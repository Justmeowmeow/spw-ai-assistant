package com.spw.ai.assistant

import org.json.JSONObject

/** 即时和延迟执行共用已校验的命令；不持有某次模型请求的回调。 */
internal class PreparedToolCall(
    val title: String,
    val writesHost: Boolean,
    val confirmation: PendingHostAction?,
    val validate: () -> String?,
    val reviseMetadata: ((List<MetadataEdit>) -> PreparedToolCall)?,
    val execute: ((String) -> Unit) -> DirectToolResult
) {
    constructor(title: String, writesHost: Boolean, confirmation: PendingHostAction?, validate: () -> String?,
                execute: ((String) -> Unit) -> DirectToolResult) : this(title, writesHost, confirmation, validate, null, execute)
}

internal class InvalidToolCall(message: String) : IllegalArgumentException(message)

internal class AuraToolPreparation(
    private val library: LibraryService,
    private val host: AuraHostActions,
    private val trackFiles: TrackFileAccess = LocalTrackFiles,
    private val coverLoader: (String) -> ByteArray = ::loadCoverBytes
) {
    fun prepare(
        name: String,
        args: JSONObject,
        snapshot: LibrarySnapshot,
        delayed: Boolean,
        dispatch: (JSONObject, LibrarySnapshot, (String) -> Unit) -> DirectToolResult
    ): PreparedToolCall {
        args.opt("action")?.let { if (it is String) args.put("action", it.trim().lowercase()) }
        if (name == "propose_playlist" && !args.has("title")) args.put("title", "Aura 推荐歌单")
        if (name == "set_track_favorite" && !args.has("favorite")) args.put("favorite", true)
        AuraToolSchemas.argumentError(name, args)?.let { throw InvalidToolCall(it) }
        try {
            if (name in setOf("audit_library", "remove_library_tracks", "trash_track_files", "organize_track_files"))
                return AuraLibraryMaintenance(library, host, trackFiles).prepare(name, args, snapshot)
            if (name == "manage_playlist_content") return AuraPlaylistTransfer(library, host, trackFiles).prepare(args, snapshot)
            if (name == "track_cover") return AuraCoverTools(library, host, coverLoader).prepare(args, snapshot)
        } catch (error: InvalidToolCall) {
            throw error
        } catch (error: java.io.IOException) {
            AuraLog.warn("维护预览读取失败（${error.javaClass.simpleName}）")
            fail("无法读取操作所需文件或图片，请检查路径、权限与来源；未执行变更。")
        } catch (error: IllegalArgumentException) {
            fail("路径或文件格式不受支持，请检查参数；未执行变更。")
        }
        val action = args.optString("action").trim().lowercase()
        val metadataEdits = if (name == "edit_track_metadata") AuraMetadataTools.parseEdits(args) else null
        val indices = metadataEdits?.let { org.json.JSONArray(it.map { edit -> edit.index }) } ?: args.optJSONArray("track_indices")
        if (name == "get_track_metadata" && indices!!.length() !in 1..AuraMetadataTools.MAX_TRACKS)
            fail("每次读取需要 1–${AuraMetadataTools.MAX_TRACKS} 首歌曲，请分批查询。")
        if (name == "search_metadata_candidates" && indices!!.length() != 1)
            fail("一次查询一首歌曲的在线元数据，请提供一个 track_indices 编号。")
        if (name == "search_metadata_candidates") MetadataSourceClient.validateSources(args)
        val selected = if (indices != null) {
            val values = (0 until indices.length()).map {
                val value = indices.getLong(it)
                if (value !in 1..Int.MAX_VALUE.toLong()) fail("包含无效的曲库编号，请基于当前查询结果重新选择。")
                value.toInt()
            }
            if (values.any { it !in 1..snapshot.tracks.size }) fail("包含无效的曲库编号，请基于当前查询结果重新选择。")
            if (values.isEmpty()) fail("请选择至少一首真实曲库歌曲。")
            snapshot.select(values)
        } else TrackSelection(emptyList())
        if (metadataEdits != null) {
            val fileCounts = snapshot.tracks.groupingBy { PathRules.normalizeMatchKey(it.item.path) }.eachCount()
            if (selected.tracks.any { fileCounts[PathRules.normalizeMatchKey(it.path)] != 1 })
                fail("多条曲目指向同一个音频文件，请先核实 CUE 或重复入库，不能按独立音轨写入。")
        }
        fun need(field: String) { if (!args.has(field) || args.isNull(field)) fail("缺少必填参数 $field。") }
        when (name) {
            "control_playback" -> when (action) {
                "seek" -> need("position_ms")
                "volume" -> need("volume")
                "speed" -> need("speed")
                "mode" -> need("mode")
            }
            "edit_playback_queue" -> when (action) {
                "replace", "append", "play_next", "remove" -> {
                    need("track_indices")
                    if (action == "replace" && args.has("start_index") && args.getLong("start_index") !in 0 until selected.tracks.size.toLong())
                        fail("start_index 超出所选歌曲范围。")
                }
                "move" -> { need("from_index"); need("to_index") }
                "jump" -> need("queue_index")
            }
            "modify_playlist" -> when (action) {
                "add_tracks", "remove_tracks" -> need("track_indices")
                "rename" -> if (args.optString("title").isBlank() && !args.has("description")) fail("至少需要提供新标题或简介。")
                "sort" -> need("sort_by")
            }
            "output_device" -> if (action == "select") need("device_id")
            "get_lyrics" -> if (args.optString("mode", "all") == "range") {
                need("from_ms"); need("to_ms")
                if (args.getLong("from_ms") >= args.getLong("to_ms")) fail("to_ms 必须大于 from_ms。")
            }
            "scan_library" -> if (args.optString("mode", "refresh") == "paths") {
                val paths = args.optJSONArray("paths")
                if (paths == null || paths.length() == 0 || (0 until paths.length()).any { paths.getString(it).isBlank() })
                    fail("mode=paths 时必须提供非空的 paths 路径数组。")
            }
        }

        val checks = mutableListOf<() -> String?>()
        val metadataPlan = metadataEdits?.let { AuraMetadataTools.prepare(host, snapshot, it) }
        metadataPlan?.let { checks.add(it::validate) }
        if (name == "output_device" && action == "select") {
            val id = args.getString("device_id")
            fun available(): Boolean = host.readOutputDevices().getOrElse { fail("无法读取输出设备，请稍后重新查询。") }
                .devices.count { it.id == id && it.enabled && !it.input } == 1
            if (!available()) fail("指定的输出设备不存在、不可用或不是唯一目标，请先 list 查询。")
            checks.add { if (available()) null else "输出设备已不可用，未执行切换，请重新查询。" }
        }
        val bindsQueue = name == "edit_playback_queue" && action in setOf("clear", "jump", "move")
        val queue = if (bindsQueue || (name == "control_playback" && action == "seek")) {
            host.readCurrentQueue() ?: fail("无法读取当前队列，未执行或安排操作。")
        } else null
        if (bindsQueue) {
            val identities = queue!!.items.map { it.id to it.path }
            for (field in listOf("from_index", "to_index", "queue_index")) {
                if (args.has(field) && args.getLong(field) !in 0 until identities.size.toLong()) fail("$field 超出当前队列范围。")
            }
            checks.add {
                if (host.readCurrentQueue()?.items?.map { it.id to it.path } != identities) "播放队列已变化，原操作目标已失效。" else null
            }
        } else if (queue != null) {
            val track = queue.items.getOrNull(queue.currentIndex) ?: fail("当前没有可跳转进度的歌曲。")
            checks.add {
                val current = host.readCurrentQueue()?.let { it.items.getOrNull(it.currentIndex) }
                if (current?.id != track.id || current.path != track.path) "当前歌曲已变化，原进度跳转已失效。" else null
            }
        }

        val playlistId = args.optString("playlist_id")
        val playlist = if (delayed && name in setOf("delete_playlist", "modify_playlist")) {
            host.listNativePlaylists().getOrElse { fail("无法核实原生歌单，未执行或安排操作。") }
                .firstOrNull { it.id == playlistId } ?: fail("指定的原生歌单不存在。")
        } else null
        if (playlist != null) checks.add {
            val current = host.listNativePlaylists().getOrThrow().firstOrNull { it.id == playlistId }
            if (current == null) "原生歌单已不存在，任务已失效。" else null
        }
        if (delayed && (name == "delete_playlist" || (name == "modify_playlist" && action == "remove_tracks"))) {
            val members = host.getNativePlaylistTracks(playlistId).getOrElse { fail("无法核实歌单曲目，未安排任务。") }.map { it.id to it.path }
            val targets = selected.tracks.map { it.id to it.path }
            if (name == "modify_playlist" && !members.containsAll(targets)) fail("所选歌曲不全在目标歌单中，未安排移除任务。")
            checks.add {
                val current = host.getNativePlaylistTracks(playlistId).getOrThrow().map { it.id to it.path }
                if ((name == "delete_playlist" && current != members) || (name == "modify_playlist" && !current.containsAll(targets)))
                    "歌单内容已变化，原定时变更已失效。" else null
            }
        }
        if (delayed && name == "remove_library_folder") {
            val folders = host.listHostFolders().getOrElse { fail("无法核实曲库目录，未安排任务。") }
            val key = PathRules.normalizeMatchKey(args.getString("folder_path"))
            val folder = folders.singleOrNull {
                PathRules.normalizeMatchKey(it.displayPath) == key ||
                    PathRules.normalizeMatchKey(it.vri) == key
            } ?: fail("找不到唯一匹配的已配置曲库目录。")
            checks.add { if (host.listHostFolders().getOrThrow().none { it.vri == folder.vri &&
                PathRules.normalizeMatchKey(it.displayPath) == key }) "曲库目录目标已变化，任务已失效。" else null }
        }

        var boundSelection = selected
        if (name == "create_playlists_by_subfolders") {
            val raw = PathRules.normalizeMatchKey(args.getString("parent_folder"))
            val dirs = snapshot.tracks.map { PathRules.parentDirOf(it.item.path) }
            val parents = dirs.flatMap { dir -> generateSequence(dir) { it.substringBeforeLast('/', "").takeIf { p -> p.length > 2 } }.toList() }
                .distinctBy { it.lowercase() }.filter { it.lowercase() == raw || it.lowercase().endsWith("/$raw") }
            val parent = parents.singleOrNull() ?: fail("父目录不存在或名称不唯一，请提供完整路径。")
            args.put("parent_folder", parent)
            val recursive = args.optBoolean("recursive_per_subfolder", true)
            boundSelection = snapshot.select(snapshot.tracks.filter {
                val dir = PathRules.parentDirOf(it.item.path)
                dir.startsWith("$parent/", ignoreCase = true) &&
                    (recursive || !dir.substring(parent.length + 1).contains('/'))
            }.map { it.index })
            if (boundSelection.tracks.isEmpty()) fail("父目录下没有可用于建歌单的子目录歌曲。")
        }

        val samples = boundSelection.tracks.take(3).joinToString("、") { "《${it.title}》" }
        val risk = when {
            metadataPlan != null -> "编辑 ${selected.tracks.size} 首歌曲的文件标签" to metadataPlan.summary
            name == "edit_playback_queue" && action == "clear" -> "清空当前播放队列" to "清空当前队列（${queue!!.items.size} 首），不删除音频文件。"
            name == "delete_playlist" -> "删除 SPW 原生歌单" to "删除${playlist?.let { "《${it.title}》（${it.trackCount} 首）" } ?: "歌单 $playlistId"}，不删除音频文件。"
            name == "modify_playlist" && action == "remove_tracks" -> "从歌单移除 ${selected.tracks.size} 首歌曲" to "从歌单 $playlistId 移除 $samples，仅移出歌单。"
            name == "set_track_favorite" && !args.getBoolean("favorite") && selected.tracks.size >= 3 ->
                "批量取消收藏 ${selected.tracks.size} 首歌曲" to "取消收藏 $samples 等 ${selected.tracks.size} 首歌曲。"
            name == "remove_library_folder" -> "从音乐库移除文件夹" to "移除目录「${args.getString("folder_path")}」，移除曲目索引=${args.optBoolean("remove_tracks_from_library", true)}；不删除音频文件。"
            else -> null
        }
        val confirmation = risk?.let {
            val summary = if (name == "delete_playlist" && playlist == null) {
                val found = host.listNativePlaylists().getOrNull()?.firstOrNull { entry -> entry.id == playlistId }
                found?.let { entry -> "删除《${entry.title}》（${entry.trackCount} 首），不删除音频文件。" } ?: it.second
            } else it.second
            PendingHostAction(toolName = name, title = it.first, summary = summary, argsJson = args.toString(),
                metadataPreview = metadataPlan?.preview.orEmpty())
        }
        val writesHost = AuraToolSchemas.writesHost(name, args)
        val title = risk?.first ?: AuraToolSchemas.label(name) + when {
            samples.isNotBlank() -> "：$samples${if (boundSelection.tracks.size > 3) "等 ${boundSelection.tracks.size} 首" else ""}"
            action.isNotBlank() -> "：" + ACTION_LABELS.getOrDefault(action, action)
            else -> ""
        }
        return PreparedToolCall(title, writesHost, confirmation, validate = {
            if (boundSelection.tracks.isNotEmpty()) {
                if (!library.hasLibraryReadPermission()) return@PreparedToolCall "曲库读取权限已变化，操作已失效。"
                if (delayed) library.ensureLoaded(forceRefresh = true)
                library.snapshot().validate(boundSelection)?.let { return@PreparedToolCall it }
            }
            checks.firstNotNullOfOrNull { it() }
        }, execute = { status ->
            val executionSnapshot = if (!delayed || boundSelection.tracks.isNotEmpty()) snapshot else {
                if (delayed && requiresLibrary(name, args)) library.ensureLoaded(forceRefresh = true)
                library.snapshot()
            }
            metadataPlan?.execute(library, status) ?: dispatch(args, executionSnapshot, status)
        }, reviseMetadata = metadataEdits?.let { original -> { requested ->
            val allowed = original.associate { it.index to it.fields.keys }
            if (requested.any { edit -> allowed[edit.index]?.containsAll(edit.fields.keys) != true })
                fail("只能修改本次预览已有歌曲和字段；新增修改请重新生成预览。")
            val revised = JSONObject().put("edits", org.json.JSONArray(requested.map { edit ->
                JSONObject().put("track_index", edit.index).put("fields", JSONObject(edit.fields.mapKeys { it.key.key }))
            }))
            prepare(name, revised, snapshot, delayed, dispatch)
        } })
    }

    private fun fail(message: String): Nothing = throw InvalidToolCall(message)

    companion object {
        fun label(name: String): String = AuraToolSchemas.label(name)
        fun requiresLibrary(name: String, args: JSONObject? = null): Boolean =
            AuraToolSchemas.requiresLibrary(name, args ?: JSONObject())
        private val ACTION_LABELS = mapOf("play" to "播放", "pause" to "暂停", "stop" to "停止", "next" to "下一首",
            "previous" to "上一首", "toggle" to "切换播停", "seek" to "跳转进度", "volume" to "调整音量", "speed" to "调整倍速",
            "mode" to "切换模式", "replace" to "替换起播", "append" to "追加", "play_next" to "插队", "remove" to "移除",
            "move" to "移动", "jump" to "跳播", "rename" to "修改名称或简介", "sort" to "设置歌单排序", "list" to "查询", "select" to "切换",
            "add_tracks" to "添加歌曲", "remove_tracks" to "移除歌曲")
    }
}
