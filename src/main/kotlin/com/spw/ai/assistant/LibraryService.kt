package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.util.concurrent.CompletionException
import java.util.concurrent.TimeUnit
import kotlin.math.min

data class TrackEntry(
    val index: Int,
    val item: MediaItem
) {
    fun formatCompact(): String {
        val extras = buildList {
            if (item.album.isNotBlank()) add("专辑:${item.album}")
            if (item.genre.isNotBlank()) add("曲风:${item.genre}")
            if (item.year > 0) add("年份:${item.year}")
            if (item.duration > 0) add(formatDuration(item.duration))
            if (item.isFavorite) add("★喜欢")
        }
        val extraText = if (extras.isEmpty()) "" else " [${extras.joinToString(" | ")}]"
        val artist = item.artist.ifBlank { "未知歌手" }
        val title = item.title.ifBlank { "未知标题" }
        return "#$index $title - $artist$extraText"
    }

    companion object {
        fun formatDuration(ms: Long): String {
            val totalSec = (ms / 1000).coerceAtLeast(0)
            val m = totalSec / 60
            val s = totalSec % 60
            return "%d:%02d".format(m, s)
        }
    }
}

class LibraryService(
    private val permissionChecker: () -> Boolean = {
        WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)
    },
    private val tracksLoader: () -> List<MediaItem> = {
        WorkshopApi.library.getAllTracks()
            .toCompletableFuture()
            .get(30, TimeUnit.SECONDS)
    },
    private val currentMediaProvider: () -> MediaItem? = {
        runCatching { WorkshopApi.playback.getCurrentMediaItem() }.getOrNull()
    },
    private val isPlayingProvider: () -> Boolean = {
        runCatching { WorkshopApi.playback.isPlaying() }.getOrDefault(false)
    }
) {
    @Volatile
    private var cachedTracks: List<TrackEntry> = emptyList()

    fun hasLibraryReadPermission(): Boolean = permissionChecker()

    fun getCachedCount(): Int = cachedTracks.size

    fun ensureLoaded(forceRefresh: Boolean = false): List<TrackEntry> {
        if (!forceRefresh && cachedTracks.isNotEmpty()) {
            return cachedTracks
        }
        if (!hasLibraryReadPermission()) {
            throw IllegalStateException("未授予曲库读取权限（library-read），请在 Salt Player 插件管理中勾选授权后重试。")
        }
        val items = try {
            tracksLoader()
        } catch (e: Exception) {
            val cause = (e as? CompletionException)?.cause ?: e.cause ?: e
            if (cause is PluginPermissionDeniedException) {
                throw IllegalStateException("曲库读取权限被拒绝，请在插件设置中启用 LIBRARY_READ 权限。", cause)
            }
            throw IllegalStateException("读取曲库失败：${cause.message ?: cause.javaClass.simpleName}", cause)
        }

        val entries = items
            .filter { it.path.isNotBlank() }
            .mapIndexed { idx, mediaItem -> TrackEntry(idx + 1, mediaItem) }
        cachedTracks = entries
        return entries
    }

    fun getTrackByIndex(index: Int): TrackEntry? {
        val list = cachedTracks
        if (index < 1 || index > list.size) return null
        return list[index - 1]
    }

    fun resolveIndices(indices: List<Int>): List<TrackEntry> {
        val seen = LinkedHashSet<Int>()
        val result = mutableListOf<TrackEntry>()
        for (idx in indices) {
            if (seen.add(idx)) {
                getTrackByIndex(idx)?.let(result::add)
            }
        }
        return result
    }

    fun buildLibrarySummary(): String {
        val tracks = ensureLoaded()
        if (tracks.isEmpty()) {
            return "当前曲库为空，没有读取到任何歌曲。"
        }

        val total = tracks.size
        val favs = tracks.filter { it.item.isFavorite }
        val totalMinutes = tracks.sumOf { it.item.duration.coerceAtLeast(0L) } / 60000L

        val topArtists = tracks
            .flatMap { splitMultiValue(it.item.artist) }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(25)

        val topGenres = tracks
            .flatMap { splitMultiValue(it.item.genre) }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(20)

        val decades = tracks
            .map { it.item.year }
            .filter { it in 1900..2100 }
            .groupingBy { "${(it / 10) * 10}s" }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(10)

        val topAlbums = tracks
            .map { it.item.album.trim() }
            .filter { it.isNotEmpty() }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(15)

        val sb = StringBuilder()
        sb.appendLine("=== 用户本地音乐库统计画像 ===")
        sb.appendLine("总曲目数：$total 首 | 收藏（喜欢）数：${favs.size} 首 | 总时长：约 ${totalMinutes / 60} 小时 ${totalMinutes % 60} 分钟")

        if (topArtists.isNotEmpty()) {
            sb.appendLine("Top 歌手：${topArtists.joinToString("、") { "${it.key}(${it.value})" }}")
        }
        if (topGenres.isNotEmpty()) {
            sb.appendLine("Top 曲风：${topGenres.joinToString("、") { "${it.key}(${it.value})" }}")
        }
        if (decades.isNotEmpty()) {
            sb.appendLine("年代分布：${decades.joinToString("、") { "${it.key}(${it.value})" }}")
        }
        if (topAlbums.isNotEmpty()) {
            sb.appendLine("常见专辑：${topAlbums.joinToString("、") { "${it.key}(${it.value})" }}")
        }

        if (favs.isNotEmpty()) {
            val favSample = favs.take(35)
            sb.appendLine("部分收藏歌曲样本（共 ${favs.size} 首，展示前 ${favSample.size} 首）：")
            favSample.forEach { sb.appendLine("  ${it.formatCompact()}") }
        }

        if (total <= 120) {
            sb.appendLine("曲库较小，完整曲目清单如下：")
            tracks.forEach { sb.appendLine("  ${it.formatCompact()}") }
        }
        return sb.toString()
    }

    fun getCurrentPlayingSummary(): String {
        if (!hasLibraryReadPermission()) {
            return "未授予曲库读取权限，无法读取当前播放歌曲信息。"
        }
        val current = currentMediaProvider()
            ?: return "当前没有正在播放或选中的歌曲。"
        val isPlaying = isPlayingProvider()
        val matchedIndex = cachedTracks.firstOrNull {
            (current.id.isNotBlank() && it.item.id == current.id) || it.item.path == current.path
        }?.index

        val sb = StringBuilder()
        sb.appendLine("=== 当前播放状态 ===")
        sb.appendLine("播放状态：${if (isPlaying) "正在播放" else "已暂停"}")
        if (matchedIndex != null) {
            sb.appendLine("曲库编号：#$matchedIndex")
        }
        sb.appendLine("歌名：${current.title}")
        sb.appendLine("歌手：${current.artist}")
        if (current.album.isNotBlank()) sb.appendLine("专辑：${current.album}")
        if (current.genre.isNotBlank()) sb.appendLine("曲风：${current.genre}")
        if (current.year > 0) sb.appendLine("年份：${current.year}")
        if (current.duration > 0) sb.appendLine("时长：${TrackEntry.formatDuration(current.duration)}")
        sb.appendLine("是否喜欢：${if (current.isFavorite) "是" else "否"}")

        val lyrics = runCatching { WorkshopApi.playback.getLyricsLines() }.getOrDefault(emptyList())
        if (lyrics.isNotEmpty()) {
            sb.appendLine("歌词片段（前 ${min(35, lyrics.size)} 行）：")
            lyrics.take(35).forEach { line ->
                val main = line.pureMainText.trim()
                val sub = line.pureSubText?.trim().orEmpty()
                if (main.isNotEmpty()) {
                    if (sub.isNotEmpty()) {
                        sb.appendLine("  $main / $sub")
                    } else {
                        sb.appendLine("  $main")
                    }
                }
            }
        }
        return sb.toString()
    }

    fun searchTracks(
        query: String? = null,
        artist: String? = null,
        genre: String? = null,
        yearFrom: Int? = null,
        yearTo: Int? = null,
        favoritesOnly: Boolean = false,
        limit: Int = 50
    ): String {
        val tracks = ensureLoaded()
        val safeLimit = limit.coerceIn(1, 80)
        val qTokens = query.orEmpty()
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .map { it.lowercase() }
            .distinct()
        val artistLower = artist.orEmpty().trim().lowercase()
        val genreLower = genre.orEmpty().trim().lowercase()

        data class ScoredEntry(
            val entry: TrackEntry,
            val allMatched: Boolean,
            val tokenHits: Int,
            val primaryHits: Int
        )

        val matched = tracks.mapNotNull { entry ->
            val item = entry.item
            if (favoritesOnly && !item.isFavorite) return@mapNotNull null
            if (yearFrom != null && (item.year <= 0 || item.year < yearFrom)) return@mapNotNull null
            if (yearTo != null && (item.year <= 0 || item.year > yearTo)) return@mapNotNull null
            if (artistLower.isNotEmpty() && !item.artist.lowercase().contains(artistLower) &&
                !item.albumArtist.lowercase().contains(artistLower)
            ) {
                return@mapNotNull null
            }
            if (genreLower.isNotEmpty() && !item.genre.lowercase().contains(genreLower)) {
                return@mapNotNull null
            }
            if (qTokens.isNotEmpty()) {
                val primary = "${item.title} ${item.artist}".lowercase()
                val haystack = "$primary ${item.album} ${item.genre} ${item.year}".lowercase()
                val tokenHits = qTokens.count { haystack.contains(it) }
                if (tokenHits == 0) return@mapNotNull null
                val primaryHits = qTokens.count { primary.contains(it) }
                ScoredEntry(
                    entry = entry,
                    allMatched = tokenHits == qTokens.size,
                    tokenHits = tokenHits,
                    primaryHits = primaryHits
                )
            } else {
                ScoredEntry(entry = entry, allMatched = true, tokenHits = 0, primaryHits = 0)
            }
        }

        if (matched.isEmpty()) {
            return "未检索到符合条件的歌曲。可以尝试放宽关键词、去掉曲风/年份限制，或调用 sample_tracks 随机浏览曲库。"
        }

        val ordered = if (qTokens.isNotEmpty()) {
            matched.sortedWith(
                compareByDescending<ScoredEntry> { it.allMatched }
                    .thenByDescending { it.tokenHits }
                    .thenByDescending { it.primaryHits }
                    .thenByDescending { it.entry.item.isFavorite }
                    .thenBy { it.entry.index }
            ).map { it.entry }
        } else {
            matched.map { it.entry }
        }

        val shown = ordered.take(safeLimit)
        val sb = StringBuilder()
        sb.appendLine("共匹配到 ${ordered.size} 首歌曲（展示前 ${shown.size} 首）：")
        shown.forEach { sb.appendLine(it.formatCompact()) }
        return sb.toString()
    }

    fun sampleTracks(
        count: Int = 40,
        favoritesOnly: Boolean = false,
        genre: String? = null
    ): String {
        val tracks = ensureLoaded()
        val safeCount = count.coerceIn(1, 80)
        val genreLower = genre.orEmpty().trim().lowercase()

        val pool = tracks.filter { entry ->
            val item = entry.item
            if (favoritesOnly && !item.isFavorite) return@filter false
            if (genreLower.isNotEmpty() && !item.genre.lowercase().contains(genreLower)) return@filter false
            true
        }
        if (pool.isEmpty()) {
            return "指定条件下没有可抽样的歌曲。"
        }

        val sampled = pool.shuffled().take(safeCount)
        val sb = StringBuilder()
        sb.appendLine("从符合条件的 ${pool.size} 首歌曲中随机抽样 ${sampled.size} 首：")
        sampled.forEach { sb.appendLine(it.formatCompact()) }
        return sb.toString()
    }

    private fun splitMultiValue(raw: String): List<String> =
        raw.split('/', ';', ',', '、')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
