package com.spw.ai.assistant

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ToolTimerTest {
    @Test
    fun `real scheduler executes an arbitrary operation once`() {
        val fired = CountDownLatch(1)
        var calls = 0
        ToolTimer(HostActionService()).use { timer ->
            val done = timer.observe { fired.countDown() }
            assertTrue(timer.start(1, call { calls++; DirectToolResult(true, "next") }, null).ok)
            assertTrue(fired.await(3, TimeUnit.SECONDS))
            assertEquals(1, calls)
            done.close()
        }
    }

    @Test
    fun `independent jobs survive addition and replacement cancellation are explicit`() {
        TimerFixture().use { f ->
            val calls = mutableListOf<String>()
            val first = f.timer.start(60, call { calls.add("next"); DirectToolResult(true, "next") }, null).id()
            val second = f.timer.start(1800, call { calls.add("pause"); DirectToolResult(true, "pause") }, null).id()
            assertEquals(2, f.timer.status().timerTasks!!.size)
            assertFalse(f.timer.cancel().ok)
            val third = f.timer.start(90, call { calls.add("volume"); DirectToolResult(true, "volume") }, null, first).id()
            f.trigger(0)
            assertEquals("cancelled", f.timer.status(first).timerTasks!!.single().status)
            f.fire(1)
            f.fire(2)
            f.trigger(2)
            assertEquals(listOf("pause", "volume"), calls)
            assertEquals("succeeded", f.timer.status(second).timerTasks!!.single().status)
            assertEquals("succeeded", f.timer.status(third).timerTasks!!.single().status)
        }
    }

    @Test
    fun `clock closing and capacity keep task state bounded`() {
        var now = 0L
        val scheduler = ManualTimerScheduler()
        val timer = ToolTimer(HostActionService(), scheduler, nanoTime = { now }, maxPending = 2, retainedTasks = 2)
        try {
            val first = timer.start(60, call { error("cancelled") }, null).id()
            now = TimeUnit.SECONDS.toNanos(10)
            assertEquals(50, timer.status(first).timerTasks!!.single().remainingSeconds)
            timer.start(120, call { error("cancelled") }, null)
            assertFalse(timer.start(120, call { error("capacity") }, null).ok)
            timer.cancel(first)
            timer.start(120, call { error("closed") }, null)
            assertEquals(2, timer.status().timerTasks!!.size)
            timer.close()
            scheduler.commands.forEach { it.run() }
            assertTrue(timer.status().timerTasks!!.all { it.status == "cancelled" })
            assertFalse(timer.start(60, call { error("closed") }, null).ok)
        } finally { timer.close() }
    }

    @Test
    fun `validation failure executes nothing and uncertain effect is not retried`() {
        TimerFixture().use { f ->
            var calls = 0
            val invalid = f.timer.start(60, PreparedToolCall("target", true, null, { "target changed" }, { calls++; error("invalid") }), null).id()
            f.fire(0)
            assertEquals(0, calls)
            assertFalse(f.timer.status(invalid).ok)
            val unknown = f.timer.start(60, call { calls++; hostMutationFailure(IllegalStateException(), "fixture") }, null).id()
            f.fire(1)
            f.trigger(1)
            assertEquals(1, calls)
            assertTrue(f.timer.status(unknown).outcomeUnknown)
            assertEquals("unknown", f.timer.status(unknown).timerTasks!!.single().status)
        }
    }

    @Test
    fun `waiting for host lock remains cancellable while executing cannot be withdrawn`() {
        TimerFixture().use { f ->
            var calls = 0
            val cancelled = f.timer.start(60, call { calls++; DirectToolResult(true, "effect") }, null).id()
            f.actions.mutate {
                f.trigger(0)
                assertTrue(f.timer.cancel(cancelled).ok)
            }
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val active = f.timer.start(60, call {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                calls++
                DirectToolResult(true, "done")
            }, null).id()
            val completed = CountDownLatch(1)
            val subscription = f.timer.observe { if (it.task.id == active) completed.countDown() }
            try {
                f.trigger(1)
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                assertFalse(f.timer.cancel(active).ok)
                assertFalse(f.timer.start(60, call { error("replace") }, null, active).ok)
                assertEquals("executing", f.timer.status(active).timerTasks!!.single().status)
                release.countDown()
                assertTrue(completed.await(3, TimeUnit.SECONDS))
                assertEquals(1, calls)
            } finally { release.countDown(); subscription.close() }
        }
    }

    @Test
    fun `read job can complete while a host mutation is blocked`() {
        TimerFixture().use { f ->
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            f.timer.start(60, call { entered.countDown(); check(release.await(3, TimeUnit.SECONDS)); DirectToolResult(true, "write") }, null)
            val read = f.timer.start(60, PreparedToolCall("query", false, null, { null }, { DirectToolResult(true, "fresh state") }), "original-session").id()
            var origin: String? = null
            val sub = f.timer.observe { if (it.task.id == read) origin = it.sessionId }
            try {
                f.trigger(0)
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                f.fire(1)
                assertEquals("fresh state", f.timer.status(read).message)
                assertEquals("original-session", origin)
            } finally { release.countDown(); sub.close() }
        }
    }

    private fun call(execute: () -> DirectToolResult) = PreparedToolCall("test operation", true, null, { null }, { execute() })
}

internal fun DirectToolResult.id(): String = timerTasks!!.single().id

internal class TimerFixture(val actions: HostActionService = HostActionService()) : AutoCloseable {
    val scheduler = ManualTimerScheduler()
    val timer = ToolTimer(actions, scheduler)
    fun trigger(index: Int) = scheduler.commands[index].run()
    fun fire(index: Int) {
        val completed = CountDownLatch(1)
        val sub = timer.observe { completed.countDown() }
        try { trigger(index); check(completed.await(3, TimeUnit.SECONDS)) { "Timer did not finish" } }
        finally { sub.close() }
    }
    override fun close() = timer.close()
}

internal class ManualTimerScheduler : ScheduledThreadPoolExecutor(1, { task -> Thread(task).apply { isDaemon = true } }) {
    val commands = mutableListOf<Runnable>()
    init { setExecuteExistingDelayedTasksAfterShutdownPolicy(false) }
    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
        commands.add(command)
        return super.schedule(command, 1, TimeUnit.DAYS)
    }
}
