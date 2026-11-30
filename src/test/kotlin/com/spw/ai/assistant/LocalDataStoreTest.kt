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
                exportDir = "",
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
    fun `export history records newest first and supports deletion`() {
        val dir = Files.createTempDirectory("spw-store-export")
        try {
            val store = LocalDataStore(dir)
            val rec1 = store.addExportRecord("深夜歌单", 12, dir.resolve("a.m3u8"))
            val rec2 = store.addExportRecord("运动歌单", 20, dir.resolve("b.m3u8"))

            val list = store.loadExportHistory()
            assertEquals(2, list.size)
            assertEquals(rec2.id, list[0].id)
            assertEquals(rec1.id, list[1].id)

            val afterDelete = store.deleteExportRecord(rec2.id)
            assertEquals(1, afterDelete.size)
            assertEquals("深夜歌单", afterDelete[0].title)

            store.clearExportHistory()
            assertTrue(store.loadExportHistory().isEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
