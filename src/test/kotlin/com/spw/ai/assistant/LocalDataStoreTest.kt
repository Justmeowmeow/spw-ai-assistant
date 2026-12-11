package com.spw.ai.assistant

import org.json.JSONObject
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LocalDataStoreTest {
    @Test
    fun `metadata history keeps readable preview but never restores execution arguments or authority`() {
        val dir = TestWorkspace.directory("metadata-preview-store-")
        val details = listOf(MetadataTrackPreview(1, "曲名", "艺术家", "C:/fixture.flac",
            listOf(MetadataFieldChange(MetadataField.GENRE, listOf("Jazz", "Soul"), "Pop"))))
        val action = PendingHostAction(toolName = "edit_track_metadata", title = "编辑标签", summary = "原值 → 新值",
            argsJson = "must-not-restore", metadataPreview = details,
            reviewDetails = "曲名：原路径 → 新路径", coverPreview = java.util.Base64.getEncoder().encodeToString("fixture-thumbnail".toByteArray()))
        val store = LocalDataStore(dir)
        val result = MetadataBatchResult(listOf(MetadataTrackResult(1, MetadataWriteStatus.VERIFIED, "已写入并核实")), "曲库刷新失败")
        store.saveChatSessions(ChatSessionsState("s", listOf(ChatSession("s", "标签", 1L, emptyList(), listOf(
            ChatDisplayMessage("Aura", "预览", "assistant", pendingActions = listOf(action,
                action.copy(id = "completed", status = PendingHostActionStatus.FAILED, metadataResult = result))))))))
        val actions = store.loadChatSessions().activeSession()!!.displayMessages.single().pendingActions
        val restored = actions.first()
        assertEquals(details, restored.metadataPreview)
        assertEquals(action.reviewDetails, restored.reviewDetails)
        assertEquals("", restored.coverPreview)
        assertTrue(restored.coverPreviewReference.isNotEmpty())
        assertEquals(action.coverPreview, store.loadCoverPreview(restored))
        assertEquals(PendingHostActionStatus.EXPIRED, restored.status)
        assertEquals("", restored.argsJson)
        assertEquals(null, restored.metadataResult)
        assertEquals(result, actions.last().metadataResult)
        assertEquals(details, actions.last().metadataPreview)
        assertEquals(PendingHostActionStatus.FAILED, actions.last().status)
        assertEquals("", actions.last().argsJson)
        assertTrue(!Files.readString(dir.resolve("chat_history.json")).contains("must-not-restore"))
    }
    @Test
    fun `activity summaries round trip and interrupted tools restore as unknown without capabilities`() {
        val dir = TestWorkspace.directory("activity-store-")
        val activities = listOf(
            ConversationActivity("先查专辑。"),
            ConversationActivity("检索歌曲", "read", "search_tracks"),
            ConversationActivity("播放控制", "write", "control_playback", ActivityStatus.RUNNING)
        )
        val store = LocalDataStore(dir)
        val session = ChatSession("session", "专辑", 1000L, emptyList(), listOf(
            ChatDisplayMessage("Aura", "", "assistant", reasoningDurationMs = 7800L, activities = activities),
            ChatDisplayMessage("Aura", "旧记录", "assistant", reasoning = "旧思考")
        ))
        store.saveChatSessions(ChatSessionsState("session", listOf(session)))
        val reloaded = store.loadChatSessions().activeSession()!!.displayMessages
        assertEquals(activities.take(2), reloaded[0].activities.take(2))
        assertEquals(ActivityStatus.UNKNOWN, reloaded[0].activities.last().status)
        assertEquals(7800L, reloaded[0].reasoningDurationMs)
        assertTrue(reloaded[1].activities.isEmpty())
        assertEquals("旧思考", reloaded[1].reasoning)
        val raw = Files.readString(dir.resolve("chat_history.json"))
        assertTrue(!raw.contains("argsJson") && !raw.contains("execute"))
    }


    @Test
    fun `presets lifecycle seeds default, upserts, switches active, and protects last preset`() {
        val dir = TestWorkspace.directory("spw-store-presets")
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
            TestWorkspace.retain(dir)
        }
    }

    @Test
    fun `chat history persists and clears cleanly`() {
        val dir = TestWorkspace.directory("spw-store-chat")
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
            TestWorkspace.retain(dir)
        }
    }

    @Test
    fun `persisted json includes schemaVersion and remains backward compatible with legacy files`() {
        val dir = TestWorkspace.directory("spw-store-schema")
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
            assertEquals(LocalDataStore.CHAT_SCHEMA_VERSION, chatJson.optInt("schemaVersion"))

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
            TestWorkspace.retain(dir)
        }
    }

    @Test
    fun `multi-session persistence migrates legacy v1 chat history and preserves reasoning`() {
        val dir = TestWorkspace.directory("spw-store-multisession")
        try {
            val store = LocalDataStore(dir)
            // 1. 写入旧版 v1 单会话 chat_history.json
            val legacyV1 = JSONObject()
                .put("schemaVersion", 1)
                .put(
                    "llmHistory",
                    org.json.JSONArray()
                        .put(JSONObject().put("role", "user").put("content", "深夜放松歌单"))
                        .put(JSONObject().put("role", "assistant").put("content", "已为你挑好"))
                )
                .put(
                    "displayMessages",
                    org.json.JSONArray()
                        .put(JSONObject().put("sender", "你").put("content", "深夜放松歌单").put("role", "user"))
                        .put(JSONObject().put("sender", "Aura").put("content", "已为你挑好").put("role", "assistant"))
                )
            Files.writeString(dir.resolve("chat_history.json"), legacyV1.toString(2))

            val migrated = store.loadChatSessions()
            assertEquals(1, migrated.sessions.size)
            assertEquals("深夜放松歌单", migrated.sessions[0].title)
            assertEquals(2, migrated.sessions[0].displayMessages.size)

            // 2. 保存 v2 多会话 + 思考过程 reasoning 字段
            val session2 = ChatSession(
                id = "sess-2",
                title = "重温宝藏歌",
                updatedAtMs = System.currentTimeMillis() + 1000L,
                llmHistory = listOf(JSONObject().put("role", "user").put("content", "找很久没听的歌")),
                displayMessages = listOf(
                    ChatDisplayMessage("你", "找很久没听的歌", "user"),
                    ChatDisplayMessage("Aura", "找到了 10 首", "assistant", playlistCard = null, reasoning = "先筛选收藏且播放次数为 0 的曲目")
                )
            )
            store.saveChatSessions(ChatSessionsState(activeSessionId = "sess-2", sessions = listOf(session2, migrated.sessions[0])))

            val reloaded = store.loadChatSessions()
            assertEquals(2, reloaded.sessions.size)
            assertEquals("sess-2", reloaded.activeSessionId)
            assertEquals("先筛选收藏且播放次数为 0 的曲目", reloaded.activeSession()!!.displayMessages[1].reasoning)
        } finally {
            TestWorkspace.retain(dir)
        }
    }
}
