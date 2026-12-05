package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.*

class P0ProtocolRegressionTest {
    private fun library() = testLibrary({ true }, { emptyList() },
        currentMediaProvider = { null }, isPlayingProvider = { false })

    private fun complete(provider: ApiProvider, port: Int, events: ConversationEvents = ConversationEvents()): String {
        val library = library()
        val registry = AuraToolRegistry(library)
        // 固定真实厂商地址的保护不为测试放开；直接用 Runner 注入本地传输目标。
        val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "", 10,
            reasoningEffort = ReasoningEffort.HIGH.id)
        return try {
            when (provider) {
                ApiProvider.ANTHROPIC -> AnthropicRunner(LlmHttpTransport(), registry).runToolLoop(
                    "fixture", emptyList(), "hello", settings, events.onStatus, events.onDelta,
                    onReasoningDelta = events.onReasoningDelta,
                    isCancelled = { false }, onProposal = {}, onActivity = events.onActivity, onDraft = events.onDraft).text
                ApiProvider.CHATGPT_SUBSCRIPTION -> OpenAiResponsesRunner(LlmHttpTransport(), registry) { "fixture" }.runToolLoop(
                    "fixture", mutableListOf(JSONObject().put("role", "user").put("content", "hello")), settings,
                    events.onStatus, events.onDelta, onReasoningDelta = events.onReasoningDelta, isCancelled = { false }, onProposal = {},
                    onActivity = events.onActivity, onDraft = events.onDraft).text
                else -> OpenAiClient(library, registry) { "fixture" }.complete(ConversationRequest(1, "test", "hello", settings, emptyList()), events).reply.text
            }
        } finally { registry.close() }
    }

    private fun readRequest(socket: Socket): JSONObject {
        socket.soTimeout = 5000
        val input = socket.getInputStream()
        val header = ByteArrayOutputStream()
        while (!header.toString(Charsets.US_ASCII).endsWith("\r\n\r\n")) {
            val byte = input.read()
            check(byte >= 0)
            header.write(byte)
            check(header.size() < 65536)
        }
        val length = Regex("(?i)Content-Length: (\\d+)").find(header.toString(Charsets.US_ASCII))!!.groupValues[1].toInt()
        return JSONObject(input.readNBytes(length).toString(Charsets.UTF_8))
    }

    private fun response(out: OutputStream, text: String, status: Int = 200, contentType: String = "application/json") {
        val bytes = text.toByteArray(Charsets.UTF_8)
        out.write("HTTP/1.1 $status Fixture\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes)
        out.flush()
    }

    @Test
    fun `all protocols project growing final body into UI before end frame after an isolated tool phase`() {
        for (provider in listOf(ApiProvider.CUSTOM, ApiProvider.ANTHROPIC, ApiProvider.CHATGPT_SUBSCRIPTION)) for (withCompletion in listOf(false, true)) {
            ServerSocket(0, 10, InetAddress.getLoopbackAddress()).use { server ->
                val first = CountDownLatch(1)
                val second = CountDownLatch(1)
                val continueBody = CountDownLatch(1)
                val finish = CountDownLatch(1)
                val sent = CompletableFuture.runAsync {
                    if (withCompletion) server.accept().use { socket ->
                        readRequest(socket)
                        response(socket.getOutputStream(), when (provider) {
                            ApiProvider.ANTHROPIC -> """{"content":[{"type":"tool_use","id":"query1","name":"get_library_summary","input":{}}]}"""
                            ApiProvider.CHATGPT_SUBSCRIPTION -> "data: {\"type\":\"response.output_item.done\",\"item\":{\"type\":\"function_call\",\"call_id\":\"query1\",\"name\":\"get_library_summary\",\"arguments\":\"{}\"}}\n\ndata: {\"type\":\"response.completed\"}\n\n"
                            else -> """{"choices":[{"message":{"tool_calls":[{"id":"query1","type":"function","function":{"name":"get_library_summary","arguments":"{}"}}]}}]}"""
                        }, contentType = if (provider == ApiProvider.CHATGPT_SUBSCRIPTION) "text/event-stream" else "application/json")
                    }
                    server.accept().use { socket ->
                        val body = readRequest(socket)
                        assertTrue(body.toString().contains(TOOL_PHASE_INSTRUCTION))
                        response(socket.getOutputStream(), when (provider) {
                            ApiProvider.ANTHROPIC -> """{"content":[{"type":"text","text":"ready"}]}"""
                            ApiProvider.CHATGPT_SUBSCRIPTION -> "data: {\"type\":\"response.output_text.delta\",\"delta\":\"ready\"}\n\ndata: {\"type\":\"response.completed\"}\n\n"
                            else -> """{"choices":[{"message":{"content":"ready"}}]}"""
                        }, contentType = if (provider == ApiProvider.CHATGPT_SUBSCRIPTION) "text/event-stream" else "application/json")
                    }
                    if (withCompletion) server.accept().use { socket ->
                        val body = readRequest(socket)
                        assertTrue(body.toString().contains(PLAYLIST_COMPLETION_INSTRUCTION))
                        assertEquals(1, body.getJSONArray("tools").length())
                        response(socket.getOutputStream(), when (provider) {
                            ApiProvider.ANTHROPIC -> """{"content":[]}"""
                            ApiProvider.CHATGPT_SUBSCRIPTION -> "data: {\"type\":\"response.completed\"}\n\n"
                            else -> """{"choices":[{"message":{"content":""}}]}"""
                        }, contentType = if (provider == ApiProvider.CHATGPT_SUBSCRIPTION) "text/event-stream" else "application/json")
                    }
                    server.accept().use { socket ->
                        val body = readRequest(socket)
                        if (provider == ApiProvider.CUSTOM) assertEquals("none", body.getString("tool_choice"))
                        else assertFalse(body.has("tools"))
                        assertFalse(body.toString().contains(TOOL_PHASE_INSTRUCTION))
                        assertTrue(body.toString().contains(finalReplyInstruction(false)))
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                        fun event(json: String) { out.write("data: $json\n\n".toByteArray()); out.flush() }
                        when (provider) {
                            ApiProvider.ANTHROPIC -> {
                                event("""{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"thinking"}}""")
                                event("""{"type":"content_block_stop","index":0}""")
                                event("""{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""")
                                event("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"hello "}}""")
                                check(continueBody.await(5, TimeUnit.SECONDS))
                                Thread.sleep(60) // 两个可见增量跨过界面的 45ms 合并窗口。
                                event("""{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"world"}}""")
                            }
                            ApiProvider.CHATGPT_SUBSCRIPTION -> {
                                event("""{"type":"response.reasoning_summary_text.delta","delta":"thinking"}""")
                                event("""{"type":"response.output_text.delta","delta":"hello "}""")
                                check(continueBody.await(5, TimeUnit.SECONDS))
                                Thread.sleep(60)
                                event("""{"type":"response.output_text.delta","delta":"world"}""")
                            }
                            else -> {
                                event("""{"choices":[{"delta":{"reasoning_content":"thinking"}}]}""")
                                event("""{"choices":[{"delta":{"content":"hello "}}]}""")
                                check(continueBody.await(5, TimeUnit.SECONDS))
                                Thread.sleep(60)
                                event("""{"choices":[{"delta":{"content":"world"}}]}""")
                            }
                        }
                        check(finish.await(5, TimeUnit.SECONDS))
                        event(when (provider) {
                            ApiProvider.ANTHROPIC -> """{"type":"message_stop"}"""
                            ApiProvider.CHATGPT_SUBSCRIPTION -> """{"type":"response.completed"}"""
                            else -> "[DONE]"
                        })
                    }
                }
                val engine = object : ConversationEngine {
                    override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                        var count = 0
                        val text = complete(provider, server.localPort, events.copy(onDelta = {
                            events.onDelta(it)
                            if (++count == 1) first.countDown() else second.countDown()
                        }))
                        return ConversationResult(ChatReply(text, null), emptyList())
                    }
                }
                val directory = TestWorkspace.directory("protocol-stream-ui-${provider.id}-")
                val library = library()
                val tools = AuraToolRegistry(library)
                val client = OpenAiClient(library, tools) { "fixture" }
                val ui = EmbeddedUiController(library, client, LocalDataStore(directory), ChatGptAuthService(directory),
                    toastNotifier = { _, _ -> }, autoLoadOnInit = false, conversationEngine = engine, tools = tools)
                ui.savePreset(ApiPreset("fixture", "fixture", ApiProvider.OLLAMA.id, ApiProvider.OLLAMA.defaultBaseUrl, "", "fixture"))
                val result = CompletableFuture.supplyAsync { ui.sendChatFromBridge("hello").getOrThrow().text }
                try {
                    assertTrue(first.await(5, TimeUnit.SECONDS), "${provider.id} buffered until end")
                    assertFalse(result.isDone)
                    assertTrue(ui.isBusy)
                    val firstMessage = ui.messages.last { it.role == "assistant" }
                    assertEquals("hello ", firstMessage.content)
                    continueBody.countDown()
                    assertTrue(second.await(5, TimeUnit.SECONDS))
                    assertFalse(result.isDone)
                    assertTrue(ui.isBusy)
                    val growingMessage = ui.messages.last { it.role == "assistant" }
                    assertEquals(firstMessage.id, growingMessage.id)
                    assertEquals("hello world", growingMessage.content)
                    assertTrue(growingMessage.activities.any { it.text == "ready" })
                    assertEquals("thinking", growingMessage.reasoning)
                    finish.countDown()
                    assertEquals("hello world", result.get(10, TimeUnit.SECONDS))
                    ui.awaitWorkerForTest()
                    assertEquals("hello world", ui.messages.last { it.role == "assistant" }.content)
                    sent.get(10, TimeUnit.SECONDS)
                } finally { continueBody.countDown(); finish.countDown(); ui.dispose() }
            }
        }
    }

    @Test
    fun `all protocols classify text preceding a formal tool without duplicating the final answer`() {
        for (provider in listOf(ApiProvider.CUSTOM, ApiProvider.ANTHROPIC, ApiProvider.CHATGPT_SUBSCRIPTION)) {
            ServerSocket(0, 10, InetAddress.getLoopbackAddress()).use { server ->
                val served = CompletableFuture.runAsync {
                    repeat(4) { round ->
                        server.accept().use { socket ->
                            readRequest(socket)
                            val out = socket.getOutputStream()
                            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n".toByteArray())
                            fun event(json: String) { out.write("data: $json\n\n".toByteArray()); out.flush() }
                            val text = when (round) { 0 -> "checking"; 1 -> "ready"; 2 -> ""; else -> "done" }
                            when (provider) {
                                ApiProvider.ANTHROPIC -> {
                                    event("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""")
                                    event("""{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"$text"}}""")
                                    if (round == 0) event("""{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"t1","name":"get_library_summary","input":{}}}""")
                                    event("""{"type":"message_stop"}""")
                                }
                                ApiProvider.CHATGPT_SUBSCRIPTION -> {
                                    event("""{"type":"response.output_text.delta","delta":"$text"}""")
                                    if (round == 0) event("""{"type":"response.output_item.done","item":{"type":"function_call","call_id":"t1","name":"get_library_summary","arguments":"{}"}}""")
                                    event("""{"type":"response.completed"}""")
                                }
                                else -> {
                                    event("""{"choices":[{"delta":{"content":"$text"}}]}""")
                                    if (round == 0) event("""{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"t1","type":"function","function":{"name":"get_library_summary","arguments":"{}"}}]}}]}""")
                                    event("[DONE]")
                                }
                            }
                        }
                    }
                }
                val stream = StreamingReplyBuffer()
                val drafts = mutableListOf<String>()
                val result = complete(provider, server.localPort, ConversationEvents(
                    onDraft = { drafts.add(it); stream.appendDraft(it) }, onDelta = stream::appendContent, onActivity = stream::appendActivity))
                assertEquals("done", result)
                assertEquals("done", stream.text())
                assertEquals(listOf("checking", "ready"), drafts)
                assertEquals(1, stream.activities().count { it.isRoundText && it.text == "checking" })
                assertTrue(stream.activities().any { it.toolName == "get_library_summary" && it.status == ActivityStatus.COMPLETE })
                served.get(5, TimeUnit.SECONDS)
            }
        }
    }

    @Test
    fun `Anthropic preserves signed and redacted blocks through a real tool round`() {
        ServerSocket(0, 10, InetAddress.getLoopbackAddress()).use { server ->
            val blocks = JSONArray("""[{"type":"thinking","thinking":" keep whitespace \n","signature":"sig-value"},{"type":"redacted_thinking","data":"opaque"},{"type":"text","text":"checking"},{"type":"tool_use","id":"tool1","name":"get_library_summary","input":{}}]""")
            val received = CompletableFuture.supplyAsync {
                server.accept().use { socket ->
                    readRequest(socket)
                    response(socket.getOutputStream(), JSONObject().put("content", blocks).toString())
                }
                server.accept().use { socket ->
                    val body = readRequest(socket)
                    response(socket.getOutputStream(), """{"content":[{"type":"text","text":"ready"}]}""")
                    server.accept().use { completionSocket ->
                        readRequest(completionSocket)
                        response(completionSocket.getOutputStream(), """{"content":[]}""")
                    }
                    server.accept().use { finalSocket ->
                        readRequest(finalSocket)
                        response(finalSocket.getOutputStream(), """{"content":[{"type":"text","text":"finished"}]}""")
                    }
                    body
                }
            }
            assertEquals("finished", complete(ApiProvider.ANTHROPIC, server.localPort))
            val messages = received.get(5, TimeUnit.SECONDS).getJSONArray("messages")
            val replay = messages.getJSONObject(1).getJSONArray("content")
            assertTrue(blocks.similar(replay), "signed blocks must be preserved, including whitespace and ordering")
        }
    }

    @Test
    fun `Anthropic accumulates signatures independently from display reasoning`() {
        val acc = AnthropicSseAccumulator()
        fun event(text: String) { acc.acceptDataLine(text, {}) }
        event("""{"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":" "}}""")
        event("""{"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"exact\n"}}""")
        event("""{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"part1"}}""")
        event("""{"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"part2"}}""")
        val block = acc.build().contentBlocks.getJSONObject(0)
        assertEquals(" exact\n", block.getString("thinking"))
        assertEquals("part1part2", block.getString("signature"))
    }

    @Test
    fun `an unrelated Claude 400 is surfaced instead of silently disabling thinking`() {
        ServerSocket(0, 10, InetAddress.getLoopbackAddress()).use { server ->
            val received = CompletableFuture.runAsync {
                server.accept().use { socket ->
                    assertTrue(readRequest(socket).has("thinking"))
                    response(socket.getOutputStream(), """{"error":{"message":"invalid fixture input"}}""", 400)
                }
                server.soTimeout = 500
                assertFailsWith<java.net.SocketTimeoutException> { server.accept().close() }
            }
            assertFailsWith<IllegalStateException> {
                complete(ApiProvider.ANTHROPIC, server.localPort)
            }
            received.get(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `first draft ends reasoning timing before the round completes`() {
        var time = 100L
        val stream = StreamingReplyBuffer(clock = { time })
        stream.appendReasoning("thinking")
        time = 200L
        stream.appendDraft("visible")
        time = 900L
        stream.appendContent("visible")
        assertEquals(100L, stream.duration(final = true))
    }

    @Test
    fun `round classification preserves prior final text and visible tool commentary`() {
        val stream = StreamingReplyBuffer()
        stream.appendContent("prior")
        stream.appendDraft("checking")
        assertEquals("prior", stream.text(), "未归类文字不能混入正文")
        assertEquals("checking", stream.activities().single().text)
        stream.appendActivity(ConversationActivity("checking", isRoundText = true))
        assertEquals("prior", stream.text())
        assertEquals("checking", stream.activities().single().text)
        stream.appendDraft("answer")
        assertEquals("prior", stream.text())
        stream.appendContent("answer")
        assertEquals("prioranswer", stream.text())
        assertEquals(listOf("checking"), stream.activities().map { it.text }, "已提交的临时文字不能在过程里重复")
    }

    @Test
    fun `confirmed final reply deltas remain visible immediately and are never retracted`() {
        val stream = StreamingReplyBuffer()
        stream.appendContent("这是")
        assertEquals("这是", stream.text())
        stream.appendContent("最终回复。")
        assertEquals("这是最终回复。", stream.text())
        stream.appendActivity(ConversationActivity("工具状态", id = "tool", toolName = "search_tracks"))
        assertEquals("这是最终回复。", stream.text())
    }

    @Test
    fun `first final body frame bypasses process throttle while later frames keep batching`() {
        var time = 100L
        val stream = StreamingReplyBuffer(clock = { time })
        stream.appendReasoning("thinking")
        assertTrue(stream.takeForDisplay())
        time++
        stream.appendContent("hello")
        assertTrue(stream.takeForDisplay(), "正文首帧不能被刚刷新的过程帧抑制")
        time++
        stream.appendContent(" world")
        assertFalse(stream.takeForDisplay())
        time += 45
        assertTrue(stream.takeForDisplay())
        assertEquals("hello world", stream.text())
    }
}
