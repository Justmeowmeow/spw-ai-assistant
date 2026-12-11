package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import kotlin.test.*

class ToolMessageCompactionTest {
    @Test
    fun `large structured receipts preserve every value without display whitespace`() {
        val payload = JSONObject().put("issues", JSONArray((1..100).map { index ->
            JSONObject().put("track_index", index).put("path", "C:/Synthetic 曲库/track-$index.flac")
                .put("kind", "missing").put("note", "原文含换行\n  空格、引号\"与反斜杠\\")
        })).put("next_offset", 100).put("complete", false).put("unknown", JSONObject.NULL)
        val before = payload.toString(2)
        val after = modelToolMessage(DirectToolResult(true, before))
        assertTrue(payload.similar(JSONObject(after)))
        assertTrue(after.toByteArray().size < before.toByteArray().size * 0.8)
        assertEquals("[1,{\"id\":\"a\"}]", modelToolMessage(DirectToolResult(true, "[ 1, { \"id\": \"a\" } ]")))
        val dir = TestWorkspace.directory("tool-receipt-size-")
        Files.writeString(dir.resolve("measurement.json"), JSONObject()
            .put("synthetic", true).put("before_bytes", before.toByteArray().size)
            .put("after_bytes", after.toByteArray().size).put("model_requests_added", 0).toString(2))
    }

    @Test
    fun `confirmation compaction retains full target preview and never compresses uncertain or timed results`() {
        val summary = "#1 C:/Synthetic/a.flac\nartist：旧值 → 新值\n#2 C:/Synthetic/b.flac\ncomment：删除备注"
        val action = PendingHostAction(id = "fixture", toolName = "edit_track_metadata", title = "编辑标签",
            summary = summary, argsJson = "{}")
        val result = DirectToolResult(false, "完整确认说明：$summary", true, action)
        val compact = modelToolMessage(result)
        assertTrue(compact.contains(summary))
        assertTrue(compact.contains("尚未执行"))
        val unknown = result.copy(outcomeUnknown = true, pendingAction = action.copy(status = PendingHostActionStatus.UNKNOWN))
        assertEquals(unknown.message, modelToolMessage(unknown))
        val timer = result.copy(message = "确认后才开始 60 秒倒计时，尚未安排。", pendingAction = action.copy(toolName = "timer"))
        assertEquals(timer.message, modelToolMessage(timer))
        for (message in listOf(" [broken", "{\"a\":1} 后面是错误说明", "\n普通文本与缩进  \n")) {
            assertEquals(message, modelToolMessage(DirectToolResult(false, message)))
        }
    }
}
