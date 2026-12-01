package com.spw.ai.assistant

import org.json.JSONObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalDataStoreTest {

    @Test
    fun `presets lifecycle seeds default, upserts, switches active, and protects last preset`() {
        val dir = Files.createTempDirectory("spw-store-presets")
        try {
            val store = LocalDataStore(dir)
            val fallback = AiSettings(
                baseUrl = "https://api.openai.com/v1",
                apiKey = "sk-test",
                model = "gpt-4o-mini",
                systemPrompt = "",
                defaultPlaylistCount = 15
            )

            val initial = store.loadPresets(fallback)
            assertEquals(1, initial.presets.size)
            assertEquals("gpt-4o-mini", initial.activePreset().model)

            val ollama = ApiPreset(
                id = "ollama-1",
                name = "本地 Ollama",
                baseUrl = "http://localhost:11434/v1",
                apiKey = "",
                model = "qwen2.5:7b"
            )
            val afterAdd = store.upsertPreset(initial, ollama, setActive = true)
            assertEquals(2, afterAdd.presets.size)
            assertEquals("ollama-1", afterAdd.activePresetId)

            val reloaded = store.loadPresets(fallback)
            assertEquals(2, reloaded.presets.size)
            assertEquals("本地 Ollama", reloaded.activePreset().name)

            val afterDelete = store.deletePreset(reloaded, "ollama-1")
            assertEquals(1, afterDelete.presets.size)
            assertEquals(initial.presets.first().id, afterDelete.activePresetId)

            // Cannot delete the last remaining preset
            val stillOne = store.deletePreset(afterDelete, afterDelete.activePresetId)
            assertEquals(1, stillOne.presets.size)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `chat history persists and clears cleanly`() {
        val dir = Files.createTempDirectory("spw-store-chat")
        try {
            val store = LocalDataStore(dir)
            val llm = listOf(
                JSONObject().put("role", "user").put("content", "分析我的品味"),
                JSONObject().put("role", "assistant").put("content", "你偏爱华语流行与摇滚")
            )
            val display = listOf(
                ChatDisplayMessage("你", "分析我的品味", "user"),
                ChatDisplayMessage("AI 音乐助手", "你偏爱华语流行与摇滚", "assistant")
            )

            store.saveChatState(llm, display)
            val loaded = store.loadChatState()
            assertEquals(2, loaded.llmHistory.size)
            assertEquals(2, loaded.displayMessages.size)
            assertEquals("分析我的品味", loaded.displayMessages[0].content)

            store.clearChatState()
            val empty = store.loadChatState()
            assertTrue(empty.llmHistory.isEmpty())
            assertTrue(empty.displayMessages.isEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `persisted json includes schemaVersion and remains backward compatible with legacy files`() {
        val dir = Files.createTempDirectory("spw-store-schema")
        try {
            val store = LocalDataStore(dir)
            val fallback = AiSettings(
                baseUrl = PluginConfig.DEFAULT_BASE_URL,
                apiKey = "",
                model = PluginConfig.DEFAULT_MODEL,
                systemPrompt = "",
                defaultPlaylistCount = 15
            )
            store.loadPresets(fallback)
            store.saveChatState(
                listOf(JSONObject().put("role", "user").put("content", "hi")),
                listOf(ChatDisplayMessage("你", "hi", "user"))
            )

            val presetsJson = LocalDataStore.readJsonObject(dir.resolve("presets.json"))!!
            val chatJson = LocalDataStore.readJsonObject(dir.resolve("chat_history.json"))!!
            assertEquals(LocalDataStore.SCHEMA_VERSION, presetsJson.optInt("schemaVersion"))
            assertEquals(LocalDataStore.SCHEMA_VERSION, chatJson.optInt("schemaVersion"))

            // 模拟旧版无 schemaVersion 的 presets.json，确认可无缝加载
            val legacyJson = JSONObject()
                .put("activePresetId", "legacy-1")
                .put(
                    "presets",
                    org.json.JSONArray().put(
                        JSONObject()
                            .put("id", "legacy-1")
                            .put("name", "Legacy DeepSeek")
                            .put("baseUrl", "https://api.deepseek.com/v1")
                            .put("apiKey", "k")
                            .put("model", "deepseek-chat")
                    )
                )
            Files.writeString(dir.resolve("presets.json"), legacyJson.toString(2))

            val loadedLegacy = store.loadPresets { error("should load existing file without seed") }
            assertEquals("legacy-1", loadedLegacy.activePresetId)
            assertEquals("Legacy DeepSeek", loadedLegacy.activePreset().name)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
