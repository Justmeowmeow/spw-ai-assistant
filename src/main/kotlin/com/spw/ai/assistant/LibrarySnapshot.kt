package com.spw.ai.assistant

import java.util.Locale

internal data class TrackSelection(val tracks: List<SavedPlaylistTrack>)

/** 编号属于一个快照；跨刷新保存的命令使用冻结的身份，不重新解释编号。 */
internal class LibrarySnapshot(tracks: List<TrackEntry>) {
    val tracks: List<TrackEntry> = tracks.toList()
    private val byIdentity = tracks.groupBy { identity(it.item.id, it.item.path) }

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
