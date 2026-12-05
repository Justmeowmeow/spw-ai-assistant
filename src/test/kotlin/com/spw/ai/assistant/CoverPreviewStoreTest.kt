package com.spw.ai.assistant

import java.nio.file.Files
import java.util.Base64
import org.json.JSONObject
import kotlin.test.*

class CoverPreviewStoreTest {
    private val preview = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))
    private fun state() = ChatSessionsState("one", listOf(ChatSession("one", "样本", 1, emptyList(), listOf(
        ChatDisplayMessage("Aura", "审阅", "assistant", pendingActions = listOf(PendingHostAction(
            id = "review", toolName = "set_cover", title = "封面", summary = "审阅文字", argsJson = "{}", coverPreview = preview)))
    ))))

    @Test
    fun `inline v2 migrates on successful save and old readers reject new schema`() {
        val directory = TestWorkspace.directory("preview-migration-")
        val path = directory.resolve("chat_history.json")
        val old = JSONObject().put("schemaVersion", 2).put("displayMessages", org.json.JSONArray().put(
            JSONObject().put("role", "assistant").put("sender", "Aura").put("content", "审阅")
                .put("pendingActions", org.json.JSONArray().put(JSONObject().put("id", "old").put("toolName", "set_cover")
                    .put("title", "封面").put("summary", "审阅文字").put("status", "EXECUTED").put("coverPreview", preview)))))
        Files.writeString(path, old.toString())
        val store = LocalDataStore(directory)
        val loaded = store.loadChatSessions()
        assertEquals(preview, loaded.activeSession()!!.displayMessages.single().pendingActions.single().coverPreview)
        assertEquals(old.toString(), Files.readString(path), "reading alone does not migrate")
        store.saveChatSessions(loaded)
        val serialized = Files.readString(path)
        assertFalse(serialized.contains("\"coverPreview\""))
        assertTrue(serialized.contains("coverPreviewRef"))
        assertEquals(preview, LocalDataStore(directory).loadChatSessions().activeSession()!!.displayMessages.single().pendingActions.single().coverPreview)
        val oldReader = VersionedJsonDocument(path, 2)
        assertIs<JsonLoadResult.UnsupportedVersion>(oldReader.load())
        assertFails { oldReader.write(old) }
        assertEquals(serialized, Files.readString(path))
    }

    @Test
    fun `image failure leaves old history and missing image retains review and reference`() {
        val directory = TestWorkspace.directory("preview-atomic-")
        val store = LocalDataStore(directory)
        store.saveChatSessions(state())
        val path = directory.resolve("chat_history.json")
        val saved = Files.readString(path)
        val hash = AuraCoverTools.digest(Base64.getDecoder().decode(preview))
        val image = directory.resolve("cover-previews/$hash.png")
        Files.move(image, image.resolveSibling("$hash.backup.png"))
        val restored = store.loadChatSessions()
        val action = restored.activeSession()!!.displayMessages.single().pendingActions.single()
        assertEquals("", action.coverPreview)
        assertEquals("审阅文字", action.summary)
        assertEquals(hash, action.coverPreviewReference)
        store.saveChatSessions(restored)
        assertTrue(Files.readString(path).contains(hash))
        Files.createDirectory(image) // 模拟缩略图替换失败，不能提交引用不存在的新历史。
        assertFails { store.saveChatSessions(state()) }
        assertTrue(Files.readString(path).contains(hash))
        assertTrue(JSONObject(saved).has("sessions"))
        assertEquals("", CoverPreviewStore(directory.resolve("cover-previews")).load("../chat_history.json"))
    }
}
