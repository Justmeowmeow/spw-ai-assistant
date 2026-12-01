package com.spw.ai.assistant

import java.util.concurrent.ConcurrentHashMap

/**
 * 统一的轻量诊断日志工具。
 * - 所有输出均带有 `[Aura]` 前缀，便于在 SPW 日志中快速定位。
 * - `warnOnce` 针对高频 Compose 重组或宿主反射降级仅打印一次，避免日志刷屏。
 * - 严禁向任何日志方法传入 API Key、OAuth Token 或隐私内容。
 */
internal object AuraLog {
    private val loggedOnceKeys = ConcurrentHashMap.newKeySet<String>()

    fun info(message: String) {
        println("[Aura] $message")
    }

    fun warn(message: String, error: Throwable? = null) {
        val suffix = formatError(error)
        println("[Aura][WARN] $message$suffix")
    }

    fun warnOnce(key: String, message: String, error: Throwable? = null): Boolean {
        if (!loggedOnceKeys.add(key)) return false
        warn(message, error)
        return true
    }

    internal fun resetOnceKeysForTest() {
        loggedOnceKeys.clear()
    }

    private fun formatError(error: Throwable?): String {
        if (error == null) return ""
        val detail = error.message?.takeIf { it.isNotBlank() }
        return if (detail != null) {
            " (${error.javaClass.simpleName}: $detail)"
        } else {
            " (${error.javaClass.simpleName})"
        }
    }
}
