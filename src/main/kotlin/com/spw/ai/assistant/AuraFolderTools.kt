package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject

/**
 * 音乐库文件夹浏览、按文件夹筛选曲目、按子文件夹批量建歌单、
 * 添加/移除曲库文件夹以及刷新/定点扫描工具集。
 */
internal class AuraFolderTools(
    private val libraryService: LibraryService,
    private val hostActions: AuraHostActions
) {
    fun listLibraryFolders(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        onStatus("正在读取音乐库文件夹结构...")
        val parentFilterRaw = args.optString("parent_path", "").trim()
        val maxDepth = args.optInt("max_depth", 3).coerceIn(1, 8)

        val hostFolders = hostActions.listHostFolders().onFailure {
            AuraLog.warn("读取音乐库根目录失败（${it.javaClass.simpleName}）")
        }.getOrNull()
        val allTracks = libraryService.ensureLoaded()

        // 按目录聚合直属曲目数与递归曲目数
        val directCounts = LinkedHashMap<String, Int>()
        val recursiveCounts = LinkedHashMap<String, Int>()
        val displayByKey = LinkedHashMap<String, String>()

        for (entry in allTracks) {
            val dirDisplay = SpwLibraryFolderBridge.parentDirOf(entry.item.path)
            if (dirDisplay.isBlank()) continue
            val dirKey = dirDisplay.lowercase()
            displayByKey.putIfAbsent(dirKey, dirDisplay)
            directCounts[dirKey] = (directCounts[dirKey] ?: 0) + 1

            var cur = dirDisplay
            while (cur.isNotBlank()) {
                val curKey = cur.lowercase()
                displayByKey.putIfAbsent(curKey, cur)
                recursiveCounts[curKey] = (recursiveCounts[curKey] ?: 0) + 1
                val slash = cur.lastIndexOf('/')
                if (slash <= 2) break // 保留到盘符下一级（如 D:/Music）
                cur = cur.substring(0, slash)
            }
        }

        val sb = StringBuilder()
        if (parentFilterRaw.isBlank()) {
            sb.append("【SPW 已配置的音乐库根文件夹】\n")
            if (hostFolders == null) {
                sb.append("根目录配置读取失败，数量未知；以下仅按曲库缓存中的文件路径归纳。\n")
            } else if (hostFolders.isEmpty()) {
                sb.append("未配置根目录（0 个）；以下按曲库实际文件路径归纳。\n")
            } else {
                sb.append("共 ${hostFolders.size} 个：\n")
                hostFolders.forEachIndexed { idx, f ->
                    val key = SpwLibraryFolderBridge.normalizeMatchKey(f.displayPath)
                    val total = recursiveCounts[key] ?: countTracksUnder(allTracks, key)
                    val activeTag = if (f.isActive) "启用" else "停用"
                    val alias = if (f.customName.isNotBlank()) "（${f.customName}）" else ""
                    sb.append("${idx + 1}. ${f.displayPath}$alias [$activeTag · 约 $total 首]\n")
                }
            }
            sb.append("\n")
        }

        val resolvedParent = if (parentFilterRaw.isNotBlank()) {
            resolveFolderKey(parentFilterRaw, displayByKey)
        } else {
            null
        }

        val candidateDirs = displayByKey.entries
            .filter { (key, _) ->
                if (resolvedParent == null) {
                    true
                } else {
                    if (key == resolvedParent) false
                    else if (!key.startsWith("$resolvedParent/")) false
                    else {
                        val rel = key.removePrefix("$resolvedParent/")
                        val depth = rel.count { it == '/' } + 1
                        depth <= maxDepth
                    }
                }
            }
            .sortedByDescending { (key, _) -> recursiveCounts[key] ?: 0 }
            .take(80)

        val header = if (resolvedParent != null) {
            val displayParent = displayByKey[resolvedParent] ?: SpwLibraryFolderBridge.toDisplayFsPath(parentFilterRaw)
            "【$displayParent 下的子文件夹】（深度 ≤ $maxDepth，共 ${candidateDirs.size} 个）：\n"
        } else {
            "【曲库实际目录分布】（按曲目数前 ${candidateDirs.size} 个）：\n"
        }
        sb.append(header)
        if (candidateDirs.isEmpty()) {
            sb.append("（未找到匹配的子文件夹）")
        } else {
            candidateDirs.forEachIndexed { idx, (key, disp) ->
                val direct = directCounts[key] ?: 0
                val total = recursiveCounts[key] ?: direct
                val leaf = disp.substringAfterLast('/')
                sb.append("${idx + 1}. $leaf | 路径: $disp | 直属 $direct 首 / 含子目录共 $total 首\n")
            }
        }
        return DirectToolResult(true, sb.toString().trimEnd())
    }

    fun getTracksInFolder(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val rawFolder = args.optString("folder_path", "").trim()
        if (rawFolder.isBlank()) return DirectToolResult(false, "缺少必填参数 folder_path。")
        val recursive = args.optBoolean("recursive", true)
        val limit = args.optInt("limit", 80).coerceIn(1, 200)

        onStatus("正在检索文件夹中的曲目...")
        val allTracks = libraryService.ensureLoaded()
        val dirDisplayMap = buildDirDisplayMap(allTracks)
        val targetKey = resolveFolderKey(rawFolder, dirDisplayMap)
        val targetDisplay = dirDisplayMap[targetKey] ?: SpwLibraryFolderBridge.toDisplayFsPath(rawFolder)

        val matched = allTracks.filter { entry ->
            val dirKey = SpwLibraryFolderBridge.parentDirOf(entry.item.path).lowercase()
            if (recursive) {
                dirKey == targetKey || dirKey.startsWith("$targetKey/")
            } else {
                dirKey == targetKey
            }
        }

        if (matched.isEmpty()) {
            return DirectToolResult(
                false,
                "未在文件夹「$targetDisplay」（recursive=$recursive）下找到已入库的歌曲。可先调用 list_library_folders 核对路径，或调用 scan_library 扫描该目录。"
            )
        }

        val sb = StringBuilder("文件夹「$targetDisplay」（${if (recursive) "含子目录" else "仅当前目录"}）共匹配 ${matched.size} 首歌曲")
        if (matched.size > limit) sb.append("（展示前 $limit 首）")
        sb.append("：\n")
        matched.take(limit).forEach { entry ->
            val t = entry.item
            val fav = if (t.isFavorite) " [★]" else ""
            val subDir = SpwLibraryFolderBridge.parentDirOf(t.path)
                .removePrefix(targetDisplay)
                .trimStart('/')
            val subNote = if (subDir.isNotBlank()) " [$subDir]" else ""
            sb.append("#${entry.index} ${t.title} - ${t.artist}《${t.album}》$subNote$fav\n")
        }
        return DirectToolResult(true, sb.toString().trimEnd())
    }

    fun createPlaylistsBySubfolders(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val rawParent = args.optString("parent_folder", "").trim()
        if (rawParent.isBlank()) return DirectToolResult(false, "缺少必填参数 parent_folder。")
        val titlePrefix = args.optString("title_prefix", "").trim()
        val recursivePerSubfolder = args.optBoolean("recursive_per_subfolder", true)
        val skipExisting = args.optBoolean("skip_existing", true)
        val dryRun = args.optBoolean("dry_run", false)

        onStatus("正在按子文件夹整理曲目...")
        val allTracks = libraryService.ensureLoaded()
        val dirDisplayMap = buildDirDisplayMap(allTracks)
        val parentKey = resolveFolderKey(rawParent, dirDisplayMap)
        val parentDisplay = dirDisplayMap[parentKey] ?: SpwLibraryFolderBridge.toDisplayFsPath(rawParent)

        val grouped = LinkedHashMap<String, MutableList<SavedPlaylistTrack>>()
        for (entry in allTracks) {
            val dirDisplay = SpwLibraryFolderBridge.parentDirOf(entry.item.path)
            val dirKey = dirDisplay.lowercase()
            if (!dirKey.startsWith("$parentKey/")) continue
            val relDisplay = dirDisplay.substring(parentKey.length + 1)
            val slashIdx = relDisplay.indexOf('/')
            if (!recursivePerSubfolder && slashIdx >= 0) continue
            val subName = if (slashIdx >= 0) relDisplay.substring(0, slashIdx) else relDisplay
            if (subName.isBlank()) continue
            grouped.getOrPut(subName) { mutableListOf() }.add(SavedPlaylistTrack.fromMediaItem(entry.item))
        }

        if (grouped.isEmpty()) {
            return DirectToolResult(
                false,
                "在「$parentDisplay」下未找到包含已入库歌曲的子文件夹。请先调用 list_library_folders 核对父目录路径，或调用 scan_library 扫描。"
            )
        }

        val existingTitles = if (skipExisting) {
            hostActions.listNativePlaylists().getOrElse {
                AuraLog.warn("批量建歌单前读取已有歌单失败（${it.javaClass.simpleName}）")
                return DirectToolResult(false, "无法核实已有歌单，未创建任何歌单。请恢复读取后重试，或明确设置 skip_existing=false。")
            }.map { it.title.trim().lowercase() }.toSet()
        } else {
            emptySet()
        }

        if (dryRun) {
            val sb = StringBuilder("【预览】将在「$parentDisplay」下按 ${grouped.size} 个子文件夹创建歌单：\n")
            grouped.entries.forEachIndexed { idx, (subName, tracks) ->
                val title = buildSubfolderTitle(titlePrefix, subName)
                val skipNote = if (title.lowercase() in existingTitles) "（已存在同名歌单，将跳过）" else ""
                sb.append("${idx + 1}. 《$title》（${tracks.size} 首）$skipNote\n")
            }
            return DirectToolResult(true, sb.toString().trimEnd())
        }

        val created = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val failed = mutableListOf<String>()

        for ((subName, tracks) in grouped) {
            val title = buildSubfolderTitle(titlePrefix, subName)
            if (skipExisting && title.lowercase() in existingTitles) {
                skipped.add("《$title》（已存在）")
                continue
            }
            onStatus("正在创建子文件夹歌单《$title》（${tracks.size} 首）...")
            val desc = "按文件夹自动生成：$parentDisplay/$subName"
            hostActions.createNativePlaylist(title, desc, tracks).fold(
                onSuccess = { out -> created.add("《${out.title}》（${out.savedTrackCount} 首）") },
                onFailure = { err -> failed.add(hostMutationFailure(err, "创建《$title》未能确认。").message) }
            )
        }

        val sb = StringBuilder("按子文件夹批量创建歌单完成（父目录：$parentDisplay）：\n")
        sb.append("- 成功创建：${created.size} 个")
        if (created.isNotEmpty()) sb.append("（${created.joinToString("、")}）")
        sb.append("\n")
        if (skipped.isNotEmpty()) sb.append("- 已跳过：${skipped.size} 个（${skipped.joinToString("、")}）\n")
        if (failed.isNotEmpty()) sb.append("- 结果未确认：${failed.size} 个（${failed.joinToString("；")}）\n")
        return DirectToolResult(failed.isEmpty(), sb.toString().trimEnd(), outcomeUnknown = failed.isNotEmpty())
    }

    fun addLibraryFolder(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val folderPath = args.optString("folder_path", "").trim()
        if (folderPath.isBlank()) return DirectToolResult(false, "缺少必填参数 folder_path。")
        val customName = args.optString("custom_name", "").trim()
        val scanNow = args.optBoolean("scan_immediately", true)

        onStatus("正在将文件夹加入 SPW 音乐库...")
        return hostActions.addLibraryFolder(folderPath, customName, scanNow).fold(
            onSuccess = { added ->
                val scanNote = if (scanNow) "并已触发音乐库扫描" else "（尚未触发扫描，可稍后调用 scan_library）"
                val cacheNote = if (scanNow) refreshCacheNote() else ""
                DirectToolResult(true, "已将文件夹「${added.displayPath}」加入 SPW 音乐库$scanNote。$cacheNote")
            },
            onFailure = { err ->
                hostMutationFailure(err, "添加音乐库文件夹未能完成。")
            }
        )
    }

    fun removeLibraryFolder(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val folderPath = args.optString("folder_path", "").trim()
        if (folderPath.isBlank()) return DirectToolResult(false, "缺少必填参数 folder_path。")
        val removeTracks = args.optBoolean("remove_tracks_from_library", true)

        onStatus("正在从 SPW 音乐库移除文件夹...")
        return hostActions.removeLibraryFolder(folderPath, removeTracks).fold(
            onSuccess = { removedPath ->
                DirectToolResult(true, "已从 SPW 音乐库移除文件夹「$removedPath」（本地音频文件未受影响）。${refreshCacheNote()}")
            },
            onFailure = { err ->
                hostMutationFailure(err, "移除音乐库文件夹未能完成。")
            }
        )
    }

    fun scanLibrary(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val mode = args.optString("mode", "refresh").trim().lowercase().ifBlank { "refresh" }
        return when (mode) {
            "refresh" -> {
                onStatus("正在刷新并增量扫描 SPW 音乐库...")
                hostActions.triggerLibraryScan(rebuild = false).fold(
                    onSuccess = { msg -> DirectToolResult(true, "$msg ${refreshCacheNote()}") },
                    onFailure = { err -> hostMutationFailure(err, "宿主增量扫描未能确认。") }
                )
            }

            "rebuild" -> {
                onStatus("正在触发 SPW 全量重建音乐库...")
                hostActions.triggerLibraryScan(rebuild = true).fold(
                    onSuccess = { msg -> DirectToolResult(true, msg) },
                    onFailure = { err -> hostMutationFailure(err, "触发全量重建未能确认。") }
                )
            }

            "paths" -> {
                val pathsArr = args.optJSONArray("paths") ?: JSONArray()
                val rawPaths = buildList {
                    for (i in 0 until pathsArr.length()) {
                        val s = pathsArr.optString(i, "").trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
                if (rawPaths.isEmpty()) {
                    return DirectToolResult(false, "mode=paths 时必须提供非空的 paths 文件或文件夹路径数组。")
                }
                val reread = args.optBoolean("reread_existing", false)
                onStatus("正在扫描指定路径中的音乐文件...")
                hostActions.scanSpecificPaths(rawPaths, rereadExisting = reread).fold(
                    onSuccess = { out ->
                        val verb = if (out.rereadMode) "重新读取元数据" else "扫描并更新入库"
                        DirectToolResult(
                            true,
                            "已完成指定路径$verb：共发现 ${out.audioFileCount} 个音频文件，处理 ${out.scannedTrackCount} 首曲目。${refreshCacheNote()}"
                        )
                    },
                    onFailure = { err ->
                        hostMutationFailure(err, "扫描指定路径未能确认。")
                    }
                )
            }

            else -> DirectToolResult(false, "不支持的扫描模式：$mode（支持 refresh / rebuild / paths）")
        }
    }

    private fun refreshCacheNote(): String = try {
        val tracks = libraryService.ensureLoaded(forceRefresh = true)
        "Aura 缓存已刷新，共 ${tracks.size} 首歌曲。"
    } catch (error: Exception) {
        if (error is InterruptedException || error.cause is InterruptedException) Thread.currentThread().interrupt()
        AuraLog.warn("宿主操作后刷新 Aura 缓存失败（${error.javaClass.simpleName}）")
        "宿主操作已成功，但 Aura 缓存刷新失败；保留此前缓存（${libraryService.getCachedCount()} 首，可能已过期），请稍后刷新。"
    }

    private fun buildSubfolderTitle(prefix: String, subName: String): String {
        val raw = if (prefix.isBlank()) subName else "$prefix$subName"
        return raw.trim().take(64).ifBlank { "未命名歌单" }
    }

    private fun buildDirDisplayMap(allTracks: List<TrackEntry>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        for (entry in allTracks) {
            var cur = SpwLibraryFolderBridge.parentDirOf(entry.item.path)
            while (cur.isNotBlank()) {
                val key = cur.lowercase()
                map.putIfAbsent(key, cur)
                val slash = cur.lastIndexOf('/')
                if (slash <= 2) break
                cur = cur.substring(0, slash)
            }
        }
        return map
    }

    private fun resolveFolderKey(rawInput: String, dirDisplayMap: Map<String, String>): String {
        val norm = SpwLibraryFolderBridge.normalizeMatchKey(rawInput)
        if (norm in dirDisplayMap) return norm
        // 支持用户只传目录名或后半段路径（例如 "周杰伦" 或 "华语/周杰伦"）
        val suffixMatch = dirDisplayMap.keys.firstOrNull { key ->
            key.endsWith("/$norm")
        }
        return suffixMatch ?: norm
    }

    private fun countTracksUnder(allTracks: List<TrackEntry>, folderKey: String): Int {
        return allTracks.count { entry ->
            val dirKey = SpwLibraryFolderBridge.parentDirOf(entry.item.path).lowercase()
            dirKey == folderKey || dirKey.startsWith("$folderKey/")
        }
    }
}
