package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.io.File
import java.time.Instant
import java.time.ZoneId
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
    },
    private val queueSnapshotProvider: () -> HostQueueSnapshot? = {
        SpwPlaybackQueueBridge.readCurrentQueue()
    },
    private val behaviorSnapshotProvider: () -> HostBehaviorSnapshot? = {
        SpwHostDataBridge.readListeningBehavior()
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

    fun getPlaybackQueueSummary(limit: Int = 50): String {
        val tracks = ensureLoaded()
        val snapshot = queueSnapshotProvider()
        if (snapshot == null || snapshot.items.isEmpty()) {
            return "当前播放队列为空，或暂未能从 Salt Player 读取到播放队列。"
        }
        val safeLimit = limit.coerceIn(1, 80)
        val indexById = HashMap<String, Int>(tracks.size)
        val indexByPath = HashMap<String, Int>(tracks.size)
        for (entry in tracks) {
            if (entry.item.id.isNotBlank()) indexById[entry.item.id] = entry.index
            val norm = SpwHostDataBridge.normalizePathKey(entry.item.path)
            if (norm.isNotBlank()) indexByPath[norm] = entry.index
        }

        val total = snapshot.items.size
        val curIdx = snapshot.currentIndex.takeIf { it in snapshot.items.indices } ?: -1
        val start = if (total <= safeLimit || curIdx < 0) {
            0
        } else {
            (curIdx - 5).coerceIn(0, (total - safeLimit).coerceAtLeast(0))
        }
        val endExclusive = min(total, start + safeLimit)

        val sb = StringBuilder()
        sb.appendLine("=== 当前播放队列 ===")
        sb.appendLine(
            "播放模式：${snapshot.modeLabel} | 队列共 $total 首" +
                if (curIdx >= 0) " | 当前位于第 ${curIdx + 1} 首" else ""
        )
        if (start > 0 || endExclusive < total) {
            sb.appendLine("展示范围：第 ${start + 1}~${endExclusive} 首（围绕当前曲目）")
        }
        for (pos in start until endExclusive) {
            val item = snapshot.items[pos]
            val libIdx = (if (item.id.isNotBlank()) indexById[item.id] else null)
                ?: indexByPath[SpwHostDataBridge.normalizePathKey(item.path)]
            val marker = if (pos == curIdx) "▶[当前] " else "  "
            val idxTag = if (libIdx != null) "#$libIdx " else "[队列外/未索引] "
            val title = item.title.ifBlank { "未知标题" }
            val artist = item.artist.ifBlank { "未知歌手" }
            val albumPart = if (item.album.isNotBlank()) " [专辑:${item.album}]" else ""
            sb.appendLine("${pos + 1}. $marker$idxTag$title - $artist$albumPart")
        }
        return sb.toString()
    }

    fun getListeningBehaviorSummary(
        mode: String = "overview",
        favoritesOnly: Boolean = false,
        limit: Int = 30
    ): String {
        val tracks = ensureLoaded()
        if (tracks.isEmpty()) {
            return "当前曲库为空，无法分析听歌行为。"
        }
        val safeLimit = limit.coerceIn(1, 60)
        val snapshot = behaviorSnapshotProvider()
        val normalizedMode = mode.trim().lowercase()

        data class TrackWithBehavior(
            val entry: TrackEntry,
            val playCount: Int,
            val lastPlayedAtMs: Long,
            val addedTimeMs: Long,
            val totalListenMs: Long,
            val isFavorite: Boolean
        )

        val enriched = tracks.map { entry ->
            val b = snapshot?.findFor(entry.item.id, entry.item.path)
            val added = b?.addedTimeMs?.takeIf { it > 0L } ?: 0L
            TrackWithBehavior(
                entry = entry,
                playCount = b?.playCount ?: 0,
                lastPlayedAtMs = b?.lastPlayedAtMs ?: 0L,
                addedTimeMs = added,
                totalListenMs = b?.totalListenDurationMs ?: 0L,
                isFavorite = entry.item.isFavorite || (b?.isFavorite == true)
            )
        }

        val pool = if (favoritesOnly || normalizedMode == "forgotten_favorites") {
            enriched.filter { it.isFavorite }
        } else {
            enriched
        }
        if (pool.isEmpty()) {
            return if (favoritesOnly || normalizedMode == "forgotten_favorites") {
                "当前曲库中还没有标记“喜欢（收藏）”的歌曲。"
            } else {
                "未找到可统计的曲目。"
            }
        }

        fun formatBehaviorLine(item: TrackWithBehavior, showAdded: Boolean = false): String {
            val tags = buildList {
                add("播放:${item.playCount}次")
                if (item.lastPlayedAtMs > 0L) add("最近:${formatEpochDate(item.lastPlayedAtMs)}")
                if (showAdded && item.addedTimeMs > 0L) add("入库:${formatEpochDate(item.addedTimeMs)}")
            }
            return "${item.entry.formatCompact()} (${tags.joinToString(" | ")})"
        }

        val sb = StringBuilder()
        if (snapshot == null) {
            sb.appendLine("提示：未能直接连接 SPW 宿主听歌记录库，以下统计可能仅包含基础曲库信息。")
        }

        when (normalizedMode) {
            "most_played" -> {
                val ranked = pool.filter { it.playCount > 0 }
                    .sortedWith(
                        compareByDescending<TrackWithBehavior> { it.playCount }
                            .thenByDescending { it.totalListenMs }
                            .thenByDescending { it.lastPlayedAtMs }
                    )
                    .take(safeLimit)
                if (ranked.isEmpty()) return "暂无播放次数大于 0 的歌曲记录。"
                sb.appendLine("=== 最常听的歌曲（前 ${ranked.size} 首）===")
                ranked.forEach { sb.appendLine("  ${formatBehaviorLine(it)}") }
            }

            "recently_played" -> {
                val ranked = pool.filter { it.lastPlayedAtMs > 0L }
                    .sortedByDescending { it.lastPlayedAtMs }
                    .take(safeLimit)
                if (ranked.isEmpty()) {
                    return "暂未读取到带时间戳的最近播放记录（可能尚未产生 Listen 记录）。"
                }
                sb.appendLine("=== 最近听过的歌曲（前 ${ranked.size} 首）===")
                ranked.forEach { sb.appendLine("  ${formatBehaviorLine(it)}") }
            }

            "neglected", "forgotten_favorites" -> {
                // 优先挑选：播放次数为 0 的低频/未听曲目（打散顺序避免按字母表偏向 A/B/C）与曾听过但很久没播的老歌
                val zeroPlay = pool.filter { it.playCount == 0 }.shuffled()
                val lowOrOldPlayed = pool.filter { it.playCount > 0 }
                    .sortedWith(
                        compareBy<TrackWithBehavior> { it.lastPlayedAtMs.takeIf { ts -> ts > 0L } ?: Long.MAX_VALUE }
                            .thenBy { it.playCount }
                    )
                val ranked = if (favoritesOnly || normalizedMode == "forgotten_favorites") {
                    // 收藏曲目优先展示从未听过的收藏，其次是很久没重温的收藏
                    (zeroPlay + lowOrOldPlayed).take(safeLimit)
                } else {
                    // 全库久未听模式：优先展示“曾经听过但最久没重温”的歌曲，再补充随机打散的 0 次未听曲目
                    val oldQuota = (safeLimit * 2 / 3).coerceAtLeast(1)
                    val pickedOld = lowOrOldPlayed.take(oldQuota)
                    val remaining = (safeLimit - pickedOld.size).coerceAtLeast(0)
                    val pickedZero = zeroPlay.take(remaining)
                    (pickedOld + pickedZero).ifEmpty { (zeroPlay + lowOrOldPlayed).take(safeLimit) }
                }
                val title = if (favoritesOnly || normalizedMode == "forgotten_favorites") {
                    "收藏但很久没听 / 播放很少的宝藏歌"
                } else {
                    "曲库中久未重温 / 很少播放的宝藏歌"
                }
                sb.appendLine("=== $title（前 ${ranked.size} 首）===")
                ranked.forEach { sb.appendLine("  ${formatBehaviorLine(it, showAdded = true)}") }
            }

            "recently_added" -> {
                val withTimes = pool.map { item ->
                    val ts = if (item.addedTimeMs > 0L) {
                        item.addedTimeMs
                    } else {
                        runCatching { File(item.entry.item.path).lastModified() }.getOrDefault(0L)
                    }
                    item.copy(addedTimeMs = ts)
                }
                val ranked = withTimes.filter { it.addedTimeMs > 0L }
                    .sortedByDescending { it.addedTimeMs }
                    .take(safeLimit)
                if (ranked.isEmpty()) return "未能获取到歌曲的入库或文件修改时间。"
                sb.appendLine("=== 最近新导入曲库的歌曲（前 ${ranked.size} 首）===")
                ranked.forEach { sb.appendLine("  ${formatBehaviorLine(it, showAdded = true)}") }
            }

            else -> {
                // overview
                val playedCount = pool.count { it.playCount > 0 }
                val totalPlays = pool.sumOf { it.playCount }
                val favCount = pool.count { it.isFavorite }
                sb.appendLine("=== 听歌行为总览 ===")
                sb.appendLine("范围曲目：${pool.size} 首 | 收藏：$favCount 首 | 有播放记录：$playedCount 首 | 累计播放：$totalPlays 次")

                val topPlayed = pool.filter { it.playCount > 0 }
                    .sortedWith(compareByDescending<TrackWithBehavior> { it.playCount }.thenByDescending { it.lastPlayedAtMs })
                    .take(min(10, safeLimit))
                if (topPlayed.isNotEmpty()) {
                    sb.appendLine("\n[最常听 Top ${topPlayed.size}]")
                    topPlayed.forEach { sb.appendLine("  ${formatBehaviorLine(it)}") }
                }

                val recentPlayed = pool.filter { it.lastPlayedAtMs > 0L }
                    .sortedByDescending { it.lastPlayedAtMs }
                    .take(min(10, safeLimit))
                if (recentPlayed.isNotEmpty()) {
                    sb.appendLine("\n[最近播放 Top ${recentPlayed.size}]")
                    recentPlayed.forEach { sb.appendLine("  ${formatBehaviorLine(it)}") }
                }

                val forgottenFavs = pool.filter { it.isFavorite }
                    .sortedWith(compareBy<TrackWithBehavior> { it.playCount }.thenBy { it.lastPlayedAtMs })
                    .take(min(10, safeLimit))
                if (forgottenFavs.isNotEmpty()) {
                    sb.appendLine("\n[收藏但很少听 / 久未听 Top ${forgottenFavs.size}]")
                    forgottenFavs.forEach { sb.appendLine("  ${formatBehaviorLine(it)}") }
                }

                val recentAdded = pool.filter { it.addedTimeMs > 0L }
                    .sortedByDescending { it.addedTimeMs }
                    .take(min(10, safeLimit))
                if (recentAdded.isNotEmpty()) {
                    sb.appendLine("\n[最近入库 Top ${recentAdded.size}]")
                    recentAdded.forEach { sb.appendLine("  ${formatBehaviorLine(it, showAdded = true)}") }
                }
            }
        }

        return sb.toString().trimEnd()
    }

    private fun formatEpochDate(epochMs: Long): String {
        val normalizedMs = if (epochMs in 1L..99_999_999_999L) epochMs * 1000L else epochMs
        return runCatching {
            Instant.ofEpochMilli(normalizedMs).atZone(ZoneId.systemDefault()).toLocalDate().toString()
        }.getOrDefault("")
    }

    private fun splitMultiValue(raw: String): List<String> =
        raw.split('/', ';', ',', '、')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
