package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject

internal object AuraToolSchemas {
    private fun buildDefinitions(): List<ToolDefinition> = buildList {
        add(
            toolDef(
                name = "get_library_summary",
                description = "获取用户完整音乐库的统计画像（总曲数、收藏数、Top歌手、Top曲风、年代分布、常见专辑及收藏样本）。适合回答品味分析或先了解曲库全貌。",
                properties = JSONObject(),
                label = "查询曲库概况", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "get_current_playing",
                description = "获取用户当前正在播放（或暂停中）的歌曲元数据、播放状态及歌词片段。",
                properties = JSONObject(),
                label = "查询当前播放", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "get_playback_queue",
                description = "读取 Salt Player 当前的播放队列（含播放模式、当前播放位置与各曲目对应的曲库 #编号）。适合续写当前队列、重新排序、去重或点评当前待播列表。",
                properties = JSONObject()
                    .put("limit", prop("integer", "最多返回队列条数，1~80，默认 50")),
                label = "查询播放队列", requiresLibrary = { true }, writesHost = { false })
        )
        add(toolDef("get_lyrics", "读取当前歌曲歌词，用于理解、翻译后半首或当前段落。all 分页读取（默认），current 读取正在唱的一句及上下文，range 读取与时间区间重叠的歌词。每页最多 120 行/12000 字符；start_line 是所选范围内从 1 开始的分页位置，按返回提示继续；返回的 # 是原歌词行号。没有时间数据不能猜当前句。",
            JSONObject().put("mode", enumProp("读取范围，默认 all", "all", "current", "range"))
                .put("start_line", prop("integer", "分页起始位置，默认 1").put("minimum", 1).put("maximum", Int.MAX_VALUE))
                .put("limit", prop("integer", "每页最多行数，默认 60").put("minimum", 1).put("maximum", 120))
                .put("from_ms", prop("integer", "range 必填，起始毫秒，包含").put("minimum", 0))
                .put("to_ms", prop("integer", "range 必填，结束毫秒，不包含").put("minimum", 1))
                .put("context_lines", prop("integer", "current 的上下文行数，默认 2").put("minimum", 0).put("maximum", 10))
                .put("include_translation", prop("boolean", "是否同时返回已有翻译，默认 true；不代表额外在线翻译服务")), label = "查询歌词", requiresLibrary = { false }, writesHost = { false }))
        add(toolDef("output_device", "查询或切换 SPW 输出设备。list 返回真实 device_id、名称、当前选择和可用性；select 必须使用刚查询到的唯一可用 device_id。同名设备或耳机指代不明时先澄清，不按列表位置猜选。切换后报告实际状态或尚待生效。",
            JSONObject().put("action", enumProp("设备操作", "list", "select"))
                .put("device_id", prop("string", "select 必填，来自 list 返回的真实 ID")), listOf("action"), label = "输出设备", requiresLibrary = { false }, writesHost = { it.optString("action") != "list" }))
        add(toolDef("diagnose_playback", "只读检查无声、输出设备和格式问题：返回实际播放状态、引擎模式/音量/错误码、设备可用性、文件元数据及引擎报告格式，附有依据的排查建议。读取不到的项目明确标注；不能证明 Windows 混音器、物理连线或完整 DSP/硬件输出，禁止据未知数据断言故障原因。不会自动切设备或改设置。", JSONObject(), label = "播放诊断", requiresLibrary = { false }, writesHost = { false }))
        add(
            toolDef(
                name = "get_listening_stats",
                description = "获取用户的真实听歌行为与入库统计（播放次数、最近播放时间、入库时间），支持查询最常听、最近听过、收藏但很久没听的宝藏歌、最近新导入曲目，返回带 #编号 的真实歌曲列表。",
                properties = JSONObject()
                    .put(
                        "mode",
                        prop(
                            "string",
                            "统计维度：overview（综合总览）、most_played（最常听）、recently_played（最近听过）、neglected（很久没听/播放很少）、forgotten_favorites（收藏但很久没听的宝藏歌）、recently_added（最近新导入）"
                        )
                    )
                    .put("favorites_only", prop("boolean", "是否仅限收藏（喜欢）的歌曲"))
                    .put("limit", prop("integer", "最多返回条数，1~60，默认 30")),
                label = "查询听歌统计", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "search_tracks",
                description = "按关键词、歌手、曲风、年份区间或仅收藏筛选本地曲库，返回带 #编号 的真实歌曲列表。",
                properties = JSONObject()
                    .put("query", prop("string", "搜索关键词，多个词用空格分隔，匹配歌名/歌手/专辑/曲风"))
                    .put("artist", prop("string", "按歌手名筛选"))
                    .put("album", prop("string", "精确专辑名（忽略大小写及首尾空白），可结合 artist 排除同名专辑；按音轨编号排序，缺失编号置后"))
                    .put("genre", prop("string", "按曲风筛选，例如 Pop、Rock、ACG、Jazz、Electronic"))
                    .put("year_from", prop("integer", "起始年份，例如 2010"))
                    .put("year_to", prop("integer", "结束年份，例如 2025"))
                    .put("favorites_only", prop("boolean", "是否仅限用户收藏（喜欢）的歌曲"))
                    .put("limit", prop("integer", "最多返回条数，1~80，默认 50")),
                label = "检索歌曲", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "sample_tracks",
                description = "从本地曲库中随机抽样歌曲，适合开放式推荐、探索冷门曲目或按氛围挑歌。",
                properties = JSONObject()
                    .put("count", prop("integer", "抽样数量，1~80，默认 40"))
                    .put("favorites_only", prop("boolean", "是否仅从收藏歌曲中抽样"))
                    .put("genre", prop("string", "可选曲风过滤")),
                label = "抽样歌曲", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "propose_playlist",
                description = "从真实曲库生成可操作的歌单卡片，适用于推荐、整张专辑或一组歌曲。只生成卡片，不启动播放或修改队列，等待用户点击卡片上的播放按钮。不要再调用其他工具替用户播放这份歌单。仅可使用工具返回的真实曲库 #编号，不创建原生歌单。",
                properties = JSONObject()
                    .put("title", prop("string", "歌单标题，简洁有氛围感"))
                    .put("description", prop("string", "一句话说明歌单主题或氛围"))
                    .put("track_indices", intArrayProp("按播放顺序排列的真实曲库 #编号 数组，例如 [12, 45, 88]；专辑按音轨顺序")),
                required = listOf("title", "track_indices"),
                label = "生成歌单卡片", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "control_playback",
                description = "控制 Salt Player 播放状态：播放、暂停、切换播停、下一首、上一首、停止、跳转进度、调音量、调倍速、切换播放循环模式。",
                properties = JSONObject()
                    .put("action", enumProp("动作", "play", "pause", "toggle", "next", "previous", "stop", "seek", "volume", "speed", "mode"))
                    .put("position_ms", prop("integer", "仅 action=seek 时必填，目标毫秒数").put("minimum", 0))
                    .put("volume", prop("number", "仅 action=volume 时必填，音量 0.0~1.0").put("minimum", 0).put("maximum", 1))
                    .put("speed", prop("number", "仅 action=speed 时必填，倍速 0.5~2.0").put("minimum", 0.5).put("maximum", 2))
                    .put("mode", enumProp("仅 action=mode 时必填：列表循环 / 随机 / 单曲循环 / 顺序播完停止", "circle", "random", "repeat_one", "circle_end")),
                required = listOf("action"),
                label = "播放控制", requiresLibrary = { false }, writesHost = { true })
        )
        add(
            toolDef(
                name = "timer",
                description = "延迟执行任一业务工具（timer 自身除外）。例如一分钟后切歌：action=start, seconds=60, tool_name=control_playback, arguments={action:next}。start 新增独立任务，互不覆盖；list/status 查看任务 ID、剩余时间和结果，cancel 按 task_id 取消，replace 按 task_id 替换。高风险操作先确认再安排；指定歌曲/队列目标在安排时绑定，查询在到期时读取。跨对话有效，退出播放器或停用插件取消；不重新唤醒 AI，不支持循环日程。",
                properties = JSONObject()
                    .put("action", enumProp("任务操作", "start", "replace", "list", "status", "cancel"))
                    .put("seconds", prop("integer", "action=start 时必填，1~86400 秒；一分钟为 60 秒")
                        .put("minimum", 1).put("maximum", 86400))
                    .put("tool_name", prop("string", "start/replace 的目标业务工具名，不可为 timer"))
                    .put("arguments", prop("object", "目标工具的原始参数对象，沿用该工具契约"))
                    .put("task_id", prop("string", "replace 必填；status/cancel 可选，多个任务时取消必须指定 ID"))
                    .put("playback_action", prop("string", "旧参数兼容：未提供 tool_name 时，默认为 pause，可选 stop")
                        .put("enum", JSONArray(listOf("pause", "stop")))),
                required = listOf("action"),
                label = "定时任务", requiresLibrary = { false }, writesHost = { false })
        )
        add(
            toolDef(
                name = "edit_playback_queue",
                description = "修改 Salt Player 当前播放队列：replace（替换并立即起播）、append（追加末尾）、play_next（插队下一首）、remove（移除指定曲目）、move（移动顺序）、jump（跳播队列第 N 首）、clear（清空队列，高风险需确认）。",
                properties = JSONObject()
                    .put("action", enumProp("队列操作", "replace", "append", "play_next", "remove", "move", "jump", "clear"))
                    .put("track_indices", intArrayProp("action 为 replace/append/play_next/remove 时使用的曲库 #编号 数组"))
                    .put("start_index", prop("integer", "action=replace 时起播索引（0-based，默认 0）"))
                    .put("from_index", prop("integer", "action=move 时的原队列索引（0-based）"))
                    .put("to_index", prop("integer", "action=move 时的目标队列索引（0-based）"))
                    .put("queue_index", prop("integer", "action=jump 时要跳播的队列索引（0-based）")),
                required = listOf("action"),
                label = "编辑播放队列", requiresLibrary = { false }, writesHost = { true })
        )
        add(
            toolDef(
                name = "list_playlists",
                description = "列出 Salt Player 中所有原生歌单（返回 playlist_id、标题、曲目数与简介）。编辑或删除歌单前必须先调用此工具获取真实 playlist_id。",
                properties = JSONObject(),
                label = "查询原生歌单", requiresLibrary = { false }, writesHost = { false })
        )
        add(
            toolDef(
                name = "get_playlist_tracks",
                description = "读取指定 Salt Player 原生歌单内的全部曲目（含曲库 #编号，便于后续增删或播放）。",
                properties = JSONObject()
                    .put("playlist_id", prop("string", "从 list_playlists 返回的真实歌单 ID")),
                required = listOf("playlist_id"),
                label = "查询歌单曲目", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "create_playlist",
                description = "直接在 Salt Player 中新建一个持久化原生歌单并写入指定曲库 #编号 曲目。",
                properties = JSONObject()
                    .put("title", prop("string", "歌单名称"))
                    .put("description", prop("string", "可选歌单简介"))
                    .put("track_indices", intArrayProp("要写入歌单的曲库 #编号 整数数组")),
                required = listOf("title", "track_indices"),
                label = "创建原生歌单", requiresLibrary = { true }, writesHost = { true })
        )
        add(
            toolDef(
                name = "modify_playlist",
                description = "修改已有 Salt Player 原生歌单：add_tracks（追加）、remove_tracks（移除，需确认）、rename（名称/简介）、sort（保存 SPW 原生显示排序，保留手动顺序；不重排当前播放队列）。",
                properties = JSONObject()
                    .put("playlist_id", prop("string", "真实歌单 ID"))
                    .put("action", enumProp("歌单操作", "add_tracks", "remove_tracks", "rename", "sort"))
                    .put("sort_by", enumProp("sort 必填，custom 恢复手动顺序，added_time 表示加入歌单时间", *NativePlaylistSort.entries.map { it.id }.toTypedArray()))
                    .put("descending", prop("boolean", "sort 是否降序，默认 false"))
                    .put("track_indices", intArrayProp("action 为 add_tracks / remove_tracks 时必填的曲库 #编号 数组"))
                    .put("title", prop("string", "action=rename 时的新歌单标题"))
                    .put("description", prop("string", "action=rename 时的新简介（可选）")),
                required = listOf("playlist_id", "action"),
                label = "编辑原生歌单", requiresLibrary = { it.optString("action") !in setOf("rename", "sort") }, writesHost = { true })
        )
        add(
            toolDef(
                name = "delete_playlist",
                description = "删除指定的 Salt Player 原生歌单（仅删除歌单记录，不删除本地音频文件；高风险操作需用户确认）。",
                properties = JSONObject()
                    .put("playlist_id", prop("string", "真实歌单 ID")),
                required = listOf("playlist_id"),
                label = "删除原生歌单", requiresLibrary = { false }, writesHost = { true })
        )
        add(
            toolDef(
                name = "set_track_favorite",
                description = "为指定曲库 #编号 的歌曲设置或取消收藏（喜欢/红心）。批量取消收藏 3 首及以上会触发确认提示。",
                properties = JSONObject()
                    .put("track_indices", intArrayProp("曲库 #编号 整数数组"))
                    .put("favorite", prop("boolean", "true 表示收藏（喜欢），false 表示取消收藏")),
                required = listOf("track_indices", "favorite"),
                label = "设置歌曲收藏", requiresLibrary = { true }, writesHost = { true })
        )
        add(
            toolDef(
                name = "list_library_folders",
                description = "列出 SPW 已加入的全部音乐库根文件夹以及曲库内各子文件夹结构与曲目数量。适合按文件夹/子文件夹整理歌单前先查看目录树。",
                properties = JSONObject()
                    .put("parent_path", prop("string", "可选父目录路径或目录名，只展示该目录下的子文件夹"))
                    .put("max_depth", prop("integer", "子目录展开深度，1~8，默认 3")),
                label = "查询曲库目录", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "get_tracks_in_folder",
                description = "列出指定文件夹（支持完整路径或子目录名）下的所有已入库歌曲及其真实曲库 #编号，适合「把 XXX 文件夹中的歌曲创建为歌单」或直接播放某目录。",
                properties = JSONObject()
                    .put("folder_path", prop("string", "文件夹路径（如 D:/Music/华语）或目录名"))
                    .put("recursive", prop("boolean", "是否包含子目录中的歌曲，默认 true；false 表示仅当前目录直属文件"))
                    .put("limit", prop("integer", "最多返回条数，1~200，默认 80")),
                required = listOf("folder_path"),
                label = "查询目录曲目", requiresLibrary = { true }, writesHost = { false })
        )
        add(
            toolDef(
                name = "create_playlists_by_subfolders",
                description = "一键按指定父目录下的各个直接子文件夹批量创建对应的 SPW 原生歌单（支持 dry_run 预览与 skip_existing 跳过同名歌单）。",
                properties = JSONObject()
                    .put("parent_folder", prop("string", "父文件夹路径或目录名，例如 D:/Music"))
                    .put("title_prefix", prop("string", "可选歌单名称前缀，默认空字符串（直接以子文件夹名命名）"))
                    .put("recursive_per_subfolder", prop("boolean", "每个子文件夹是否包含更深层子目录的歌曲，默认 true"))
                    .put("skip_existing", prop("boolean", "若已存在同名 SPW 歌单是否跳过，默认 true"))
                    .put("dry_run", prop("boolean", "true 仅预览将要创建的歌单列表与首数，不落盘；默认 false")),
                required = listOf("parent_folder"),
                label = "按子目录创建歌单", requiresLibrary = { true }, writesHost = { !it.optBoolean("dry_run", false) })
        )
        add(
            toolDef(
                name = "add_library_folder",
                description = "将指定的本机文件夹加入 SPW 音乐库根目录，并可选立即触发扫描入库。",
                properties = JSONObject()
                    .put("folder_path", prop("string", "本机存在的文件夹绝对路径，例如 D:/Music/NewAlbum"))
                    .put("custom_name", prop("string", "可选自定义显示名称"))
                    .put("scan_immediately", prop("boolean", "加入后是否立即触发 SPW 音乐库扫描，默认 true")),
                required = listOf("folder_path"),
                label = "添加曲库目录", requiresLibrary = { false }, writesHost = { true })
        )
        add(
            toolDef(
                name = "remove_library_folder",
                description = "从 SPW 音乐库移除指定的根文件夹（仅移除曲库配置与索引，绝不删除磁盘音频文件；高风险操作需用户确认）。",
                properties = JSONObject()
                    .put("folder_path", prop("string", "已加入音乐库的文件夹路径或 VRI"))
                    .put("remove_tracks_from_library", prop("boolean", "是否同时从 SPW 曲库移除该目录曲目索引，默认 true")),
                required = listOf("folder_path"),
                label = "移除曲库目录", requiresLibrary = { false }, writesHost = { true })
        )
        add(
            toolDef(
                name = "scan_library",
                description = "刷新或扫描 SPW 音乐库：mode=refresh（增量扫描所有已加入文件夹并刷新缓存）、mode=rebuild（全量重建音乐库）、mode=paths（仅扫描或强制重读指定的单个/多个音频文件或文件夹）。",
                properties = JSONObject()
                    .put("mode", enumProp("扫描模式：refresh（默认）/ rebuild / paths", "refresh", "rebuild", "paths"))
                    .put("paths", stringArrayProp("仅 mode=paths 时必填，要扫描的本机音频文件或文件夹绝对路径数组"))
                    .put("reread_existing", prop("boolean", "仅 mode=paths 时有效：true 强制重新读取已有曲目的标签元数据，false 常规扫描入库/更新")),
                label = "扫描曲库", requiresLibrary = { true }, writesHost = { true })
        )
        add(toolDef("get_track_metadata", "读取所选本地 FLAC、MP3、M4A/MP4、OGG Vorbis 音频文件的真实标签（不是曲库显示回退值），保留艺术家/曲风等多值。每次 1–20 首，先检索真实曲库编号；不支持远程和 CUE 虚拟音轨。MP3 保留总数并清空序号时，序号可能读作占位值 0，表示未设置。",
            JSONObject().put("track_indices", intArrayProp("当前曲库查询的 #编号，1–20 首")), listOf("track_indices"), label = "读取文件标签", requiresLibrary = { true }, writesHost = { false }))
        val metadataFields = JSONObject().apply {
            MetadataField.entries.forEach { field ->
                put(field.key, prop("string", field.label + when (field) {
                    MetadataField.ARTIST -> "，按原名保留；多个值推荐用 / 分隔，不擅自拆分含 / 的名字"
                    MetadataField.GENRE -> "，必须先查询 get_metadata_genres，只能使用其 value；多个原生流派用 / 分隔；禁止自创分类、中文翻译或根据语言/国籍猜测"
                    MetadataField.YEAR -> "，四位年份，如 2025"
                    MetadataField.TRACK_NUMBER, MetadataField.TRACK_TOTAL, MetadataField.DISC_NUMBER, MetadataField.DISC_TOTAL -> "，1–9999 的数字字符串，序号与总数分别填写"
                    else -> ""
                } + "；未提供不变，空字符串清空，禁止 null"))
            }
        }
        add(toolDef("edit_track_metadata", "编辑本地 FLAC、MP3、M4A/MP4、OGG Vorbis 文件标签，每次 1–20 首，每首可指定不同字段。先读取实际标签、核实用户意图，不编造缺失信息。返回逐首改前/改后预览，必须确认原 action_id 才写入；未提供字段及封面保留。支持指定字段清空，不提供全标签清除或封面写入。MP3 保留总数并清空序号会使用 0 占位。写后核实并刷新曲库，失败可能部分生效，禁止自动重试。",
            JSONObject().put("edits", prop("array", "每首歌一条编辑，曲库编号不得重复")
                .put("minItems", 1).put("maxItems", AuraMetadataTools.MAX_TRACKS)
                .put("items", JSONObject().put("type", "object").put("additionalProperties", false)
                    .put("required", JSONArray(listOf("track_index", "fields")))
                    .put("properties", JSONObject().put("track_index", prop("integer", "当前曲库查询中的 #编号").put("minimum", 1))
                        .put("fields", prop("object", "仅填写明确要改的字段").put("additionalProperties", false)
                            .put("minProperties", 1).put("properties", metadataFields))))), listOf("edits"), label = "编辑文件标签", requiresLibrary = { true }, writesHost = { true }))
        add(toolDef("get_metadata_genres", "查询 SPW 原生可写流派目录（value 与宿主别名）；修改 genre 前必须先查，只能从返回 value 中选择。未知流派不会自动改为 Pop 或 Others。", JSONObject(), label = "查询原生流派", requiresLibrary = { false }, writesHost = { false }))
        add(toolDef("search_metadata_candidates", "为一首真实曲库歌曲查询在线元数据候选，默认 iTunes 与网易云；将歌曲标题/艺术家发送给所选服务。不写文件，不自动采用首条候选。返回源、源内 ID、可用字段、版本/标题/歌手/专辑匹配证据与时长差异；缺失信息不猜测。核实后仅将用户要求的字段交给 edit_track_metadata 预览并确认。",
            JSONObject().put("track_indices", intArrayProp("当前曲库查询的 #编号，一次仅 1 首").put("minItems", 1).put("maxItems", 1))
                .put("sources", stringArrayProp("可选来源，默认全部：itunes、netease").put("minItems", 1).put("maxItems", MetadataSourceClient.sources.size)
                    .put("items", enumProp("来源", *MetadataSourceClient.sources.keys.toTypedArray())))
                .put("limit", prop("integer", "最多返回候选数，默认 5，上限 10").put("minimum", 1).put("maximum", 10)), listOf("track_indices"), label = "查询在线元数据", requiresLibrary = { true }, writesHost = { false }))
        add(toolDef("remove_library_tracks", "将选定歌曲移出音乐库，保留磁盘音频。支持单首和批量，最多 100 首；按 SPW 原生删除逻辑处理关联和队列，歌单可能保留不可用项，重新扫描可能再次入库。始终生成确认预览，不等于物理删除。",
            JSONObject().put("track_indices", intArrayProp("真实曲库编号，1–100 首").put("minItems", 1).put("maxItems", 100)), listOf("track_indices"), label = "移出音乐库", requiresLibrary = { true }, writesHost = { true }))
        add(toolDef("trash_track_files", "将选定独立音频文件移入系统回收站，成功后移出曲库；不永久删除，不处理附属歌词/封面，不自动重试。最多 100 首，必须先从当前播放队列移出。生成逐首路径确认，失败停止后续文件。",
            JSONObject().put("track_indices", intArrayProp("真实曲库编号，1–100 首").put("minItems", 1).put("maxItems", 100)), listOf("track_indices"), label = "移入回收站", requiresLibrary = { true }, writesHost = { true }))
        add(toolDef("audit_library", "只读查找失效和重复候选。默认比较标题、歌手、专辑及时长，不能证明重复；verify_hash=true 在同大小文件间计算完整 SHA-256。仅比较本页，不自动删除。检查路径缺失、权限不可读和不支持分别展示。可指定 track_indices 一起复核候选。",
            JSONObject().put("track_indices", intArrayProp("可选，限定真实曲库编号"))
                .put("verify_hash", prop("boolean", "是否核对完整文件 SHA-256，默认 false；大文件会耗时"))
                .put("offset", prop("integer", "检查范围内起始偏移，默认 0").put("minimum", 0).put("maximum", Int.MAX_VALUE))
                .put("limit", prop("integer", "本页检查条数，默认 200，上限 500").put("minimum", 1).put("maximum", 500)), label = "检查曲库", requiresLibrary = { true }, writesHost = { false }))
        add(toolDef("organize_track_files", "同盘移动、重命名或批量整理音频，保留 ID、收藏与歌单关联；最多 100 首，不覆盖目标，不处理附属文件。目标目录需预先存在。二选一：destination_paths 逐首绝对路径，或 destination_folder 加 filename_template 模板（不含扩展名/目录）；默认 {original}，支持 {title}/{artist}/{album}/{number}。先移出播放队列，再审阅确认逐首路径。",
            JSONObject().put("track_indices", intArrayProp("真实曲库编号，按目标路径顺序").put("minItems", 1).put("maxItems", 100))
                .put("destination_paths", stringArrayProp("与选定曲目一一对应的完整目标文件路径，保留扩展名"))
                .put("destination_folder", prop("string", "已存在的绝对目标目录"))
                .put("filename_template", prop("string", "文件名模板，不含扩展名，默认 {original}")), listOf("track_indices"), label = "整理音频路径", requiresLibrary = { true }, writesHost = { true }))
        add(toolDef("manage_playlist_content", "本地歌单导入、原生歌单合并或去重，变更前确认。import 精确匹配 M3U/M3U8/PLS 中的本地路径；merge 按源歌单顺序追加并去重；deduplicate 默认按相同路径保留第一首，verify_hash=true 按完整文件哈希去重。只改歌单，不改文件或源歌单。保留手动曲序，当前队列不变。",
            JSONObject().put("action", enumProp("内容操作", "import", "merge", "deduplicate"))
                .put("playlist_id", prop("string", "已存在目标歌单的真实 ID；省略则用 title 新建"))
                .put("title", prop("string", "新歌单标题，新建时必填"))
                .put("description", prop("string", "新歌单简介"))
                .put("source_path", prop("string", "import 必填，本地歌单文件的绝对路径"))
                .put("encoding", enumProp("导入字符集，默认 UTF-8", "UTF-8", "GB18030"))
                .put("source_playlist_ids", stringArrayProp("merge 必填，真实源歌单 ID，最多 20 张"))
                .put("skip_unmatched", prop("boolean", "import 是否明确跳过未匹配路径，默认 false，先审阅未匹配列表"))
                .put("verify_hash", prop("boolean", "deduplicate 是否按完整文件哈希去重，默认 false")), listOf("action"), label = "导入合并或去重歌单", requiresLibrary = { true }, writesHost = { true }))
        add(toolDef("track_cover", "预览或写入歌曲内嵌封面，一次 1–20 首。先用 search_metadata_candidates 查询 artwork_url 与版本证据；image_source 支持该来源的 HTTPS 图片或本地绝对路径。仅 JPEG/PNG，最大 10 MiB/4096 边长。preview 只展示；write 用同一份冻结图片生成确认，替换全部原内嵌图片、保留文字标签，执行后重读核实。",
            JSONObject().put("action", enumProp("封面操作", "preview", "write"))
                .put("track_indices", intArrayProp("真实曲库编号，1–20 首").put("minItems", 1).put("maxItems", 20))
                .put("image_source", prop("string", "查询返回的 artwork_url 或用户提供的本地图片绝对路径")), listOf("action", "track_indices", "image_source"), label = "预览或写入封面", requiresLibrary = { true }, writesHost = { it.optString("action") == "write" }))
        add(toolDef("personal_preferences", "查看或变更用户明确保存的个人音乐偏好。list 读取；remember 添加用户明确要求记住的规则；forget 必须使用 list 返回的完整原文。变更只生成确认预览，用户确认后跨会话、跨模型预设生效。不要从移除歌曲或听歌记录自行推断永久偏好，不保存凭据。",
            JSONObject().put("action", enumProp("操作", "list", "remember", "forget"))
                .put("rule", prop("string", "remember/forget 必填，每次一条完整规则，最多 500 字")),
            listOf("action"), label = "个人偏好", requiresLibrary = { false }, writesHost = { false }))

    }

