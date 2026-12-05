package com.spw.ai.assistant

internal class StreamingReplyBuffer(
    private val intervalMs: Long = 45L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val content = StringBuilder()
    private val draft = StringBuilder()
    private val reasoning = StringBuilder()
    private val activities = mutableListOf<ConversationActivity>()
    private val processText = StringBuilder()
    private var firstReasoningMs = 0L
    private var lastReasoningMs = 0L
    private var endReasoningMs = 0L
    private var lastFlushMs: Long? = null

    fun appendDraft(text: String) {
        if (text.isNotEmpty() && lastReasoningMs > 0 && endReasoningMs == 0L) endReasoningMs = clock()
        draft.append(text)
    }

    fun appendContent(text: String) {
        if (text.isEmpty()) return
        // 从过程转入正文时立即展示首帧，后续增量仍合并刷新。
        if (content.isEmpty()) lastFlushMs = null
        draft.clear()
        if (text.isNotEmpty() && lastReasoningMs > 0 && endReasoningMs == 0L) endReasoningMs = clock()
        content.append(text)
    }

    fun appendReasoning(text: String) {
        if (text.isEmpty()) return
        val now = clock()
        if (firstReasoningMs == 0L) firstReasoningMs = now
        lastReasoningMs = now
        endReasoningMs = 0L
        reasoning.append(text)
        processText.append(text)
    }

    fun appendActivity(activity: ConversationActivity) {
        // 只迁移明确标记的本轮临时文本，既有最终正文不受工具状态影响。
        if (activity.isRoundText) draft.clear()
        if (processText.isNotBlank()) {
            activities.add(ConversationActivity(processText.toString()))
            processText.clear()
        }
        val index = activities.indexOfFirst { it.id == activity.id && it.toolName.isNotEmpty() }
        if (index < 0) activities.add(activity) else activities[index] = activity
    }

    fun activities(): List<ConversationActivity> = buildList {
        addAll(activities)
        if (processText.isNotBlank()) add(ConversationActivity(processText.toString()))
        if (draft.isNotBlank()) add(ConversationActivity(draft.toString(), isRoundText = true))
    }

    fun takeForDisplay(): Boolean {
        val now = clock()
        if (lastFlushMs?.let { now - it < intervalMs } == true) return false
        lastFlushMs = now
        return true
    }

    // 工具轮结束前无法判断文字属于操作说明还是最终回复，不能先当正文再撤回。
    fun text(): String = content.toString()
    fun reasoning(): String = reasoning.toString()
    fun duration(final: Boolean = false): Long {
        if (lastReasoningMs == 0L) return 0L
        val end = if (endReasoningMs > 0L) endReasoningMs else if (final) lastReasoningMs else clock()
        return (end - firstReasoningMs).coerceAtLeast(0L)
    }
}
