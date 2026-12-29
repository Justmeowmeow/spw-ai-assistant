package com.spw.ai.assistant

import com.sun.net.httpserver.HttpServer
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProviderWebSearchTest {

    private fun sampleItem(title: String, artist: String, album: String, path: String, id: String): MediaItem =
        MediaItem(title, artist, album, artist, path, id, 2003, "Pop", 1, 240_000L, false, true)

    private fun baseTools(): JSONArray = JSONArray().put(
        JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", "search_tracks")
                    .put("description", "Search local tracks")
                    .put("parameters", JSONObject().put("type", "object").put("properties", JSONObject()))
            )
    )

    private fun testSettings(provider: ApiProvider, baseUrl: String, apiKey: String = "test-key"): AiSettings =
        AiSettings(
            providerId = provider.id,
            baseUrl = baseUrl,
            apiKey = apiKey,
            model = provider.defaultModel,
            systemPrompt = "",
            defaultPlaylistCount = 10
        )

    private fun withMockServer(
        handler: (path: String, auth: String?, body: JSONObject, attempt: Int) -> Pair<Int, String>,
        block: (port: Int, requests: List<Triple<String, String?, JSONObject>>) -> Unit
    ) {
        val requests = CopyOnWriteArrayList<Triple<String, String?, JSONObject>>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val raw = exchange.requestBody.readBytes().toString(StandardCharsets.UTF_8)
            val parsed = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            val attempt = requests.size
            val auth = exchange.requestHeaders.getFirst("Authorization")
            requests.add(Triple(exchange.requestURI.path, auth, parsed))
            val (status, resp) = handler(exchange.requestURI.path, auth, parsed, attempt)
            val bytes = resp.toByteArray(StandardCharsets.UTF_8)
            val isSse = resp.startsWith("data:") || resp.startsWith("event:")
            exchange.responseHeaders.add("Content-Type", if (isSse) "text/event-stream; charset=utf-8" else "application/json; charset=utf-8")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            block(server.address.port, requests)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `chat completion web search injects official payloads and strips cleanly for all providers`() {
        for (provider in listOf(
            ApiProvider.DEEPSEEK,
            ApiProvider.GEMINI,
            ApiProvider.QWEN,
            ApiProvider.ZHIPU,
            ApiProvider.MOONSHOT,
            ApiProvider.OPENROUTER
        )) {
            assertTrue(ProviderWebSearch.supportsChatCompletionWebSearch(provider), provider.id)
            val body = JSONObject().put("model", provider.defaultModel).put("tools", baseTools())
            ProviderWebSearch.applyChatCompletionWebSearch(body, provider)
            assertTrue(ProviderWebSearch.hasChatCompletionWebSearch(body), provider.id)

            when (provider) {
                ApiProvider.DEEPSEEK -> assertEquals("deepseek_web_search", body.getJSONArray("tools").getJSONObject(1).getString("type"))
                ApiProvider.GEMINI -> assertTrue(body.getJSONObject("extra_body").getJSONObject("google").getJSONArray("tools").getJSONObject(0).has("google_search"))
                ApiProvider.QWEN -> {
                    assertTrue(body.getBoolean("enable_search"))
                    assertFalse(body.getJSONObject("search_options").getBoolean("forced_search"))
                }
                ApiProvider.ZHIPU -> {
                    val tool = body.getJSONArray("tools").getJSONObject(1)
                    assertEquals("web_search", tool.getString("type"))
                    assertTrue(tool.getJSONObject("web_search").getBoolean("enable"))
                    assertFalse(tool.getJSONObject("web_search").getBoolean("search_result"))
                }
                ApiProvider.MOONSHOT -> {
                    val tool = body.getJSONArray("tools").getJSONObject(1)
                    assertEquals("builtin_function", tool.getString("type"))
                    assertEquals("\$web_search", tool.getJSONObject("function").getString("name"))
                }
                ApiProvider.OPENROUTER -> {
                    val tool = body.getJSONArray("tools").getJSONObject(1)
                    assertEquals("openrouter:web_search", tool.getString("type"))
                    assertEquals(3, tool.getJSONObject("parameters").getInt("max_uses"))
                }
                else -> Unit
            }

            val stripped = ProviderWebSearch.stripChatCompletionWebSearch(body)
            assertFalse(ProviderWebSearch.hasChatCompletionWebSearch(stripped), "strip failed for ${provider.id}")
            assertEquals(1, stripped.getJSONArray("tools").length(), "local tools must be preserved for ${provider.id}")
            assertEquals("search_tracks", stripped.getJSONArray("tools").getJSONObject(0).getJSONObject("function").getString("name"))
            assertFalse(stripped.has("extra_body"))
            assertFalse(stripped.has("enable_search"))
            assertFalse(stripped.has("search_options"))
        }

        for (provider in listOf(ApiProvider.SILICONFLOW, ApiProvider.OLLAMA, ApiProvider.CUSTOM)) {
            assertFalse(ProviderWebSearch.supportsChatCompletionWebSearch(provider), provider.id)
            val body = JSONObject().put("model", provider.defaultModel).put("tools", baseTools())
            ProviderWebSearch.applyChatCompletionWebSearch(body, provider)
            assertFalse(ProviderWebSearch.hasChatCompletionWebSearch(body), provider.id)
            assertEquals(1, body.getJSONArray("tools").length())
        }
    }

    @Test
    fun `responses and anthropic accumulators report built-in web search without dispatching local tools`() {
        val respAcc = ResponsesSseAccumulator()
        var respSearchCount = 0
        respAcc.acceptDataLine(
            """{"type":"response.output_item.added","output_index":0,"item":{"id":"ws_1","type":"web_search_call","status":"in_progress"}}""",
            onDelta = {},
            onWebSearch = { respSearchCount++ }
        )
        respAcc.acceptDataLine(
            """{"type":"response.web_search_call.searching","output_index":0,"item_id":"ws_1"}""",
            onDelta = {},
            onWebSearch = { respSearchCount++ }
        )
        respAcc.acceptDataLine(
            """{"type":"response.output_text.delta","delta":"创作于 2003 年。"}""",
            onDelta = {},
            onWebSearch = { respSearchCount++ }
        )
        respAcc.acceptDataLine("""{"type":"response.completed","response":{"output":[]}}""", onDelta = {})
        val respResult = respAcc.build()
        assertEquals(2, respSearchCount)
        assertTrue(respResult.functionCalls.isEmpty())
        assertEquals("创作于 2003 年。", respResult.content)

        val anthAcc = AnthropicSseAccumulator()
        var anthSearchCount = 0
        anthAcc.acceptDataLine(
            """{"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"srvtoolu_1","name":"web_search","input":{"query":"叶惠美 创作背景"}}}""",
            onDelta = {},
            onWebSearch = { anthSearchCount++ }
        )
        anthAcc.acceptDataLine(
            """{"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}""",
            onDelta = {},
            onWebSearch = { anthSearchCount++ }
        )
        anthAcc.acceptDataLine(
            """{"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"参考来源。"}}""",
            onDelta = {},
            onWebSearch = { anthSearchCount++ }
        )
        anthAcc.acceptDataLine("""{"type":"message_stop"}""", onDelta = {})
        val anthResult = anthAcc.build()
        assertEquals(1, anthSearchCount)
        assertTrue(anthResult.toolUses.isEmpty())
        assertEquals("参考来源。", anthResult.content)
        assertEquals("server_tool_use", anthResult.contentBlocks.getJSONObject(0).getString("type"))
    }

    @Test
    fun `responses runner uses api key when not oauth and strips web_search on compatibility error`() {
        val library = testLibrary(
            { true },
            { listOf(sampleItem("晴天", "周杰伦", "叶惠美", "C:/Music/qingtian.flac", "id-1")) },
            currentMediaProvider = { null },
            isPlayingProvider = { false }
        )
        library.ensureLoaded()
        val registry = AuraToolRegistry(library, SpwAuraHostActions)
        var oauthCalls = 0
        try {
            withMockServer({ path, _, _, attempt ->
                assertEquals("/v1/responses", path)
                if (attempt == 0) {
                    400 to """{"error":{"message":"Tool type 'web_search' is not supported for this model"}}"""
                } else {
                    200 to listOf(
                        """data: {"type":"response.output_text.delta","delta":"《晴天》发行于 2003 年。"}""",
                        """data: {"type":"response.completed","response":{"output":[]}}"""
                    ).joinToString("\n") + "\n"
                }
            }) { port, requests ->
                assertTrue(testSettings(ApiProvider.OPENAI, "").usesOpenAiResponses())
                assertTrue(testSettings(ApiProvider.CHATGPT_SUBSCRIPTION, "").usesOpenAiResponses())
                assertFalse(testSettings(ApiProvider.DEEPSEEK, "").usesOpenAiResponses())

                val settings = AiSettings(
                    providerId = ApiProvider.CUSTOM.id,
                    baseUrl = "http://127.0.0.1:$port/v1",
                    apiKey = "sk-openai-test",
                    model = "gpt-5",
                    systemPrompt = "",
                    defaultPlaylistCount = 10
                )
                val diagnostics = RequestDiagnostics()
                val runner = OpenAiResponsesRunner(
                    transport = LlmHttpTransport(diagnostics = diagnostics),
                    toolRegistry = registry,
                    tokenProvider = {
                        oauthCalls++
                        "unexpected-oauth-token"
                    },
                    forceApiKeyAuth = true
                )
                val reply = runner.runToolLoop(
                    instructions = "你是助手",
                    inputItems = mutableListOf(JSONObject().put("role", "user").put("content", "这首歌的背景是什么")),
                    settings = settings,
                    onStatus = {},
                    onDelta = {},
                    isCancelled = { false },
                    onProposal = {}
                )
                assertTrue(reply.text.contains("2003"))
                assertEquals(0, oauthCalls, "Non-OAuth Responses call must use apiKey directly")
                assertEquals(2, requests.size)
                assertEquals("Bearer sk-openai-test", requests[0].second)
                assertTrue(ProviderWebSearch.hasResponsesWebSearch(requests[0].third))
                assertFalse(ProviderWebSearch.hasResponsesWebSearch(requests[1].third))
                assertTrue(requests[1].third.getJSONArray("tools").length() == AuraToolSchemas.toolNames().size)
                assertEquals(1, diagnostics.report("responses", "returned").getInt("compatibility_retries"))
            }
        } finally {
            registry.close()
        }
    }

    @Test
    fun `anthropic runner strips web_search_20250305 on 403 error and succeeds on retry`() {
        val library = testLibrary(
            { true },
            { listOf(sampleItem("晴天", "周杰伦", "叶惠美", "C:/Music/qingtian.flac", "id-1")) },
            currentMediaProvider = { null },
            isPlayingProvider = { false }
        )
        library.ensureLoaded()
        val registry = AuraToolRegistry(library, SpwAuraHostActions)
        try {
            withMockServer({ path, _, _, attempt ->
                assertEquals("/v1/messages", path)
                if (attempt == 0) {
                    403 to """{"error":{"type":"permission_error","message":"web_search is not enabled for this organization"}}"""
                } else {
                    200 to listOf(
                        """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                        """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"已回答。"}}""",
                        """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
                        """data: {"type":"message_stop"}"""
                    ).joinToString("\n") + "\n"
                }
            }) { port, requests ->
                val settings = AiSettings(
                    providerId = ApiProvider.CUSTOM.id,
                    baseUrl = "http://127.0.0.1:$port/v1",
                    apiKey = "sk-ant-test",
                    model = "claude-sonnet-5-5",
                    systemPrompt = "",
                    defaultPlaylistCount = 10
                )
                val diagnostics = RequestDiagnostics()
                val runner = AnthropicRunner(LlmHttpTransport(diagnostics = diagnostics), registry)
                val reply = runner.runToolLoop(
                    systemPrompt = "你是助手",
                    historyMessages = emptyList(),
                    userMessage = "这首歌的背景是什么",
                    settings = settings,
                    onStatus = {},
                    onDelta = {},
                    isCancelled = { false },
                    onProposal = {}
                )
                assertEquals("已回答。", reply.text)
                assertEquals(2, requests.size)
                assertTrue(ProviderWebSearch.hasAnthropicWebSearch(requests[0].third))
                assertFalse(ProviderWebSearch.hasAnthropicWebSearch(requests[1].third))
                assertEquals(AuraToolSchemas.toolNames().size, requests[1].third.getJSONArray("tools").length())
                assertEquals(1, diagnostics.report("anthropic", "returned").getInt("compatibility_retries"))
            }
            val prompt = registry.buildSystemPrompt(testSettings(ApiProvider.MOONSHOT, ""), 1)
            assertTrue(prompt.contains("内置联网搜索"))
            assertTrue(prompt.contains("严禁联网搜索"))
            val customPrompt = registry.buildSystemPrompt(testSettings(ApiProvider.CUSTOM, "http://127.0.0.1:11434/v1"), 1)
            assertFalse(customPrompt.contains("内置联网搜索"))
            assertTrue(ProviderWebSearch.supportsBuiltInWebSearch(ApiProvider.DEEPSEEK))
            assertTrue(ProviderWebSearch.supportsBuiltInWebSearch(ApiProvider.OPENAI))
            assertFalse(ProviderWebSearch.supportsBuiltInWebSearch(ApiProvider.OLLAMA))

            // Verify DeepSeek SSE server_tool_calls & annotations trigger onWebSearch callback
            val sse = SseAccumulator()
            var sseSearchEvents = 0
            sse.acceptDataLine(
                """{"choices":[{"delta":{"server_tool_calls":[{"index":0,"calls":[{"type":"deepseek_web_search"}]}]}}]}""",
                onDelta = {},
                onWebSearch = { sseSearchEvents++ }
            )
            sse.acceptDataLine(
                """{"choices":[{"delta":{"annotations":[{"type":"url_citation","url_citation":{"url":"https://example.com"}}]}}]}""",
                onDelta = {},
                onWebSearch = { sseSearchEvents++ }
            )
            assertEquals(2, sseSearchEvents)
        } finally {
            registry.close()
        }
    }

    @Test
    fun `library snapshot lazy indexes and summary cache return exact results without redundant scans`() {
        val items = listOf(
            sampleItem("晴天", "周杰伦", "叶惠美", "C:/Music/Jay/Qingtian.flac", "id-1"),
            sampleItem("夜曲", "周杰伦", "十一月的萧邦", "C:/Music/Jay/Yequ.flac", "id-2"),
            sampleItem("江南", "林俊杰", "第二天堂", "C:/Music/JJ/Jiangnan.flac", "id-3")
        )
        val entries = items.mapIndexed { idx, item -> TrackEntry(idx + 1, item) }
        val snapshot = LibrarySnapshot(entries)
        assertEquals(1, snapshot.findTrackIndex(id = "", path = "c:\\music\\jay\\qingtian.flac"))
        assertEquals(2, snapshot.findTrackIndex(id = "id-2", path = ""))
        assertEquals(3, snapshot.findTrackIndex(id = "", path = "C:/Music/JJ/Jiangnan.flac"))
        assertNull(snapshot.findTrackIndex(id = "missing", path = "C:/Music/none.flac"))

        var buildCount = 0
        val first = snapshot.getOrBuildSummary { list -> buildCount++; "summary-${list.size}" }
        val second = snapshot.getOrBuildSummary { buildCount++; "summary-again" }
        assertEquals(1, buildCount)
        assertSame(first, second)

        val service = testLibrary({ true }, { items }, currentMediaProvider = { null }, isPlayingProvider = { false })
        service.ensureLoaded()
        val search = service.searchTracks(query = "叶惠美", limit = 10)
        assertTrue(search.contains("#1"))
        assertTrue(search.contains("晴天"))
        assertFalse(search.contains("江南"))
    }

    @Test
    fun `chat history persists compact JSON without pretty-print indentation bloat`() {
        val dir = TestWorkspace.directory("compact-chat-history-")
        val store = LocalDataStore(baseDir = dir)
        val state = ChatSessionsState(
            activeSessionId = "s1",
            sessions = listOf(
                ChatSession(
                    id = "s1",
                    title = "测试会话",
                    updatedAtMs = 2L,
                    llmHistory = listOf(JSONObject().put("role", "user").put("content", "你好")),
                    displayMessages = listOf(ChatDisplayMessage(role = "user", sender = "你", content = "你好"))
                )
            )
        )
        store.saveChatSessions(state)
        val raw = Files.readString(dir.resolve("chat_history.json"), StandardCharsets.UTF_8)
        assertFalse(raw.contains("\n  "), "chat_history.json should be compact single-line JSON")
        val loaded = store.loadChatSessions()
        assertEquals("s1", loaded.activeSessionId)
        assertEquals(1, loaded.sessions.size)
        assertEquals("你好", loaded.sessions.single().displayMessages.single().content)
    }
}
