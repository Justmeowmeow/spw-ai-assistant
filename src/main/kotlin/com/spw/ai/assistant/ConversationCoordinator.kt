package com.spw.ai.assistant

import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class RequestCancellation {
    private val cancelled = AtomicBoolean(false)
    private val callbacks = mutableListOf<() -> Unit>()
    val isCancelled: Boolean get() = cancelled.get()

    fun onCancel(callback: () -> Unit) {
        val invoke = synchronized(callbacks) {
            if (cancelled.get()) {
                true
            } else {
                callbacks.add(callback)
                false
            }
        }
        if (invoke) callback()
    }

    internal fun signal(): List<() -> Unit> = synchronized(callbacks) {
        if (!cancelled.compareAndSet(false, true)) return emptyList()
        callbacks.toList().also { callbacks.clear() }
    }

    fun check() {
        if (isCancelled || Thread.currentThread().isInterrupted) throw InterruptedException("请求已取消")
    }
}

data class ConversationRequest(
    val id: Long,
    val sessionId: String,
    val prompt: String,
    val settings: AiSettings,
    val history: List<JSONObject>,
    val cancellation: RequestCancellation = RequestCancellation()
)

enum class ActivityStatus { RUNNING, COMPLETE, FAILED, WAITING, UNKNOWN }

/** 仅保存展示摘要，不保存工具参数、原始返回值或执行能力。 */
data class ConversationActivity(
    val text: String,
    val id: String = "",
    val toolName: String = "",
    val status: ActivityStatus = ActivityStatus.COMPLETE,
    val isRoundText: Boolean = false
)

data class ConversationEvents(
    val onStatus: (String) -> Unit = {},
    val onDelta: (String) -> Unit = {},
    val onReasoningDelta: (String) -> Unit = {},
    val onActivity: (ConversationActivity) -> Unit = {},
    val onDraft: (String) -> Unit = {}
)

data class ConversationResult(val reply: ChatReply, val history: List<JSONObject>)

interface ConversationEngine {
    fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult
}

data class ConversationPolicy(
    val uiTimeoutMs: Long = 10 * 60_000L,
    val bridgeTimeoutMs: Long = 180_000L,
    val historyLimit: Int = 20
) {
    init { require(uiTimeoutMs > 0 && bridgeTimeoutMs > 0 && historyLimit > 0) }
}

internal class ConversationHandle(val request: ConversationRequest) {
    val completion = CompletableFuture<ChatReply>()
    var worker: Future<*>? = null
    var deadline: ScheduledFuture<*>? = null
}

