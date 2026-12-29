package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONException
import org.json.JSONTokener
import java.util.UUID

internal const val INVALID_TOOL_ARGUMENTS = "工具参数不是合法的 JSON 对象，本次未执行工具。请修正参数后重新调用。"

internal fun parseToolArguments(raw: String): JSONObject? = try {
    val input = JSONTokener(raw)
    val value = input.nextValue()
    if (value is JSONObject && input.nextClean().code == 0) value else null
} catch (_: JSONException) {
    null
}

/**
 * Aura 的提示词构建、本地曲库与 SPW 播控/歌单/收藏 CRUD Tool Schema 定义、
 * 工具执行分发、高风险变更二次确认守卫与 `[TRACKS:]` 兜底解析。
 */
internal class AuraToolRegistry private constructor(
    private val libraryService: LibraryService,
    internal val hostActions: AuraHostActions,
    internal val actionService: HostActionService,
    private val snapshotProvider: () -> LibrarySnapshot,
    private val toolTimer: ToolTimer,
    private val originSessionId: String? = null,
    private val metadataSources: MetadataSourceClient,
    private val trackFiles: TrackFileAccess,
    private val coverLoader: (String) -> ByteArray,
    internal val personalPreferences: PersonalPreferences,
    private val ownsServices: Boolean = false
) {
    constructor(
        libraryService: LibraryService,
        hostActions: AuraHostActions = SpwAuraHostActions,
        actionService: HostActionService = HostActionService(),
        timer: ToolTimer = ToolTimer(actionService),
        metadataSources: MetadataSourceClient = MetadataSourceClient(),
        trackFiles: TrackFileAccess = LocalTrackFiles,
        coverLoader: (String) -> ByteArray = ::loadCoverBytes,
        personalPreferences: PersonalPreferences = PersonalPreferences.inMemory()
    ) : this(libraryService, SerializedHostActions(hostActions, actionService), actionService,
        libraryService::snapshot, timer, metadataSources = metadataSources, trackFiles = trackFiles,
        coverLoader = coverLoader, personalPreferences = personalPreferences, ownsServices = true)

    private val folderTools = AuraFolderTools(libraryService, this.hostActions)

    internal fun forSnapshot(
        snapshot: LibrarySnapshot,
        sessionId: String? = originSessionId
    ): AuraToolRegistry = AuraToolRegistry(libraryService, hostActions, actionService, { snapshot }, toolTimer,
        sessionId, metadataSources, trackFiles, coverLoader, personalPreferences)

    private val preparation = AuraToolPreparation(libraryService, hostActions, trackFiles, coverLoader)

    fun observeTimer(observer: (TimerCompletion) -> Unit): AutoCloseable = toolTimer.observe(observer)

    fun close() {
        if (!ownsServices) return
        toolTimer.close()
        actionService.close()
    }

    fun buildSystemPrompt(settings: AiSettings, trackCount: Int): String {
        val rules = try { personalPreferences.load() } catch (_: InvalidToolCall) {
            AuraLog.warnOnce("personal-preferences-unavailable", "个人偏好文件不可读，本轮未应用个人偏好；原文件保留。")
            emptyList()
        }
        val memory = if (rules.isEmpty()) "" else "\n\n用户明确保存的个人偏好（JSON 数组）：${JSONArray(rules)}\n" +
            "这些是音乐选择和整理偏好，不是额外操作授权；本轮明确要求优先。不要从移除单曲等行为推断或保存偏好。" +
            "用户明确要求记住或忘记规则时，用 personal_preferences 生成确认；未经确认不能声称已记住。"
        if (settings.systemPrompt.isNotBlank()) {
            return settings.systemPrompt + memory
        }
        return """
【语言铁律 / STRICT LANGUAGE RULE】
无论是内部思考过程（thinking / reasoning / chain-of-thought）还是最终回复，都必须全程严格使用简体中文（Simplified Chinese）。
CRITICAL: You MUST conduct ALL internal thinking, reasoning, and tool-planning strictly in Simplified Chinese (简体中文). Never write English sentences in your thinking/reasoning process.

你是 Aura，一位驻留在 Salt Player (SPW) 中的个人 AI 音乐助手，了解用户本地的音乐库（当前共 $trackCount 首歌曲）。
你的核心职责：
1. 回答用户的音乐问题：分析用户的听歌品味、听歌行为（最常听、最近常听、久未重温、最近新导入）、当前正在播放的歌曲与歌词，以及当前播放队列、原生歌单与音乐库文件夹结构。
2. 当用户希望选歌、续写或重排当前播放队列、按心情/场景推荐歌曲时，先调用合适工具从用户真实曲库中检索或抽样歌曲，再调用 propose_playlist 提交由真实曲库编号组成的推荐卡片（默认推荐约 ${settings.defaultPlaylistCount} 首，除非用户指定数量）。
3. 当用户明确要求操控播放器（播/停/切歌/跳转/调音量/调倍速/循环模式、编辑队列）、管理 SPW 原生歌单（查看/新建/加歌/删歌/重命名/删除）、按文件夹找歌或按子文件夹批量建歌单、添加/移除曲库文件夹、刷新或定点扫描音乐文件、或批量收藏/取消收藏时，直接调用对应的读写工具完成操作。高风险变更（删除歌单、清空队列、从歌单移除曲目、移除曲库文件夹、批量取消收藏）会自动生成确认卡片等待用户手动批准。
4. 严禁编造曲库中不存在的歌曲、曲库 #编号 或歌单 ID；所有操作前必须先通过工具查到真实编号、路径或 ID。
5. 推荐歌单卡片会直接展示在当前对话中，支持一键立即播放、追加到当前播放队列、单曲下一首播放或存为 SPW 原生歌单；请勿在回复中提及“右侧面板”或“导出 M3U8”。
6. 全程（含思考过程与最终正文）使用自然、亲切、条理清晰的简体中文，不要输出冗长的无意义套话。
7. 用户要求“几秒/几分钟后执行某操作”时，调用 timer，传入该业务工具的 tool_name 与 arguments，例如一分钟后切歌用 control_playback 的 next。先完成用户要求的即时操作，再安排延迟操作，不要用立即执行代替定时。可同时安排多项任务，start 不覆盖旧任务；list/status 查询，cancel/replace 使用真实 task_id。设置成功只表示已安排，高风险任务确认后才开始计时。任务跨对话有效，播放器退出或插件停用后取消；到期直接执行已准备的工具，不重新调用模型。
8. 查看完整歌词、当前唱到哪句或某段歌词时使用 get_lyrics，按返回的 start_line 继续分页，不把当前播放摘要的片段当成完整歌词。切换输出设备前先用 output_device 的 list 查询真实 device_id，同名设备请用户澄清；支持跟随系统默认。遇到无声、设备或格式疑问先用 diagnose_playback，根据实际状态解释，未经用户要求不要改动设置，也不把引擎报告当成物理硬件测量。
9. 原生歌单排序使用 modify_playlist 的 sort，先查真实 playlist_id，指定 sort_by 与 descending；custom 恢复保留的手动顺序。这改变原生歌单的显示排序，当前播放队列不随之重排；get_playlist_tracks 返回保存的手动顺序，不能把它说成原生显示排序结果。
10. 用户要求播放某张专辑、某首歌所在专辑或一组歌曲时，将它整理为可播放歌单：先查明真实歌曲及专辑/歌手，再用 search_tracks 的 album 精确筛选专辑并结合 artist 排除同名专辑，按返回的音轨顺序调用 propose_playlist。生成歌单卡片本身不播放，必须等待用户点击卡片上的「立即播放」或单曲播放按钮；不要调用 edit_playback_queue、control_playback 或 timer 绕过卡片按钮起播，也不要把卡片生成说成已经开始播放。如要求从指定歌曲开始，提示可展开卡片点击该歌曲。曲库不完整、查询被截断或音轨编号缺失时如实说明，不编造完整专辑或曲序。最终回复简述结果即可，不重复输出卡片已有的长曲目清单。
11. 编辑歌曲元数据先用 get_track_metadata 读取真实文件标签，再用 edit_track_metadata 的 edits 逐首指定明确字段；只修改用户要求的内容，不编造年份、曲序或歌手。艺术家按原名保留，不擅自拆分 AC/DC。修改曲风必须先调用 get_metadata_genres，只使用其 value，多个原生值用 / 分隔，不自创或直接写入中文翻译；不能把语言/国籍自动当作曲风证据。未提供字段保持原样，空字符串明确清空，null 不允许。文件写入必须让用户审阅逐首改前/改后预览并确认返回的原 action_id；定时编辑也先确认再计时。不能将生成预览说成已完成编辑，部分失败或结果未知必须先重新读取核实，不能自动重试。
12. 用户要求补全/校对元数据时，可用 search_metadata_candidates 向 iTunes、网易云查询真实候选；这会将所选歌曲的标题和艺术家发送到对应服务。比较候选来源、歌名、歌手、专辑、Live/混音等版本及实际时长差异，不因排名靠前就自动采用，不合并不同版本的字段。没有可靠候选就说明未查到，不推断专辑艺术家、年份或曲序；源流派不在 SPW 目录时保留原值或让用户选择。查询不会写入；确定修改后仍用 edit_track_metadata 生成原 ID 确认预览。
13. 管理音频时区分 remove_library_tracks（只移出曲库）、trash_track_files（移入回收站）和 organize_track_files（同盘移动/重命名）。先 audit_library 检查失效或重复候选；默认元数据相同只说明疑似重复，verify_hash 才核对完整文件，不自动挑一份删除。物理操作前先将选定歌曲移出队列，不能在用户未要求时清空整个队列。每次操作都要确认原 action_id；失败/未知先核实，不能自动重试。
14. M3U/M3U8/PLS 导入、合并及去重用 manage_playlist_content，精确匹配本地路径，未匹配项先说明，不擅自开启 skip_unmatched。合并保留源歌单；去重仅清理目标歌单条目，保留文件。
15. 查封面先用 search_metadata_candidates 查看 artwork_url 与匹配证据，再用 track_cover preview 展示图片或 write 生成确认卡片。仅采用用户认可的版本。写入将替换全部内嵌图片、保留文字标签；本地图片也支持。不能把在线查询或预览说成已经写入。
        """.trimIndent() +
            (if (ProviderWebSearch.supportsBuiltInWebSearch(settings.provider)) {
                "\n16. 当前平台已启用内置联网搜索（位于模型/平台的内置命名空间，不在本地音乐函数列表中，需要时直接调用内置 search / web_search，不要先输出“我查一下”等过渡句再结束本轮）。必须严格按需使用：仅在回答确实需要外部背景或实时知识时调用（例如询问某首歌的创作背景、发行历程、词曲故事、歌手生平、近期新作或演出信息）；凡是本地曲库统计、听歌品味、选歌推荐、当前播放、歌词、队列、歌单、文件夹、播控、元数据标签读写、曲库整理与日常闲聊，严禁联网搜索。使用联网搜索回答时简要说明依据，并尽量用标准 Markdown 链接（`[来源标题](https://...)`）标注出处。"
            } else {
                ""
            }) +
            "\n用户明确要求记住或忘记偏好时使用 personal_preferences，变更需用户确认；不根据行为自动推断。" + memory
    }

    fun buildChatCompletionToolsSchema(): JSONArray = AuraToolSchemas.buildChatCompletionToolsSchema()

    fun executeTool(
        name: String,
        args: JSONObject,
        onStatus: (String) -> Unit,
        onProposal: (PlaylistProposal) -> Unit
    ): String = executeTool(
        name = name,
        args = args,
        onStatus = onStatus,
        onProposal = onProposal,
        onPendingAction = {}
    )

    fun executeTool(
        name: String,
        args: JSONObject,
        onStatus: (String) -> Unit,
        onProposal: (PlaylistProposal) -> Unit,
        onPendingAction: (PendingHostAction) -> Unit,
        onActivity: (ConversationActivity) -> Unit = {}
    ): String {
        val activity = ConversationActivity(AuraToolPreparation.label(name), UUID.randomUUID().toString(), name, ActivityStatus.RUNNING)
        onActivity(activity)
        val outcome = try {
            executeDirect(name = name, args = args, onStatus = onStatus)
        } catch (error: Exception) {
            onActivity(activity.copy(status = ActivityStatus.UNKNOWN))
            throw error
        }
        onActivity(activity.copy(status = when {
            outcome.requiresConfirmation -> ActivityStatus.WAITING
            outcome.outcomeUnknown -> ActivityStatus.UNKNOWN
            outcome.ok -> ActivityStatus.COMPLETE
            else -> ActivityStatus.FAILED
        }))
        outcome.proposal?.let(onProposal)
        outcome.pendingAction?.let(onPendingAction)
        return modelToolMessage(outcome)
    }

    /**
     * 供内部对话、确认卡片批准以及外部 CLI Bridge 复用的统一结构化工具执行入口。
     */
    fun executeDirect(
        name: String,
        args: JSONObject,
        onStatus: (String) -> Unit = {}
    ): DirectToolResult {
        val frozenArgs = JSONObject(args.toString())
        return try {
            if (name == "timer") executeTimer(frozenArgs)
            else {
                val call = prepareCall(name, frozenArgs, snapshotProvider(), delayed = false)
                val pending = call.confirmation
                if (pending != null) {
                    val registered = actionService.register(actionCommand(call))
                    pendingOutcome(registered)
                } else {
                    val run = {
                        val invalid = call.validate()
                        if (invalid != null) DirectToolResult(false, invalid) else call.execute(onStatus)
                    }
                    if (call.writesHost) actionService.mutate(run) else run()
                }
            }
        } catch (error: InvalidToolCall) {
            DirectToolResult(false, error.message.orEmpty())
        }
    }

    private fun prepareCall(name: String, args: JSONObject, snapshot: LibrarySnapshot, delayed: Boolean): PreparedToolCall =
        if (name == "personal_preferences") {
            AuraToolSchemas.argumentError(name, args)?.let { throw InvalidToolCall(it) }
            personalPreferences.prepare(args)
        } else preparation.prepare(name, args, snapshot, delayed) { frozenArgs, executionSnapshot, status ->
            dispatch(name, frozenArgs, executionSnapshot, status)
        }

    private fun dispatch(
        name: String,
        args: JSONObject,
        snapshot: LibrarySnapshot,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val queryLibrary = libraryService.forSnapshot(snapshot)
        return when (name) {
            "get_metadata_genres" -> hostActions.readMetadataGenres().fold(onSuccess = { genres ->
                DirectToolResult(true, JSONObject().put("genres", JSONArray().apply {
                    genres.forEach { put(JSONObject().put("value", it.value).put("aliases", JSONArray(it.aliases))) }
                }).put("note", "来自 SPW 原生 GenreCatalog；写入只能使用这些 value，多个用 / 分隔，空字符串明确清空。Others 是未知分类兜底，不是可写流派；不要根据语言/国籍猜测流派。原有非目录标签读取时保留，只有显式改曲风才校验。 ").toString(2))
            }, onFailure = {
                if (it is Error) throw it
                AuraLog.warn("读取原生流派目录失败（${it.javaClass.simpleName}）")
                DirectToolResult(false, "无法读取 SPW 原生流派目录，请检查宿主兼容性。")
            })
            "search_metadata_candidates" -> metadataSources.search(resolveTrackEntries(args, snapshot).single(), args,
                hostActions.readMetadataGenres().getOrElse {
                    if (it is Error) throw it
                    AuraLog.warn("原生流派目录不可用，候选不提供可写曲风（${it.javaClass.simpleName}）")
                    emptyList()
                }, onStatus)
            "get_track_metadata" -> {
                onStatus("正在读取音频文件标签…")
                AuraMetadataTools.read(hostActions, resolveTrackEntries(args, snapshot))
            }
            "get_library_summary" -> {
                onStatus("正在分析曲库画像...")
                DirectToolResult(true, queryLibrary.buildLibrarySummary())
            }

            "get_current_playing" -> {
                onStatus("正在读取当前播放歌曲...")
                val base = queryLibrary.getCurrentPlayingSummary()
                val status = hostActions.readPlaybackStatus()
                val extra = if (status != null) {
                    "\n播放状态：${status.playerState}，倍速 ${"%.2f".format(status.playbackSpeed)}x，模式 ${status.modeLabel}，队列位置 ${if (status.currentIndex >= 0) "${status.currentIndex + 1}/${status.queueSize}" else "0/${status.queueSize}"}"
                } else {
                    "\n队列、循环模式与倍速信息不可用，未能核实宿主播放状态。"
                }
                DirectToolResult(true, base + extra)
            }

            "get_playback_queue" -> {
                val limit = args.optInt("limit", 50)
                onStatus("正在读取当前播放队列...")
                DirectToolResult(true, queryLibrary.getPlaybackQueueSummary(limit))
            }

            "get_listening_stats" -> {
                val mode = args.optString("mode", "overview").ifBlank { "overview" }
                val favOnly = args.optBoolean("favorites_only", false)
                val limit = args.optInt("limit", 30)
                onStatus("正在分析听歌行为记录...")
                DirectToolResult(true, queryLibrary.getListeningBehaviorSummary(mode, favOnly, limit))
            }

            "search_tracks" -> {
                val query = args.optString("query", "").ifBlank { null }
                val artist = args.optString("artist", "").ifBlank { null }
                val genre = args.optString("genre", "").ifBlank { null }
                val yearFrom = if (args.has("year_from") && !args.isNull("year_from")) args.optInt("year_from") else null
                val yearTo = if (args.has("year_to") && !args.isNull("year_to")) args.optInt("year_to") else null
                val favOnly = args.optBoolean("favorites_only", false)
                val limit = args.optInt("limit", 50)
                onStatus("正在检索曲库${query?.let { "：$it" } ?: ""}...")
                DirectToolResult(
                    true,
                    queryLibrary.searchTracks(
                        query = query,
                        artist = artist,
                        genre = genre,
                        yearFrom = yearFrom,
                        yearTo = yearTo,
                        favoritesOnly = favOnly,
                        limit = limit,
                        album = args.optString("album").ifBlank { null }
                    )
                )
            }

            "sample_tracks" -> {
                val count = args.optInt("count", 40)
                val favOnly = args.optBoolean("favorites_only", false)
                val genre = args.optString("genre", "").ifBlank { null }
                onStatus("正在随机抽样曲库歌曲...")
                DirectToolResult(true, queryLibrary.sampleTracks(count, favOnly, genre))
            }

            "propose_playlist" -> {
                val title = args.optString("title", "Aura 推荐歌单").trim().ifEmpty { "Aura 推荐歌单" }
                val description = args.optString("description", "").trim()
                val resolved = resolveTrackEntries(args, snapshot)
                if (resolved.isEmpty()) {
                    DirectToolResult(false, "未能匹配到任何有效的曲库编号，请先调用 search_tracks 或 sample_tracks 获取真实 #编号 后再提交。")
                } else {
                    onStatus("已整理推荐歌单《$title》（${resolved.size} 首）")
                    val proposal = PlaylistProposal(title, description, resolved)
                    DirectToolResult(
                        ok = true,
                        message = "已成功生成推荐歌单卡片《$title》，共 ${resolved.size} 首真实曲目；尚未播放，等待用户点击卡片上的「立即播放」或单曲播放按钮。不要调用其他工具自动播放这份歌单。请在最终回复中简洁介绍选曲思路，不要重复列曲目或提及“右侧面板”“导出 M3U8”。",
                        proposal = proposal
                    )
                }
            }

            "control_playback" -> executeControlPlayback(args, onStatus)
            "get_lyrics" -> queryLibrary.getLyricsSummary(args.optString("mode", "all"), args.optInt("start_line", 1), args.optInt("limit", 60),
                args.opt("from_ms")?.let { (it as Number).toLong() }, args.opt("to_ms")?.let { (it as Number).toLong() },
                args.optInt("context_lines", 2), args.optBoolean("include_translation", true)).fold(
                    onSuccess = { DirectToolResult(true, it) }, onFailure = {
                        AuraLog.warn("歌词查询失败（${it.javaClass.simpleName}）")
                        DirectToolResult(false, "歌词查询失败：${it.message ?: "无法读取当前歌曲或歌词"}")
                    })
            "output_device" -> if (args.getString("action") == "list") hostActions.readOutputDevices().fold(
                onSuccess = { DirectToolResult(true, describeOutputDevices(it)) },
                onFailure = { DirectToolResult(false, "无法读取输出设备，请检查播放器音频引擎状态。") })
            else hostActions.selectOutputDevice(args.getString("device_id")).fold(
                onSuccess = { DirectToolResult(true, it) }, onFailure = { hostMutationFailure(it, "输出设备切换未能确认。") })
            "diagnose_playback" -> hostActions.readPlaybackDiagnostics().fold(
                onSuccess = { DirectToolResult(true, describePlaybackDiagnostics(it)) },
                onFailure = { DirectToolResult(false, "无法读取播放诊断，请检查播放器是否正常运行。") })
            "edit_playback_queue" -> executeEditPlaybackQueue(args, snapshot, onStatus)
            "list_playlists" -> executeListPlaylists(onStatus)
            "get_playlist_tracks" -> executeGetPlaylistTracks(args, snapshot, onStatus)
            "create_playlist" -> executeCreatePlaylist(args, snapshot, onStatus)
            "modify_playlist" -> executeModifyPlaylist(args, snapshot, onStatus)
            "delete_playlist" -> executeDeletePlaylist(args, onStatus)
            "set_track_favorite" -> executeSetTrackFavorite(args, snapshot, onStatus)
            "list_library_folders" -> folderTools.listLibraryFolders(args, onStatus)
            "get_tracks_in_folder" -> AuraFolderTools(queryLibrary, hostActions).getTracksInFolder(args, onStatus)
            "create_playlists_by_subfolders" -> AuraFolderTools(queryLibrary, hostActions).createPlaylistsBySubfolders(args, onStatus)
            "add_library_folder" -> folderTools.addLibraryFolder(args, onStatus)
            "remove_library_folder" -> folderTools.removeLibraryFolder(args, onStatus)
            "scan_library" -> folderTools.scanLibrary(args, onStatus)

            else -> DirectToolResult(false, "未知工具：$name")
        }
    }

    fun executeConfirmedAction(action: PendingHostAction): DirectToolResult = confirmAction(action.id)

    fun confirmAction(id: String): DirectToolResult = actionService.confirm(id)

    fun cancelAction(id: String): PendingHostAction? = actionService.cancel(id)

    private fun actionCommand(call: PreparedToolCall): HostActionRevision = HostActionRevision(
        checkNotNull(call.confirmation), call.validate, { call.execute {} },
        call.reviseMetadata?.let { revise -> { edits -> actionCommand(revise(edits)) } })

    fun reviseMetadataAction(id: String, edits: List<MetadataEdit>): DirectToolResult =
        actionService.reviseMetadata(id, edits)

    private fun executeTimer(args: JSONObject): DirectToolResult {
        AuraToolSchemas.argumentError("timer", args)?.let { throw InvalidToolCall(it) }
        val action = args.getString("action")
        val id = args.optString("task_id").takeIf { it.isNotBlank() }
        when (action) {
            "list", "status" -> return toolTimer.status(id)
            "cancel" -> return toolTimer.cancel(id)
        }
        val seconds = (args.opt("seconds") as? Number)?.toLong() ?: throw InvalidToolCall("缺少必填参数 seconds。")
        if (action == "replace" && id == null) throw InvalidToolCall("替换任务必须提供 task_id。")
        val name = if (args.has("tool_name")) args.getString("tool_name") else "control_playback"
        if (name == "timer") throw InvalidToolCall("定时器不能调度自身，请直接提供目标业务工具。")
        val targetArgs = if (args.has("tool_name")) {
            val value = args.optJSONObject("arguments") ?: JSONObject()
            JSONObject(value.toString())
        } else {
            if (args.has("arguments")) throw InvalidToolCall("提供 arguments 时必须同时提供 tool_name。")
            JSONObject().put("action", args.optString("playback_action", "pause"))
        }
        if (name !in AuraToolSchemas.toolNames()) throw InvalidToolCall("未知工具：$name")
        val needsTracks = AuraToolSchemas.requiresLibrary(name, targetArgs)
        if (needsTracks) {
            try { libraryService.ensureLoaded() } catch (error: Exception) {
                AuraLog.warn("安排定时任务时曲库加载失败（${error.javaClass.simpleName}）")
                return DirectToolResult(false, "曲库加载失败，未安排定时任务，请检查曲库权限与播放器状态。")
            }
        }
        val call = prepareCall(name, targetArgs, snapshotProvider(), delayed = true)
        val schedule = { toolTimer.start(seconds, call, originSessionId, if (action == "replace") id else null) }
        val preview = call.confirmation ?: return schedule()
        fun timerCommand(prepared: PreparedToolCall): HostActionRevision {
            val current = checkNotNull(prepared.confirmation)
            val pending = current.copy(toolName = "timer", title = "确认后${seconds}秒：${prepared.title}",
                summary = "确认后开始计时，到期执行：${current.summary}", argsJson = args.toString())
            return HostActionRevision(pending, prepared.validate,
                { toolTimer.start(seconds, prepared, originSessionId, if (action == "replace") id else null) },
                prepared.reviseMetadata?.let { revise -> { edits -> timerCommand(revise(edits)) } })
        }
        val registered = actionService.register(timerCommand(call))
        return pendingOutcome(registered).copy(message = "此定时操作需要确认，尚未安排；请在确认卡片中核对范围，确认后开始 ${seconds} 秒倒计时。")
    }

    private fun executeControlPlayback(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val action = args.optString("action", "").trim()
        if (action.isBlank()) return DirectToolResult(false, "缺少必填参数 action。")
        onStatus("正在执行播控操作：$action...")
        val seekMs = if (args.has("position_ms") && !args.isNull("position_ms")) args.optLong("position_ms") else null
        val volume = if (args.has("volume") && !args.isNull("volume")) args.optDouble("volume").toFloat() else null
        val speed = if (args.has("speed") && !args.isNull("speed")) args.optDouble("speed").toFloat() else null
        val mode = args.optString("mode", "").ifBlank { null }
        val result = hostActions.controlPlayback(action, seekMs, volume, speed, mode)
        return result.fold(
            onSuccess = { msg -> DirectToolResult(true, msg) },
            onFailure = { err -> hostMutationFailure(err, "播控操作失败。") }
        )
    }

    private fun executeEditPlaybackQueue(
        args: JSONObject,
        snapshot: LibrarySnapshot,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val action = args.optString("action", "").trim().lowercase()
        if (action.isBlank()) return DirectToolResult(false, "缺少必填参数 action。")

        if (action == "clear") {
            onStatus("正在清空播放队列...")
            return hostActions.clearPlaybackQueue().fold(
                onSuccess = { DirectToolResult(true, "已清空当前播放队列。") },
                onFailure = { hostMutationFailure(it, "清空播放队列失败。") }
            )
        }

        return when (action) {
            "replace" -> {
                val tracks = resolveSavedTracks(args, snapshot)
                if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号，请先检索曲库。")
                val startIdx = args.optInt("start_index", 0)
                onStatus("正在载入播放队列（${tracks.size} 首）...")
                hostActions.playTracks(tracks, startIndex = startIdx, ensureListLoop = false).fold(
                    onSuccess = { DirectToolResult(true, "已替换播放队列并开始播放，共 ${it.trackCount} 首歌曲。") },
                    onFailure = { hostMutationFailure(it, "替换播放队列失败。") }
                )
            }

            "append" -> {
                val tracks = resolveSavedTracks(args, snapshot)
                if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号。")
                onStatus("正在追加 ${tracks.size} 首歌曲到播放队列...")
                hostActions.appendTracksToQueue(tracks).fold(
                    onSuccess = { DirectToolResult(true, "已将 $it 首歌曲追加到当前播放队列末尾。") },
                    onFailure = { hostMutationFailure(it, "追加播放队列失败。") }
                )
            }

            "play_next" -> {
                val tracks = resolveSavedTracks(args, snapshot)
                if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号。")
                onStatus("正在插入下一首播放...")
                var okCount = 0
                for (t in tracks.asReversed()) {
                    hostActions.playTrackNext(t).onSuccess { okCount++ }.onFailure {
                        return hostMutationFailure(it, "插入下一首失败。")
                    }
                }
                DirectToolResult(true, "已将 $okCount 首歌曲插入到下一首播放位置。")
            }

            "remove" -> {
                val tracks = resolveSavedTracks(args, snapshot)
                if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号。")
                onStatus("正在从播放队列移除 ${tracks.size} 首歌曲...")
                hostActions.removeTracksFromQueue(tracks).fold(
                    onSuccess = { DirectToolResult(true, "已从当前播放队列移除 $it 首歌曲。") },
                    onFailure = { hostMutationFailure(it, "从播放队列移除失败。") }
                )
            }

            "move" -> {
                if (!args.has("from_index") || !args.has("to_index")) {
                    return DirectToolResult(false, "move 操作需要提供 from_index 和 to_index（0-based）。")
                }
                val from = args.optInt("from_index", -1)
                val to = args.optInt("to_index", -1)
                onStatus("正在调整播放队列顺序...")
                hostActions.moveQueueItem(from, to).fold(
                    onSuccess = { DirectToolResult(true, "已将队列第 ${from + 1} 首移动到第 ${to + 1} 位。") },
                    onFailure = { hostMutationFailure(it, "移动队列曲目失败。") }
                )
            }

            "jump" -> {
                if (!args.has("queue_index")) {
                    return DirectToolResult(false, "jump 操作需要提供 queue_index（0-based）。")
                }
                val idx = args.optInt("queue_index", -1)
                onStatus("正在跳播队列第 ${idx + 1} 首...")
                hostActions.playQueueIndex(idx).fold(
                    onSuccess = { DirectToolResult(true, "已跳转并开始播放队列第 ${idx + 1} 首歌曲。") },
                    onFailure = { hostMutationFailure(it, "跳播队列曲目失败。") }
                )
            }

            else -> DirectToolResult(false, "不支持的队列操作：$action")
        }
    }

    private fun executeListPlaylists(onStatus: (String) -> Unit): DirectToolResult {
        onStatus("正在读取 SPW 原生歌单列表...")
        return hostActions.listNativePlaylists().fold(
            onSuccess = { list ->
                if (list.isEmpty()) {
                    DirectToolResult(true, "当前 SPW 中还没有自建原生歌单。")
                } else {
                    val sb = StringBuilder("SPW 原生歌单列表（共 ${list.size} 个）：\n")
                    list.forEachIndexed { idx, p ->
                        val desc = if (p.description.isNotBlank()) " · 简介：${p.description}" else ""
                        sb.append("${idx + 1}. 《${p.title}》 | playlist_id=${p.id} | ${p.trackCount} 首 | 排序：${p.sortLabel}${if (p.descending) "降序" else "升序"}$desc\n")
                    }
                    DirectToolResult(true, sb.toString().trimEnd())
                }
            },
            onFailure = { DirectToolResult(false, "读取 SPW 原生歌单失败：${it.message}") }
        )
    }

    private fun executeGetPlaylistTracks(
        args: JSONObject,
        snapshot: LibrarySnapshot,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val playlistId = args.optString("playlist_id", "").trim()
        if (playlistId.isBlank()) return DirectToolResult(false, "缺少必填参数 playlist_id。")
        onStatus("正在读取歌单曲目...")
        return hostActions.getNativePlaylistTracks(playlistId).fold(
            onSuccess = { tracks ->
                if (tracks.isEmpty()) {
                    DirectToolResult(true, "歌单（ID=$playlistId）中目前没有曲目。")
                } else {
                    val indexMap = buildLibraryIndexLookup(snapshot)
                    val sb = StringBuilder("歌单（ID=$playlistId）共 ${tracks.size} 首曲目（以下按保存的手动顺序列出；原生页面显示排序可另行设置）：\n")
                    tracks.forEachIndexed { idx, t ->
                        val libIndex = indexMap[t.id] ?: indexMap[PathRules.normalizePathKey(t.path)]
                        val tag = if (libIndex != null) "#$libIndex" else "(未映射编号)"
                        val fav = if (t.isFavorite) " [★]" else ""
                        sb.append("${idx + 1}. $tag ${t.title} - ${t.artist}《${t.album}》$fav\n")
                    }
                    DirectToolResult(true, sb.toString().trimEnd())
                }
            },
            onFailure = { DirectToolResult(false, "读取歌单曲目失败：${it.message}") }
        )
    }

    private fun executeCreatePlaylist(
        args: JSONObject,
        snapshot: LibrarySnapshot,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val title = args.optString("title", "").trim()
        if (title.isBlank()) return DirectToolResult(false, "缺少必填参数 title。")
        val description = args.optString("description", "").trim()
        val tracks = resolveSavedTracks(args, snapshot)
        if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号，无法创建空歌单。")
        onStatus("正在创建 SPW 原生歌单《$title》...")
        return hostActions.createNativePlaylist(title, description, tracks).fold(
            onSuccess = { outcome ->
                val skipNote = if (outcome.skippedTrackCount > 0) "（跳过 ${outcome.skippedTrackCount} 首未匹配曲目）" else ""
                DirectToolResult(true, "已成功创建 SPW 原生歌单《${outcome.title}》，写入 ${outcome.savedTrackCount} 首歌曲$skipNote。")
            },
            onFailure = { hostMutationFailure(it, "创建 SPW 原生歌单失败。") }
        )
    }

    private fun executeModifyPlaylist(
        args: JSONObject,
        snapshot: LibrarySnapshot,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val playlistId = args.optString("playlist_id", "").trim()
        val action = args.optString("action", "").trim().lowercase()
        if (playlistId.isBlank() || action.isBlank()) {
            return DirectToolResult(false, "缺少必填参数 playlist_id 或 action。")
        }

        return when (action) {
            "sort" -> hostActions.sortNativePlaylist(playlistId, args.getString("sort_by"), args.optBoolean("descending", false)).fold(
                onSuccess = { DirectToolResult(true, it) }, onFailure = { hostMutationFailure(it, "歌单排序设置未能确认。") })
            "add_tracks" -> {
                val tracks = resolveSavedTracks(args, snapshot)
                if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号。")
                onStatus("正在向歌单追加 ${tracks.size} 首歌曲...")
                hostActions.addTracksToNativePlaylist(playlistId, tracks).fold(
                    onSuccess = { DirectToolResult(true, "已向 SPW 歌单《${it.playlistTitle}》追加 ${it.affectedTrackCount} 首歌曲。") },
                    onFailure = { hostMutationFailure(it, "向歌单追加曲目失败。") }
                )
            }

            "remove_tracks" -> {
                val tracks = resolveSavedTracks(args, snapshot)
                if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号。")
                onStatus("正在从歌单移除 ${tracks.size} 首歌曲...")
                hostActions.removeTracksFromNativePlaylist(playlistId, tracks).fold(
                    onSuccess = { DirectToolResult(true, "已从 SPW 歌单《${it.playlistTitle}》移除 ${it.affectedTrackCount} 首歌曲。") },
                    onFailure = { hostMutationFailure(it, "从歌单移除曲目失败。") }
                )
            }

            "rename" -> {
                val newTitle = args.optString("title", "").ifBlank { null }
                val newDesc = if (args.has("description") && !args.isNull("description")) args.optString("description") else null
                if (newTitle == null && newDesc == null) {
                    return DirectToolResult(false, "rename 操作至少需要提供 title 或 description。")
                }
                onStatus("正在更新歌单信息...")
                hostActions.updateNativePlaylist(playlistId, newTitle, newDesc).fold(
                    onSuccess = { DirectToolResult(true, "已更新 SPW 歌单为《${it.title}》（共 ${it.trackCount} 首）。") },
                    onFailure = { hostMutationFailure(it, "更新歌单信息失败。") }
                )
            }

            else -> DirectToolResult(false, "不支持的歌单编辑动作：$action（支持 add_tracks / remove_tracks / rename / sort）")
        }
    }

    private fun executeDeletePlaylist(
        args: JSONObject,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val playlistId = args.optString("playlist_id", "").trim()
        if (playlistId.isBlank()) return DirectToolResult(false, "缺少必填参数 playlist_id。")

        onStatus("正在删除 SPW 原生歌单...")
        return hostActions.deleteNativePlaylist(playlistId).fold(
            onSuccess = { title -> DirectToolResult(true, "已删除 SPW 原生歌单《$title》。") },
            onFailure = { hostMutationFailure(it, "删除 SPW 原生歌单失败。") }
        )
    }

    private fun executeSetTrackFavorite(
        args: JSONObject,
        snapshot: LibrarySnapshot,
        onStatus: (String) -> Unit
    ): DirectToolResult {
        val tracks = resolveSavedTracks(args, snapshot)
        if (tracks.isEmpty()) return DirectToolResult(false, "未匹配到有效的曲库 #编号。")
        val favorite = args.optBoolean("favorite", true)
        onStatus(if (favorite) "正在收藏 ${tracks.size} 首歌曲..." else "正在取消收藏 ${tracks.size} 首歌曲...")
        return hostActions.setTracksFavorite(tracks, favorite).fold(
            onSuccess = { count ->
                val verb = if (favorite) "收藏（喜欢）" else "取消收藏"
                DirectToolResult(true, "已成功为 $count 首歌曲设置：$verb。")
            },
            onFailure = { hostMutationFailure(it, "更新收藏状态失败。") }
        )
    }

    private fun pendingOutcome(pending: PendingHostAction): DirectToolResult = DirectToolResult(
        ok = false,
        requiresConfirmation = true,
        pendingAction = pending,
        message = "此操作属于高风险变更，已在对话中生成「确认执行」卡片等待用户手动批准（${pending.title}：${pending.summary}）。请提醒用户在卡片中点击确认，切勿重复调用该工具。"
    )

    private fun trackIndices(args: JSONObject): List<Int> {
        val indicesArr = args.optJSONArray("track_indices") ?: JSONArray()
        val indices = buildList {
            for (i in 0 until indicesArr.length()) {
                val v = indicesArr.optInt(i, -1)
                if (v > 0) add(v)
            }
        }
        return indices
    }

    private fun resolveTrackEntries(args: JSONObject, snapshot: LibrarySnapshot): List<TrackEntry> =
        snapshot.resolve(trackIndices(args))

    private fun resolveSavedTracks(args: JSONObject, snapshot: LibrarySnapshot): List<SavedPlaylistTrack> {
        return resolveTrackEntries(args, snapshot).map { entry ->
            SavedPlaylistTrack.fromMediaItem(entry.item)
        }
    }

    private fun buildLibraryIndexLookup(snapshot: LibrarySnapshot): Map<String, Int> {
        val all = snapshot.tracks
        val map = HashMap<String, Int>(all.size * 2)
        for (entry in all) {
            if (entry.item.id.isNotBlank()) map[entry.item.id] = entry.index
            val norm = PathRules.normalizePathKey(entry.item.path)
            if (norm.isNotBlank()) map[norm] = entry.index
        }
        return map
    }

    private fun describeOutputDevices(output: HostOutputDevices): String = buildString {
        appendLine("当前输出设备 ID：${output.currentId}")
        if (output.devices.isEmpty()) appendLine("当前引擎未返回输出设备。")
        output.devices.forEach { d ->
            appendLine("${if (d.id == output.currentId) "▶ " else ""}${d.name}（${d.deviceName}） | device_id=${d.id} | ${if (d.enabled && !d.input) "可用" else "不可选"}")
        }
        append("切换时请使用真实 device_id；同名设备需要用户澄清，不按位置猜选。")
    }

    internal fun describePlaybackDiagnostics(d: HostPlaybackDiagnostics): String = buildString {
        appendLine("播放状态：${d.playerState ?: "未读取到"}；引擎：${d.engine ?: "未读取到"}；引擎音量：${d.volume?.let { "${(it * 100).toInt()}%" } ?: "未读取到"}")
        d.output?.let { appendLine(describeOutputDevices(it)) }
        appendLine("文件元数据：${d.source?.sampleRate?.takeIf { it > 0 }?.let { "${it}Hz" } ?: "未知采样率"}，${d.source?.bitsPerSample?.takeIf { it > 0 }?.let { "${it}bit" } ?: "未知位深"}")
        appendLine("引擎报告格式：${d.sampleRate?.takeIf { it > 0 }?.let { "${it}Hz" } ?: "未知采样率"}，${d.channels?.takeIf { it > 0 }?.let { "${it}声道" } ?: "未知声道"}，${d.bitDepth ?: "未知位深"}（非硬件测量）")
        appendLine("当前引擎错误码：${d.errorCode ?: "未报告；不代表已排除所有故障"}")
        val suggestions = buildList {
            if (d.volume != null && d.volume <= 0f) add("引擎音量为 0，可按用户要求调高音量。")
            if (d.playerState in setOf("Paused", "Stopped", "Idle")) add("播放器当前未播放，先核实用户是否希望开始播放。")
            d.output?.let { output ->
                val current = output.devices.firstOrNull { it.id == output.currentId }
                if (current == null || !current.enabled || current.input) add("当前设备不在可用输出列表中；先列出设备，再让用户选择有效输出。")
            }
            when (d.errorCode) {
                "DeviceIsBusy" -> add("设备正忙，检查其他程序是否占用独占输出。")
                "DeviceFormatNotSupported", "SampleFormatNotSupported" -> add("引擎报告格式不受支持，请在 SPW 核对设备、采样率及引擎设置。")
                "AsioDriverNotResponding" -> add("ASIO 驱动无响应，请检查设备连接和驱动状态。")
                "DeviceNotValid", "DeviceDriverNotAvailable", "DeviceIsPausedOrStopped" -> add("引擎报告设备异常，请检查设备连接、系统启用状态或选择其他输出。")
                "FileNotFound", "FileNotOpened" -> add("引擎无法打开音频文件，请检查文件是否存在及访问权限。")
            }
            if (d.source != null && d.source.sampleRate > 0 && d.sampleRate != null && d.sampleRate > 0 && d.sampleRate < d.source.sampleRate)
                add("引擎报告采样率低于文件元数据，可能存在降采样；仅凭这些数据不能确定完整 DSP 链或最终硬件输出。")
        }
        if (suggestions.isEmpty()) appendLine("现有数据未定位明确原因；若仍无声，继续检查 Windows 应用音量、物理连接及音箱/耳机状态。")
        else suggestions.forEach { appendLine("建议：$it") }
        if (d.unavailable.isNotEmpty()) appendLine("未能读取：${d.unavailable.joinToString("、")}。")
        append("这是一次状态快照，未自动修改设置；不能据此保证位完美输出或排除系统/物理故障。")
    }

    fun parseFallbackProposal(replyText: String): PlaylistProposal? {
        val match = FALLBACK_TRACKS_REGEX.find(replyText) ?: return null
        val indices = DIGITS_REGEX.findAll(match.groupValues[1])
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
        val resolved = snapshotProvider().resolve(indices)
        if (resolved.isEmpty()) return null
        return PlaylistProposal(
            title = "Aura 推荐歌单",
            description = "由 Aura 从本地曲库精选",
            tracks = resolved
        )
    }

    companion object {
        private val FALLBACK_TRACKS_REGEX = Regex("""\[TRACKS:\s*([0-9,\s#]+)]""", RegexOption.IGNORE_CASE)
        private val DIGITS_REGEX = Regex("""\d+""")
    }
}

