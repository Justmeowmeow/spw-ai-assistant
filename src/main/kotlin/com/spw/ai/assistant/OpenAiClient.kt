package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

data class PlaylistProposal(
    val title: String,
    val description: String,
    val tracks: List<TrackEntry>
)

data class ChatReply(
    val text: String,
    val proposal: PlaylistProposal?,
    val streamed: Boolean = false,
    val reasoning: String = ""
)

class OpenAiClient(
    private val libraryService: LibraryService,
    chatGptTokenProvider: (forceRefresh: Boolean) -> String = {
        throw IllegalStateException("尚未初始化 ChatGPT OAuth 认证服务。")
    }
) {
    private val transport = LlmHttpTransport()
    private val toolRegistry = AuraToolRegistry(libraryService)
    private val responsesRunner = OpenAiResponsesRunner(transport, toolRegistry, chatGptTokenProvider)
    private val anthropicRunner = AnthropicRunner(transport, toolRegistry)
    private val conversationHistory = mutableListOf<JSONObject>()

    fun cancelActiveConnection() {
        transport.cancelActiveConnection()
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

    /**
     * 重新生成上一轮回复前，回滚对话上下文末尾对应的一组 user/assistant 记录，避免上下文重复叠加。
     */
    @Synchronized
    fun rollbackLastTurn(expectedUserMessage: String) {
        if (conversationHistory.isNotEmpty() && conversationHistory.last().optString("role") == "assistant") {
            conversationHistory.removeAt(conversationHistory.lastIndex)
        }
        if (conversationHistory.isNotEmpty()) {
            val last = conversationHistory.last()
            if (last.optString("role") == "user" && last.optString("content").trim() == expectedUserMessage.trim()) {
                conversationHistory.removeAt(conversationHistory.lastIndex)
            }
        }
    }

    fun fetchModels(settings: AiSettings): List<String> {
        if (settings.isAnthropic()) {
            return anthropicRunner.fetchModels(settings, ::parseModelIds)
        }
        val endpoint = resolveModelsEndpoint(settings.effectiveBaseUrl())
        if (settings.isChatGptSubscription()) {
            return responsesRunner.fetchModels(endpoint, ::parseModelIds)
        }
        if (settings.requiresApiKey() && settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key 再获取模型列表（本地 Ollama 可留空）。")
        }
        val conn = transport.openConnection(
            url = endpoint,
            method = "GET",
            apiKey = settings.apiKey,
            accept = "application/json",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000
        )
        return try {
            val status = conn.responseCode
            val body = transport.readResponseBody(conn, status)
            if (status !in 200..299) {
                val errMsg = transport.extractErrorMessage(body).ifBlank { "HTTP $status" }
                throw IllegalStateException("获取模型列表失败（$status）：$errMsg")
            }
            parseModelIds(body)
        } finally {
            conn.disconnect()
        }
    }

    fun testConnection(settings: AiSettings): String {
        if (settings.isAnthropic()) {
            return anthropicRunner.testConnection(settings)
        }
        if (settings.isChatGptSubscription()) {
            return responsesRunner.testConnection(settings)
        }
        if (settings.requiresApiKey() && settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key 再测试连接（本地 Ollama 可留空）。")
        }
        val startedAt = System.currentTimeMillis()
        val body = JSONObject()
            .put("model", settings.model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "请只回复 OK")))
            .put("max_tokens", 16)
            .put("stream", false)

        val response = postChatCompletionNonStream(settings, body, allowToolFallback = false)
        val elapsed = System.currentTimeMillis() - startedAt
        val reply = response.optJSONArray("choices")
            ?.optJSONObject(0)
            ?.optJSONObject("message")
            ?.optString("content", "")
            ?.trim()
            .orEmpty()
            .ifBlank { "OK" }
            .take(40)
        return "连接成功（${elapsed} ms），模型 ${settings.model} 回复：$reply"
    }

    fun sendMessage(
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit = {},
        onReasoningDelta: (String) -> Unit = {},
        isCancelled: () -> Boolean = { false }
    ): ChatReply {
        if (!settings.isChatGptSubscription() && settings.requiresApiKey() && settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 API Key（点击顶部设置图标或在 SPW 插件设置页配置；本地 Ollama 可留空）。")
        }

        // 确保曲库在对话前至少加载一次，便于工具调用与编号映射
        onStatus("正在读取本地曲库...")
        val allTracks = libraryService.ensureLoaded()
        val systemPrompt = toolRegistry.buildSystemPrompt(settings, allTracks.size)

        val userObj = JSONObject()
            .put("role", "user")
            .put("content", userMessage)

        if (settings.isAnthropic()) {
            val historySnapshot = synchronized(this) {
                conversationHistory.map { JSONObject(it.toString()) }
            }
            var latestProposal: PlaylistProposal? = null
            val loopReply = anthropicRunner.runToolLoop(
                systemPrompt = systemPrompt,
                historyMessages = historySnapshot,
                userMessage = userMessage,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it }
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(loopReply.text)
            }
            recordTurn(userObj, loopReply.text)
            return ChatReply(
                text = loopReply.text,
                proposal = latestProposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning
            )
        }

        if (settings.isChatGptSubscription()) {
            val inputItems = mutableListOf<JSONObject>()
            synchronized(this) {
                conversationHistory.forEach { inputItems.add(JSONObject(it.toString())) }
            }
            inputItems.add(userObj)

            var latestProposal: PlaylistProposal? = null
            val loopReply = responsesRunner.runToolLoop(
                instructions = systemPrompt,
                inputItems = inputItems,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it }
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(loopReply.text)
            }
            recordTurn(userObj, loopReply.text)
            return ChatReply(
                text = loopReply.text,
                proposal = latestProposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning
            )
        }

        val workingMessages = mutableListOf<JSONObject>()
        workingMessages.add(JSONObject().put("role", "system").put("content", systemPrompt))
        synchronized(this) {
            workingMessages.addAll(conversationHistory)
        }
        workingMessages.add(userObj)

        var latestProposal: PlaylistProposal? = null

        return try {
            val loopReply = runToolLoop(
                workingMessages = workingMessages,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it }
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(loopReply.text)
            }
            recordTurn(userObj, loopReply.text)
            ChatReply(
                text = loopReply.text,
                proposal = latestProposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning
            )
        } catch (_: ToolUnsupportedException) {
            onStatus("当前模型不支持 Tool Calling，自动切换为兼容模式...")
            val loopReply = runFallbackMode(
                userMessage = userMessage,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled
            )
            val proposal = parseFallbackProposal(loopReply.text)
            recordTurn(userObj, loopReply.text)
            ChatReply(
                text = loopReply.text,
                proposal = proposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning
            )
        }
    }

    private fun runToolLoop(
        workingMessages: MutableList<JSONObject>,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit,
        isCancelled: () -> Boolean,
        onProposal: (PlaylistProposal) -> Unit
    ): LoopReply {
        val tools = toolRegistry.buildChatCompletionToolsSchema()
        val maxRounds = 6
        var anyStreamed = false
        val allReasoning = StringBuilder()

        for (round in 1..maxRounds) {
            transport.checkCancelled(isCancelled)
            onStatus(if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val body = JSONObject()
                .put("model", settings.model)
                .put("messages", JSONArray(workingMessages))
                .put("tools", tools)
                .put("tool_choice", "auto")
                .put("stream", true)
            applyChatCompletionReasoningEffort(body, settings.effectiveReasoningEffort)

            var roundReasoningStarted = false
            val result = postChatCompletionStream(
                settings = settings,
                body = body,
                allowToolFallback = true,
                onDelta = onDelta,
                onReasoning = { onStatus("正在深度思考...") },
                onReasoningDelta = { piece ->
                    if (!roundReasoningStarted && allReasoning.isNotEmpty()) {
                        allReasoning.append("\n\n")
                        onReasoningDelta("\n\n")
                    }
                    roundReasoningStarted = true
                    allReasoning.append(piece)
                    onReasoningDelta(piece)
                },
                isCancelled = isCancelled
            )
            if (result.streamedText) anyStreamed = true

            val toolCalls = result.toolCalls
            if (toolCalls == null || toolCalls.length() == 0) {
                return LoopReply(
                    text = result.content.ifEmpty { "已完成处理。" },
                    streamed = anyStreamed,
                    reasoning = allReasoning.toString().trim()
                )
            }

            workingMessages.add(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", result.content.ifEmpty { JSONObject.NULL })
                    .put("tool_calls", toolCalls)
            )

            for (i in 0 until toolCalls.length()) {
                transport.checkCancelled(isCancelled)
                val tc = toolCalls.getJSONObject(i)
                val callId = tc.optString("id", "call_$i")
                val func = tc.getJSONObject("function")
                val funcName = func.getString("name")
                val rawArgs = func.optString("arguments", "{}")
                val args = runCatching { JSONObject(rawArgs) }.getOrDefault(JSONObject())

                val toolResult = toolRegistry.executeTool(funcName, args, onStatus, onProposal)
                workingMessages.add(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", callId)
                        .put("content", toolResult)
                )
            }
        }

        transport.checkCancelled(isCancelled)
        onStatus("正在生成最终回复...")
        val summaryBody = JSONObject()
            .put("model", settings.model)
            .put("messages", JSONArray(workingMessages))
            .put("stream", true)
        applyChatCompletionReasoningEffort(summaryBody, settings.effectiveReasoningEffort)
        val summaryResult = postChatCompletionStream(
            settings = settings,
            body = summaryBody,
            allowToolFallback = false,
            onDelta = onDelta,
            onReasoning = { onStatus("正在深度思考...") },
            onReasoningDelta = { piece ->
                allReasoning.append(piece)
                onReasoningDelta(piece)
            },
            isCancelled = isCancelled
        )
        if (summaryResult.streamedText) anyStreamed = true
        return LoopReply(
            text = summaryResult.content.ifEmpty { "已完成曲库分析。" },
            streamed = anyStreamed,
            reasoning = allReasoning.toString().trim()
        )
    }

    private fun runFallbackMode(
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit,
        isCancelled: () -> Boolean
    ): LoopReply {
        transport.checkCancelled(isCancelled)
        val summary = libraryService.buildLibrarySummary()
        val current = libraryService.getCurrentPlayingSummary()
        val candidates = libraryService.sampleTracks(count = 60)

        val fallbackSystem = buildString {
            appendLine(toolRegistry.buildSystemPrompt(settings, libraryService.getCachedCount()))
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
        applyChatCompletionReasoningEffort(body, settings.effectiveReasoningEffort)
        val result = postChatCompletionStream(
            settings = settings,
            body = body,
            allowToolFallback = false,
            onDelta = onDelta,
            onReasoning = { onStatus("正在深度思考...") },
            onReasoningDelta = onReasoningDelta,
            isCancelled = isCancelled
        )
        return LoopReply(
            text = result.content.ifEmpty { "已完成回复。" },
            streamed = result.streamedText,
            reasoning = result.reasoning
        )
    }

    private fun postChatCompletionNonStream(
        settings: AiSettings,
        body: JSONObject,
        allowToolFallback: Boolean
    ): JSONObject {
        val endpoint = resolveEndpoint(settings.effectiveBaseUrl())
        val conn = transport.openConnection(
            url = endpoint,
            method = "POST",
            apiKey = settings.apiKey,
            accept = "application/json",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000
        )
        return try {
            transport.writeRequestBody(conn, body)
            val status = conn.responseCode
            val respBody = transport.readResponseBody(conn, status)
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
        onReasoningDelta: (String) -> Unit = {},
        isCancelled: () -> Boolean
    ): StreamCompletionResult {
        val endpoint = resolveEndpoint(settings.effectiveBaseUrl())
        val conn = transport.openConnection(
            url = endpoint,
            method = "POST",
            apiKey = settings.apiKey,
            accept = "text/event-stream, application/json"
        )
        transport.setActiveConnection(conn)
        try {
            transport.checkCancelled(isCancelled)
            transport.writeRequestBody(conn, body)
            val status = conn.responseCode
            val contentType = conn.contentType.orEmpty().lowercase()

            if (status !in 200..299) {
                val errBody = transport.readResponseBody(conn, status)
                // 若当前厂商或模型不接受 reasoning_effort 参数，自动去掉该字段重试一次，避免中断对话
                if (status in 400..422 && body.has("reasoning_effort")) {
                    val lowerErr = errBody.lowercase()
                    if (lowerErr.contains("reasoning") || lowerErr.contains("unknown") ||
                        lowerErr.contains("unrecognized") || lowerErr.contains("unsupported") ||
                        lowerErr.contains("extra") || lowerErr.contains("invalid")
                    ) {
                        val stripped = JSONObject(body.toString()).apply { remove("reasoning_effort") }
                        return postChatCompletionStream(
                            settings = settings,
                            body = stripped,
                            allowToolFallback = allowToolFallback,
                            onDelta = onDelta,
                            onReasoning = onReasoning,
                            onReasoningDelta = onReasoningDelta,
                            isCancelled = isCancelled
                        )
                    }
                }
                handleHttpErrorIfNeeded(status, errBody, allowToolFallback)
            }

            conn.inputStream.use { inputStream ->
                // 兼容部分忽略 stream=true 直接返回完整 JSON 的代理服务
                if (contentType.contains("application/json")) {
                    val raw = inputStream.readBytes().toString(StandardCharsets.UTF_8)
                    return parseNonStreamResponse(raw, onDelta, onReasoningDelta)
                }

                val accumulator = SseAccumulator()
                val reader = BufferedReader(InputStreamReader(inputStream, StandardCharsets.UTF_8))
                var firstNonEmptyLine: String? = null
                val rawFallback = StringBuilder()

                while (true) {
                    transport.checkCancelled(isCancelled)
                    val line = reader.readLine() ?: break
                    if (firstNonEmptyLine == null && line.isNotBlank()) {
                        firstNonEmptyLine = line.trim()
                    }
                    if (firstNonEmptyLine != null && firstNonEmptyLine.startsWith("{")) {
                        rawFallback.append(line).append('\n')
                        continue
                    }
                    if (line.startsWith("data:")) {
                        val data = line.removePrefix("data:")
                        val done = accumulator.acceptDataLine(data, onDelta, onReasoning, onReasoningDelta)
                        if (done) break
                    }
                }

                if (rawFallback.isNotEmpty()) {
                    return parseNonStreamResponse(rawFallback.toString(), onDelta, onReasoningDelta)
                }
                return accumulator.build()
            }
        } finally {
            transport.clearActiveConnection(conn)
            runCatching { conn.disconnect() }
        }
    }

    private fun parseNonStreamResponse(
        raw: String,
        onDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit = {}
    ): StreamCompletionResult {
        val json = JSONObject(raw)
        val choice = json.getJSONArray("choices").getJSONObject(0)
        val message = choice.getJSONObject("message")
        val toolCalls = message.optJSONArray("tool_calls")
        val reasoning = when {
            !message.isNull("reasoning_content") -> message.optString("reasoning_content", "").trim()
            !message.isNull("reasoning") -> message.optString("reasoning", "").trim()
            else -> ""
        }
        if (reasoning.isNotEmpty()) {
            onReasoningDelta(reasoning)
        }
        val content = if (message.isNull("content")) "" else message.optString("content", "").trim()
        val streamed = if (content.isNotEmpty() && (toolCalls == null || toolCalls.length() == 0)) {
            onDelta(content)
            true
        } else {
            false
        }
        return StreamCompletionResult(
            content = content,
            toolCalls = toolCalls,
            streamedText = streamed,
            reasoning = reasoning
        )
    }

    private fun handleHttpErrorIfNeeded(status: Int, respBody: String, allowToolFallback: Boolean) {
        if (status in 200..299) return
        val lower = respBody.lowercase()
        if (allowToolFallback && status in 400..422 &&
            (lower.contains("tool") || lower.contains("function"))
        ) {
            throw ToolUnsupportedException(respBody)
        }
        val errMsg = transport.extractErrorMessage(respBody).ifBlank { "HTTP $status" }
        throw IllegalStateException("API 请求失败（$status）：$errMsg")
    }

    @Synchronized
    private fun recordTurn(userObj: JSONObject, assistantReply: String) {
        conversationHistory.add(userObj)
        conversationHistory.add(JSONObject().put("role", "assistant").put("content", assistantReply))
        while (conversationHistory.size > MAX_HISTORY_MESSAGES) {
            conversationHistory.removeAt(0)
        }
    }

    internal fun resolveEndpoint(baseUrl: String): String {
        val trimmed = baseUrl.trim().trimEnd('/')
        return if (trimmed.endsWith("/chat/completions")) trimmed else "$trimmed/chat/completions"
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

    internal fun parseFallbackProposal(replyText: String): PlaylistProposal? =
        toolRegistry.parseFallbackProposal(replyText)

    private class ToolUnsupportedException(message: String) : RuntimeException(message)

    companion object {
        private const val MAX_HISTORY_MESSAGES = 20

        internal fun applyChatCompletionReasoningEffort(body: JSONObject, effort: ReasoningEffort) {
            when (effort) {
                ReasoningEffort.DEFAULT -> Unit
                ReasoningEffort.OFF -> body.put("reasoning_effort", "none")
                ReasoningEffort.LOW -> body.put("reasoning_effort", "low")
                ReasoningEffort.MEDIUM -> body.put("reasoning_effort", "medium")
                ReasoningEffort.HIGH -> body.put("reasoning_effort", "high")
            }
        }
    }
}
