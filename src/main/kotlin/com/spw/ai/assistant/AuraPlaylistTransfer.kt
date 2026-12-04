package com.spw.ai.assistant

import org.json.JSONObject
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path
import java.net.URI
import com.spw.ai.assistant.AuraLibraryMaintenance.Companion.pathKey
import com.spw.ai.assistant.AuraLibraryMaintenance.Companion.requireCall

/** 歌单导入只解释本地路径；不下载音频、不按相似文件名猜匹配，不删除源歌单。 */
internal class AuraPlaylistTransfer(private val library: LibraryService, private val host: AuraHostActions, private val files: TrackFileAccess) {
    fun prepare(args: JSONObject, snapshot: LibrarySnapshot): PreparedToolCall {
        val action = args.getString("action")
        val targetId = args.optString("playlist_id")
        val playlists = host.listNativePlaylists().getOrThrow()
        val target = if (targetId.isBlank()) null else playlists.singleOrNull { it.id == targetId }
            ?: throw InvalidToolCall("目标歌单不存在，请重新查询真实 playlist_id。")
        requireCall(target != null || action != "deduplicate", "去重需要指定目标 playlist_id。")
        requireCall(target != null || args.optString("title").isNotBlank(), "新建歌单需要提供 title。")
        val original = target?.let { host.getNativePlaylistTracks(it.id).getOrThrow() }.orEmpty()
        requireCall(target == null || target.trackCount == original.size, "目标歌单包含不可用条目，请先在 SPW 核实这些条目后再整理。")
        val frozenSources = linkedMapOf<String, List<SavedPlaylistTrack>>()
        var sourcePath: Path? = null
        var sourceStamp: TrackFileStamp? = null
        var sourceHash: String? = null
        val missing = mutableListOf<String>()
        val incoming: List<SavedPlaylistTrack> = when (action) {
            "import" -> {
                sourcePath = Path.of(args.getString("source_path")).normalize()
                requireCall(sourcePath.isAbsolute, "source_path 必须是本地绝对路径。")
                sourceStamp = files.stamp(sourcePath)
                requireCall(sourceStamp.size <= MAX_IMPORT_BYTES, "导入文件超过 2 MiB，请拆分歌单。")
                sourceHash = files.hash(sourcePath)
                val bytes = Files.newInputStream(sourcePath).use { it.readNBytes(MAX_IMPORT_BYTES + 1) }
                requireCall(bytes.size <= MAX_IMPORT_BYTES, "导入文件超过 2 MiB，请拆分歌单。")
                val text = Charset.forName(args.optString("encoding", "UTF-8")).newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
                requireCall(files.stamp(sourcePath) == sourceStamp && files.hash(sourcePath) == sourceHash, "读取时源歌单已变化，请重试预览。")
                val paths = parse(text, sourcePath)
                requireCall(paths.size in 1..500, "一次导入 1–500 条路径，请拆分歌单。")
                val byPath = snapshot.tracks.groupBy { pathKey(it.item.path) }
                paths.mapNotNull { raw ->
                    val match = byPath[pathKey(raw)]?.singleOrNull()
                    if (match == null) { missing += raw; null } else SavedPlaylistTrack.fromMediaItem(match.item)
                }
            }
            "merge" -> {
                val ids = args.optJSONArray("source_playlist_ids") ?: throw InvalidToolCall("合并需要 source_playlist_ids。")
                requireCall(ids.length() in 1..20, "一次合并 1–20 张歌单。")
                (0 until ids.length()).map { ids.getString(it) }.distinct().flatMap { id ->
                    requireCall(id != targetId && playlists.any { it.id == id }, "源歌单无效或与目标相同。")
                    host.getNativePlaylistTracks(id).getOrThrow().also {
                        requireCall(it.size == playlists.single { p -> p.id == id }.trackCount, "源歌单包含不可用条目，未静默跳过；请先在 SPW 核实。")
                        frozenSources[id] = it
                    }
                }
            }
            "deduplicate" -> original
            else -> throw InvalidToolCall("不支持的歌单内容操作。")
        }
        requireCall(original.size + incoming.size <= 2000, "本次处理超过 2000 首，请分批合并或去重。")
        val removals = mutableListOf<SavedPlaylistTrack>()
        val additions: List<SavedPlaylistTrack>
        val hashStamps = linkedMapOf<Path, TrackFileStamp>()
        val hashValues = linkedMapOf<Path, String>()
        if (action == "deduplicate") {
            val seen = hashSetOf<String>()
            original.forEach { track ->
                val key = if (args.optBoolean("verify_hash", false)) {
                    val path = trackFilePath(track)
                    val stamp = files.stamp(path)
                    val hash = files.hash(path)
                    requireCall(files.stamp(path) == stamp, "计算哈希期间文件已变化。")
                    hashStamps[path] = stamp; hashValues[path] = hash
                    hash
                } else pathKey(track.path)
                if (!seen.add(key)) removals += track
            }
            requireCall(removals.none { removal -> original.count { it.id == removal.id } > 1 }, "歌单重复条目共享同一 ID，当前宿主接口不能只删除其中一次，未执行去重。")
            additions = emptyList()
        } else {
            val seen = original.map { pathKey(it.path) }.toHashSet()
            additions = incoming.filter { seen.add(pathKey(it.path)) }
        }
        val bound = TrackSelection((original + incoming).distinctBy { it.id to pathKey(it.path) })
        val title = when (action) { "import" -> "导入本地歌单"; "merge" -> "合并原生歌单"; else -> "移除歌单中的重复条目" }
        val summary = "目标：《${target?.title ?: args.getString("title")}》；新增 ${additions.size} 首，移除 ${removals.size} 个重复条目，未匹配 ${missing.size} 条。保留手动曲序；不改变当前播放队列，不修改或删除音频及源歌单。"
        val details = buildList {
            additions.forEach { add("加入《${it.title}》 · ${it.artist}\n${it.path}") }
            removals.forEach { add("移出歌单《${it.title}》 · ${it.artist}\n${it.path}") }
            missing.forEach { add("未匹配（缺失、歧义或不在当前曲库）：$it") }
        }.joinToString("\n\n")
        fun validate(): String? {
            if (!library.hasLibraryReadPermission()) return "曲库读取权限已变化，未执行。"
            library.ensureLoaded(forceRefresh = true)
            library.snapshot().validate(bound)?.let { return it }
            val freshPlaylists = host.listNativePlaylists().getOrThrow()
            if (target != null && freshPlaylists.none { it.id == target.id && it.trackCount == target.trackCount }) return "目标歌单已删除或内容已变化，请重新预览。"
            if (frozenSources.any { (id, tracks) -> freshPlaylists.none { it.id == id && it.trackCount == tracks.size } }) return "源歌单已删除或内容已变化，请重新预览。"
            if (target != null && host.getNativePlaylistTracks(target.id).getOrThrow() != original) return "目标歌单内容已变化，请重新预览。"
            if (frozenSources.any { (id, tracks) -> host.getNativePlaylistTracks(id).getOrThrow() != tracks }) return "源歌单已变化，请重新预览。"
            if (sourcePath != null && (files.stamp(sourcePath) != sourceStamp || files.hash(sourcePath) != sourceHash)) return "导入文件已变化，请重新预览。"
            if (hashStamps.any { (path, stamp) -> files.stamp(path) != stamp || files.hash(path) != hashValues[path] }) return "用于去重的文件已变化，请重新预览。"
            return null
        }
        // 未匹配项必须由调用者明确选择跳过；预览仍列出所有缺失，不能静默少导歌曲。
        val canExecute = missing.isEmpty() || args.optBoolean("skip_unmatched", false)
        val pending = if (canExecute && (additions.isNotEmpty() || removals.isNotEmpty())) PendingHostAction(
            toolName = "manage_playlist_content", title = title, summary = summary, argsJson = args.toString(), reviewDetails = details) else null
        return PreparedToolCall(title, pending != null, pending, ::validate) {
            if (!canExecute) DirectToolResult(false, "$summary\n$details\n请核实缺失项；若明确跳过，可传 skip_unmatched=true 重新预览。")
            else if (additions.isEmpty() && removals.isEmpty()) DirectToolResult(true, "没有需要变更的歌单条目。\n$summary")
            else {
                val result = runCatching {
                    val message: String
                    val changedId: String
                    val countVerified: Boolean
                    when {
                        removals.isNotEmpty() -> {
                            val outcome = host.removeTracksFromNativePlaylist(target!!.id, removals).getOrThrow()
                            changedId = target.id
                            countVerified = outcome.affectedTrackCount == removals.size && outcome.skippedTrackCount == 0
                            message = "从《${outcome.playlistTitle}》移除 ${outcome.affectedTrackCount} 个重复条目；跳过 ${outcome.skippedTrackCount} 首。"
                        }
                        target != null -> {
                            val outcome = host.addTracksToNativePlaylist(target.id, additions).getOrThrow()
                            changedId = target.id
                            countVerified = outcome.affectedTrackCount == additions.size && outcome.skippedTrackCount == 0
                            message = "向《${outcome.playlistTitle}》加入 ${outcome.affectedTrackCount} 首；跳过 ${outcome.skippedTrackCount} 首。"
                        }
                        else -> {
                            val outcome = host.createNativePlaylist(args.getString("title"), args.optString("description"), additions).getOrThrow()
                            changedId = host.listNativePlaylists().getOrThrow().single { p -> p.id !in playlists.map { it.id } && p.title == outcome.title }.id
                            countVerified = outcome.savedTrackCount == additions.size && outcome.skippedTrackCount == 0
                            message = "创建《${outcome.title}》，写入 ${outcome.savedTrackCount} 首；跳过 ${outcome.skippedTrackCount} 首。"
                        }
                    }
                    val expected = original.filter { t -> removals.none { it.id == t.id } } + additions
                    val actual = host.getNativePlaylistTracks(changedId).getOrThrow()
                    val membersVerified = actual.map { it.id to pathKey(it.path) } == expected.map { it.id to pathKey(it.path) }
                    if (countVerified && membersVerified) DirectToolResult(true, "已核实：$message\n未匹配 ${missing.size} 条，源歌单及音频文件保留。")
                    else DirectToolResult(false, "$message\n实际成员或数量与预览不一致，请核实目标歌单；不要重复执行整批。", outcomeUnknown = true)
                }
                result.getOrElse { hostMutationFailure(it, "歌单内容变更未确认。") }
            }
        }
    }

    companion object {
        private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
        internal fun parse(text: String, source: Path): List<String> {
            val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).filter { it.isNotEmpty() }.toList()
            val values = when (source.fileName.toString().substringAfterLast('.').lowercase()) {
                "m3u", "m3u8" -> lines.filterNot { it.startsWith('#') }
                "pls" -> lines.mapNotNull { line -> Regex("(?i)^File([1-9][0-9]*)=(.*)$").matchEntire(line)?.let { it.groupValues[1].toInt() to it.groupValues[2] } }
                    .sortedBy { it.first }.map { it.second }
                else -> throw InvalidToolCall("支持 M3U、M3U8 和 PLS 本地歌单。")
            }
            return values.map { raw ->
                if (raw.contains("://") && !raw.startsWith("file:", true)) raw
                else {
                    val path = if (raw.startsWith("file:", true)) Path.of(URI.create(raw)) else Path.of(raw)
                    (if (path.isAbsolute) path else source.parent.resolve(path)).normalize().toString()
                }
            }
        }
    }
}
