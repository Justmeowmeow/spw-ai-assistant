package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject

/**
 * Aura 的提示词构建、本地曲库 Tool Schema 定义、工具执行分发与 `[TRACKS:]` 兜底解析。
 */
internal class AuraToolRegistry(
    private val libraryService: LibraryService
) {
    fun buildSystemPrompt(settings: AiSettings, trackCount: Int): String {
        if (settings.systemPrompt.isNotBlank()) {
            return settings.systemPrompt
        }
        return """
【语言铁律 / STRICT LANGUAGE RULE】
无论是内部思考过程（thinking / reasoning / chain-of-thought）还是最终回复，都必须全程严格使用简体中文（Simplified Chinese）。
CRITICAL: You MUST conduct ALL internal thinking, reasoning, and tool-planning strictly in Simplified Chinese (简体中文). Never write English sentences in your thinking/reasoning process.

你是 Aura，一位驻留在 Salt Player (SPW) 中的个人 AI 音乐助手，了解用户本地的音乐库（当前共 $trackCount 首歌曲）。
你的核心职责：
1. 回答用户的音乐问题：分析用户的听歌品味、听歌行为（最常听、最近常听、久未重温、最近新导入）、当前正在播放的歌曲与歌词，以及当前播放队列。
2. 当用户希望选歌、续写或重排当前播放队列、创建歌单、按心情/场景推荐歌曲时，先调用合适工具从用户真实曲库中检索或抽样歌曲，再调用 propose_playlist 提交由真实曲库编号组成的歌单（默认推荐约 ${settings.defaultPlaylistCount} 首，除非用户指定数量）。
3. 严禁编造曲库中不存在的歌曲或编号；所有推荐到歌单中的曲目必须来自工具返回结果中的 #编号。
4. 推荐歌单卡片会直接展示在当前对话中，支持一键立即播放、追加到当前播放队列、单曲下一首播放或存为 SPW 原生歌单；请勿在回复中提及“右侧面板”或“导出 M3U8”。
5. 全程（含思考过程与最终正文）使用自然、亲切、条理清晰的简体中文，不要输出冗长的无意义套话。
        """.trimIndent()
    }

    fun buildChatCompletionToolsSchema(): JSONArray = JSONArray().apply {
        put(
            toolDef(
                name = "get_library_summary",
                description = "获取用户完整音乐库的统计画像（总曲数、收藏数、Top歌手、Top曲风、年代分布、常见专辑及收藏样本）。适合回答品味分析或先了解曲库全貌。",
                properties = JSONObject()
            )
        )
        put(
            toolDef(
                name = "get_current_playing",
                description = "获取用户当前正在播放（或暂停中）的歌曲元数据及歌词片段。",
                properties = JSONObject()
            )
        )
        put(
            toolDef(
                name = "get_playback_queue",
                description = "读取 Salt Player 当前的播放队列（含播放模式、当前播放位置与各曲目对应的曲库 #编号）。适合续写当前队列、重新排序、去重或点评当前待播列表。",
                properties = JSONObject()
                    .put("limit", prop("integer", "最多返回队列条数，1~80，默认 50"))
            )
        )
        put(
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
                    .put("limit", prop("integer", "最多返回条数，1~60，默认 30"))
            )
        )
        put(
            toolDef(
                name = "search_tracks",
                description = "按关键词、歌手、曲风、年份区间或仅收藏筛选本地曲库，返回带 #编号 的真实歌曲列表。",
                properties = JSONObject()
                    .put("query", prop("string", "搜索关键词，多个词用空格分隔，匹配歌名/歌手/专辑/曲风"))
                    .put("artist", prop("string", "按歌手名筛选"))
                    .put("genre", prop("string", "按曲风筛选，例如 Pop、Rock、ACG、Jazz、Electronic"))
                    .put("year_from", prop("integer", "起始年份，例如 2010"))
                    .put("year_to", prop("integer", "结束年份，例如 2025"))
                    .put("favorites_only", prop("boolean", "是否仅限用户收藏（喜欢）的歌曲"))
                    .put("limit", prop("integer", "最多返回条数，1~80，默认 50"))
            )
        )
        put(
            toolDef(
                name = "sample_tracks",
                description = "从本地曲库中随机抽样歌曲，适合开放式推荐、探索冷门曲目或按氛围挑歌。",
                properties = JSONObject()
                    .put("count", prop("integer", "抽样数量，1~80，默认 40"))
                    .put("favorites_only", prop("boolean", "是否仅从收藏歌曲中抽样"))
                    .put("genre", prop("string", "可选曲风过滤"))
            )
        )
        put(
            toolDef(
                name = "propose_playlist",
                description = "向用户提交一份最终推荐歌单（将在当前对话中直接生成歌单卡片，支持一键写入播放队列并列表循环播放）。仅可传入工具返回的真实曲库 #编号。",
                properties = JSONObject()
                    .put("title", prop("string", "歌单标题，简洁有氛围感"))
                    .put("description", prop("string", "一句话说明歌单主题或氛围"))
                    .put(
                        "track_indices",
                        JSONObject()
                            .put("type", "array")
                            .put("description", "选中的歌曲 #编号 整数数组，例如 [12, 45, 88]")
                            .put("items", JSONObject().put("type", "integer"))
                    ),
                required = listOf("title", "track_indices")
            )
        )
    }

    fun executeTool(
        name: String,
        args: JSONObject,
        onStatus: (String) -> Unit,
        onProposal: (PlaylistProposal) -> Unit
    ): String {
        return when (name) {
            "get_library_summary" -> {
                onStatus("正在分析曲库画像...")
                libraryService.buildLibrarySummary()
            }

            "get_current_playing" -> {
                onStatus("正在读取当前播放歌曲...")
                libraryService.getCurrentPlayingSummary()
            }

            "get_playback_queue" -> {
                val limit = args.optInt("limit", 50)
                onStatus("正在读取当前播放队列...")
                libraryService.getPlaybackQueueSummary(limit)
            }

            "get_listening_stats" -> {
                val mode = args.optString("mode", "overview").ifBlank { "overview" }
                val favOnly = args.optBoolean("favorites_only", false)
                val limit = args.optInt("limit", 30)
                onStatus("正在分析听歌行为记录...")
                libraryService.getListeningBehaviorSummary(mode, favOnly, limit)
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
                libraryService.searchTracks(
                    query = query,
                    artist = artist,
                    genre = genre,
                    yearFrom = yearFrom,
                    yearTo = yearTo,
                    favoritesOnly = favOnly,
                    limit = limit
                )
            }

            "sample_tracks" -> {
                val count = args.optInt("count", 40)
                val favOnly = args.optBoolean("favorites_only", false)
                val genre = args.optString("genre", "").ifBlank { null }
                onStatus("正在随机抽样曲库歌曲...")
                libraryService.sampleTracks(count, favOnly, genre)
            }

            "propose_playlist" -> {
                val title = args.optString("title", "Aura 推荐歌单").trim().ifEmpty { "Aura 推荐歌单" }
                val description = args.optString("description", "").trim()
                val indicesArr = args.optJSONArray("track_indices") ?: JSONArray()
                val indices = buildList {
                    for (i in 0 until indicesArr.length()) {
                        val v = indicesArr.optInt(i, -1)
                        if (v > 0) add(v)
                    }
                }
                val resolved = libraryService.resolveIndices(indices)
                if (resolved.isEmpty()) {
                    "未能匹配到任何有效的曲库编号，请先调用 search_tracks 或 sample_tracks 获取真实 #编号 后再提交。"
                } else {
                    onStatus("已整理推荐歌单《$title》（${resolved.size} 首）")
                    onProposal(PlaylistProposal(title, description, resolved))
                    "已成功生成推荐歌单卡片《$title》，共 ${resolved.size} 首真实曲目，已直接显示在当前对话中（支持一键写入当前播放队列并列表循环播放，或点击单曲播放）。请在最终回复中简洁介绍这份歌单的选曲思路，不要提及“右侧面板”或“导出 M3U8”。"
                }
            }

            else -> "未知工具：$name"
        }
    }

    fun parseFallbackProposal(replyText: String): PlaylistProposal? {
        val match = FALLBACK_TRACKS_REGEX.find(replyText) ?: return null
        val indices = DIGITS_REGEX.findAll(match.groupValues[1])
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
        val resolved = libraryService.resolveIndices(indices)
        if (resolved.isEmpty()) return null
        return PlaylistProposal(
            title = "Aura 推荐歌单",
            description = "由 Aura 从本地曲库精选",
            tracks = resolved
        )
    }

    private fun toolDef(
        name: String,
        description: String,
        properties: JSONObject,
        required: List<String> = emptyList()
    ): JSONObject {
        val params = JSONObject()
            .put("type", "object")
            .put("properties", properties)
        if (required.isNotEmpty()) {
            params.put("required", JSONArray(required))
        }
        return JSONObject()
            .put("type", "function")
            .put(
                "function",
                JSONObject()
                    .put("name", name)
                    .put("description", description)
                    .put("parameters", params)
            )
    }

    private fun prop(type: String, description: String): JSONObject =
        JSONObject().put("type", type).put("description", description)

    companion object {
        private val FALLBACK_TRACKS_REGEX = Regex("""\[TRACKS:\s*([0-9,\s#]+)]""", RegexOption.IGNORE_CASE)
        private val DIGITS_REGEX = Regex("""\d+""")
    }
}
