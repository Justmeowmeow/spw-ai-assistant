package com.spw.ai.assistant

import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.UUID

/** 历史只保存引用，缩略图在展开卡片或外部请求图片时读取；这里不拥有清理用户历史的权限。 */
internal class CoverPreviewStore(private val directory: Path) {
    fun save(base64: String): String {
        if (base64.isEmpty()) return ""
        val bytes = try { Base64.getDecoder().decode(base64) } catch (error: IllegalArgumentException) {
            throw IOException("封面预览不是有效图片数据，历史原件保留。", error)
        }
        if (bytes.size !in 1..MAX_BYTES) throw IOException("封面预览超过存储上限，历史原件保留。")
        val hash = AuraCoverTools.digest(bytes)
        val path = directory.resolve("$hash.png")
        if (Files.isRegularFile(path) && Files.size(path) <= MAX_BYTES && Files.readAllBytes(path).contentEquals(bytes)) return hash
        Files.createDirectories(directory)
        val temporary = directory.resolve("$hash.${UUID.randomUUID()}.tmp")
        Files.write(temporary, bytes)
        try {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
        }
        return hash
    }

    fun load(reference: String): String {
        if (reference.isEmpty()) return ""
        if (!HASH.matches(reference)) return unavailable()
        val path = directory.resolve("$reference.png")
        return try {
            if (Files.size(path) !in 1..MAX_BYTES) return unavailable()
            val bytes = Files.newInputStream(path).use { it.readNBytes(MAX_BYTES + 1) }
            if (bytes.size > MAX_BYTES || AuraCoverTools.digest(bytes) != reference) return unavailable()
            Base64.getEncoder().encodeToString(bytes)
        } catch (_: IOException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    private fun unavailable(): String {
        AuraLog.warnOnce("cover-preview-unavailable", "部分历史封面预览无法读取，操作文字仍保留。")
        return ""
    }

    private companion object {
        const val MAX_BYTES = 1024 * 1024
        val HASH = Regex("[0-9a-f]{64}")
    }
}