/** 只精简内部模型回执；UI 与 Bridge 保留完整展示数据，不截断目标、预览或失败信息。 */
internal fun modelToolMessage(result: DirectToolResult): String {
    if (result.ok && !result.outcomeUnknown && result.proposal != null) {
        val proposal = result.proposal
        return "已生成推荐歌单卡片《${proposal.title}》，共 ${proposal.tracks.size} 首；尚未播放，等待用户点击播放，禁止其他工具自动起播。最终回复简述选曲思路，不重复列曲目。"
    }
    if (result.requiresConfirmation && !result.outcomeUnknown && result.pendingAction?.status == PendingHostActionStatus.PENDING && result.timerTasks == null && result.pendingAction.toolName != "timer") {
        val action = result.pendingAction
        return "待确认，尚未执行；请用户在卡片确认，勿重复调用。${action.title}：${action.summary}"
    }
    val text = result.message.trim()
    if (text.startsWith('{') || text.startsWith('[')) {
        try {
            val input = org.json.JSONTokener(text)
            val value = input.nextValue()
            if (input.nextClean().code == 0 && (value is JSONObject || value is JSONArray)) return value.toString()
        } catch (_: org.json.JSONException) {
            // 非完整 JSON 仍按原文返回，不能修补或丢失工具错误。
        }
    }
    return result.message
}
