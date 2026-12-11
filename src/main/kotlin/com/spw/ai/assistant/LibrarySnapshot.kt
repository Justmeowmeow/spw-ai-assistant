package com.spw.ai.assistant

import java.util.Locale

internal data class TrackSelection(val tracks: List<SavedPlaylistTrack>)

/** 预小写化的不可变曲目检索索引项，随所属 [LibrarySnapshot] 生命周期自然失效。 */
internal class IndexedTrack(
    val entry: TrackEntry,
    val artistLower: String,
    val albumArtistLower: String,
    val genreLower: String,
    val albumTrimmed: String,
    val primaryLower: String,
    val haystackLower: String
)

/** 编号属于一个快照；跨刷新保存的命令使用冻结的身份，不重新解释编号。 */
internal class LibrarySnapshot(tracks: List<TrackEntry>) {
    val tracks: List<TrackEntry> = tracks.toList()
    private val byIdentity = this.tracks.groupBy { identity(it.item.id, it.item.path) }

    internal val indexById: Map<String, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        HashMap<String, Int>(this.tracks.size).also { map ->
            for (entry in this.tracks) {
                if (entry.item.id.isNotBlank()) map.putIfAbsent(entry.item.id, entry.index)
            }
        }
    }

    internal val indexByPathKey: Map<String, Int> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        HashMap<String, Int>(this.tracks.size).also { map ->
            for (entry in this.tracks) {
                val key = PathRules.normalizePathKey(entry.item.path)
                if (key.isNotBlank()) map.putIfAbsent(key, entry.index)
            }
        }
    }

    internal val searchIndex: List<IndexedTrack> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        this.tracks.map { entry ->
            val item = entry.item
            val titleLower = item.title.lowercase()
            val artistLower = item.artist.lowercase()
            val albumArtistLower = item.albumArtist.lowercase()
            val genreLower = item.genre.lowercase()
            val albumTrimmed = item.album.trim()
            val primaryLower = "$titleLower $artistLower"
            val haystackLower = "$primaryLower ${albumTrimmed.lowercase()} $genreLower ${item.year}"
            IndexedTrack(
                entry = entry,
                artistLower = artistLower,
                albumArtistLower = albumArtistLower,
                genreLower = genreLower,
                albumTrimmed = albumTrimmed,
                primaryLower = primaryLower,
                haystackLower = haystackLower
            )
        }
    }

    @Volatile
    private var cachedSummary: String? = null

    internal fun getOrBuildSummary(builder: (List<TrackEntry>) -> String): String =
        cachedSummary ?: builder(tracks).also { cachedSummary = it }

    internal fun findTrackIndex(id: String, path: String): Int? {
        if (id.isNotBlank()) indexById[id]?.let { return it }
        val key = PathRules.normalizePathKey(path)
        return if (key.isNotBlank()) indexByPathKey[key] else null
    }

    fun resolve(indices: List<Int>): List<TrackEntry> = indices.distinct().mapNotNull { tracks.getOrNull(it - 1) }

    fun select(indices: List<Int>): TrackSelection = TrackSelection(
        resolve(indices).map { SavedPlaylistTrack.fromMediaItem(it.item) }
    )

    fun validate(selection: TrackSelection): String? {
        // 宿主 ID 的跨扫描稳定性尚无契约，保守要求 ID 和路径同时匹配且唯一。
        return if (selection.tracks.any { byIdentity[identity(it.id, it.path)]?.size != 1 }) {
            "曲库中的操作目标已变化、缺失或无法唯一识别，请重新生成预览。"
        } else null
    }

    private fun identity(id: String, path: String): Pair<String, String> =
        id to path.replace('\\', '/').trimEnd('/').lowercase(Locale.ROOT)
}
