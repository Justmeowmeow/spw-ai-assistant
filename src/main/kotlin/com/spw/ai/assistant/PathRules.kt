package com.spw.ai.assistant

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.util.Locale

/** 只处理路径文字；曲目索引与文件夹匹配沿用各自的等价规则，不访问文件或宿主。 */
internal object PathRules {
    private val AUDIO_EXTENSIONS = setOf(
        "flac", "mp3", "wav", "m4a", "aac", "ogg", "opus",
        "ape", "wv", "alac", "aiff", "aif", "dsf", "dff", "wma", "m4b", "mp4"
    )

    internal fun normalizePathKey(path: String): String {
        return path.trim().replace('\\', '/').lowercase(Locale.ROOT)
    }

    internal fun isSupportedAudioFile(path: Path): Boolean {
        val name = path.fileName?.toString().orEmpty()
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return false
        return name.substring(dot + 1).lowercase(Locale.ROOT) in AUDIO_EXTENSIONS
    }

    internal fun toDisplayFsPath(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("file:///", ignoreCase = true)) {
            s = s.substring(8)
            s = runCatching {
                URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8)
            }.getOrDefault(s)
        } else if (s.startsWith("file://", ignoreCase = true)) {
            s = s.substring(7)
            s = runCatching {
                URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8)
            }.getOrDefault(s)
        }
        s = s.replace('\\', '/')
        while (s.length > 3 && s.endsWith('/')) {
            s = s.dropLast(1)
        }
        return s
    }

    internal fun normalizeMatchKey(raw: String): String =
        toDisplayFsPath(raw).lowercase(Locale.ROOT)

    internal fun parentDirOf(rawFilePath: String): String {
        val norm = toDisplayFsPath(rawFilePath)
        val idx = norm.lastIndexOf('/')
        return if (idx > 0) norm.substring(0, idx) else ""
    }

}
