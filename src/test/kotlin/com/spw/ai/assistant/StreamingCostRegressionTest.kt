package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.*

class StreamingCostRegressionTest {
    private val protocols = listOf("chat_completions", "responses", "anthropic")
    private data class Reply(val body: String, val status: Int = 200, val type: String = "text/event-stream")
    private fun event(value: String) = "data: $value\n\n"

    private fun serve(replies: List<Reply>, run: (Int) -> Unit): List<JSONObject> =
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val received = CompletableFuture.supplyAsync {
                replies.map { reply -> server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream()
                    val headers = ByteArrayOutputStream()
                    while (!headers.toString(Charsets.US_ASCII).endsWith("\r\n\r\n")) {
                        val byte = input.read()
                        check(byte >= 0 && headers.size() < 65536)
                        headers.write(byte)
                    }
                    val length = Regex("(?i)Content-Length: (\\d+)").find(headers.toString(Charsets.US_ASCII))!!.groupValues[1].toInt()
                    val body = JSONObject(input.readNBytes(length).toString(Charsets.UTF_8))
                    val bytes = reply.body.toByteArray(Charsets.UTF_8)
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 ${reply.status} Fixture\r\nContent-Type: ${reply.type}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes)
                        flush()
                    }
                    body
                } }.also { server.close() }
            }
            run(server.localPort)
            received.get(5, TimeUnit.SECONDS)
        }

    private fun run(protocol: String, port: Int, metrics: MutableList<JSONObject>, writes: MutableList<String> = mutableListOf()): String {
        val library = testLibrary({ true }, { emptyList() }, currentMediaProvider = { null }, isPlayingProvider = { false })
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> {
                writes.add(action)
                return Result.success("done")
            }
        }
        val registry = AuraToolRegistry(library, host)
        val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "", 10)
        val diagnostics = RequestDiagnostics()
        val transport = LlmHttpTransport(diagnostics = diagnostics)
        try {
            return when (protocol) {
                "responses" -> OpenAiResponsesRunner(transport, registry) { "fixture" }.runToolLoop("fixture",
                    mutableListOf(JSONObject().put("role", "user").put("content", "fixture")), settings,
                    {}, diagnostics::finalText, isCancelled = { false }, onProposal = {}).text
                "anthropic" -> AnthropicRunner(transport, registry).runToolLoop("fixture", emptyList(), "fixture", settings,
                    {}, diagnostics::finalText, isCancelled = { false }, onProposal = {}).text
                else -> OpenAiClient(library, registry, { "fixture" }, metrics::add).complete(
                    ConversationRequest(1, "fixture", "fixture", settings, emptyList()), ConversationEvents()).reply.text
            }
        } finally {
            if (protocol != "chat_completions") metrics.add(diagnostics.report(protocol, "returned"))
            registry.close()
        }
    }

    private fun answer(protocol: String, text: String = "done", usage: Boolean = false): String = when (protocol) {
        "responses" -> event("""{"type":"response.output_text.delta","delta":"$text"}""") +
            event(if (usage) """{"type":"response.completed","response":{"usage":{"input_tokens":100,"output_tokens":20,"input_tokens_details":{"cached_tokens":40},"output_tokens_details":{"reasoning_tokens":5}}}}"""
                else """{"type":"response.completed"}""")
        "anthropic" -> (if (usage) event("""{"type":"message_start","message":{"usage":{"input_tokens":100,"output_tokens":1,"cache_read_input_tokens":40,"cache_creation_input_tokens":10}}}""") else "") +
            event("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"$text"}}""") +
            (if (usage) event("""{"type":"message_delta","usage":{"output_tokens":10}}""") +
                event("""{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":20,"output_tokens_details":{"reasoning_tokens":5}}}""") else "") + event("""{"type":"message_stop"}""")
        else -> event("""{"choices":[{"delta":{"content":"$text"}}]}""") +
            event("""{"choices":[{"delta":{},"finish_reason":"stop"}]}""") +
            (if (usage) event("""{"choices":[],"usage":{"prompt_tokens":100,"completion_tokens":20,"prompt_tokens_details":{"cached_tokens":40},"completion_tokens_details":{"reasoning_tokens":5}}}""") else "") + event("[DONE]")
    }

    @Test
    fun `usage is collected from the same response with cumulative Claude snapshots counted once`() {
        for (protocol in protocols) {
            val metrics = mutableListOf<JSONObject>()
            val requests = serve(listOf(Reply(answer(protocol, usage = true)))) { port -> assertEquals("done", run(protocol, port, metrics)) }
            assertEquals(1, requests.size)
            val report = metrics.single()
            assertEquals(1, report.getInt("usage_attempts"))
            assertEquals(1, report.getInt("usage_complete_attempts"))
            assertEquals(0, report.getInt("usage_missing_attempts"))
            assertEquals(100, report.getLong("reported_input_tokens"))
            assertEquals(20, report.getLong("reported_output_tokens"))
            assertEquals(40, report.getLong("reported_cached_input_tokens"))
            assertEquals(5, report.getLong("reported_reasoning_tokens"))
            assertFalse(report.isNull("first_received_text_ms"))
            if (protocol == "anthropic") assertEquals(10, report.getLong("reported_cache_creation_input_tokens"))
        }
    }

    @Test
    fun `missing usage is null and never triggers an extra request`() {
        for (protocol in protocols) {
            val metrics = mutableListOf<JSONObject>()
            serve(listOf(Reply(answer(protocol)))) { port -> assertEquals("done", run(protocol, port, metrics)) }
            val report = metrics.single()
            assertEquals(0, report.getInt("usage_attempts"))
            assertEquals(1, report.getInt("usage_missing_attempts"))
            assertTrue(report.isNull("reported_input_tokens"))
            assertTrue(report.isNull("reported_output_tokens"))
        }
    }

    @Test
    fun `usage totals retain reported attempts without adding cache or reasoning details again`() {
        val diagnostics = RequestDiagnostics()
        val first = diagnostics.httpAttempt(1, 0, 0)
        first.usage(JSONObject("""{"input_tokens":100,"output_tokens":1,"cache_read_input_tokens":40}"""), "anthropic")
        first.usage(JSONObject("""{"output_tokens":20}"""), "anthropic")
        first.finish()
        first.finish()
        val second = diagnostics.httpAttempt(1, 0, 0)
        second.usage(JSONObject("""{"input_tokens":120,"output_tokens":30,"output_tokens_details":{"reasoning_tokens":5}}"""), "responses")
        second.finish()
        diagnostics.httpAttempt(1, 0, 0).finish()
        val report = diagnostics.report("responses", "returned")
        assertEquals(220, report.getLong("reported_input_tokens"))
        assertEquals(50, report.getLong("reported_output_tokens"))
        assertEquals(2, report.getInt("usage_complete_attempts"))
        assertEquals(1, report.getInt("usage_missing_attempts"))
    }

    @Test
    fun `empty completed responses stop locally without buying another answer`() {
        for (protocol in protocols) {
            val metrics = mutableListOf<JSONObject>()
            serve(listOf(Reply(answer(protocol, "")))) { port -> assertTrue(run(protocol, port, metrics).contains("未自动重新生成")) }
            assertEquals(1, metrics.single().getInt("http_attempts"))
        }
    }

    @Test
    fun `EOF and explicit truncation never execute returned tools or regenerate`() {
        for (protocol in protocols) for (explicit in listOf(false, true)) {
            val writes = mutableListOf<String>()
            val metrics = mutableListOf<JSONObject>()
            val tool = when (protocol) {
                "responses" -> event("""{"type":"response.output_item.done","output_index":0,"item":{"type":"function_call","id":"f1","call_id":"c1","name":"control_playback","arguments":"{\"action\":\"pause\"}"}}""") +
                    if (explicit) event("""{"type":"response.incomplete","response":{"status":"incomplete"}}""") else ""
                "anthropic" -> event("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"c1","name":"control_playback","input":{"action":"pause"}}}""") +
                    if (explicit) event("""{"type":"message_delta","delta":{"stop_reason":"max_tokens"}}""") + event("""{"type":"message_stop"}""") else ""
                else -> event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"control_playback","arguments":"{\"action\":\"pause\"}"}}]}}]}""") +
                    if (explicit) event("""{"choices":[{"delta":{},"finish_reason":"length"}]}""") + event("[DONE]") else ""
            }
            serve(listOf(Reply(tool))) { port -> assertTrue(run(protocol, port, metrics, writes).contains(INCOMPLETE_REPLY_NOTICE)) }
            assertTrue(writes.isEmpty(), "$protocol/$explicit must not execute truncated tools")
            assertEquals(1, metrics.single().getInt("http_attempts"))
        }
    }

    @Test
    fun `Responses replays original encrypted reasoning and all calls exactly once`() {
        val reasoning = JSONObject("""{"type":"reasoning","id":"r1","summary":[],"encrypted_content":"synthetic-opaque"}""")
        val calls = listOf("c1", "c2").mapIndexed { i, id -> JSONObject().put("type", "function_call").put("id", "f$i")
            .put("call_id", id).put("name", "get_library_summary").put("arguments", "{}") }
        val output = JSONArray().put(reasoning).put(calls[0]).put(calls[1])
        val first = event(JSONObject().put("type", "response.output_item.done").put("output_index", 0).put("item", reasoning).toString()) +
            calls.mapIndexed { i, item -> event(JSONObject().put("type", "response.output_item.done").put("output_index", i + 1).put("item", item).toString()) }.joinToString("") +
            event(JSONObject().put("type", "response.completed").put("response", JSONObject().put("output", output)).toString())
        val requests = serve(listOf(Reply(first), Reply(answer("responses")))) { port -> assertEquals("done", run("responses", port, mutableListOf())) }
        assertTrue(requests.all { !it.getBoolean("store") })
        assertEquals("reasoning.encrypted_content", requests.first().getJSONArray("include").getString(0))
        val input = requests[1].getJSONArray("input")
        val items = (0 until input.length()).map { input.getJSONObject(it) }
        assertTrue(reasoning.similar(items[1]))
        assertEquals(listOf("c1", "c2"), items.filter { it.optString("type") == "function_call" }.map { it.getString("call_id") })
        assertEquals(listOf("c1", "c2"), items.filter { it.optString("type") == "function_call_output" }.map { it.getString("call_id") })
    }

    @Test
    fun `auth refresh is counted separately and does not regenerate successful output`() {
        val metrics = mutableListOf<JSONObject>()
        serve(listOf(Reply("""{"error":{"message":"expired"}}""", 401, "application/json"), Reply(answer("responses", usage = true)))) { port ->
            assertEquals("done", run("responses", port, metrics))
        }
        val report = metrics.single()
        assertEquals(2, report.getInt("http_attempts"))
        assertEquals(1, report.getInt("auth_retries"))
        assertEquals(0, report.getInt("compatibility_retries"))
        assertEquals(1, report.getInt("usage_missing_attempts"))
    }

    @Test
    fun `unsupported tools after a real playback result cannot restart in fallback mode`() {
        val first = """{"choices":[{"message":{"tool_calls":[{"id":"c1","type":"function","function":{"name":"control_playback","arguments":"{\"action\":\"pause\"}"}}]}}]}"""
        val writes = mutableListOf<String>()
        val metrics = mutableListOf<JSONObject>()
        serve(listOf(Reply(first, type = "application/json"), Reply("""{"error":{"message":"tools unsupported"}}""", 400, "application/json"))) { port ->
            assertFailsWith<IllegalStateException> { run("chat_completions", port, metrics, writes) }
        }
        assertEquals(listOf("pause"), writes)
        assertEquals(2, metrics.single().getInt("http_attempts"))
        assertEquals(0, metrics.single().getInt("compatibility_retries"))
    }
}
