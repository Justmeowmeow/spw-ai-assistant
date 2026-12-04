package com.spw.ai.assistant

internal class StreamingReplyBuffer(
    private val intervalMs: Long = 45L,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val content = StringBuilder()
    private val reasoning = StringBuilder()
    private val activities = mutableListOf<ConversationActivity>()
    private val processText = StringBuilder()
    private var firstReasoningMs = 0L
    private var lastReasoningMs = 0L
    private var endReasoningMs = 0L
    private var lastFlushMs: Long? = null

    fun appendContent(text: String) {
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
        // 协议层已区分工具前说明与最终正文；状态事件不能撤回已发布的正文。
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
    }

    fun takeForDisplay(): Boolean {
        val now = clock()
        if (lastFlushMs?.let { now - it < intervalMs } == true) return false
        lastFlushMs = now
        return true
    }

    fun text(): String = content.toString()
    fun reasoning(): String = reasoning.toString()
    fun duration(final: Boolean = false): Long {
        if (lastReasoningMs == 0L) return 0L
        val end = if (endReasoningMs > 0L) endReasoningMs else if (final) lastReasoningMs else clock()
        return (end - firstReasoningMs).coerceAtLeast(0L)
    }
}
