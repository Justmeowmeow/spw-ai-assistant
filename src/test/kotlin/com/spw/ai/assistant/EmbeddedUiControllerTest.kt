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
}
