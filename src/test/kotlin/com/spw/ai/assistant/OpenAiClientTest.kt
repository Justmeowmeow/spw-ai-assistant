package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OpenAiClientTest {
    @Test
    fun `raw DSML is withheld at every frame boundary while ordinary text keeps streaming`() {
        for (marker in listOf("<｜DSML｜", "<|DSML|")) {
            val raw = "说明。${marker}calls>${marker}invoke name=\"control_playback\">pause"
            for (split in 0..raw.length) {
                val deltas = mutableListOf<String>()
                val text = ChatCompletionText(deltas::add)
                text.append(raw.take(split))
                text.append(raw.drop(split))
                val result = text.finish(StreamCompletionResult(raw, null, true))
                assertEquals("说明。", deltas.joinToString(""), "split=$split")
                assertEquals("说明。", result.content)
                assertTrue(result.hasUnparsedToolMarkup)
            }
        }
        val deltas = mutableListOf<String>()
        val text = ChatCompletionText(deltas::add)
        text.append("音量 < 50%，")
        assertEquals("音量 < 50%，", deltas.joinToString(""))
        text.append("A < B，C > D；结尾 <")
        val result = text.finish(StreamCompletionResult("", null, true))
        assertEquals("音量 < 50%，A < B，C > D；结尾 <", result.content)
        assertEquals(result.content, deltas.joinToString(""))
        assertFalse(result.hasUnparsedToolMarkup)
        val truncated = ChatCompletionText({})
        truncated.append("<｜DSML")
        assertTrue(truncated.finish(StreamCompletionResult("", null, true)).hasUnparsedToolMarkup)
    }

    @Test
    fun `malformed tool text gets one correction and only formal calls execute in JSON and SSE`() {
        for (contentType in listOf("application/json", "text/event-stream")) {
            val bodies = listOf(
                JSONObject().put("content", "准备执行。<｜DSML｜calls><｜DSML｜invoke name=\"control_playback\">pause"),
                JSONObject().put("content", "先查曲库。<｜DSML｜calls>ignored")
                    .put("reasoning_content", "先核实真实歌曲。")
                    .put("tool_calls", org.json.JSONArray().put(JSONObject().put("id", "c1").put("type", "function")
                        .put("function", JSONObject().put("name", "search_tracks").put("arguments", "{}")))),
                JSONObject().put("content", "就绪。"),
                JSONObject().put("content", ""),
                JSONObject().put("content", "查完了。")
            )
            val replies = bodies.map { message -> if (contentType == "application/json")
                JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", message))).toString()
            else {
                // 含标记的文本刻意逐字符分帧，正式工具字段随后到达。
                message.optString("content").map { piece ->
                    "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", JSONObject().put("content", piece.toString())))) + "\n\n"
                }.joinToString("") + "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta",
                    JSONObject(message.toString()).apply { remove("content") }))) + "\n\ndata: [DONE]\n\n"
            } }
            var writes = 0
            val host = object : AuraHostActions by SpwAuraHostActions {
                override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> {
                    writes++
                    return Result.success("paused")
                }
            }
            val client = OpenAiClient(testLibrary({ true }, { emptyList() }), hostActions = host)
            val deltas = mutableListOf<String>()
            val activities = mutableListOf<ConversationActivity>()
            try {
                val requests = serveReplies(contentType, replies) { port ->
                    val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "", 10)
                    val result = client.complete(ConversationRequest(1, "test", "查询", settings, emptyList()),
                        ConversationEvents(onDelta = deltas::add, onActivity = activities::add))
                    assertEquals("查完了。", result.reply.text)
                    assertFalse(result.history.toString().contains("DSML"))
                }
                assertEquals("查完了。", deltas.joinToString(""))
                assertFalse(activities.any { it.text.contains("DSML") })
                assertEquals(listOf("search_tracks", "search_tracks"), activities.filter { it.toolName.isNotEmpty() }.map { it.toolName })
                assertEquals(0, writes)
                val messages = requests.last().getJSONArray("messages")
                val assistant = (0 until messages.length()).map { messages.getJSONObject(it) }
                    .single { it.optString("role") == "assistant" && it.has("tool_calls") }
                assertEquals("先核实真实歌曲。", assistant.getString("reasoning_content"))
                assertEquals("先查曲库。", assistant.getString("content"))
            } finally { client.toolRegistry().close() }
        }
    }

    @Test
    fun `persistent malformed output stops without replaying completed actions`() {
        val call = """{"choices":[{"message":{"tool_calls":[{"id":"c1","type":"function","function":{"name":"control_playback","arguments":"{\"action\":\"pause\"}"}}]}}]}"""
        val malformed = """{"choices":[{"message":{"content":"<|DSML|calls><|DSML|invoke name=\"control_playback\">pause"}}]}"""
        var writes = 0
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> {
                writes++
                return Result.success("已暂停")
            }
        }
        val client = OpenAiClient(testLibrary({ true }, { emptyList() }), hostActions = host)
        val deltas = mutableListOf<String>()
        try {
            serveReplies("application/json", listOf(call, malformed, malformed)) { port ->
                val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "", 10)
                val reply = client.complete(ConversationRequest(1, "test", "暂停", settings, emptyList()), ConversationEvents(onDelta = deltas::add)).reply
                assertEquals(UNPARSED_TOOL_NOTICE, reply.text)
                assertEquals(reply.text, deltas.joinToString(""))
            }
            assertEquals(1, writes)
        } finally { client.toolRegistry().close() }
    }

    @Test
    fun `round limit explicitly disables tools and suppresses raw summary markers without losing cards`() {
        for (contentType in listOf("application/json", "text/event-stream")) {
            val media = MediaItem("Song", "Artist", "Album", "Artist", "C:/fixture/track.flac", "track", 2020, "Pop", 1, 1000L, false, true)
            val client = OpenAiClient(testLibrary({ true }, { listOf(media) }))
            val call = JSONObject().put("tool_calls", org.json.JSONArray().put(JSONObject().put("id", "c1").put("type", "function")
                .put("function", JSONObject().put("name", "propose_playlist").put("arguments", """{"title":"待试听","track_indices":[1]}"""))))
            fun encode(message: JSONObject) = if (contentType == "application/json")
                JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("message", message))).toString()
            else "data: " + JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("delta", message))) + "\n\ndata: [DONE]\n\n"
            val summary = JSONObject().put("content", "已生成卡片。<｜DSML｜calls>must not render")
            val deltas = mutableListOf<String>()
            try {
                val requests = serveReplies(contentType, List(ToolPhase.MAX_ROUNDS) { encode(call) } + encode(summary)) { port ->
                    val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "", 10)
                    val reply = client.complete(ConversationRequest(1, "test", "选歌", settings, emptyList()), ConversationEvents(onDelta = deltas::add)).reply
                    assertEquals("已生成卡片。\n\n$UNPARSED_TOOL_NOTICE", reply.text)
                    assertEquals(reply.text, deltas.joinToString(""))
                    assertEquals("待试听", reply.proposal!!.title)
                    assertTrue(reply.pendingActions.isEmpty())
                }
                assertEquals("none", requests.last().getString("tool_choice"))
                assertTrue(requests.last().getJSONArray("tools").length() > 0)
                val messages = requests.last().getJSONArray("messages")
                assertTrue(messages.getJSONObject(messages.length() - 1).getString("content").contains("尚未处理"))
            } finally { client.toolRegistry().close() }
        }
    }

    @Test
    fun `all three protocols report actual tools as ordered activity events`() {
        fun event(obj: JSONObject) = "data: $obj\n\n"
        fun sse(vararg json: String) = json.joinToString("") { "data: $it\n\n" }
        val chatCall = """{"choices":[{"message":{"content":"先查曲库。","tool_calls":[{"id":"call1","type":"function","function":{"name":"search_tracks","arguments":"{}"}}]}}]}"""
        val responseCall = event(JSONObject().put("type", "response.output_text.delta").put("delta", "先查曲库。")) + event(JSONObject().put("type", "response.output_item.done").put("output_index", 0)
            .put("item", JSONObject().put("type", "function_call").put("id", "item1").put("call_id", "call1")
                .put("name", "search_tracks").put("arguments", "{}"))) + event(JSONObject().put("type", "response.completed"))
        val anthropicCall = """{"content":[{"type":"text","text":"先查曲库。"},{"type":"tool_use","id":"call1","name":"search_tracks","input":{}}]}"""
        val chatStream = sse("""{"choices":[{"delta":{"content":"先查"}}]}""",
            """{"choices":[{"delta":{"content":"曲库。"}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call1","type":"function","function":{"name":"search_tracks","arguments":"{}"}}]}}]}""", "[DONE]")
        val anthropicStream = sse("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"先查"}}""",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"曲库。"}}""",
            """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"call1","name":"search_tracks","input":{}}}""",
            """{"type":"message_stop"}""")
        for (rounds in listOf(1, 6, ToolPhase.MAX_ROUNDS)) {
        for ((provider, type, first) in listOf(
            Triple(ApiProvider.CUSTOM, "application/json", chatCall),
            Triple(ApiProvider.CHATGPT_SUBSCRIPTION, "text/event-stream", responseCall),
            Triple(ApiProvider.ANTHROPIC, "application/json", anthropicCall),
            Triple(ApiProvider.CUSTOM, "text/event-stream", chatStream),
            Triple(ApiProvider.ANTHROPIC, "text/event-stream", anthropicStream)
        )) {
            val library = testLibrary({ true }, { emptyList() })
            val registry = AuraToolRegistry(library)
            val client = OpenAiClient(library)
            val activities = mutableListOf<ConversationActivity>()
            val deltas = mutableListOf<String>()
            val timeline = mutableListOf<String>()
            val displayText: (String) -> Unit = { deltas.add(it); timeline.add("body:$it") }
            val displayActivity: (ConversationActivity) -> Unit = { activities.add(it); timeline.add("activity:${it.text}") }
            val last = when (provider) {
                ApiProvider.CHATGPT_SUBSCRIPTION -> event(JSONObject().put("type", "response.output_text.delta").put("delta", "do")) +
                    event(JSONObject().put("type", "response.output_text.delta").put("delta", "ne")) +
                    event(JSONObject().put("type", "response.completed"))
                ApiProvider.ANTHROPIC -> if (type == "application/json") """{"content":[{"type":"text","text":"done"}]}""" else sse(
                    """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":"do"}}""",
                    """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ne"}}""", """{"type":"message_stop"}""")
                else -> if (type == "application/json") """{"choices":[{"message":{"content":"done"}}]}""" else sse(
                    """{"choices":[{"delta":{"content":"do"}}]}""", """{"choices":[{"delta":{"content":"ne"}}]}""", "[DONE]")
            }
            try {
                val ready = when (provider) {
                    ApiProvider.CHATGPT_SUBSCRIPTION -> sse("""{"type":"response.completed"}""")
                    ApiProvider.ANTHROPIC -> if (type == "application/json") """{"content":[]}""" else sse("""{"type":"message_stop"}""")
                    else -> if (type == "application/json") """{"choices":[{"message":{"content":""}}]}""" else sse("[DONE]")
                }
                serveReplies(type, List(rounds) { first } + List(if (rounds < ToolPhase.MAX_ROUNDS) 2 else 1) { ready } + last) { port ->
                    val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "fixture", 10)
                    val text = when (provider) {
                        ApiProvider.CHATGPT_SUBSCRIPTION -> OpenAiResponsesRunner(LlmHttpTransport(), registry) { "fixture" }
                            .runToolLoop("fixture", mutableListOf(JSONObject().put("role", "user").put("content", "query")),
                                settings, {}, displayText, isCancelled = { false }, onProposal = {}, onActivity = displayActivity).text
                        ApiProvider.ANTHROPIC -> AnthropicRunner(LlmHttpTransport(), registry)
                            .runToolLoop("fixture", emptyList(), "query", settings, {}, displayText, isCancelled = { false },
                                onProposal = {}, onActivity = displayActivity).text
                        else -> client.complete(ConversationRequest(1, "fixture", "query", settings, emptyList()),
                            ConversationEvents(onDelta = displayText, onActivity = displayActivity)).reply.text
                    }
                    assertEquals("done", text)
                }
                assertEquals("done", deltas.joinToString(""), "工具前说明不能先进入正文再撤回：${provider.name}")
                assertEquals(if (type == "text/event-stream") listOf("do", "ne") else listOf("done"), deltas)
                assertEquals("activity:先查曲库。", timeline.first())
                assertEquals("body:${deltas.last()}", timeline.last())
                val tools = activities.filter { it.toolName.isNotEmpty() }
                assertEquals(List(rounds) { listOf(ActivityStatus.RUNNING, ActivityStatus.COMPLETE) }.flatten(), tools.map { it.status }, provider.name)
                assertEquals("search_tracks", activities.last().toolName)
                tools.chunked(2).forEach { assertEquals(it.first().id, it.last().id) }
            } finally { registry.close(); client.toolRegistry().close() }
        }
        }
    }

    @Test
    fun `AI album request returns a card without autoplay even with a legacy play now flag`() {
        val media = MediaItem("天使心", "林俊杰", "第二天堂", "林俊杰", "C:/fixture/track.flac", "track", 2004, "Pop", 2, 1000L, false, true)
        val library = testLibrary({ true }, { listOf(media) })
        val plays = mutableListOf<Boolean>()
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> {
                assertEquals(listOf("track"), tracks.map { it.id })
                assertEquals(0, startIndex)
                plays.add(ensureListLoop)
                return Result.success(QueuePlayOutcome(1))
            }
        }
        val client = OpenAiClient(library, hostActions = host)
        val first = """{"choices":[{"message":{"tool_calls":[{"id":"call1","type":"function","function":{"name":"propose_playlist","arguments":"{\"title\":\"第二天堂\",\"track_indices\":[1],\"play_now\":true}"}}]}}]}"""
        val last = """{"choices":[{"message":{"content":"已生成歌单，请点击立即播放。"}}]}"""
        try {
            for (autoLoop in listOf(false, true)) {
            serveReplies("application/json", listOf(first, """{"choices":[{"message":{"content":"ready"}}]}""", last)) { port ->
                val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture", "fixture", "fixture", 10,
                    autoSwitchToListLoop = autoLoop)
                val reply = client.complete(ConversationRequest(1, "fixture", "播放天使心所在专辑", settings, emptyList()), ConversationEvents()).reply
                assertEquals("第二天堂", reply.proposal!!.title)
                assertTrue(plays.isEmpty(), "生成卡片不能启动播放，与列表循环偏好无关")
                assertEquals("已生成歌单，请点击立即播放。", reply.text)
            }
            }
        } finally { client.toolRegistry().close() }
    }

    @Test
    fun `responses tools preserve open timer arguments and optional parameters`() {
        val tools = convertToolsToResponsesFormat(AuraToolSchemas.buildChatCompletionToolsSchema())
        val timer = (0 until tools.length()).map { tools.getJSONObject(it) }.single { it.getString("name") == "timer" }
        assertFalse(timer.getBoolean("strict"))
        val parameters = timer.getJSONObject("parameters")
        val arguments = parameters.getJSONObject("properties").getJSONObject("arguments")
        assertEquals("object", arguments.getString("type"))
        assertFalse(arguments.has("additionalProperties"))
        assertEquals(listOf("action"), parameters.getJSONArray("required").let { array ->
            (0 until array.length()).map { array.getString(it) }
        })
    }

    @Test
    fun `invalid tool arguments return protocol errors without invoking default scan`() {
        fun event(obj: JSONObject) = "data: $obj\n\n"
        val responsesCall = event(JSONObject().put("type", "response.output_item.done").put("output_index", 0)
            .put("item", JSONObject().put("type", "function_call").put("id", "item1").put("call_id", "call1")
                .put("name", "scan_library").put("arguments", "{broken"))) + event(JSONObject().put("type", "response.completed"))
        val responsesReply = event(JSONObject().put("type", "response.output_text.delta").put("delta", "done")) +
            event(JSONObject().put("type", "response.completed"))
        val anthropicCall = """{"content":[{"type":"tool_use","id":"call1","name":"scan_library","input":[]}]}"""
        val anthropicStreamCall = event(JSONObject().put("type", "content_block_start").put("index", 0)
            .put("content_block", JSONObject().put("type", "tool_use").put("id", "call1").put("name", "scan_library").put("input", JSONObject()))) +
            event(JSONObject().put("type", "content_block_delta").put("index", 0)
                .put("delta", JSONObject().put("type", "input_json_delta").put("partial_json", "{broken"))) +
            event(JSONObject().put("type", "message_stop"))
        val chatCall = """{"choices":[{"message":{"tool_calls":[{"id":"call1","type":"function","function":{"name":"scan_library","arguments":"{broken"}}]}}]}"""
        val cases = listOf(
            Triple(ApiProvider.CUSTOM, "application/json", chatCall),
            Triple(ApiProvider.CHATGPT_SUBSCRIPTION, "text/event-stream", responsesCall),
            Triple(ApiProvider.ANTHROPIC, "application/json", anthropicCall),
            Triple(ApiProvider.ANTHROPIC, "application/json", """{"content":[{"type":"tool_use","id":"call1","name":"scan_library","input":"{}"}]}"""),
            Triple(ApiProvider.ANTHROPIC, "text/event-stream", anthropicStreamCall))
        for ((provider, contentType, firstReply) in cases) {
            var scanCalls = 0
            val library = testLibrary(permissionChecker = { true }, tracksLoader = { emptyList() })
            val host = object : AuraHostActions by SpwAuraHostActions {
                override fun triggerLibraryScan(rebuild: Boolean): Result<String> { scanCalls++; return Result.success("scanned") }
            }
            val client = OpenAiClient(library, chatGptTokenProvider = { "fixture-token" }, hostActions = host)
            val finalReply = when (provider) {
                ApiProvider.CHATGPT_SUBSCRIPTION -> responsesReply
                ApiProvider.ANTHROPIC -> if (contentType == "application/json") """{"content":[{"type":"text","text":"done"}]}"""
                    else event(JSONObject().put("type", "content_block_start").put("index", 0)
                        .put("content_block", JSONObject().put("type", "text").put("text", "done"))) + event(JSONObject().put("type", "message_stop"))
                else -> """{"choices":[{"message":{"content":"done"}}]}"""
            }
            val bodies = serveReplies(contentType, listOf(firstReply, finalReply, finalReply)) { port ->
                // 固定厂商预设会选官方地址；直接测试既有 Runner，并显式传入本地自定义设置。
                val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:$port/v1", "fixture-key", "fixture", "fixture", 10)
                val text = when (provider) {
                    ApiProvider.CHATGPT_SUBSCRIPTION -> OpenAiResponsesRunner(LlmHttpTransport(), client.toolRegistry()) { "fixture-token" }
                        .runToolLoop("fixture", mutableListOf(JSONObject().put("role", "user").put("content", "scan")),
                            settings, {}, {}, isCancelled = { false }, onProposal = {}).text
                    ApiProvider.ANTHROPIC -> AnthropicRunner(LlmHttpTransport(), client.toolRegistry())
                        .runToolLoop("fixture", emptyList(), "scan", settings, {}, {}, isCancelled = { false }, onProposal = {}).text
                    else -> client.complete(ConversationRequest(1, "fixture", "scan", settings, emptyList()), ConversationEvents()).reply.text
                }
                assertEquals("done", text)
            }
            assertEquals(0, scanCalls, "$provider $contentType")
            val toolOutput = when (provider) {
                ApiProvider.CHATGPT_SUBSCRIPTION -> bodies[1].getJSONArray("input").getJSONObject(2).also {
                    assertEquals("call1", it.getString("call_id"))
                }.getString("output")
                ApiProvider.ANTHROPIC -> bodies[1].getJSONArray("messages").getJSONObject(2).getJSONArray("content").getJSONObject(0).also {
                    assertEquals("call1", it.getString("tool_use_id"))
                    assertTrue(it.getBoolean("is_error"))
                }.getString("content")
                else -> bodies[1].getJSONArray("messages").getJSONObject(3).also {
                    assertEquals("call1", it.getString("tool_call_id"))
                }.getString("content")
            }
            assertEquals(INVALID_TOOL_ARGUMENTS, toolOutput)
        }
    }

    @Test
    fun `tool argument parser rejects incomplete nonobject empty and trailing input`() {
        for (raw in listOf("{broken", "[]", "null", "", "  ", "{} trailing", "{} {}")) assertNull(parseToolArguments(raw), raw)
        assertEquals(0, parseToolArguments("{}")!!.length())
        assertEquals("refresh", parseToolArguments("{\"mode\":\"refresh\"}")!!.getString("mode"))
        val chat = SseAccumulator()
        chat.acceptDataLine("""{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"scan_library","arguments":" "}}]}}]}""", {})
        assertNull(parseToolArguments(chat.build().toolCalls!!.getJSONObject(0).getJSONObject("function").getString("arguments")))
        val anthropic = AnthropicSseAccumulator()
        anthropic.acceptDataLine("""{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","name":"scan_library","input":{}}}""", {})
        assertEquals(0, parseToolArguments(anthropic.build().toolUses.single().inputJson)!!.length())
        anthropic.acceptDataLine("""{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":" "}}""", {})
        assertNull(parseToolArguments(anthropic.build().toolUses.single().inputJson))
    }

    private fun serveReplies(contentType: String, replies: List<String>, request: (Int) -> Unit): List<JSONObject> =
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val received = CompletableFuture.supplyAsync {
                replies.map { reply -> server.accept().use { socket ->
                    socket.soTimeout = 5000
                    val input = socket.getInputStream().buffered()
                    val headers = ByteArrayOutputStream()
                    var tail = 0
                    while (tail != 0x0d0a0d0a) {
                        val byte = input.read()
                        check(byte >= 0)
                        headers.write(byte)
                        tail = (tail shl 8) or byte
                    }
                    val length = headers.toString(Charsets.US_ASCII).lineSequence()
                        .first { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
                    val body = JSONObject(String(input.readNBytes(length), Charsets.UTF_8))
                    val bytes = reply.toByteArray(Charsets.UTF_8)
                    socket.getOutputStream().apply {
                        write("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                        write(bytes)
                        flush()
                    }
                    body
                } }.also { server.close() }
            }
            request(server.localPort)
            received.get(5, TimeUnit.SECONDS)
        }

    @Test
    fun `requests use only supplied history and fallback records the turn exactly once`() {
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 5000
            val received = CompletableFuture.supplyAsync {
                (0 until 6).map { index ->
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream().buffered()
                        val headers = ByteArrayOutputStream()
                        var tail = 0
                        while (tail != 0x0d0a0d0a) {
                            val byte = input.read()
                            check(byte >= 0)
                            headers.write(byte)
                            tail = (tail shl 8) or byte
                        }
                        val length = headers.toString(Charsets.US_ASCII).lineSequence()
                            .first { it.startsWith("Content-Length:", ignoreCase = true) }.substringAfter(':').trim().toInt()
                        val body = JSONObject(String(input.readNBytes(length), Charsets.UTF_8))
                        val status = if (index == 4) "400 Bad Request" else "200 OK"
                        val reply = if (index == 4) """{"error":{"message":"tools unsupported"}}"""
                            else """{"choices":[{"message":{"content":"reply"}}]}"""
                        val bytes = reply.toByteArray(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                            write(bytes)
                            flush()
                        }
                        body
                    }
                }
            }
            val library = testLibrary(permissionChecker = { true }, tracksLoader = { emptyList() },
                currentMediaProvider = { null }, isPlayingProvider = { false })
            val client = OpenAiClient(library)
            val settings = AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1:${server.localPort}/v1", "", "fixture", "fixture", 10)
            val original = listOf(
                JSONObject().put("role", "user").put("content", "old question"),
                JSONObject().put("role", "assistant").put("content", "old answer"))
            fun complete(id: Long, prompt: String, history: List<JSONObject>): ConversationResult =
                client.complete(ConversationRequest(id, "session$id", prompt, settings, history), ConversationEvents())
            val first = complete(1, "first question", original)
            val second = complete(2, "new session", emptyList())
            val fallback = complete(3, "fallback question", first.history)
            assertEquals(2, original.size)
            assertEquals(4, first.history.size)
            assertEquals(listOf("new session", "reply"), second.history.map { it.getString("content") })
            assertEquals(listOf("old question", "old answer", "first question", "reply", "fallback question", "reply"),
                fallback.history.map { it.getString("content") })
            val bodies = received.get(5, TimeUnit.SECONDS)
            fun historyAt(index: Int): List<String> {
                val messages = bodies[index].getJSONArray("messages")
                return (0 until messages.length()).map { messages.getJSONObject(it) }
                    .filter { it.getString("role") != "system" }.map { it.getString("content") }
            }
            assertEquals(listOf("old question", "old answer", "first question"), historyAt(0))
            assertEquals(historyAt(0), historyAt(1))
            assertEquals(listOf("new session"), historyAt(2))
            assertEquals(historyAt(2), historyAt(3))
            assertEquals(historyAt(4), historyAt(5))
            assertFalse(bodies[5].has("tools"))
        }
    }

    @Test
    fun `resolveEndpoint normalizes trailing slash and completions suffix`() {
        val client = OpenAiClient(testLibrary({ true }, { emptyList() }))
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            client.resolveEndpoint("https://api.openai.com/v1")
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            client.resolveEndpoint("https://api.openai.com/v1/")
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            client.resolveEndpoint("https://api.deepseek.com/v1/chat/completions")
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            client.resolveModelsEndpoint("https://api.deepseek.com/v1")
        )
        assertEquals(
            "https://api.deepseek.com/v1/models",
            client.resolveModelsEndpoint("https://api.deepseek.com/v1/chat/completions")
        )
    }

    @Test
    fun `parseModelIds supports both OpenAI data array and Ollama models array`() {
        val client = OpenAiClient(testLibrary({ true }, { emptyList() }))
        val openaiJson = """{"data":[{"id":"gpt-4o-mini"},{"id":"gpt-4o"},{"id":"gpt-4o-mini"}]}"""
        assertEquals(listOf("gpt-4o", "gpt-4o-mini"), client.parseModelIds(openaiJson))

        val ollamaJson = """{"models":[{"name":"qwen2.5:7b"},{"name":"llama3.2:latest"}]}"""
        assertEquals(listOf("llama3.2:latest", "qwen2.5:7b"), client.parseModelIds(ollamaJson))
    }

    @Test
    fun `ApiProvider resolves baseUrl automatically and supports keyless Ollama`() {
        val deepseek = AiSettings(
            providerId = ApiProvider.DEEPSEEK.id,
            baseUrl = "",
            apiKey = "sk-123",
            model = "deepseek-chat",
            systemPrompt = "",
            defaultPlaylistCount = 15
        )
        assertEquals("https://api.deepseek.com/v1", deepseek.effectiveBaseUrl())
        assertTrue(deepseek.requiresApiKey())

        val ollama = AiSettings(
            providerId = ApiProvider.OLLAMA.id,
            baseUrl = "",
            apiKey = "",
            model = "qwen2.5:7b",
            systemPrompt = "",
            defaultPlaylistCount = 15
        )
        assertEquals("http://localhost:11434/v1", ollama.effectiveBaseUrl())
        assertFalse(ollama.requiresApiKey())
    }

    @Test
    fun `isLocalEndpoint detects localhost and loopback addresses`() {
        assertTrue(PluginConfig.isLocalEndpoint("http://localhost:11434/v1"))
        assertTrue(PluginConfig.isLocalEndpoint("http://127.0.0.1:8000/v1"))
        assertTrue(PluginConfig.isLocalEndpoint("http://[::1]:11434/v1"))
        assertFalse(PluginConfig.isLocalEndpoint("https://api.openai.com/v1"))
        assertFalse(PluginConfig.isLocalEndpoint("https://api.deepseek.com/v1"))
    }

    @Test
    fun `SseAccumulator streams text deltas and handles DONE`() {
        val acc = SseAccumulator()
        val deltas = mutableListOf<String>()

        assertFalse(acc.acceptDataLine("""{"choices":[{"delta":{"content":"你好"}}]}""", deltas::add))
        assertFalse(acc.acceptDataLine("""{"choices":[{"delta":{"content":"，音乐爱好者！"}}]}""", deltas::add))
        assertTrue(acc.acceptDataLine("[DONE]", deltas::add))

        val result = acc.build()
        assertEquals(listOf("你好", "，音乐爱好者！"), deltas)
        assertEquals("你好，音乐爱好者！", result.content)
        assertTrue(result.streamedText)
        assertNull(result.toolCalls)
    }

    @Test
    fun `SseAccumulator merges chunked tool_calls across SSE frames`() {
        val acc = SseAccumulator()
        val deltas = mutableListOf<String>()

        acc.acceptDataLine(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"search_tracks","arguments":"{\"query\":"}}]}}]}""",
            deltas::add
        )
        acc.acceptDataLine(
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"晴天\"}"}}]}}]}""",
            deltas::add
        )
        acc.acceptDataLine("[DONE]", deltas::add)

        val result = acc.build()
        assertTrue(deltas.isEmpty())
        assertFalse(result.streamedText)
        val calls = assertNotNull(result.toolCalls)
        assertEquals(1, calls.length())
        val first = calls.getJSONObject(0)
        assertEquals("call_abc", first.getString("id"))
        assertEquals("search_tracks", first.getJSONObject("function").getString("name"))
        assertEquals("""{"query":"晴天"}""", first.getJSONObject("function").getString("arguments"))
    }

    @Test
    fun `parseFallbackProposal extracts track indices from reply text`() {
        val service = testLibrary(
            permissionChecker = { true },
            tracksLoader = {
                listOf(
                    MediaItem("Song A", "Artist 1", "", "", "D:/a.mp3", "1", 2020, "Pop", 1, 180_000L, false, true),
                    MediaItem("Song B", "Artist 2", "", "", "D:/b.mp3", "2", 2021, "Rock", 2, 200_000L, true, true)
                )
            }
        )
        service.ensureLoaded()
        val client = OpenAiClient(service)

        val proposal = client.parseFallbackProposal("推荐这两首歌给你！\n[TRACKS: #2, 1, 99]")
        assertNotNull(proposal)
        assertEquals(listOf("Song B", "Song A"), proposal.tracks.map { it.item.title })
    }
}