/** 管理请求准入、取消和历史；回调在私有锁外执行，由调用方管理表现状态。 */
internal class ConversationCoordinator(
    private val engine: ConversationEngine,
    private val policy: ConversationPolicy = ConversationPolicy(),
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-embedded-worker").apply { isDaemon = true }
    },
    private val cleanupExecutor: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "spw-ai-request-cleanup").apply { isDaemon = true }
    }
) {
    private val lock = Any()
    private val timer = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "spw-ai-request-deadline").apply { isDaemon = true }
    }
    private var sequence = 0L
    private var active: ConversationHandle? = null
    private var history = emptyList<JSONObject>()
    private var closed = false

    val isBusy: Boolean get() = synchronized(lock) { active != null }
    val isClosed: Boolean get() = synchronized(lock) { closed }

    fun submit(
        sessionId: String,
        prompt: String,
        settings: AiSettings,
        timeoutMs: Long,
        events: (ConversationRequest) -> ConversationEvents,
        onStarted: (ConversationRequest) -> Unit,
        onSuccess: (ConversationRequest, ChatReply) -> Unit,
        onFailure: (ConversationRequest, Throwable) -> Unit
    ): ConversationHandle? {
        require(timeoutMs > 0)
        val handle = synchronized(lock) {
            if (closed || active != null) return null
            ConversationHandle(ConversationRequest(++sequence, sessionId, prompt, settings, copyHistory(history)))
                .also { active = it }
        }
        val request = handle.request
        try {
            onStarted(request)
            synchronized(lock) {
                if (active !== handle) return handle
                handle.deadline = timer.schedule({
                    val expired = synchronized(lock) { takeActiveLocked(handle) }
                    if (expired != null) {
                        val error = TimeoutException("请求已超时并中止，请稍后重试。")
                        finishCancellation(expired, error)
                        notifyFailure(request, error, onFailure)
                    }
                }, timeoutMs, TimeUnit.MILLISECONDS)
                handle.worker = executor.submit worker@ {
                    try {
                        request.cancellation.check()
                        val result = engine.complete(request, events(request))
                        synchronized(lock) {
                            if (active !== handle || request.cancellation.isCancelled || closed) return@worker
                            handle.deadline?.cancel(false)
                            history = copyHistory(result.history.takeLast(policy.historyLimit))
                            active = null
                        }
                        onSuccess(request, result.reply)
                        handle.completion.complete(result.reply)
                    } catch (error: Throwable) {
                        if (error is InterruptedException) Thread.currentThread().interrupt()
                        val report = synchronized(lock) {
                            if (active === handle && !closed && !request.cancellation.isCancelled) {
                                active = null
                                handle.deadline?.cancel(false)
                                true
                            } else false
                        }
                        if (report) notifyFailure(request, error, onFailure)
                        handle.completion.completeExceptionally(error)
                        // 先终结等待方，JVM Error 仍交回执行器，不能作为普通请求失败吞掉。
                        if (error is Error) throw error
                    }
                }
            }
            handle.completion.whenComplete { _, _ ->
                if (handle.completion.isCancelled) cancel(handle)
            }
        } catch (error: Exception) {
            synchronized(lock) {
                if (active === handle) active = null
                handle.deadline?.cancel(false)
            }
            handle.completion.completeExceptionally(error)
            notifyFailure(request, error, onFailure)
        }
        return handle
    }

    fun cancel(handle: ConversationHandle? = null) {
        val previous = synchronized(lock) { takeActiveLocked(handle) } ?: return
        finishCancellation(previous, InterruptedException("请求已取消"))
    }

    private fun takeActiveLocked(expected: ConversationHandle? = null): ConversationHandle? {
        val previous = active ?: return null
        if (expected != null && previous !== expected) return null
        active = null
        // 在释放准入之前撤销旧请求的提交权。
        previous.request.cancellation.signal().also { cleanup ->
            if (cleanup.isNotEmpty()) cleanupExecutor.submit { cleanup.forEach { runCatching(it) } }
        }
        return previous
    }

    private fun finishCancellation(previous: ConversationHandle, reason: Throwable) {
        previous.deadline?.cancel(false)
        previous.completion.completeExceptionally(reason)
        previous.worker?.cancel(true)
    }

    fun exportHistory(): List<JSONObject> = synchronized(lock) { copyHistory(history) }
    fun restoreHistory(messages: List<JSONObject>) = synchronized(lock) { history = copyHistory(messages.takeLast(policy.historyLimit)) }
    fun clearHistory() = synchronized(lock) { history = emptyList() }

    fun rollbackLastTurn(prompt: String) = synchronized(lock) {
        val updated = history.toMutableList()
        if (updated.lastOrNull()?.optString("role") == "assistant") updated.removeAt(updated.lastIndex)
        val last = updated.lastOrNull()
        if (last?.optString("role") == "user" && last.optString("content").trim() == prompt.trim()) {
            updated.removeAt(updated.lastIndex)
        }
        history = updated
    }

    fun awaitIdle(timeoutMs: Long) { executor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS) }

    fun close() {
        val previous = synchronized(lock) {
            closed = true
            takeActiveLocked()
        }
        previous?.let { finishCancellation(it, InterruptedException("插件已关闭")) }
        timer.shutdownNow()
        executor.shutdownNow()
        cleanupExecutor.shutdown()
    }

    private fun copyHistory(messages: List<JSONObject>): List<JSONObject> = messages.map { JSONObject(it.toString()) }

    private fun notifyFailure(request: ConversationRequest, error: Throwable, observer: (ConversationRequest, Throwable) -> Unit) {
        try {
            observer(request, error)
        } catch (failure: Exception) {
            AuraLog.warn("请求失败通知无法提交（${failure.javaClass.simpleName}）")
        }
    }
}