    private data class ToolDefinition(
        val name: String, val label: String, val schema: JSONObject,
        val requiresLibrary: (JSONObject) -> Boolean, val writesHost: (JSONObject) -> Boolean
    )

    private val definitions: Map<String, ToolDefinition> by lazy {
        buildDefinitions().also { tools -> check(tools.map { it.name }.distinct().size == tools.size) }
            .associateBy { it.name }
    }

    fun buildChatCompletionToolsSchema(): JSONArray = JSONArray(definitions.values.map { JSONObject(it.schema.toString()) })
    fun playlistCompletionSchema(): JSONArray = JSONArray().put(JSONObject(definitions.getValue("propose_playlist").schema.toString()))
    fun toolNames(): Set<String> = definitions.keys
    fun label(name: String): String = definitions[name]?.label ?: "调用工具"
    fun requiresLibrary(name: String, args: JSONObject = JSONObject()): Boolean =
        args.has("track_indices") || definitions[name]?.requiresLibrary?.invoke(args) == true
    fun writesHost(name: String, args: JSONObject): Boolean = definitions.getValue(name).writesHost(args)

    /** 仅实现本项目 schema 实际使用的类型、必填、枚举和数值范围，不引入另一套校验框架。 */
    fun argumentError(name: String, args: JSONObject): String? {
        val schema = definitions[name]?.schema?.getJSONObject("function")?.getJSONObject("parameters") ?: return "未知工具：$name"
        val required = schema.optJSONArray("required")
        if (required != null) for (i in 0 until required.length()) {
            val key = required.getString(i)
            if (!args.has(key) || args.isNull(key)) return "缺少必填参数 $key。"
        }
        val properties = schema.getJSONObject("properties")
        for (key in args.keySet()) {
            val field = properties.optJSONObject(key) ?: continue
            val value = args.get(key)
            val type = field.getString("type")
            if (!matchesType(value, type)) return "$key 必须是 $type 类型。"
            if (value is String && field.getString("type") == "string" && value.isBlank() && required != null &&
                (0 until required.length()).any { required.getString(it) == key }) return "$key 不能为空。"
            val choices = field.optJSONArray("enum")
            if (choices != null && (0 until choices.length()).none { choices.get(it) == value }) return "$key 的取值不受支持。"
            if (value is Number) {
                val number = value.toDouble()
                if ((field.has("minimum") && number < field.getDouble("minimum")) ||
                    (field.has("maximum") && number > field.getDouble("maximum"))) return "$key 超出允许范围。"
            }
            if (value is JSONArray) {
                if ((field.has("minItems") && value.length() < field.getInt("minItems")) ||
                    (field.has("maxItems") && value.length() > field.getInt("maxItems"))) return "$key 的条数超出允许范围。"
                val itemType = field.getJSONObject("items").getString("type")
                if ((0 until value.length()).any { !matchesType(value.get(it), itemType) }) return "$key 包含错误类型的数组元素。"
            }
        }
        return null
    }

