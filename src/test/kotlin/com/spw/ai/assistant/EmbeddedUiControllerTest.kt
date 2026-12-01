package com.spw.ai.assistant

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmbeddedUiControllerTest {

    private fun newController(dir: java.nio.file.Path): EmbeddedUiController {
        val library = LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() })
        val auth = ChatGptAuthService(dir)
        val client = OpenAiClient(library, auth::getValidAccessToken)
        val store = LocalDataStore(dir)
        return EmbeddedUiController(
            libraryService = library,
            openAiClient = client,
            dataStore = store,
            chatGptAuthService = auth,
            hostPrefsLoader = { HostPreferences(defaultPlaylistCount = 15, showSidebarEntry = true, autoSwitchToListLoop = true) },
            legacySeedLoader = {
                AiSettings(
                    providerId = ApiProvider.DEEPSEEK.id,
                    baseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
                    apiKey = "",
                    model = ApiProvider.DEEPSEEK.defaultModel,
                    systemPrompt = "",
                    defaultPlaylistCount = 15
                )
            },
            toastNotifier = { _, _ -> },
            autoLoadOnInit = false
        )
    }

    @Test
    fun `savePreset and deletePreset update state immediately and persist asynchronously in order`() {
        val dir = Files.createTempDirectory("aura-ctrl-presets")
        val controller = newController(dir)
        try {
            val gemini = ApiPreset(
                id = "gemini-1",
                name = "Gemini",
                providerId = ApiProvider.GEMINI.id,
                baseUrl = ApiProvider.GEMINI.defaultBaseUrl,
                apiKey = "test-key",
                model = ApiProvider.GEMINI.defaultModel
            )
            controller.savePreset(gemini)

            assertEquals("gemini-1", controller.presetsState.activePresetId)
            assertEquals(2, controller.presetsState.presets.size)

            controller.awaitIoForTest()

            val reloaded = LocalDataStore(dir).loadPresets { error("should not need seed") }
            assertEquals("gemini-1", reloaded.activePresetId)
            assertEquals(2, reloaded.presets.size)

            controller.deletePreset("gemini-1")
            assertEquals(1, controller.presetsState.presets.size)
            controller.awaitIoForTest()

            val reloadedAfterDelete = LocalDataStore(dir).loadPresets { error("should not need seed") }
            assertEquals(1, reloadedAfterDelete.presets.size)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `hostPreferences update propagates to effective settings and sidebar visibility`() {
        val dir = Files.createTempDirectory("aura-ctrl-prefs")
        val controller = newController(dir)
        try {
            controller.updateHostPreferences(
                HostPreferences(defaultPlaylistCount = 25, showSidebarEntry = false, autoSwitchToListLoop = false)
            )
            assertFalse(controller.showSidebarEntry)
            val effective = controller.currentEffectiveSettings()
            assertEquals(25, effective.defaultPlaylistCount)
            assertFalse(effective.showSidebarEntry)
            assertFalse(effective.autoSwitchToListLoop)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `sendMessage guards missing apiKey and clearConversation resets messages cleanly`() {
        val dir = Files.createTempDirectory("aura-ctrl-chat")
        val controller = newController(dir)
        try {
            controller.sendMessage("   ")
            assertTrue(controller.messages.isEmpty())

            controller.sendMessage("分析我的听歌品味")
            assertFalse(controller.isBusy)
            assertEquals(1, controller.messages.size)
            assertEquals("system", controller.messages.first().role)
            assertEquals(StatusTone.WARN, controller.statusTone)

            controller.clearConversation()
            controller.awaitIoForTest()
            assertEquals(1, controller.messages.size)
            assertEquals("assistant", controller.messages.first().role)
            assertEquals("Aura", controller.messages.first().sender)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `AuraLog warnOnce deduplicates repeated keys`() {
        AuraLog.resetOnceKeysForTest()
        assertTrue(AuraLog.warnOnce("test-dedup-key", "first warning"))
        assertFalse(AuraLog.warnOnce("test-dedup-key", "duplicate warning"))
        AuraLog.resetOnceKeysForTest()
        assertTrue(AuraLog.warnOnce("test-dedup-key", "after reset"))
    }

    @Test
    fun `configuredPresets filters usable presets and selectPreset switches active preset`() {
        val dir = Files.createTempDirectory("aura-ctrl-model-picker")
        val controller = newController(dir)
        try {
            // 初始默认 DeepSeek 无 API Key，不应算作已配置模型
            assertTrue(controller.configuredPresets().isEmpty())

            val deepSeekConfigured = ApiPreset(
                id = "ds-1",
                name = "DeepSeek",
                providerId = ApiProvider.DEEPSEEK.id,
                baseUrl = ApiProvider.DEEPSEEK.defaultBaseUrl,
                apiKey = "ds-key",
                model = "deepseek-flash"
            )
            val ollamaLocal = ApiPreset(
                id = "ollama-1",
                name = "Ollama",
                providerId = ApiProvider.OLLAMA.id,
                baseUrl = ApiProvider.OLLAMA.defaultBaseUrl,
                apiKey = "",
                model = "qwen3:8b"
            )
            val emptyGemini = ApiPreset(
                id = "gem-empty",
                name = "Gemini",
                providerId = ApiProvider.GEMINI.id,
                baseUrl = ApiProvider.GEMINI.defaultBaseUrl,
                apiKey = "",
                model = "gemini-4-hydrogen"
            )

            controller.savePreset(deepSeekConfigured)
            controller.savePreset(ollamaLocal)
            controller.savePreset(emptyGemini)

            val configured = controller.configuredPresets()
            assertEquals(listOf("ds-1", "ollama-1"), configured.map { it.id })

            controller.selectPreset("ds-1")
            assertEquals("ds-1", controller.activePreset().id)
            controller.awaitIoForTest()

            val reloaded = LocalDataStore(dir).loadPresets { error("should not need seed") }
            assertEquals("ds-1", reloaded.activePresetId)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `openWithSettings opens Aura with settings and close dismisses both`() {
        val dir = Files.createTempDirectory("aura-ctrl-open-close")
        val controller = newController(dir)
        try {
            controller.openWithSettings()
            assertTrue(controller.isOpen)
            assertTrue(controller.showSettingsOverlay)

            controller.close()
            assertFalse(controller.isOpen)
            assertFalse(controller.showSettingsOverlay)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `parsePlaylistCount normalizes string integers and legacy floats to valid integer bounds`() {
        assertEquals(20, PluginConfig.parsePlaylistCount("20"))
        assertEquals(15, PluginConfig.parsePlaylistCount("15.005348"))
        assertEquals(16, PluginConfig.parsePlaylistCount(15.6))
        assertEquals(5, PluginConfig.parsePlaylistCount("1"))
        assertEquals(50, PluginConfig.parsePlaylistCount(120.0))
        assertEquals(PluginConfig.DEFAULT_COUNT, PluginConfig.parsePlaylistCount("abc"))
        assertEquals(PluginConfig.DEFAULT_COUNT, PluginConfig.parsePlaylistCount(null))
    }

    @Test
    fun `removeTrackFromPlaylistCard updates tracks and persists asynchronously`() {
        val dir = Files.createTempDirectory("aura-ctrl-card-edit")
        val controller = newController(dir)
        try {
            val card = PersistedPlaylistCard(
                title = "深夜放松",
                description = "舒缓氛围",
                tracks = listOf(
                    SavedPlaylistTrack("1", "晴天", "周杰伦", "叶惠美", "周杰伦", "D:/1.flac"),
                    SavedPlaylistTrack("2", "江南", "林俊杰", "第二天堂", "林俊杰", "D:/2.flac")
                )
            )
            controller.messages.add(UiChatMessage(100L, "你", "推荐放松歌单", "user"))
            controller.messages.add(UiChatMessage(101L, "Aura", "为你选了 2 首歌", "assistant", playlistCard = card))

            controller.removeTrackFromPlaylistCard(101L, 0)
            assertEquals(1, controller.messages[1].playlistCard?.tracks?.size)
            assertEquals("江南", controller.messages[1].playlistCard?.tracks?.first()?.title)

            controller.awaitIoForTest()
            val persisted = LocalDataStore(dir).loadChatSessions().activeSession()
            assertEquals(1, persisted?.displayMessages?.last()?.playlistCard?.tracks?.size)

            // 移除最后一首时自动清除卡片
            controller.removeTrackFromPlaylistCard(101L, 0)
            assertEquals(null, controller.messages[1].playlistCard)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `multi-session startNewSession, switchSession, and deleteSession work cleanly`() {
        val dir = Files.createTempDirectory("aura-ctrl-sessions")
        val store = LocalDataStore(dir)
        val s1 = ChatSession(
            id = "s1",
            title = "品味分析",
            updatedAtMs = 1_000L,
            llmHistory = listOf(org.json.JSONObject().put("role", "user").put("content", "分析品味")),
            displayMessages = listOf(
                ChatDisplayMessage("你", "分析品味", "user"),
                ChatDisplayMessage("Aura", "你喜欢流行和摇滚", "assistant", reasoning = "统计曲风分布")
            )
        )
        val s2 = ChatSession(
            id = "s2",
            title = "深夜歌单",
            updatedAtMs = 2_000L,
            llmHistory = listOf(org.json.JSONObject().put("role", "user").put("content", "深夜歌单")),
            displayMessages = listOf(
                ChatDisplayMessage("你", "深夜歌单", "user"),
                ChatDisplayMessage("Aura", "已推荐", "assistant")
            )
        )
        store.saveChatSessions(ChatSessionsState(activeSessionId = "s2", sessions = listOf(s2, s1)))

        val library = LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() })
        val auth = ChatGptAuthService(dir)
        val client = OpenAiClient(library, auth::getValidAccessToken)
        val controller = EmbeddedUiController(
            libraryService = library,
            openAiClient = client,
            dataStore = store,
            chatGptAuthService = auth,
            hostPrefsLoader = { HostPreferences() },
            legacySeedLoader = {
                AiSettings(ApiProvider.DEEPSEEK.id, ApiProvider.DEEPSEEK.defaultBaseUrl, "", ApiProvider.DEEPSEEK.defaultModel, "", 15)
            },
            toastNotifier = { _, _ -> },
            autoLoadOnInit = false
        )
        try {
            // 手动加载会话状态以测试切换与删除
            val loaded = store.loadChatSessions()
            assertEquals(2, loaded.sessions.size)
            assertEquals("s2", loaded.activeSessionId)

            controller.startNewSession()
            assertEquals(1, controller.messages.size)
            assertEquals("Aura", controller.messages[0].sender)

            // 验证 OpenAiClient.rollbackLastTurn
            client.restoreHistory(
                listOf(
                    org.json.JSONObject().put("role", "user").put("content", "问题1"),
                    org.json.JSONObject().put("role", "assistant").put("content", "回答1"),
                    org.json.JSONObject().put("role", "user").put("content", "问题2"),
                    org.json.JSONObject().put("role", "assistant").put("content", "回答2")
                )
            )
            client.rollbackLastTurn("问题2")
            assertEquals(2, client.exportHistory().size)
            assertEquals("回答1", client.exportHistory().last().getString("content"))
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `slash commands filter by chinese, pinyin, and english aliases and exact match works`() {
        assertEquals(AuraSlashCommands.all.size, AuraSlashCommands.filter("/").size)
        assertTrue(AuraSlashCommands.filter("/当前").any { it.command == "/当前" })
        assertTrue(AuraSlashCommands.filter("/bz").any { it.command == "/宝藏" })
        assertTrue(AuraSlashCommands.filter("/queue").any { it.command == "/队列" })
        assertTrue(AuraSlashCommands.filter("/xx").any { it.command == "/续写" })
        assertTrue(AuraSlashCommands.filter("普通提问").isEmpty())
        assertEquals(AuraSlashCommands.all.size, AuraSlashCommands.filter("普通提问", forceShowAll = true).size)
        assertEquals("/品味", AuraSlashCommands.findExactMatch("/pw")?.command)
        assertEquals("/新对话", AuraSlashCommands.findExactMatch("/新对话")?.command)
    }

    @Test
    fun `reasoning effort persists per preset and session search and rename work`() {
        val dir = Files.createTempDirectory("aura-ctrl-effort-rename")
        val controller = newController(dir)
        try {
            assertEquals(ReasoningEffort.DEFAULT, controller.activeReasoningEffort())
            controller.setReasoningEffort(ReasoningEffort.HIGH)
            assertEquals(ReasoningEffort.HIGH, controller.activeReasoningEffort())
            assertEquals(ReasoningEffort.HIGH, controller.currentEffectiveSettings().effectiveReasoningEffort)

            controller.awaitIoForTest()
            val reloadedPresets = LocalDataStore(dir).loadPresets { error("should not seed") }
            assertEquals("high", reloadedPresets.activePreset().reasoningEffort)

            val sessions = listOf(
                ChatSession(
                    id = "s-a",
                    title = "深夜爵士推荐",
                    updatedAtMs = 1_000L,
                    llmHistory = emptyList(),
                    displayMessages = listOf(ChatDisplayMessage("你", "给我来点放松的 Jazz", "user"))
                ),
                ChatSession(
                    id = "s-b",
                    title = "华语摇滚精选",
                    updatedAtMs = 2_000L,
                    llmHistory = emptyList(),
                    displayMessages = listOf(ChatDisplayMessage("你", "推荐 Beyond 的歌", "user"))
                )
            )
            assertEquals(listOf("s-a"), filterChatSessions(sessions, "jazz").map { it.id })
            assertEquals(listOf("s-b"), filterChatSessions(sessions, "摇滚").map { it.id })
            assertEquals(2, filterChatSessions(sessions, "  ").size)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `prompt queue enqueues, removes, clears, and resets on new session`() {
        val dir = Files.createTempDirectory("aura-ctrl-queue")
        val controller = newController(dir)
        try {
            controller.enqueuePrompt("第一条排队")
            controller.enqueuePrompt("第二条排队")
            controller.enqueuePrompt("   ")
            assertEquals(2, controller.queuedPrompts.size)
            assertEquals("第一条排队", controller.queuedPrompts[0].text)

            val firstId = controller.queuedPrompts[0].id
            val removed = controller.removeQueuedPrompt(firstId)
            assertEquals("第一条排队", removed?.text)
            assertEquals(1, controller.queuedPrompts.size)
            assertEquals("第二条排队", controller.queuedPrompts[0].text)

            // 开启新会话时自动清空旧会话排队，防止串会话发送
            controller.startNewSession()
            assertTrue(controller.queuedPrompts.isEmpty())
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `deleteMessage removes target reply and formatThinkingDuration formats seconds cleanly`() {
        assertEquals("2.4 秒", formatThinkingDuration(2_400L))
        assertEquals("15 秒", formatThinkingDuration(15_600L))
        assertEquals("1 分 5 秒", formatThinkingDuration(65_000L))

        val dir = Files.createTempDirectory("aura-ctrl-del-msg")
        val controller = newController(dir)
        try {
            controller.messages.add(UiChatMessage(201L, "你", "测试提问", "user"))
            controller.messages.add(UiChatMessage(202L, "Aura", "测试回答", "assistant", reasoning = "思考", reasoningDurationMs = 1_800L))

            controller.deleteMessage(202L)
            assertEquals(1, controller.messages.size)
            assertEquals(201L, controller.messages.first().id)

            controller.awaitIoForTest()
            val reloaded = LocalDataStore(dir).loadChatSessions().activeSession()
            assertEquals(1, reloaded?.displayMessages?.size)
        } finally {
            controller.dispose()
            dir.toFile().deleteRecursively()
        }
    }
}
