package com.spw.ai.assistant

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import javax.imageio.ImageIO
import com.spw.ai.assistant.AuraLibraryMaintenance.Companion.requireCall

data class HostTrackCover(val metadata: HostTrackMetadata, val hashes: List<String>)
data class CoverAsset(val bytes: ByteArray, val mime: String, val width: Int, val height: Int, val sha256: String)

/** 封面字节只在准备阶段读取一次；确认显示的缩略图与实际写入来自同一份不可重下载的内容。 */
internal class AuraCoverTools(
    private val library: LibraryService,
    private val host: AuraHostActions,
    private val load: (String) -> ByteArray = ::loadCoverBytes
) {
    fun prepare(args: JSONObject, snapshot: LibrarySnapshot): PreparedToolCall {
        val entries = AuraLibraryMaintenance.selected(args, snapshot)
        requireCall(entries.size in 1..20, "一次预览或写入 1–20 首歌曲的封面。")
        val source = args.getString("image_source")
        val preparedImage = decodeImage(load(source))
        val asset = preparedImage.asset
        val thumbnail = preparedImage.thumbnail
        val selection = TrackSelection(entries.map { SavedPlaylistTrack.fromMediaItem(it.item) })
        val summary = "${asset.width} × ${asset.height} · ${asset.mime} · ${asset.bytes.size} 字节\n来源：$source\nSHA-256：${asset.sha256}"
        val previewOnly = args.getString("action") == "preview"
        val current = if (previewOnly) emptyList() else {
            val counts = snapshot.tracks.groupingBy { AuraLibraryMaintenance.pathKey(it.item.path) }.eachCount()
            requireCall(selection.tracks.all { counts[AuraLibraryMaintenance.pathKey(it.path)] == 1 }, "多个音轨共用文件，不能分别写封面。")
            selection.tracks.map { host.readTrackCover(it).getOrThrow() }
        }
        val details = entries.mapIndexed { i, e ->
            "#${e.index} 《${e.item.title}》 · ${e.item.artist}\n${e.item.path}" +
                if (previewOnly) "" else "\n原内嵌图片 ${current[i].hashes.size} 张 → 1 张新封面；替换全部原内嵌图片，文字标签保留。"
        }.joinToString("\n\n")
        val card = PendingHostAction(toolName = "track_cover", title = if (previewOnly) "封面预览" else "写入 ${entries.size} 首歌曲的封面",
            summary = summary, argsJson = args.toString(), reviewDetails = details, coverPreview = thumbnail,
            status = if (previewOnly) PendingHostActionStatus.EXECUTED else PendingHostActionStatus.PENDING)
        return PreparedToolCall(card.title, !previewOnly, card.takeUnless { previewOnly }, validate = {
            if (!library.hasLibraryReadPermission()) return@PreparedToolCall "曲库读取权限已变化，未执行。"
            library.ensureLoaded(forceRefresh = true)
            library.snapshot().validate(selection) ?: if (!previewOnly && current.any { host.readTrackCover(it.metadata.track).getOrThrow() != it })
                "歌曲文件、标签或封面已变化，请重新预览。" else null
        }) { status ->
            if (previewOnly) DirectToolResult(true, "封面仅预览，未修改音频。\n$summary", pendingAction = card.copy(argsJson = ""))
            else {
                var ok = true
                var unknown = false
                val messages = mutableListOf<String>()
                val attempted = mutableListOf<String>()
                for (i in current.indices) {
                    status("正在写入封面 ${i + 1}/${current.size}…")
                    attempted += current[i].metadata.track.path
                    val result = host.writeTrackCover(current[i], asset)
                    if (result.isFailure || !result.getOrThrow().updated) {
                        ok = false; unknown = result.isFailure
                        messages += "#${entries[i].index}：${if (unknown) "写入结果待核实" else result.getOrThrow().message}；后续 ${current.size - i - 1} 首未执行。"
                        break
                    }
                    messages += "#${entries[i].index} 《${entries[i].item.title}》：封面已写入并核实。"
                }
                val scan = host.scanSpecificPaths(attempted, true)
                if (scan.isFailure || scan.getOrThrow().audioFileCount != attempted.size || scan.getOrThrow().scannedTrackCount < attempted.size) {
                    ok = false; messages += "SPW 未确认重新读取全部文件，请手动重新读取；文件结果如上。"
                }
                if (runCatching { library.ensureLoaded(forceRefresh = true) }.isFailure) { ok = false; messages += "Aura 曲库缓存刷新失败。" }
                DirectToolResult(ok, messages.joinToString("\n"), outcomeUnknown = unknown)
            }
        }
    }

    companion object {
        const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
        internal fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        internal fun allowedRemote(source: String): Boolean {
            val uri = runCatching { URI.create(source) }.getOrNull() ?: return false
            val host = uri.host?.lowercase() ?: return false
            return uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1, 443) &&
                (host.endsWith(".mzstatic.com") || host.endsWith(".music.126.net"))
        }
        private data class PreparedImage(val asset: CoverAsset, val thumbnail: String)
        internal fun decode(bytes: ByteArray): CoverAsset = decodeImage(bytes).asset

        private fun decodeImage(bytes: ByteArray): PreparedImage {
            requireCall(bytes.size in 1..MAX_IMAGE_BYTES, "封面需要 1 字节–10 MiB 的 JPEG 或 PNG。")
            javax.imageio.stream.MemoryCacheImageInputStream(ByteArrayInputStream(bytes)).use { input ->
                val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: throw InvalidToolCall("无法读取图片，仅支持 JPEG 或 PNG。")
                try {
                    reader.input = input
                    val format = reader.formatName.lowercase()
                    requireCall(format in setOf("jpeg", "jpg", "png"), "封面仅支持 JPEG 或 PNG。")
                    val width = reader.getWidth(0); val height = reader.getHeight(0)
                    requireCall(width in 1..4096 && height in 1..4096 && width.toLong() * height <= 16_000_000, "封面尺寸过大，最长边不超过 4096，像素不超过 1600 万。")
                    val image = reader.read(0) ?: throw InvalidToolCall("图片内容不完整。")
                    val asset = CoverAsset(bytes.copyOf(), if (format == "png") "image/png" else "image/jpeg", width, height, digest(bytes))
                    return PreparedImage(asset, thumbnail(image))
                } finally { reader.dispose() }
            }
        }
        private fun thumbnail(image: java.awt.image.BufferedImage): String {
            val scale = 256.0 / maxOf(image.width, image.height)
            val target = java.awt.image.BufferedImage(maxOf(1, (image.width * scale).toInt()), maxOf(1, (image.height * scale).toInt()), java.awt.image.BufferedImage.TYPE_INT_ARGB)
            val graphics = target.createGraphics()
            try { graphics.drawImage(image, 0, 0, target.width, target.height, null) } finally { graphics.dispose() }
            return Base64.getEncoder().encodeToString(ByteArrayOutputStream().also { ImageIO.write(target, "png", it) }.toByteArray())
        }
    }
}

internal fun loadCoverBytes(source: String): ByteArray {
    if (!source.contains("://")) {
        val path = Path.of(source)
        AuraLibraryMaintenance.requireCall(path.isAbsolute, "图片需要本地绝对路径或受支持的在线来源 URL。")
        AuraLibraryMaintenance.requireCall(Files.size(path) <= AuraCoverTools.MAX_IMAGE_BYTES, "封面超过 10 MiB。")
        return Files.newInputStream(path).use { it.readNBytes(AuraCoverTools.MAX_IMAGE_BYTES + 1) }
    }
    AuraLibraryMaintenance.requireCall(AuraCoverTools.allowedRemote(source), "在线封面请使用查询返回的 iTunes/网易云图片 URL；其他图片先由用户保存到本地。")
    val connection = URI.create(source).toURL().openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5000; connection.readTimeout = 8000; connection.instanceFollowRedirects = false
        connection.setRequestProperty("User-Agent", BuildInfo.USER_AGENT)
        AuraLibraryMaintenance.requireCall(connection.responseCode == 200, "封面来源未返回图片，未写入。")
        return connection.inputStream.use { it.readNBytes(AuraCoverTools.MAX_IMAGE_BYTES + 1) }
    } finally { connection.disconnect() }
}