    private fun matchesType(value: Any, type: String): Boolean = when (type) {
        "string" -> value is String
        "boolean" -> value is Boolean
        "object" -> value is JSONObject
        "array" -> value is JSONArray
        "integer" -> value is Number && value.toDouble().isFinite() && value.toDouble() % 1.0 == 0.0 &&
            value.toDouble() >= Long.MIN_VALUE.toDouble() && value.toDouble() < Long.MAX_VALUE.toDouble()
        "number" -> value is Number && value.toDouble().isFinite()
        else -> error("未实现的工具参数类型：$type")
    }

    private fun enumProp(description: String, vararg values: String): JSONObject =
        prop("string", description).put("enum", JSONArray(values.toList()))

    private fun toolDef(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String> = emptyList(),
        label: String,
        requiresLibrary: (JSONObject) -> Boolean,
        writesHost: (JSONObject) -> Boolean
    ): ToolDefinition {
        val params = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            params.put("required", JSONArray(required))
        }
        val schema = JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put("parameters", params)
            )
        return ToolDefinition(name, label, schema, requiresLibrary, writesHost)
    }

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)

    private fun intArrayProp(description: String): JSONObject =
        JSONObject()
            .put("type", "array")
            .put("description", description)
            .put("items", JSONObject().put("type", "integer"))

    private fun stringArrayProp(description: String): JSONObject =
        JSONObject()
            .put("type", "array")
            .put("description", description)
            .put("items", JSONObject().put("type", "string"))

}
