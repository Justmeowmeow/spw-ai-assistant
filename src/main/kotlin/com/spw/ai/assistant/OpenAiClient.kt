package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicReference

data class PlaylistProposal(
    val title: String,
    val description: String,
    val tracks: List<TrackEntry>
)

data class ChatReply(
    val text: String,
    val proposal: PlaylistProposal?,
    val streamed: Boolean = false
)

internal data class StreamCompletionResult(
    val content: String,
    val toolCalls: JSONArray?,
    val streamedText: Boolean
)

internal class SseAccumulator {
    private val contentBuilder = StringBuilder()
    private val toolCallsByIndex = TreeMap<Int, ToolCallBuilder>()
    var streamedText: Boolean = false
        private set
    var sawReasoning: Boolean = false
        private set

    private class ToolCallBuilder {
        var id: String = ""
        var type: String = "function"
        var name: String = ""
        val arguments = StringBuilder()
    }

    fun acceptDataLine(
        data: String,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit = {}
    ): Boolean {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == "[DONE]") return true

        val chunk = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        val choices = chunk.optJSONArray("choices") ?: return false
        if (choices.length() == 0) return false

        val choice = choices.optJSONObject(0) ?: return false
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return false

        val reasoning = delta.optString("reasoning_content", "")
        if (reasoning.isNotEmpty() && !sawReasoning && contentBuilder.isEmpty()) {
            sawReasoning = true
            onReasoning()
        }

        val contentPiece = if (delta.isNull("content")) "" else delta.optString("content", "")
        if (contentPiece.isNotEmpty()) {
            contentBuilder.append(contentPiece)
            streamedText = true
            onDelta(contentPiece)
        }

        val deltaToolCalls = delta.optJSONArray("tool_calls")
        if (deltaToolCalls != null) {
            for (i in 0 until deltaToolCalls.length()) {
                val tc = deltaToolCalls.optJSONObject(i) ?: continue
                val idx = tc.optInt("index", i)
                val builder = toolCallsByIndex.getOrPut(idx) { ToolCallBuilder() }
                val id = tc.optString("id", "")
                if (id.isNotEmpty()) builder.id = id
                val type = tc.optString("type", "")
                if (type.isNotEmpty()) builder.type = type
                val fn = tc.optJSONObject("function")
                if (fn != null) {
                    val fnName = fn.optString("name", "")
                    if (fnName.isNotEmpty()) builder.name += fnName
                    val fnArgs = fn.optString("arguments", "")
                    if (fnArgs.isNotEmpty()) builder.arguments.append(fnArgs)
                }
            }
        }
        return false
    }

    fun build(): StreamCompletionResult {
        val toolCalls = if (toolCallsByIndex.isEmpty()) {
            null
        } else {
            JSONArray().apply {
                for ((idx, b) in toolCallsByIndex) {
                    put(
                        JSONObject()
                            .put("id", b.id.ifBlank { "call_$idx" })
                            .put("type", b.type.ifBlank { "function" })
                            .put(
                                "function",
                                JSONObject()
                                    .put("name", b.name)
                                    .put("arguments", b.arguments.toString().ifBlank { "{}" })
                            )
                    )
                }
            }
        }
        return StreamCompletionResult(
            content = contentBuilder.toString().trim(),
            toolCalls = toolCalls,
            streamedText = streamedText
        )
    }
}

