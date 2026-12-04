package com.spw.ai.assistant

import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

data class TrackFileStamp(val size: Long, val modified: String, val key: String)

/** 文件系统能力与宿主索引分开；测试不需要触碰真实音乐或回收站。 */
internal interface TrackFileAccess {
    fun stamp(path: Path): TrackFileStamp
    fun hash(path: Path): String
    fun move(source: Path, destination: Path)
    fun recycle(path: Path)
}

internal object LocalTrackFiles : TrackFileAccess {
    override fun stamp(path: Path): TrackFileStamp {
        val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(attributes.isRegularFile && !attributes.isSymbolicLink && path.toRealPath() == path.normalize()) {
            "只支持独立的本地普通文件，不处理符号链接、目录联接或虚拟分轨。"
        }
        return TrackFileStamp(attributes.size(), attributes.lastModifiedTime().toString(), attributes.fileKey()?.toString().orEmpty())
    }

    override fun hash(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("文件核验已取消")
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    override fun move(source: Path, destination: Path) {
        // 同盘重命名，不走跨盘复制后删除；不覆盖任何目标文件。
        require(Files.getFileStore(source) == Files.getFileStore(destination.parent)) { "暂不支持跨磁盘移动，请先在同一磁盘整理。" }
        Files.move(source, destination)
    }

    override fun recycle(path: Path) {
        val desktop = Desktop.getDesktop()
        check(desktop.isSupported(Desktop.Action.MOVE_TO_TRASH)) { "系统未提供回收站能力，未删除文件。" }
        check(desktop.moveToTrash(path.toFile())) { "系统未确认文件已进入回收站；不会退回永久删除。" }
        check(Files.notExists(path, NOFOLLOW_LINKS)) { "回收站调用后原路径仍存在，请核实。" }
    }
}

internal fun trackFilePath(track: SavedPlaylistTrack): Path {
    val raw = SpwLibraryFolderBridge.toDisplayFsPath(track.path)
    require(!raw.contains("://") && !raw.startsWith("//") && !raw.startsWith("\\\\")) { "不支持远程或虚拟音轨。" }
    return Path.of(raw).also { require(it.isAbsolute) { "需要本地绝对路径。" } }.normalize()
}
