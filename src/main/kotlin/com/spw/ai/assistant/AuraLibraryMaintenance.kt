package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.Locale

/** 曲库移除、物理文件整理和只读体检共用身份绑定，不把名称相同当作可删除依据。 */
internal class AuraLibraryMaintenance(
    private val library: LibraryService,
    private val host: AuraHostActions,
    private val files: TrackFileAccess
) {
    fun prepare(name: String, args: JSONObject, snapshot: LibrarySnapshot): PreparedToolCall {
        val entries = selected(args, snapshot)
        if (name == "audit_library") return PreparedToolCall("检查曲库", false, null, {
            if (!library.hasLibraryReadPermission()) "曲库读取权限已变化。" else {
                library.ensureLoaded(forceRefresh = true)
                library.snapshot().validate(TrackSelection((entries.ifEmpty { snapshot.tracks }).map { SavedPlaylistTrack.fromMediaItem(it.item) }))
            }
        }) { status ->
            audit(entries.ifEmpty { snapshot.tracks }, args, status)
        }
        requireCall(entries.size in 1..100, "一次处理 1–100 首歌曲，请分批选择。")
        val tracks = entries.map { SavedPlaylistTrack.fromMediaItem(it.item) }
        val selection = TrackSelection(tracks)
        val changesFiles = name != "remove_library_tracks"
        val paths = if (changesFiles) tracks.map(::trackFilePath) else emptyList()
        if (changesFiles) {
            val counts = snapshot.tracks.groupingBy { pathKey(it.item.path) }.eachCount()
            requireCall(tracks.all { counts[pathKey(it.path)] == 1 }, "多条曲目共用一个文件，不能作为独立音轨整理，请先核实 CUE 或重复入库。")
            requireCall(paths.all(SpwLibraryFolderBridge::isSupportedAudioFile), "只处理独立音频文件，不移动 CUE、目录或其他附属文件。")
        }
        val stamps = paths.map(files::stamp)
        val destinations = if (name == "organize_track_files") destinations(args, entries, paths) else emptyList()
        fun validate(): String? {
            if (!library.hasLibraryReadPermission()) return "曲库读取权限已变化，未执行。"
            library.ensureLoaded(forceRefresh = true)
            library.snapshot().validate(selection)?.let { return it }
            if (changesFiles) {
                val freshPaths = library.snapshot().tracks.groupingBy { pathKey(it.item.path) }.eachCount()
                if (tracks.any { freshPaths[pathKey(it.path)] != 1 }) return "音频文件现在被多条曲目引用，请重新核实。"
                if (destinations.any { pathKey(it.toString()) in freshPaths }) return "目标路径已被其他曲目占用，请重新预览。"
                val queue = host.readCurrentQueue() ?: return "无法核实播放队列，未执行文件操作。"
                val selectedPaths = tracks.map { pathKey(it.path) }.toSet()
                if (queue.items.any { pathKey(it.path) in selectedPaths })
                    return "所选文件仍在播放队列中，请先将它们移出队列再重新预览。"
                paths.forEachIndexed { index, path -> if (files.stamp(path) != stamps[index]) return "音频文件已变化，请重新生成预览。" }
                destinations.forEach { validateDestination(it) }
            }
            return null
        }
        val title = when (name) {
            "remove_library_tracks" -> "移出音乐库（保留文件）"
            "trash_track_files" -> "将音频文件移入回收站"
            else -> "移动或重命名音频文件"
        }
        val details = entries.mapIndexed { i, e ->
            "#${e.index} 《${e.item.title}》 · ${e.item.artist}\n${e.item.path}" +
                if (destinations.isNotEmpty()) "\n→ ${destinations[i]}" else ""
        }.joinToString("\n\n")
        val summary = "${tracks.size} 首。" + when (name) {
            "remove_library_tracks" -> "移除本地曲库索引和队列条目；原生歌单可能显示不可用项，收藏与听歌记录由 SPW 原生删除逻辑处理。音频保留，重新扫描可能再次入库。"
            "trash_track_files" -> "文件进入系统回收站后再移除曲库索引；不删除歌词、封面等附属文件。失败立即停止，不永久删除、不自动重试。"
            else -> "同盘整理，保留曲目 ID、收藏及歌单关联；不覆盖文件，不移动歌词、封面等附属文件。失败停止，已移动文件不自动回滚。"
        }
        val pending = PendingHostAction(toolName = name, title = title, summary = summary, argsJson = args.toString(), reviewDetails = details)
        validate()?.let { throw InvalidToolCall(it) }
        return PreparedToolCall(title, true, pending, ::validate) { status ->
            val results = mutableListOf<String>()
            var ok = true
            var unknown = false
            if (!changesFiles) {
                status("正在将 ${tracks.size} 首曲目移出音乐库…")
                // 原生接口支持批量事务；不要每首各触发两次全库读取和删除协程。
                val removed = host.removeLibraryTracks(tracks)
                ok = removed.isSuccess && removed.getOrThrow() == tracks.size
                unknown = !ok
                results += if (ok) "${tracks.size} 首曲目已移出音乐库，原文件保留。"
                    else "宿主未确认整批移除结果，请刷新曲库核实；不要重复执行整批。"
            } else for (i in tracks.indices) {
                status("正在处理 ${i + 1}/${tracks.size} 首…")
                var physicalDone = false
                var mutationStarted = false
                try {
                    check(library.hasLibraryReadPermission()) { "曲库读取权限已变化。" }
                    if (changesFiles) {
                        check(files.stamp(paths[i]) == stamps[i]) { "文件在执行前变化。" }
                        val queue = host.readCurrentQueue() ?: error("无法读取播放队列。")
                        check(queue.items.none { pathKey(it.path) == pathKey(tracks[i].path) }) { "文件已进入播放队列。" }
                        if (destinations.isNotEmpty()) {
                            validateDestination(destinations[i])
                            mutationStarted = true
                            files.move(paths[i], destinations[i])
                        } else {
                            mutationStarted = true
                            files.recycle(paths[i])
                        }
                        physicalDone = true
                    }
                    mutationStarted = true
                    if (destinations.isNotEmpty()) host.relocateLibraryTrack(tracks[i], destinations[i].toString()).getOrThrow()
                    else check(host.removeLibraryTracks(listOf(tracks[i])).getOrThrow() == 1) { "宿主未确认移除这首曲目。" }
                    results += "#${entries[i].index} 《${tracks[i].title}》：已完成" + if (physicalDone && destinations.isNotEmpty()) " → ${destinations[i]}" else ""
                } catch (error: Exception) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    AuraLog.warn("曲库整理中断（${error.javaClass.simpleName}）")
                    ok = false
                    unknown = mutationStarted
                    results += "#${entries[i].index} 《${tracks[i].title}》：" +
                        if (physicalDone) "文件已${if (destinations.isEmpty()) "移入回收站" else "移动到 ${destinations[i]}"}，曲库同步未确认。"
                        else if (mutationStarted) "结果待核实，请检查原路径及目标位置。" else "执行前检查未通过，本首未修改，请重新预览。"
                    results += "后续 ${tracks.size - i - 1} 首未执行；不要重复执行整批。"
                    break
                }
            }
            val refresh = runCatching { library.ensureLoaded(forceRefresh = true) }
            if (refresh.isFailure) { ok = false; results += "Aura 曲库缓存刷新失败，旧缓存保留，请刷新后核实。" }
            DirectToolResult(ok, results.joinToString("\n"), outcomeUnknown = unknown)
        }
    }

    private fun destinations(args: JSONObject, entries: List<TrackEntry>, paths: List<Path>): List<Path> {
        val array = args.optJSONArray("destination_paths")
        val destination = args.optString("destination_folder")
        requireCall((array != null) != destination.isNotBlank(), "提供 destination_paths 或 destination_folder 其中一种。")
        val targets = if (array != null) {
            requireCall(array.length() == entries.size, "destination_paths 必须与所选曲目逐一对应。")
            (0 until array.length()).map { Path.of(array.getString(it)).normalize() }
        } else {
            val folder = Path.of(destination).normalize()
            val template = args.optString("filename_template", "{original}")
            requireCall(template.isNotBlank() && !template.contains(Regex("[\\\\/:*?\"<>|]")), "文件名模板不能包含目录或非法字符。")
            val placeholder = Regex("\\{(original|title|artist|album|number)\\}")
            requireCall(!placeholder.replace(template, "").contains(Regex("[{}]")), "模板仅支持 {original}、{title}、{artist}、{album}、{number}。")
            entries.mapIndexed { i, e ->
                val values = mapOf("original" to paths[i].fileName.toString().substringBeforeLast('.'), "title" to e.item.title,
                    "artist" to e.item.artist, "album" to e.item.album, "number" to e.item.number.takeIf { it > 0 }?.toString()?.padStart(2, '0').orEmpty())
                val name = placeholder.replace(template) { safeName(values.getValue(it.groupValues[1])) }
                folder.resolve(name + "." + paths[i].fileName.toString().substringAfterLast('.'))
            }
        }
        requireCall(targets.map { pathKey(it.toString()) }.distinct().size == targets.size, "多首歌曲的目标路径冲突，请调整文件名。")
        targets.forEachIndexed { i, target ->
            requireCall(target.isAbsolute && target.fileName.toString().substringAfterLast('.').equals(paths[i].fileName.toString().substringAfterLast('.'), true), "目标必须是绝对路径，且保留音频扩展名。")
            requireCall(pathKey(target.toString()) != pathKey(paths[i].toString()), "目标路径与原路径相同，无需整理。")
            validateDestination(target)
        }
        return targets
    }

    private fun validateDestination(path: Path) {
        requireCall(path.isAbsolute && Files.isDirectory(path.parent) && path.parent.toRealPath() == path.parent.normalize(), "目标文件夹必须已存在，且不能经过符号链接或目录联接。")
        requireCall(Files.notExists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS), "目标已存在或无法确定其状态，未覆盖文件。")
        requireCall(safeName(path.fileName.toString()) == path.fileName.toString(), "目标文件名包含 Windows 不支持的字符或保留名称。")
    }

    private fun audit(scope: List<TrackEntry>, args: JSONObject, status: (String) -> Unit): DirectToolResult {
        val offset = args.optInt("offset", 0)
        val page = scope.drop(offset).take(args.optInt("limit", 200))
        val issues = JSONArray()
        val valid = mutableListOf<Triple<TrackEntry, Path, TrackFileStamp>>()
        page.forEach { e ->
            status("正在检查 #${e.index}…")
            try {
                val path = trackFilePath(SavedPlaylistTrack.fromMediaItem(e.item))
                valid += Triple(e, path, files.stamp(path))
                if (!e.item.readable) issues.put(JSONObject().put("track_index", e.index).put("kind", "host_unreadable").put("path", e.item.path))
            } catch (error: NoSuchFileException) {
                issues.put(JSONObject().put("track_index", e.index).put("kind", "missing").put("path", e.item.path))
            } catch (error: java.io.IOException) {
                issues.put(JSONObject().put("track_index", e.index).put("kind", "unreadable").put("path", e.item.path))
            } catch (error: IllegalArgumentException) {
                issues.put(JSONObject().put("track_index", e.index).put("kind", "unsupported").put("path", e.item.path))
            }
        }
        val duplicates = JSONArray()
        if (args.optBoolean("verify_hash", false)) {
            valid.groupBy { it.third.size }.values.filter { it.size > 1 }.forEach { group ->
                val hashed = group.mapNotNull { (e, path, stamp) ->
                    try {
                        val hash = files.hash(path)
                        if (files.stamp(path) != stamp) { issues.put(JSONObject().put("track_index", e.index).put("kind", "changed_during_hash")); null }
                        else e to hash
                    } catch (error: java.io.IOException) {
                        if (Thread.currentThread().isInterrupted) throw error
                        issues.put(JSONObject().put("track_index", e.index).put("kind", "hash_unavailable")); null
                    }
                }
                hashed.groupBy { it.second }.values.filter { it.size > 1 }.forEach { matches -> duplicates.put(JSONObject()
                    .put("evidence", "sha256_equal").put("sha256", matches.first().second)
                    .put("tracks", JSONArray(matches.map { trackJson(it.first) }))) }
            }
        } else {
            page.filter { it.item.title.isNotBlank() && it.item.artist.isNotBlank() }.groupBy {
                listOf(it.item.title.trim().lowercase(), it.item.artist.trim().lowercase(), it.item.album.trim().lowercase(), it.item.duration.toString())
            }.values.filter { it.size > 1 }.forEach { group -> duplicates.put(JSONObject().put("evidence", "metadata_candidate_only").put("tracks", JSONArray(group.map(::trackJson)))) }
        }
        return DirectToolResult(true, JSONObject().put("issues", issues).put("duplicate_groups", duplicates)
            .put("checked", page.size).put("next_offset", (offset + page.size).takeIf { it < scope.size } ?: JSONObject.NULL)
            .put("note", "仅展示本页候选，不执行清理。missing 表示读取时路径不存在；unreadable 不能认定已丢失。默认同名、歌手、专辑及时长相同只提示疑似重复；verify_hash=true 比较本页完整文件 SHA-256，不检测不同编码的相同音乐。跨页比较请用 track_indices 指定候选一起复核，不能因候选排名自动删除。") .toString(2))
    }

    private fun trackJson(e: TrackEntry) = JSONObject().put("track_index", e.index).put("title", e.item.title).put("artist", e.item.artist).put("path", e.item.path)
    companion object {
        fun selected(args: JSONObject, snapshot: LibrarySnapshot): List<TrackEntry> {
            val indices = args.optJSONArray("track_indices") ?: return emptyList()
            requireCall(indices.length() in 1..500, "track_indices 需要 1–500 个真实曲库编号。")
            val numbers = (0 until indices.length()).map { indices.getLong(it) }
            requireCall(numbers.all { it in 1..snapshot.tracks.size.toLong() } && numbers.distinct().size == numbers.size, "曲库编号无效或重复，请重新查询。")
            return snapshot.resolve(numbers.map(Long::toInt))
        }
        fun pathKey(path: String) = SpwLibraryFolderBridge.normalizeMatchKey(path)
        fun safeName(value: String): String {
            val clean = value.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trimEnd('.')
            return if (clean.isBlank() || clean.substringBefore('.').uppercase(Locale.ROOT).matches(Regex("CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9]"))) "_$clean" else clean
        }
        fun requireCall(condition: Boolean, message: String) { if (!condition) throw InvalidToolCall(message) }
    }
}
