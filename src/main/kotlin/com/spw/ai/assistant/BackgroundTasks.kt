package com.spw.ai.assistant

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** 拒绝超额任务，由入口反馈忙碌；不能在 UI/accept 线程上代为执行阻塞操作。 */
internal fun boundedExecutor(name: String, workers: Int, queued: Int): ThreadPoolExecutor =
    ThreadPoolExecutor(workers, workers, 30, TimeUnit.SECONDS, ArrayBlockingQueue(queued),
        { task -> Thread(task, name).apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
        .apply { allowCoreThreadTimeOut(true) }
