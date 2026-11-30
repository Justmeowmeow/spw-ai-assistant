package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class PlaylistProposal(
    val title: String,
    val description: String,
    val tracks: List<TrackEntry>
)

data class ChatReply(
    val text: String,
    val proposal: PlaylistProposal?
)

class OpenAiClient(
    private val libraryService: LibraryService
) {
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(20))
        .build()

    private val conversationHistory = mutableListOf<JSONObject>()

    fun clearHistory() {
        conversationHistory.clear()
    }

    fun sendMessage(
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit
    ): ChatReply {
        if (settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key（点击顶部“API 设置”或在 SPW 插件设置页配置）。")
        }

        // 确保曲库在对话前至少加载一次，便于工具调用与编号映射
        onStatus("正在读取本地曲库...")
        val allTracks = libraryService.ensureLoaded()
        val systemPrompt = buildSystemPrompt(settings, allTracks.size)

        val userObj = JSONObject()
            .put("role", "user")
            .put("content", userMessage)

        val workingMessages = mutableListOf<JSONObject>()
        workingMessages.add(JSONObject().put("role", "system").put("content", systemPrompt))
        workingMessages.addAll(conversationHistory)
        workingMessages.add(userObj)

        var latestProposal: PlaylistProposal? = null

        return try {
            val finalReply = runToolLoop(
                workingMessages = workingMessages,
                settings = settings,
                onStatus = onStatus,
                onProposal = { latestProposal = it }
            )
            // 如果模型没调用 propose_playlist，尝试从回复文本中兜底解析 [TRACKS: 1, 2, 3]
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(finalReply)
            }
            conversationHistory.add(userObj)
            conversationHistory.add(JSONObject().put("role", "assistant").put("content", finalReply))
            trimHistory()
            ChatReply(finalReply, latestProposal)
        } catch (e: ToolUnsupportedException) {
            onStatus("当前模型不支持 Tool Calling，自动切换为兼容模式...")
            val fallbackReply = runFallbackMode(userMessage, settings, onStatus)
            val proposal = parseFallbackProposal(fallbackReply)
            conversationHistory.add(userObj)
            conversationHistory.add(JSONObject().put("role", "assistant").put("content", fallbackReply))
            trimHistory()
            ChatReply(fallbackReply, proposal)
        }
    }

    private fun runToolLoop(
        workingMessages: MutableList<JSONObject>,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onProposal: (PlaylistProposal) -> Unit
    ): String {
        val tools = buildToolsSchema()
        val maxRounds = 6

        for (round in 1..maxRounds) {
            onStatus(if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val body = JSONObject()
                .put("model", settings.model)
                .put("messages", JSONArray(workingMessages))
                .put("tools", tools)
                .put("tool_choice", "auto")

            val responseJson = postChatCompletion(settings, body, allowToolFallback = true)
            val choice = responseJson.getJSONArray("choices").getJSONObject(0)
            val message = choice.getJSONObject("message")
            val toolCalls = message.optJSONArray("tool_calls")

            if (toolCalls == null || toolCalls.length() == 0) {
                val content = message.optString("content", "").trim()
                return content.ifEmpty { "已完成处理。" }
            }

            // 将 assistant 的 tool_calls 消息加入上下文
            val assistantMsg = JSONObject()
                .put("role", "assistant")
                .put("content", if (message.isNull("content")) JSONObject.NULL else message.optString("content", ""))
                .put("tool_calls", toolCalls)
            workingMessages.add(assistantMsg)

            for (i in 0 until toolCalls.length()) {
                val tc = toolCalls.getJSONObject(i)
                val callId = tc.optString("id", "call_$i")
                val func = tc.getJSONObject("function")
                val funcName = func.getString("name")
                val rawArgs = func.optString("arguments", "{}")
                val args = runCatching { JSONObject(rawArgs) }.getOrDefault(JSONObject())

                val toolResult = executeTool(funcName, args, onStatus, onProposal)
                workingMessages.add(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", callId)
                        .put("content", toolResult)
                )
            }
        }

        // 达到最大轮次后做一次纯文本总结
        onStatus("正在生成最终回复...")
        val summaryBody = JSONObject()
            .put("model", settings.model)
            .put("messages", JSONArray(workingMessages))
        val summaryJson = postChatCompletion(settings, summaryBody, allowToolFallback = false)
        return summaryJson.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .optString("content", "")
            .trim()
            .ifEmpty { "已完成曲库分析。" }
    }

    private fun runFallbackMode(
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit
    ): String {
        val summary = libraryService.buildLibrarySummary()
        val current = libraryService.getCurrentPlayingSummary()
        val candidates = libraryService.sampleTracks(count = 60)

        val fallbackSystem = buildString {
            appendLine(buildSystemPrompt(settings, libraryService.getCachedCount()))
            appendLine()
            appendLine("【兼容模式提示】请直接根据下方提供的曲库统计与抽样曲目回答用户。若推荐歌单，请在回答末尾附带一行：[TRACKS: 编号1, 编号2, ...]，且仅使用下方出现的真实编号。")
            appendLine()
            appendLine(summary)
            appendLine()
            appendLine(current)
            appendLine()
            appendLine(candidates)
        }

        val msgs = mutableListOf<JSONObject>()
        msgs.add(JSONObject().put("role", "system").put("content", fallbackSystem))
        msgs.addAll(conversationHistory)
        msgs.add(JSONObject().put("role", "user").put("content", userMessage))

        onStatus("正在思考（兼容模式）...")
        val body = JSONObject()
            .put("model", settings.model)
            .put("messages", JSONArray(msgs))
        val json = postChatCompletion(settings, body, allowToolFallback = false)
        return json.getJSONArray("choices")
            .getJSONObject(0)
            .getJSONObject("message")
            .optString("content", "")
            .trim()
    }

    private fun executeTool(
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
                val title = args.optString("title", "AI 推荐歌单").trim().ifEmpty { "AI 推荐歌单" }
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
                    "已成功生成可导出歌单《$title》，共 ${resolved.size} 首真实曲目，用户可在右侧面板预览并一键导出 .m3u8。请在最终回复中简洁介绍这份歌单的选曲思路。"
                }
            }

            else -> "未知工具：$name"
        }
    }

    private fun postChatCompletion(
        settings: AiSettings,
        body: JSONObject,
        allowToolFallback: Boolean
    ): JSONObject {
        val endpoint = resolveEndpoint(settings.baseUrl)
        val request = HttpRequest.newBuilder()
            .uri(URI.create(endpoint))
            .timeout(Duration.ofSeconds(120))
            .header("Content-Type", "application/json; charset=utf-8")
            .header("Authorization", "Bearer ${settings.apiKey}")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()

        val response = httpClient.send(request, HttpResponse.BodyHandlers.ofString())
        val status = response.statusCode()
        val respBody = response.body().orEmpty()

        if (status !in 200..299) {
            val lower = respBody.lowercase()
            if (allowToolFallback && status in 400..422 &&
                (lower.contains("tool") || lower.contains("function"))
            ) {
                throw ToolUnsupportedException(respBody)
            }
            val errMsg = extractErrorMessage(respBody).ifBlank { "HTTP $status" }
            throw IllegalStateException("API 请求失败（$status）：$errMsg")
        }

        return JSONObject(respBody)
    }

    private fun resolveEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    private fun extractErrorMessage(raw: String): String {
        return runCatching {
            val obj = JSONObject(raw)
            obj.optJSONObject("error")?.optString("message")
                ?: obj.optString("message")
                ?: raw.take(300)
        }.getOrDefault(raw.take(300))
    }

    private fun buildSystemPrompt(settings: AiSettings, trackCount: Int): String {
        if (settings.systemPrompt.isNotBlank()) {
            return settings.systemPrompt
        }
        return """
你是一位驻留在 Salt Player (SPW) 中的个人 AI 音乐助手，了解用户本地的音乐库（当前共 $trackCount 首歌曲）。
你的核心职责：
1. 回答用户的音乐问题：分析用户的听歌品味、歌手/曲风/年代偏好、结合当前正在播放的歌曲与歌词进行交流。
2. 当用户希望选歌、创建歌单、按心情/场景推荐歌曲时，先调用工具从用户真实曲库中检索或抽样歌曲，再调用 propose_playlist 提交由真实曲库编号组成的歌单（默认推荐约 ${settings.defaultPlaylistCount} 首，除非用户指定数量）。
3. 严禁编造曲库中不存在的歌曲或编号；所有推荐到歌单中的曲目必须来自工具返回结果中的 #编号。
4. 回答请使用自然、亲切、条理清晰的中文，不要输出冗长的无意义套话。
        """.trimIndent()
    }

    private fun buildToolsSchema(): JSONArray = JSONArray().apply {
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
                description = "向用户提交一份最终推荐歌单（将在界面右侧生成可勾选列表并支持一键导出 M3U8）。仅可传入工具返回的真实曲库 #编号。",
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

    private fun parseFallbackProposal(replyText: String): PlaylistProposal? {
        val regex = Regex("""\[TRACKS:\s*([0-9,\s#]+)]""", RegexOption.IGNORE_CASE)
        val match = regex.find(replyText) ?: return null
        val indices = Regex("""\d+""").findAll(match.groupValues[1])
            .mapNotNull { it.value.toIntOrNull() }
            .toList()
        val resolved = libraryService.resolveIndices(indices)
        if (resolved.isEmpty()) return null
        return PlaylistProposal(
            title = "AI 推荐歌单",
            description = "由 AI 音乐助手从本地曲库精选",
            tracks = resolved
        )
    }

    private fun trimHistory() {
        val maxMessages = 20
        while (conversationHistory.size > maxMessages) {
            conversationHistory.removeAt(0)
        }
    }

    private class ToolUnsupportedException(message: String) : RuntimeException(message)
}
