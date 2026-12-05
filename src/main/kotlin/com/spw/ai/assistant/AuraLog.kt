package com.spw.ai.assistant

import java.util.concurrent.ConcurrentHashMap
import java.time.Instant

internal data class AuraLogSnapshot(val entries: List<String>, val discarded: Long)

/** 只保留近期诊断；普通记录不做文件 IO，导出时再写入磁盘。 */
internal class AuraLogBuffer(
    private val maxEntries: Int = 2000,
    private val maxBytes: Int = 1024 * 1024,
    private val now: () -> Instant = Instant::now
) {
    private data class Entry(val text: String, val bytes: Int)
    private val entries = ArrayDeque<Entry>()
    private var bytes = 0
    private var discarded = 0L

    init {
        require(maxEntries > 0 && maxBytes > 0)
    }

    @Synchronized
    fun append(line: String) {
        val text = "${now()} ${line.take(8192)}"
        val size = text.toByteArray(Charsets.UTF_8).size + 1
        if (size > maxBytes) {
            discarded++
            return
        }
        while (entries.size >= maxEntries || bytes + size > maxBytes) {
            bytes -= entries.removeFirst().bytes
            discarded++
        }
        entries.addLast(Entry(text, size))
        bytes += size
    }

    @Synchronized
    fun snapshot(): AuraLogSnapshot = AuraLogSnapshot(entries.map { it.text }, discarded)
}

/**
 * 统一的轻量诊断日志工具。
 * - 所有输出均带有 `[Aura]` 前缀，便于在 SPW 日志中快速定位。
 * - `warnOnce` 针对高频 Compose 重组或宿主反射降级仅打印一次，避免日志刷屏。
 * - 严禁向任何日志方法传入 API Key、OAuth Token 或隐私内容。
 */
internal object AuraLog {
    private val loggedOnceKeys = ConcurrentHashMap.newKeySet<String>()
    private val buffer = AuraLogBuffer()

    fun info(message: String) {
        write("[Aura] $message")
    }

    fun warn(message: String, error: Throwable? = null) {
        val suffix = formatError(error)
        write("[Aura][WARN] $message$suffix")
    }

    fun warnOnce(key: String, message: String, error: Throwable? = null): Boolean {
        if (!loggedOnceKeys.add(key)) return false
        warn(message, error)
        return true
    }

    internal fun resetOnceKeysForTest() {
        loggedOnceKeys.clear()
    }

    fun snapshot(): AuraLogSnapshot = buffer.snapshot()

    private fun write(line: String) {
        buffer.append(line)
        println(line)
    }

    private fun formatError(error: Throwable?): String {
        if (error == null) return ""
        // 异常消息、堆栈及 suppressed 可能含密钥、请求正文或用户路径。
        return " (${listOfNotNull(error, error.cause).map { it.javaClass.simpleName }.distinct().joinToString(" <- ")})"
    }
}
