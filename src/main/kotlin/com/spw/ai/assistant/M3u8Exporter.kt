package com.spw.ai.assistant

import java.awt.Desktop
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

object M3u8Exporter {
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val illegalFileChars = Regex("""[\\/:*?"<>|\r\n\t]+""")

    fun export(
        title: String,
        tracks: List<TrackEntry>,
        exportDir: Path
    ): Path {
        require(tracks.isNotEmpty()) { "没有选中的歌曲可导出。" }
        Files.createDirectories(exportDir)

        val safeTitle = sanitizeFileName(title).ifBlank { "AI推荐歌单" }
        val timestamp = LocalDateTime.now().format(timeFormatter)
        var target = exportDir.resolve("$safeTitle-$timestamp.m3u8")
        var suffix = 1
        while (Files.exists(target)) {
            target = exportDir.resolve("$safeTitle-$timestamp-$suffix.m3u8")
            suffix++
        }

        val sb = StringBuilder()
        sb.appendLine("#EXTM3U")
        sb.appendLine("#PLAYLIST:$safeTitle")
        for (entry in tracks) {
            val item = entry.item
            val durationSec = if (item.duration > 0) (item.duration / 1000L) else -1L
            val displayName = buildString {
                if (item.artist.isNotBlank()) {
                    append(item.artist.trim())
                    append(" - ")
                }
                append(item.title.ifBlank { "Unknown" }.trim())
            }
            sb.appendLine("#EXTINF:$durationSec,$displayName")
            sb.appendLine(item.path)
        }

        Files.writeString(target, sb.toString(), StandardCharsets.UTF_8)
        return target
    }

    fun revealInExplorer(file: Path) {
        val os = System.getProperty("os.name").orEmpty().lowercase()
        if (os.contains("win")) {
            runCatching {
                ProcessBuilder("explorer.exe", "/select,${file.toAbsolutePath()}").start()
            }.onFailure {
                openDirectory(file.parent)
            }
        } else {
            openDirectory(file.parent)
        }
    }

    fun openDirectory(dir: Path?) {
        if (dir == null) return
        runCatching {
            Files.createDirectories(dir)
            if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(dir.toFile())
            }
        }
    }

    private fun sanitizeFileName(raw: String): String =
        raw.trim()
            .replace(illegalFileChars, "_")
            .trim('.', ' ')
            .take(64)
}
