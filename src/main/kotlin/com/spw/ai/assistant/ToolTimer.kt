package com.spw.ai.assistant

import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class TimerTaskView(
    val id: String,
    val title: String,
    val status: String,
    val remainingSeconds: Long,
    val resultMessage: String = ""
)

internal data class TimerCompletion(val task: TimerTaskView, val sessionId: String?, val result: DirectToolResult)

/** 只管理一次性任务的时机与状态，业务语义由准备好的操作提供。 */
internal class ToolTimer(
    private val actionService: HostActionService,
    private val scheduler: ScheduledExecutorService = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "spw-ai-tool-timer").apply { isDaemon = true }
    }.apply { removeOnCancelPolicy = true },
    private val executor: ExecutorService = Executors.newFixedThreadPool(2) { task ->
        Thread(task, "spw-ai-timer-worker").apply { isDaemon = true }
    },
    private val nanoTime: () -> Long = System::nanoTime,
    private val maxPending: Int = 16,
    private val retainedTasks: Int = 64
) : AutoCloseable {
    private class Task(val id: String, val deadline: Long, val title: String, val sessionId: String?, var call: PreparedToolCall?) {
        var status = "scheduled"
        var future: ScheduledFuture<*>? = null
        var outcome: DirectToolResult? = null
    }
    private val lock = Any()
    private val tasks = LinkedHashMap<String, Task>()
    private val observers = CopyOnWriteArrayList<(TimerCompletion) -> Unit>()
    private var closed = false

    init { require(maxPending > 0 && retainedTasks >= maxPending) }

    fun observe(observer: (TimerCompletion) -> Unit): AutoCloseable {
        observers.add(observer)
        return AutoCloseable { observers.remove(observer) }
    }

    fun start(seconds: Long, call: PreparedToolCall, sessionId: String?, replaceId: String? = null): DirectToolResult = synchronized(lock) {
        require(seconds in 1..86_400)
        if (closed) return@synchronized DirectToolResult(false, "插件已停止，不能安排任务。")
        val old = replaceId?.let { tasks[it] ?: return@synchronized DirectToolResult(false, "找不到待替换的任务。") }
        if (old != null && old.status != "scheduled") return@synchronized DirectToolResult(false, "只能替换等待中的任务。")
        if (old == null && tasks.values.count { it.status in ACTIVE } >= maxPending) {
            return@synchronized DirectToolResult(false, "最多同时保留 $maxPending 项待执行任务，请先取消不需要的任务。")
        }
        val task = Task(UUID.randomUUID().toString(), nanoTime() + TimeUnit.SECONDS.toNanos(seconds), call.title, sessionId, call)
        task.future = scheduler.schedule({ synchronized(lock) {
            if (!closed && task.status == "scheduled") executor.execute { fire(task) }
        } }, seconds, TimeUnit.SECONDS)
        old?.let(::cancelTask)
        while (tasks.size >= retainedTasks) {
            val finished = tasks.entries.firstOrNull { it.value.status !in ACTIVE } ?: break
            tasks.remove(finished.key)
        }
        tasks[task.id] = task
        DirectToolResult(true, "已安排任务 ${task.id}：${seconds}秒后${call.title}。${if (old != null) "原任务已取消。" else ""}退出播放器或停用插件会取消等待任务。",
            timerTasks = listOf(view(task)))
    }

    fun status(id: String? = null): DirectToolResult = synchronized(lock) {
        if (id == null) {
            val views = tasks.values.map { view(it).let { v -> v.copy(resultMessage = v.resultMessage.take(240)) } }
            return@synchronized DirectToolResult(true, if (views.isEmpty()) "当前没有定时任务。" else views.joinToString("\n") {
                "${it.id} · ${it.title} · ${label(it.status)}${if (it.status == "scheduled") "（约${it.remainingSeconds}秒）" else ""}${it.resultMessage.takeIf(String::isNotBlank)?.let { msg -> "：$msg" }.orEmpty()}"
            }, timerTasks = views)
        }
        val task = tasks[id] ?: return@synchronized DirectToolResult(false, "找不到此定时任务。")
        task.outcome?.copy(timerTasks = listOf(view(task))) ?: DirectToolResult(true,
            "任务 ${task.id}：${task.title}，${label(task.status)}${if (task.status == "scheduled") "，约${view(task).remainingSeconds}秒后执行" else ""}。",
            timerTasks = listOf(view(task)))
    }

    fun cancel(id: String? = null): DirectToolResult = synchronized(lock) {
        val task = if (id != null) tasks[id] ?: return@synchronized DirectToolResult(false, "找不到此定时任务。") else {
            val waiting = tasks.values.filter { it.status == "scheduled" }
            if (waiting.size > 1) return@synchronized DirectToolResult(false, "有多个等待任务，请先 list 查询，再提供 task_id 取消指定任务。")
            waiting.singleOrNull() ?: return@synchronized if (tasks.values.any { it.status == "executing" })
                DirectToolResult(false, "任务已开始执行，无法撤回，请查询结果。")
            else DirectToolResult(true, "当前没有等待执行的定时任务。")
        }
        if (task.status == "executing") return@synchronized DirectToolResult(false, "任务已开始执行，无法撤回，请查询结果。")
        if (task.status == "scheduled") cancelTask(task)
        DirectToolResult(true, "任务 ${task.id}：${label(task.status)}。", timerTasks = listOf(view(task)))
    }

    private fun cancelTask(task: Task) {
        task.future?.cancel(false)
        task.status = "cancelled"
        task.call = null
    }

    private fun fire(task: Task) {
        val call = synchronized(lock) { task.call } ?: return
        val operation = operation@{
            synchronized(lock) {
                // 在宿主写锁内认领，排队期间的取消/替换仍然有效。
                if (closed || tasks[task.id] !== task || task.status != "scheduled") return@operation null
                task.status = "executing"
            }
            val validation = try { call.validate() } catch (error: Exception) {
                AuraLog.warn("定时任务目标核实失败（${error.javaClass.simpleName}）")
                "无法核实任务目标，本次未执行。"
            }
            if (validation != null) DirectToolResult(false, validation) else try {
                call.execute {}
            } catch (error: Exception) {
                if (call.writesHost) hostMutationFailure(error, "定时任务结果未能确认。") else {
                    AuraLog.warn("定时查询失败（${error.javaClass.simpleName}）")
                    DirectToolResult(false, "定时查询失败，请检查播放器状态。")
                }
            }
        }
        val executed = (if (call.writesHost) actionService.mutate(operation) else operation()) ?: return
        val outcome = call.confirmation?.let { preview -> executed.copy(pendingAction = preview.copy(
            status = when { executed.outcomeUnknown -> PendingHostActionStatus.UNKNOWN; executed.ok -> PendingHostActionStatus.EXECUTED; else -> PendingHostActionStatus.FAILED },
            argsJson = "", resultMessage = executed.message, metadataResult = executed.metadataResult)) } ?: executed
        val completion = synchronized(lock) {
            task.outcome = outcome
            task.status = when { outcome.outcomeUnknown -> "unknown"; outcome.ok -> "succeeded"; else -> "failed" }
            task.call = null
            TimerCompletion(view(task), task.sessionId, outcome)
        }
        observers.forEach { observer ->
            try { observer(completion) } catch (error: Exception) {
                AuraLog.warn("定时任务结果投影失败（${error.javaClass.simpleName}）")
            }
        }
    }

    private fun view(task: Task) = TimerTaskView(task.id, task.title, task.status,
        if (task.status == "scheduled") ((task.deadline - nanoTime()).coerceAtLeast(0) + 999_999_999) / 1_000_000_000 else 0,
        task.outcome?.message.orEmpty())

    private fun label(status: String): String = when (status) {
        "scheduled" -> "等待中"; "executing" -> "执行中"; "succeeded" -> "已完成"; "failed" -> "失败"
        "unknown" -> "结果未知"; "cancelled" -> "已取消"; else -> error("未知任务状态")
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            tasks.values.filter { it.status == "scheduled" }.forEach(::cancelTask)
        }
        scheduler.shutdown()
        executor.shutdown()
    }

    companion object { private val ACTIVE = setOf("scheduled", "executing") }
}