class OpenAiClient(
    private val libraryService: LibraryService,
    private val chatGptTokenProvider: (forceRefresh: Boolean) -> String = {
        throw IllegalStateException("尚未初始化 ChatGPT OAuth 认证服务。")
    }
) {
    private val conversationHistory = mutableListOf<JSONObject>()
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    fun cancelActiveConnection() {
        runCatching { activeConnection.getAndSet(null)?.disconnect() }
    }

    @Synchronized
    fun clearHistory() {
        conversationHistory.clear()
    }

    @Synchronized
    fun exportHistory(): List<JSONObject> =
        conversationHistory.map { JSONObject(it.toString()) }

    @Synchronized
    fun restoreHistory(messages: List<JSONObject>) {
        conversationHistory.clear()
        for (m in messages.takeLast(MAX_HISTORY_MESSAGES)) {
            conversationHistory.add(JSONObject(m.toString()))
        }
    }

    fun fetchModels(settings: AiSettings): List<String> {
        if (settings.isChatGptSubscription()) {
            return fetchModelsWithChatGptOAuth(settings)
        }
        if (settings.requiresApiKey() && settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key 再获取模型列表（本地 Ollama 可留空）。")
        }
        val endpoint = resolveModelsEndpoint(settings.effectiveBaseUrl())
        val conn = openConnection(
            url = endpoint,
            method = "GET",
            apiKey = settings.apiKey,
            accept = "application/json",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000
        )
        return try {
            val status = conn.responseCode
            val body = readResponseBody(conn, status)
            if (status !in 200..299) {
                val errMsg = extractErrorMessage(body).ifBlank { "HTTP $status" }
                throw IllegalStateException("获取模型列表失败（$status）：$errMsg")
            }
            parseModelIds(body)
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchModelsWithChatGptOAuth(settings: AiSettings): List<String> {
        val endpoint = resolveModelsEndpoint(settings.effectiveBaseUrl())
        var attempt = 0
        while (attempt < 2) {
            val token = chatGptTokenProvider(attempt > 0)
            val conn = openConnection(
                url = endpoint,
                method = "GET",
                apiKey = token,
                accept = "application/json",
                connectTimeoutMs = 15_000,
                readTimeoutMs = 30_000
            )
            try {
                val status = conn.responseCode
                val body = readResponseBody(conn, status)
                if (status == 401 && attempt == 0) {
                    attempt++
                    continue
                }
                if (status !in 200..299) {
                    val errMsg = extractErrorMessage(body).ifBlank { "HTTP $status" }
                    throw IllegalStateException("获取 ChatGPT 订阅模型列表失败（$status）：$errMsg")
                }
                return parseModelIds(body)
            } finally {
                conn.disconnect()
            }
        }
        throw IllegalStateException("ChatGPT 登录令牌校验失败，请重新点击「使用 ChatGPT 登录」。")
    }

    fun testConnection(settings: AiSettings): String {
        if (settings.isChatGptSubscription()) {
            val startedAt = System.currentTimeMillis()
            val models = fetchModelsWithChatGptOAuth(settings)
            val elapsed = System.currentTimeMillis() - startedAt
            return "ChatGPT 订阅连接成功（可用 ${models.size} 个模型，耗时 ${elapsed}ms）"
        }
        if (settings.requiresApiKey() && settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key（本地 Ollama 可留空）。")
        }
        val startedAt = System.currentTimeMillis()
        val body = JSONObject()
            .put("model", settings.model)
            .put(
                "messages",
                JSONArray().put(
                    JSONObject()
                        .put("role", "user")
                        .put("content", "hi")
                )
            )
            .put("max_tokens", 8)
            .put("stream", false)

        val response = postChatCompletionNonStream(settings, body, allowToolFallback = false)
        val elapsed = System.currentTimeMillis() - startedAt
        val modelUsed = response.optString("model", settings.model).ifBlank { settings.model }
        return "连接成功（模型：$modelUsed，耗时 ${elapsed}ms）"
    }

    fun sendMessage(
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): ChatReply {
        if (!settings.isChatGptSubscription() && settings.requiresApiKey() && settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key（点击顶部设置图标或在 SPW 插件设置页配置；本地 Ollama 可留空）。")
        }

        // 确保曲库在对话前至少加载一次，便于工具调用与编号映射
        onStatus("正在读取本地曲库...")
        val allTracks = libraryService.ensureLoaded()
        val systemPrompt = buildSystemPrompt(settings, allTracks.size)

        val userObj = JSONObject()
            .put("role", "user")
            .put("content", userMessage)

        if (settings.isChatGptSubscription()) {
            val inputItems = mutableListOf<JSONObject>()
            synchronized(this) {
                conversationHistory.forEach { inputItems.add(JSONObject(it.toString())) }
            }
            inputItems.add(userObj)

            var latestProposal: PlaylistProposal? = null
            val (finalReply, streamed) = runResponsesToolLoop(
                instructions = systemPrompt,
                inputItems = inputItems,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it }
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(finalReply)
            }
            recordTurn(userObj, finalReply)
            return ChatReply(finalReply, latestProposal, streamed = streamed)
        }

        val workingMessages = mutableListOf<JSONObject>()
        workingMessages.add(JSONObject().put("role", "system").put("content", systemPrompt))
        synchronized(this) {
            workingMessages.addAll(conversationHistory)
        }
        workingMessages.add(userObj)

        var latestProposal: PlaylistProposal? = null

        return try {
            val (finalReply, streamed) = runToolLoop(
                workingMessages = workingMessages,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it }
            )
            // 如果模型没调用 propose_playlist，尝试从回复文本中兜底解析 [TRACKS: 1, 2, 3]
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(finalReply)
            }
            recordTurn(userObj, finalReply)
            ChatReply(finalReply, latestProposal, streamed = streamed)
        } catch (e: ToolUnsupportedException) {
            onStatus("当前模型不支持 Tool Calling，自动切换为兼容模式...")
            val (fallbackReply, streamed) = runFallbackMode(
                userMessage = userMessage,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                isCancelled = isCancelled
            )
            val proposal = parseFallbackProposal(fallbackReply)
            recordTurn(userObj, fallbackReply)
            ChatReply(fallbackReply, proposal, streamed = streamed)
        }
    }

    private fun runToolLoop(
        workingMessages: MutableList<JSONObject>,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit,
        isCancelled: () -> Boolean,
        onProposal: (PlaylistProposal) -> Unit
    ): Pair<String, Boolean> {
        val tools = buildToolsSchema()
        val maxRounds = 6
        var anyStreamed = false

        for (round in 1..maxRounds) {
            checkCancelled(isCancelled)
            onStatus(if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val body = JSONObject()
                .put("model", settings.model)
                .put("messages", JSONArray(workingMessages))
                .put("tools", tools)
                .put("tool_choice", "auto")
                .put("stream", true)

            val result = postChatCompletionStream(
                settings = settings,
                body = body,
                allowToolFallback = true,
                onDelta = onDelta,
                onReasoning = { onStatus("正在深度思考...") },
                isCancelled = isCancelled
            )
            if (result.streamedText) anyStreamed = true

            val toolCalls = result.toolCalls
            if (toolCalls == null || toolCalls.length() == 0) {
                val content = result.content.ifEmpty { "已完成处理。" }
                return content to anyStreamed
            }

            // 将 assistant 的 tool_calls 消息加入上下文
            val assistantMsg = JSONObject()
                .put("role", "assistant")
                .put("content", result.content.ifEmpty { JSONObject.NULL })
                .put("tool_calls", toolCalls)
            workingMessages.add(assistantMsg)

            for (i in 0 until toolCalls.length()) {
                checkCancelled(isCancelled)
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

        // 达到最大轮次后做一次纯文本流式总结
        checkCancelled(isCancelled)
        onStatus("正在生成最终回复...")
        val summaryBody = JSONObject()
            .put("model", settings.model)
            .put("messages", JSONArray(workingMessages))
            .put("stream", true)
        val summaryResult = postChatCompletionStream(
            settings = settings,
            body = summaryBody,
            allowToolFallback = false,
            onDelta = onDelta,
            onReasoning = { onStatus("正在深度思考...") },
            isCancelled = isCancelled
        )
        if (summaryResult.streamedText) anyStreamed = true
        return summaryResult.content.ifEmpty { "已完成曲库分析。" } to anyStreamed
    }

    private fun runFallbackMode(
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit,
        isCancelled: () -> Boolean
    ): Pair<String, Boolean> {
        checkCancelled(isCancelled)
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
        synchronized(this) {
            msgs.addAll(conversationHistory)
        }
        msgs.add(JSONObject().put("role", "user").put("content", userMessage))

        onStatus("正在思考（兼容模式）...")
        val body = JSONObject()
            .put("model", settings.model)
            .put("messages", JSONArray(msgs))
            .put("stream", true)
        val result = postChatCompletionStream(
            settings = settings,
            body = body,
            allowToolFallback = false,
            onDelta = onDelta,
            onReasoning = { onStatus("正在深度思考...") },
            isCancelled = isCancelled
        )
        return result.content.ifEmpty { "已完成回复。" } to result.streamedText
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
                    "已成功生成推荐歌单卡片《$title》，共 ${resolved.size} 首真实曲目，已直接显示在当前对话中（支持一键写入当前播放队列并列表循环播放，或点击单曲播放）。请在最终回复中简洁介绍这份歌单的选曲思路，不要提及“右侧面板”或“导出 M3U8”。"
                }
            }

            else -> "未知工具：$name"
        }
    }

    private fun openConnection(
        url: String,
        method: String,
        apiKey: String,
        accept: String,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 120_000
    ): HttpURLConnection {
        val conn = URI.create(url).toURL().openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        conn.useCaches = false
        conn.setRequestProperty("Accept", accept)
        if (method == "POST") {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        if (apiKey.isNotBlank()) {
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
        }
        return conn
    }

    private fun writeRequestBody(conn: HttpURLConnection, body: JSONObject) {
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        conn.outputStream.use { os ->
            os.write(bytes)
            os.flush()
        }
    }

    private fun readResponseBody(conn: HttpURLConnection, status: Int): String {
        val stream: InputStream? = if (status in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return stream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
    }

    private fun postChatCompletionNonStream(
        settings: AiSettings,
        body: JSONObject,
        allowToolFallback: Boolean
    ): JSONObject {
        val endpoint = resolveEndpoint(settings.effectiveBaseUrl())
        val conn = openConnection(
            url = endpoint,
            method = "POST",
            apiKey = settings.apiKey,
            accept = "application/json",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000
        )
        return try {
            writeRequestBody(conn, body)
            val status = conn.responseCode
            val respBody = readResponseBody(conn, status)
            handleHttpErrorIfNeeded(status, respBody, allowToolFallback)
            JSONObject(respBody)
        } finally {
            conn.disconnect()
        }
    }

    private fun postChatCompletionStream(
        settings: AiSettings,
        body: JSONObject,
        allowToolFallback: Boolean,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit,
        isCancelled: () -> Boolean
    ): StreamCompletionResult {
        val endpoint = resolveEndpoint(settings.effectiveBaseUrl())
        val conn = openConnection(
            url = endpoint,
            method = "POST",
            apiKey = settings.apiKey,
            accept = "text/event-stream, application/json"
        )
        activeConnection.set(conn)
        try {
            checkCancelled(isCancelled)
            writeRequestBody(conn, body)
            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty().lowercase()

            if (status !in 200..299) {
                val errBody = readResponseBody(conn, status)
                handleHttpErrorIfNeeded(status, errBody, allowToolFallback)
            }

            conn.inputStream.use { inputStream ->
                // 兼容部分忽略 stream=true 直接返回完整 JSON 的代理服务
                if (contentType.contains("application/json")) {
                    val raw = inputStream.readBytes().toString(StandardCharsets.UTF_8)
                    return parseNonStreamResponse(raw, onDelta)
                }

                val accumulator = SseAccumulator()
                val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8))
                var firstNonEmptyLine: String? = null
                val rawFallback = StringBuilder()

                while (true) {
                    checkCancelled(isCancelled)
                    val line = reader.readLine() ?: break
                    if (firstNonEmptyLine == null && line.isNotBlank()) {
                        firstNonEmptyLine = line.trim()
                    }
                    // 如果响应不是 SSE 而是裸 JSON（无 content-type 声明）
                    if (firstNonEmptyLine != null && firstNonEmptyLine.startsWith("{")) {
                        rawFallback.append(line).append('\n')
                        continue
                    }
                    if (line.startsWith("data:")) {
                        val data = line.removePrefix("data:")
                        val done = accumulator.acceptDataLine(data, onDelta, onReasoning)
                        if (done) break
                    }
                }

                if (rawFallback.isNotEmpty()) {
                    return parseNonStreamResponse(rawFallback.toString(), onDelta)
                }
                return accumulator.build()
            }
        } finally {
            activeConnection.compareAndSet(conn, null)
            runCatching { conn.disconnect() }
        }
    }

    private fun parseNonStreamResponse(raw: String, onDelta: (String) -> Unit): StreamCompletionResult {
        val json = JSONObject(raw)
        val choice = json.getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        val toolCalls = message.optJSONArray("tool_calls")
        val content = if (message.isNull("content")) "" else message.optString("content", "").trim()
        val streamed = if (content.isNotEmpty() && (toolCalls == null || toolCalls.length() == 0)) {
            onDelta(content)
            true
        } else {
            false
        }
        return StreamCompletionResult(content = content, toolCalls = toolCalls, streamedText = streamed)
    }

    private fun handleHttpErrorIfNeeded(status: Int, respBody: String, allowToolFallback: Boolean) {
        if (status in 200..299) return
        val lower = respBody.lowercase()
        if (allowToolFallback && status in 400..422 &&
            (lower.contains("tool") || lower.contains("function"))
        ) {
            throw ToolUnsupportedException(respBody)
        }
        val errMsg = extractErrorMessage(respBody).ifBlank { "HTTP $status" }
        throw IllegalStateException("API 请求失败（$status）：$errMsg")
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw InterruptedException("请求已取消")
        }
    }

    @Synchronized
    private fun recordTurn(userObj: JSONObject, assistantReply: String) {
        conversationHistory.add(userObj)
        conversationHistory.add(JSONObject().put("role", "assistant").put("content", assistantReply))
        trimHistory()
    }

    internal fun resolveEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) {
            trimmed
        } else {
            "$trimmed/chat/completions"
        }
    }

    internal fun resolveModelsEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        val base = if (trimmed.endsWith("/chat/completions")) {
            trimmed.removeSuffix("/chat/completions")
        } else {
            trimmed
        }
        return if (base.endsWith("/models")) base else "$base/models"
    }

    internal fun parseModelIds(rawJson: String): List<String> {
        val obj = JSONObject(rawJson)
        val ids = LinkedHashSet<String>()
        val dataArr = obj.optJSONArray("data")
        if (dataArr != null) {
            for (i in 0 until dataArr.length()) {
                val item = dataArr.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                if (id.isNotEmpty()) ids.add(id)
            }
        }
        // 兼容 OpenAI SIWC（models[].slug 且 visibility == "list"）以及 Ollama（models[].name / models[].id）
        val modelsArr = obj.optJSONArray("models")
        if (modelsArr != null) {
            for (i in 0 until modelsArr.length()) {
                val item = modelsArr.optJSONObject(i) ?: continue
                val visibility = item.optString("visibility", "").trim()
                if (visibility.isNotEmpty() && !visibility.equals("list", ignoreCase = true)) {
                    continue
                }
                val id = item.optString("slug", "")
                    .ifBlank { item.optString("id", "") }
                    .ifBlank { item.optString("name", "") }
                    .trim()
                if (id.isNotEmpty()) ids.add(id)
            }
        }
        return ids.sorted()
    }

    private fun runResponsesToolLoop(
        instructions: String,
        inputItems: MutableList<JSONObject>,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit,
        isCancelled: () -> Boolean,
        onProposal: (PlaylistProposal) -> Unit
    ): Pair<String, Boolean> {
        val tools = convertToolsToResponsesFormat(buildToolsSchema())
        val maxRounds = 6
        var anyStreamed = false

        for (round in 1..maxRounds) {
            checkCancelled(isCancelled)
            onStatus(if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val body = JSONObject()
                .put("model", settings.model)
                .put("instructions", instructions)
                .put("input", JSONArray(inputItems))
                .put("tools", tools)
                .put("store", false)
                .put("stream", true)

            val result = postResponsesStream(
                settings = settings,
                body = body,
                onDelta = onDelta,
                onReasoning = { onStatus("正在深度思考...") },
                isCancelled = isCancelled
            )
            if (result.streamedText) anyStreamed = true

            if (result.functionCalls.isEmpty()) {
                val content = result.content.ifEmpty { "已完成处理。" }
                return content to anyStreamed
            }

            if (result.content.isNotEmpty()) {
                inputItems.add(
                    JSONObject()
                        .put("role", "assistant")
                        .put("content", result.content)
                )
            }

            for (fc in result.functionCalls) {
                checkCancelled(isCancelled)
                inputItems.add(
                    JSONObject()
                        .put("type", "function_call")
                        .put("call_id", fc.callId)
                        .put("name", fc.name)
                        .put("arguments", fc.arguments)
                )
                val args = runCatching { JSONObject(fc.arguments) }.getOrDefault(JSONObject())
                val toolResult = executeTool(fc.name, args, onStatus, onProposal)
                inputItems.add(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", fc.callId)
                        .put("output", toolResult)
                )
            }
        }

        checkCancelled(isCancelled)
        onStatus("正在整理最终回复...")
        val summaryBody = JSONObject()
            .put("model", settings.model)
            .put("instructions", instructions)
            .put("input", JSONArray(inputItems))
            .put("store", false)
            .put("stream", true)
        val summary = postResponsesStream(
            settings = settings,
            body = summaryBody,
            onDelta = onDelta,
            onReasoning = { onStatus("正在深度思考...") },
            isCancelled = isCancelled
        )
        if (summary.streamedText) anyStreamed = true
        return summary.content.ifEmpty { "已完成曲库检索与歌单整理。" } to anyStreamed
    }

    private fun postResponsesStream(
        settings: AiSettings,
        body: JSONObject,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit,
        isCancelled: () -> Boolean
    ): ResponsesStreamResult {
        val endpoint = resolveResponsesEndpoint(settings.effectiveBaseUrl())
        var attempt = 0
        while (attempt < 2) {
            checkCancelled(isCancelled)
            val token = chatGptTokenProvider(attempt > 0)
            val conn = openConnection(
                url = endpoint,
                method = "POST",
                apiKey = token,
                accept = "text/event-stream",
                connectTimeoutMs = 25_000,
                readTimeoutMs = 180_000
            )
            activeConnection.set(conn)
            try {
                writeRequestBody(conn, body)
                val status = conn.responseCode
                if (status == 401 && attempt == 0) {
                    readResponseBody(conn, status)
                    attempt++
                    continue
                }
                if (status !in 200..299) {
                    val errBody = readResponseBody(conn, status)
                    val errMsg = extractErrorMessage(errBody).ifBlank { "HTTP $status" }
                    throw IllegalStateException("ChatGPT Responses 请求失败（$status）：$errMsg")
                }

                val accumulator = ResponsesSseAccumulator()
                BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        checkCancelled(isCancelled)
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.startsWith("data:")) {
                            val data = trimmed.removePrefix("data:").trim()
                            val done = accumulator.acceptDataLine(data, onDelta, onReasoning)
                            if (done) break
                        }
                    }
                }
                return accumulator.build()
            } finally {
                activeConnection.compareAndSet(conn, null)
                runCatching { conn.disconnect() }
            }
        }
        throw IllegalStateException("ChatGPT 登录令牌校验失败，请重新点击「使用 ChatGPT 登录」。")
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
你是 Aura，一位驻留在 Salt Player (SPW) 中的个人 AI 音乐助手，了解用户本地的音乐库（当前共 $trackCount 首歌曲）。
你的核心职责：
1. 回答用户的音乐问题：分析用户的听歌品味、歌手/曲风/年代偏好、结合当前正在播放的歌曲与歌词进行交流。
2. 当用户希望选歌、创建歌单、按心情/场景推荐歌曲时，先调用工具从用户真实曲库中检索或抽样歌曲，再调用 propose_playlist 提交由真实曲库编号组成的歌单（默认推荐约 ${settings.defaultPlaylistCount} 首，除非用户指定数量）。
3. 严禁编造曲库中不存在的歌曲或编号；所有推荐到歌单中的曲目必须来自工具返回结果中的 #编号。
4. 推荐歌单卡片会直接展示在当前对话中，支持一键写入当前播放队列并自动切换为列表循环播放，也可点击单曲播放；请勿在回复中提及“右侧面板”或“导出 M3U8”。
5. 回答请使用自然、亲切、条理清晰的中文，不要输出冗长的无意义套话。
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

    internal fun parseFallbackProposal(replyText: String): PlaylistProposal? {
        val regex = Regex("""\[TRACKS:\s*([0-9,\s#]+)]""", RegexOption.IGNORE_CASE)
        val match = regex.find(replyText) ?: return null
        val indices = Regex("""\d+""").findAll(match.groupValues[1])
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

    private fun trimHistory() {
        while (conversationHistory.size > MAX_HISTORY_MESSAGES) {
            conversationHistory.removeAt(0)
        }
    }

    private class ToolUnsupportedException(message: String) : RuntimeException(message)

    companion object {
        private const val MAX_HISTORY_MESSAGES = 20
    }
}
