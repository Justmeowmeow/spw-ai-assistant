package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.*

class RequestDiagnosticsTest {
    @Test fun failuresAndPrecancelledRequestsEmitOneNumericReport() {
        val library = testLibrary({ true }, { emptyList() })
        val registry = AuraToolRegistry(library)
        val reports = mutableListOf<JSONObject>()
        val client = OpenAiClient(library, registry, { "PRIVATE_TOKEN" }, reports::add)
        try {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5000
                val received = CompletableFuture.runAsync {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream()
                        val headers = ByteArrayOutputStream()
                        while (!headers.toString(Charsets.US_ASCII).endsWith("\r\n\r\n")) {
                            val b = input.read()
                            check(b >= 0 && headers.size() < 65536)
                            headers.write(b)
                        }
                        val length = Regex("(?i)Content-Length: (\\d+)").find(headers.toString(Charsets.US_ASCII))!!.groupValues[1].toInt()
                        check(input.readNBytes(length).size == length)
                        val error = """{"error":{"message":"PRIVATE_ERROR"}}""".toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json\r\nContent-Length: ${error.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(error)
                            flush()
                        }
                    }
                }
                val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:${server.localPort}/v1", "PRIVATE_KEY", "PRIVATE_MODEL", "PRIVATE_SYSTEM", 10)
                assertFailsWith<IllegalStateException> {
                    client.complete(ConversationRequest(1, "PRIVATE_SESSION", "PRIVATE_PROMPT", settings, emptyList()), ConversationEvents())
                }
                received.get(5, TimeUnit.SECONDS)
                assertEquals(1, reports.size)
                assertEquals("failed", reports.single().getString("outcome"))
                assertEquals(1, reports.single().getInt("http_errors"))
                assertEquals(1, reports.single().getInt("http_finished"))
                val cancel = RequestCancellation()
                cancel.signal().forEach { it() }
                assertFailsWith<InterruptedException> {
                    client.complete(ConversationRequest(2, "PRIVATE_SESSION", "PRIVATE_PROMPT", settings, emptyList(), cancel), ConversationEvents())
                }
                assertEquals(2, reports.size)
                assertEquals("cancelled", reports.last().getString("outcome"))
                assertEquals(0, reports.last().getInt("http_attempts"))
                assertFalse(reports.toString().contains("PRIVATE_"))
            }
        } finally { registry.close() }
    }

    @Test fun numericCountersDistinguishWaitingFailureAndUnassessedTask() {
        var now = 0L
        val metrics = RequestDiagnostics { now }
        val attempt = metrics.httpAttempt(100, 2, 70)
        now = 3_000_000
        attempt.headers(401)
        attempt.headers(200)
        now = 8_000_000
        attempt.finish()
        attempt.finish()
        val tool = metrics.toolStarted()
        now = 10_000_000
        metrics.toolFinished(tool, ActivityStatus.WAITING)
        metrics.toolFinished(tool, ActivityStatus.FAILED)
        metrics.rejectedCall()
        metrics.finalText("")
        assertTrue(metrics.report("chat_completions", "failed").isNull("first_final_text_ms"))
        metrics.finalText("private text")
        now = 20_000_000
        metrics.finalText("later")
        metrics.roundCompleted(18, false, true)
        metrics.roundCompleted(19, true, false)
        val report = metrics.report("chat_completions", "returned")
        assertEquals(1, report.getInt("http_errors"))
        assertEquals(1, report.getInt("http_finished"))
        assertEquals(3, report.getInt("http_header_ms_total"))
        assertEquals(8, report.getInt("http_elapsed_ms_total"))
        assertEquals(10, report.getInt("first_final_text_ms"))
        assertEquals(1, report.getInt("tools_waiting"))
        assertEquals(1, report.getInt("tools_failed"))
        assertEquals(1, report.getInt("rejected_calls"))
        assertEquals(18, report.getInt("ordinary_rounds"))
        assertTrue(report.getBoolean("playlist_closure"))
        assertTrue(report.getBoolean("round_limit_reached"))
        assertEquals("unassessed", report.getString("task_success"))
        assertFalse(report.toString().contains("private text"))
    }

    private data class Call(val name: String? = null, val args: String = "{}")

    private fun response(protocol: String, call: Call, final: Boolean): String {
        val text = if (final) "完成。" else "处理过程。"
        val events = when (protocol) {
            "anthropic" -> listOf(
                JSONObject().put("type", "content_block_start").put("index", 0).put("content_block",
                    if (call.name == null) JSONObject().put("type", "text").put("text", text)
                    else JSONObject().put("type", "tool_use").put("id", "c1").put("name", call.name).put("input", JSONObject(call.args))),
                JSONObject().put("type", "message_stop"))
            "responses" -> listOf(
                if (call.name == null) JSONObject().put("type", "response.output_text.delta").put("delta", text)
                else JSONObject().put("type", "response.output_item.done").put("item", JSONObject().put("type", "function_call")
                    .put("call_id", "c1").put("name", call.name).put("arguments", call.args)),
                JSONObject().put("type", "response.completed"))
            else -> listOf(JSONObject().put("choices", JSONArray().put(JSONObject().put("delta",
                if (call.name == null) JSONObject().put("content", text) else JSONObject().put("tool_calls", JSONArray().put(
                    JSONObject().put("index", 0).put("id", "c1").put("type", "function").put("function",
                        JSONObject().put("name", call.name).put("arguments", call.args))))))))
        }
        return events.joinToString("") { "data: $it\n\n" } + if (protocol == "chat_completions") "data: [DONE]\n\n" else ""
    }

    @Test fun allProtocolsMeasureActualWireBytesAndOfflineTaskContracts() {
        val measurements = JSONArray()
        val scenarios = linkedMapOf(
            "question" to listOf(Call()),
            "playlist" to listOf(Call("search_tracks"), Call("propose_playlist", """{"title":"合成歌单","track_indices":[1]}"""), Call()),
            "read_only_query" to listOf(Call("search_tracks"), Call()),
            "structured_query" to listOf(Call("get_metadata_genres"), Call()),
            "preference_preview" to listOf(Call("personal_preferences", """{"action":"remember","rule":"推荐合成曲目"}"""), Call()),
            "rejected_action" to listOf(Call("control_playback", """{"action":"invalid"}"""), Call())
        )
        for (protocol in listOf("chat_completions", "responses", "anthropic")) for ((scenario, calls) in scenarios) {
            ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5000
                val wire = CompletableFuture.supplyAsync {
                    calls.mapIndexed { index, call -> server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream()
                        val header = ByteArrayOutputStream()
                        while (!header.toString(Charsets.US_ASCII).endsWith("\r\n\r\n")) {
                            val b = input.read()
                            check(b >= 0 && header.size() < 65536)
                            header.write(b)
                        }
                        val length = Regex("(?i)Content-Length: (\\d+)").find(header.toString(Charsets.US_ASCII))!!.groupValues[1].toInt()
                        val bytes = input.readNBytes(length)
                        check(bytes.size == length)
                        val body = JSONObject(bytes.toString(Charsets.UTF_8))
                        val reply = response(protocol, call, index == calls.lastIndex).toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${reply.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(reply)
                            flush()
                        }
                        length to body
                    } }
                }
                val track = MediaItem("Synthetic", "Artist", "Album", "Artist", "C:/Synthetic/track.flac", "synthetic", 2020, "Pop", 1, 1000L, false, true)
                val library = testLibrary({ true }, { listOf(track) }, currentMediaProvider = { null }, isPlayingProvider = { false })
                library.ensureLoaded()
                var writes = 0
                val host = object : AuraHostActions by SpwAuraHostActions {
                    override fun readMetadataGenres() = Result.success((1..50).map {
                        HostMetadataGenre("Genre-$it", listOf("流派-$it", "Alias-$it"))
                    })
                    override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> {
                        writes++
                        return Result.success(QueuePlayOutcome(tracks.size))
                    }
                    override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> {
                        writes++
                        return Result.success("synthetic")
                    }
                }
                val registry = AuraToolRegistry(library, host)
                val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:${server.localPort}/v1", "PRIVATE_KEY", "PRIVATE_MODEL", "PRIVATE_PROMPT", 10)
                val metrics = RequestDiagnostics()
                val transport = LlmHttpTransport(diagnostics = metrics)
                val proposals = mutableListOf<PlaylistProposal>()
                val pending = mutableListOf<PendingHostAction>()
                var report: JSONObject? = null
                val events = ConversationEvents(onDelta = metrics::finalText)
                try {
                    val reply = when (protocol) {
                        "anthropic" -> AnthropicRunner(transport, registry).runToolLoop("fixture", emptyList(), "fixture", settings,
                            {}, events.onDelta, isCancelled = { false }, onProposal = proposals::add, onPendingAction = pending::add).text
                        "responses" -> OpenAiResponsesRunner(transport, registry) { "PRIVATE_TOKEN" }.runToolLoop("fixture",
                            mutableListOf(JSONObject().put("role", "user").put("content", "fixture")), settings, {}, events.onDelta,
                            isCancelled = { false }, onProposal = proposals::add, onPendingAction = pending::add).text
                        else -> OpenAiClient(library, registry, { "PRIVATE_TOKEN" }, { report = it }).complete(
                            ConversationRequest(1, "PRIVATE_SESSION", "PRIVATE_USER_TEXT", settings, emptyList()), events).reply.also {
                                it.proposal?.let(proposals::add)
                                pending.addAll(it.pendingActions)
                            }.text
                    }
                    assertEquals("完成。", reply)
                    assertEquals(if (scenario == "playlist") 1 else 0, proposals.size)
                    assertEquals(if (scenario == "preference_preview") 1 else 0, pending.size)
                    assertTrue(registry.personalPreferences.load().isEmpty(), "生成预览不能写入偏好")
                    assertEquals(0, writes, "诊断和推荐不能触发真实播放或其他写入")
                    val bodies = wire.get(5, TimeUnit.SECONDS)
                    if (scenario == "structured_query") {
                        assertEquals(2, bodies.size, "精简工具回执不能增加模型请求")
                        val body = bodies.last().second
                        val items = body.getJSONArray(if (protocol == "responses") "input" else "messages")
                        val records = (0 until items.length()).map { items.getJSONObject(it) }
                        val receipt = when (protocol) {
                            "responses" -> records.last { it.optString("type") == "function_call_output" }.getString("output")
                            "anthropic" -> records.mapNotNull { it.optJSONArray("content") }.flatMap { blocks ->
                                (0 until blocks.length()).map { blocks.getJSONObject(it) }
                            }.last { it.optString("type") == "tool_result" }.getString("content")
                            else -> records.last { it.optString("role") == "tool" }.getString("content")
                        }
                        assertTrue(receipt.startsWith('{'), "$protocol structured receipt: $receipt")
                        val json = JSONObject(receipt)
                        assertEquals(50, json.getJSONArray("genres").length())
                        assertEquals("流派-50", json.getJSONArray("genres").getJSONObject(49).getJSONArray("aliases").getString(0))
                        assertEquals(json.toString(), receipt, "三种协议均使用无损紧凑回执")
                        assertEquals(18, ToolPhase.MAX_ROUNDS)
                    }
                    val actual = report ?: metrics.report(protocol, "returned")
                    assertEquals(bodies.sumOf { it.first }.toLong(), actual.getLong("request_body_bytes"))
                    assertEquals(bodies.size, actual.getInt("http_attempts"))
                    assertEquals(bodies.size, actual.getInt("http_finished"))
                    assertEquals(0, actual.getInt("http_errors"))
                    assertEquals(if (scenario == "rejected_action") 1 else 0, actual.getInt("tools_failed"))
                    assertEquals(if (scenario == "preference_preview") 1 else 0, actual.getInt("tools_waiting"))
                    assertFalse(actual.isNull("first_final_text_ms"))
                    assertEquals("unassessed", actual.getString("task_success"))
                    assertFalse(actual.toString().contains("PRIVATE_"))
                    val full = bodies.first().second
                    val compact = JSONObject(full.toString()).put("tools", candidateTools(protocol))
                    measurements.put(JSONObject().put("scenario", scenario).put("metrics", actual)
                        .put("offline_contract_passed", true).put("first_request_bytes", bodies.first().first)
                        .put("hypothetical_core_request_bytes", compact.toString().toByteArray(Charsets.UTF_8).size))
                } finally { registry.close() }
            }
        }
        val dir = Path.of(System.getProperty("aura.test.workspace"), "ai-native-batch2")
        Files.createDirectories(dir)
        Files.writeString(dir.resolve("benchmark.json"), JSONObject().put("environment", "loopback_scripted_sse_synthetic_library")
            .put("real_model_tasks_assessed", 0).put("production_tool_loading", "full")
            .put("business_tools", AuraToolSchemas.toolNames().size).put("measurements", measurements).toString(2))
    }

    /** 仅估算候选方案，尚不路由真实模型；不把移除 schema 当成任务成功。 */
    private fun candidateTools(protocol: String): JSONArray {
        val core = setOf("get_library_summary", "get_current_playing", "get_playback_queue", "get_lyrics", "get_listening_stats",
            "search_tracks", "sample_tracks", "propose_playlist", "control_playback", "list_playlists", "get_playlist_tracks", "timer", "personal_preferences")
        val all = AuraToolSchemas.buildChatCompletionToolsSchema()
        val selected = JSONArray((0 until all.length()).map { all.getJSONObject(it) }.filter { it.getJSONObject("function").getString("name") in core })
        return when (protocol) {
            "responses" -> convertToolsToResponsesFormat(selected)
            "anthropic" -> convertToolsToAnthropicFormat(selected)
            else -> selected
        }
    }
}
