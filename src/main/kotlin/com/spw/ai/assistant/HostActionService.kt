package com.spw.ai.assistant

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal data class HostActionPolicy(
    val validityMs: Long = 15 * 60_000L,
    val retainedActions: Int = 128
) {
    init { require(retainedActions > 0 && validityMs > 0) }
}

/** 提案对象仅供展示；执行权、冻结的命令和去重结果始终由服务持有。 */
internal class HostActionService(
    private val policy: HostActionPolicy = HostActionPolicy(),
    private val clock: () -> Long = System::currentTimeMillis
) : AutoCloseable {
    private class Command(val validate: () -> String?, val execute: () -> DirectToolResult)
    private class Entry(
        var action: PendingHostAction,
        val createdAt: Long,
        var command: Command?,
        var outcome: DirectToolResult? = null,
        var expiry: ScheduledFuture<*>? = null
    )

    private val stateLock = Any()
    private val mutationLock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val observers = CopyOnWriteArrayList<(PendingHostAction) -> Unit>()
    private val expiryScheduler = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "spw-ai-action-expiry").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true }
    private var closed = false

    fun observe(observer: (PendingHostAction) -> Unit): AutoCloseable {
        observers.add(observer)
        return AutoCloseable { observers.remove(observer) }
    }

    fun register(
        action: PendingHostAction,
        validate: () -> String? = { null },
        execute: () -> DirectToolResult
    ): PendingHostAction {
        val evicted = mutableListOf<PendingHostAction>()
        val registered = synchronized(stateLock) {
            check(!closed) { "插件已停止，不能生成操作预览。" }
            require(action.id !in entries) { "操作标识重复。" }
            while (entries.size >= policy.retainedActions) {
                val removable = entries.entries.firstOrNull { it.value.action.status !in setOf(PendingHostActionStatus.PENDING, PendingHostActionStatus.EXECUTING) }
                    ?: entries.entries.firstOrNull { it.value.action.status == PendingHostActionStatus.PENDING }
                    ?: error("待执行操作过多，请稍后再试。")
                releaseCommand(removable.value)
                if (removable.value.action.status == PendingHostActionStatus.PENDING) {
                    evicted += removable.value.action.copy(status = PendingHostActionStatus.EXPIRED,
                        resultMessage = "操作预览已被后续预览替换，请重新生成。")
                }
                entries.remove(removable.key)
            }
            action.copy(status = PendingHostActionStatus.PENDING).also {
                val entry = Entry(it, clock(), Command(validate, execute))
                entries[it.id] = entry
                // 即使用户不再打开卡片，到期也释放冻结图片、快照与执行能力。
                entry.expiry = expiryScheduler.schedule({ expire(it.id) }, policy.validityMs, TimeUnit.MILLISECONDS)
            }
        }
        evicted.forEach(::notify)
        return registered
    }

    fun find(id: String): PendingHostAction? {
        expire(id)
        return synchronized(stateLock) { entries[id]?.action }
    }

    private fun expire(id: String) {
        val expired = synchronized(stateLock) {
            val entry = entries[id] ?: return
            if (entry.action.status != PendingHostActionStatus.PENDING) return
            val remaining = policy.validityMs - (clock() - entry.createdAt)
            if (remaining > 0) {
                entry.expiry?.cancel(false)
                entry.expiry = expiryScheduler.schedule({ expire(id) }, remaining, TimeUnit.MILLISECONDS)
                return
            }
            releaseCommand(entry)
            entry.action = entry.action.copy(status = PendingHostActionStatus.EXPIRED, resultMessage = "操作预览已过期，请重新生成。")
            entry.action
        }
        notify(expired)
    }

    private fun releaseCommand(entry: Entry) {
        entry.command = null
        entry.expiry?.cancel(false)
        entry.expiry = null
    }

    fun cancel(id: String): PendingHostAction? {
        val action = synchronized(stateLock) {
            entries[id]?.let { entry ->
                if (entry.action.status == PendingHostActionStatus.PENDING) {
                    releaseCommand(entry)
                    entry.action = entry.action.copy(status = PendingHostActionStatus.CANCELLED, resultMessage = "已取消此操作")
                }
                entry.action
            }
        }
        action?.let(::notify)
        return action
    }

    fun <T> mutate(operation: () -> T): T = synchronized(mutationLock) { operation() }

    fun confirm(id: String): DirectToolResult {
        expire(id)
        val (entry, command) = synchronized(stateLock) {
            val found = entries[id] ?: return DirectToolResult(false, "操作已失效，请重新生成并确认。")
            if (found.action.status != PendingHostActionStatus.PENDING) {
                return@synchronized found to null
            }
            val command = checkNotNull(found.command)
            // 认领后仅本次执行栈持有命令，终态条目不再保留闭包。
            releaseCommand(found)
            found.action = found.action.copy(status = PendingHostActionStatus.EXECUTING, resultMessage = "正在执行…")
            found to command
        }
        notify(entry.action)
        if (command == null) return synchronized(stateLock) { entry.outcome ?: stateResult(entry.action) }

        var executionStarted = false
        val (outcome, status) = try {
            mutate {
                if (synchronized(stateLock) { closed }) {
                    return@mutate DirectToolResult(false, "插件已停止，操作未执行。") to PendingHostActionStatus.CANCELLED
                }
                if (clock() - entry.createdAt >= policy.validityMs) {
                    return@mutate DirectToolResult(false, "操作预览已过期，请重新生成。") to PendingHostActionStatus.EXPIRED
                }
                val invalid = try {
                    command.validate()
                } catch (error: Exception) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    AuraLog.warn("操作目标验证失败（${error.javaClass.simpleName}）")
                    return@mutate DirectToolResult(false, "无法核实操作目标，未执行此操作，请检查后重新生成预览。") to PendingHostActionStatus.FAILED
                }
                if (invalid != null) return@mutate DirectToolResult(false, invalid) to PendingHostActionStatus.EXPIRED
                try {
                    executionStarted = true
                    val result = command.execute()
                    result to when {
                        result.outcomeUnknown -> PendingHostActionStatus.UNKNOWN
                        result.ok -> PendingHostActionStatus.EXECUTED
                        else -> PendingHostActionStatus.FAILED
                    }
                } catch (error: Exception) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    AuraLog.warn("宿主操作结果无法确认（${error.javaClass.simpleName}）")
                    DirectToolResult(false, "操作结果尚无法确认，请先检查播放器状态，勿重复执行。", outcomeUnknown = true) to PendingHostActionStatus.UNKNOWN
                }
            }
        } catch (error: Error) {
            // 不吞掉 JVM 错误，但保留去重记录，避免卡片永远停在执行中。
            finish(entry, DirectToolResult(false,
                if (executionStarted) "操作结果尚无法确认，请先检查播放器状态，勿重复执行。" else "无法核实操作目标，操作未执行。",
                outcomeUnknown = executionStarted),
                if (executionStarted) PendingHostActionStatus.UNKNOWN else PendingHostActionStatus.FAILED)
            throw error
        }
        return finish(entry, outcome, status)
    }

    private fun finish(entry: Entry, outcome: DirectToolResult, status: PendingHostActionStatus): DirectToolResult {
        val finished = synchronized(stateLock) {
            entry.action = entry.action.copy(status = status, resultMessage = outcome.message, metadataResult = outcome.metadataResult)
            entry.outcome = outcome.copy(pendingAction = entry.action)
            entry.action
        }
        notify(finished)
        return outcome.copy(pendingAction = finished)
    }

    private fun stateResult(action: PendingHostAction): DirectToolResult = DirectToolResult(
        ok = action.status == PendingHostActionStatus.EXECUTED,
        message = action.resultMessage.ifBlank { "此操作已处理，请勿重复确认。" },
        pendingAction = action,
        outcomeUnknown = action.status == PendingHostActionStatus.UNKNOWN
    )

    private fun notify(action: PendingHostAction) {
        observers.forEach { listener ->
            try {
                listener(action)
            } catch (error: Exception) {
                AuraLog.warn("操作状态订阅通知失败（${error.javaClass.simpleName}）")
            }
        }
    }

    override fun close() {
        val cancelled = synchronized(stateLock) {
            if (closed) return
            closed = true
            entries.values.mapNotNull { entry ->
                releaseCommand(entry)
                if (entry.action.status != PendingHostActionStatus.PENDING) null else {
                    entry.action = entry.action.copy(status = PendingHostActionStatus.CANCELLED, resultMessage = "插件已停止，操作预览已撤销。")
                    entry.action
                }
            }
        }
        expiryScheduler.shutdownNow()
        cancelled.forEach(::notify)
        observers.clear()
    }
}
