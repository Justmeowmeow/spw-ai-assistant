package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.TreeMap

internal data class AnthropicToolUse(
    val id: String,
    val name: String,
    val inputJson: String
)

internal data class AnthropicStreamResult(
    val content: String,
    val reasoning: String,
    val toolUses: List<AnthropicToolUse>,
    val streamedText: Boolean,
    val contentBlocks: JSONArray = JSONArray()
)

/**
 * 解析 Anthropic Messages API（POST /v1/messages, stream=true）SSE 事件流：
 * - `content_block_start`：`text` / `thinking` / `tool_use`
 * - `content_block_delta`：`text_delta` / `thinking_delta` / `input_json_delta`
 * - `message_stop` / `error`
 */
internal class AnthropicSseAccumulator {
    private val contentBuilder = StringBuilder()
    private val reasoningBuilder = StringBuilder()
    private val toolUsesByIndex = TreeMap<Int, ToolUseBuilder>()
    private val blocksByIndex = TreeMap<Int, JSONObject>()
    var streamedText: Boolean = false
        private set
    var sawReasoning: Boolean = false
        private set

    private class ToolUseBuilder(
        var id: String = "",
        var name: String = "",
        var initialInput: String = "",
        val input: StringBuilder = StringBuilder()
    )

    fun acceptDataLine(
        data: String,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit = {},
        onReasoningDelta: (String) -> Unit = {}
    ): Boolean {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == "[DONE]") return true

        val event = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        when (event.optString("type", "")) {
            "content_block_start" -> {
                val index = event.optInt("index", 0)
                val block = event.optJSONObject("content_block") ?: return false
                blocksByIndex[index] = JSONObject(block.toString())
                when (block.optString("type", "")) {
                    "tool_use" -> {
                        val b = toolUsesByIndex.getOrPut(index) { ToolUseBuilder() }
                        val id = block.optString("id", "")
                        if (id.isNotBlank()) b.id = id
                        val name = block.optString("name", "")
                        if (name.isNotBlank()) b.name = name
                        b.initialInput = block.optJSONObject("input")?.toString().orEmpty()
                    }

                    "thinking" -> {
                        val initialThinking = block.optString("thinking", "")
                        if (initialThinking.isNotEmpty()) {
                            reasoningBuilder.append(initialThinking)
                            if (!sawReasoning && contentBuilder.isEmpty()) {
                                sawReasoning = true
                                onReasoning()
                            }
                            onReasoningDelta(initialThinking)
                        }
                    }

                    "text" -> {
                        val initialText = block.optString("text", "")
                        if (initialText.isNotEmpty()) {
                            contentBuilder.append(initialText)
                            streamedText = true
                            onDelta(initialText)
                        }
                    }
                }
            }

            "content_block_delta" -> {
                val index = event.optInt("index", 0)
                val delta = event.optJSONObject("delta") ?: return false
                when (delta.optString("type", "")) {
                    "text_delta" -> {
                        val piece = delta.optString("text", "")
                        blocksByIndex[index]?.let { it.put("text", it.optString("text") + piece) }
                        if (piece.isNotEmpty()) {
                            contentBuilder.append(piece)
                            streamedText = true
                            onDelta(piece)
                        }
                    }

                    "thinking_delta" -> {
                        val piece = delta.optString("thinking", "")
                        blocksByIndex[index]?.let { it.put("thinking", it.optString("thinking") + piece) }
                        if (piece.isNotEmpty()) {
                            reasoningBuilder.append(piece)
                            if (!sawReasoning && contentBuilder.isEmpty()) {
                                sawReasoning = true
                                onReasoning()
                            }
                            onReasoningDelta(piece)
                        }
                    }

                    "signature_delta" -> blocksByIndex[index]?.let {
                        it.put("signature", it.optString("signature") + delta.optString("signature"))
                    }

                    "input_json_delta" -> {
                        val piece = delta.optString("partial_json", "")
                        if (piece.isNotEmpty()) {
                            val b = toolUsesByIndex.getOrPut(index) { ToolUseBuilder() }
                            b.input.append(piece)
                        }
                    }
                }
            }

            "message_stop" -> return true

            "error" -> {
                val errMsg = event.optJSONObject("error")?.optString("message", "")
                    ?.takeIf { it.isNotBlank() }
                    ?: event.optString("message", "").ifBlank { "未知流式错误" }
                throw IllegalStateException("Claude 请求失败：$errMsg")
            }
        }
        return false
    }

    fun build(): AnthropicStreamResult {
        val uses = toolUsesByIndex.entries.mapIndexedNotNull { idx, (_, b) ->
            if (b.name.isBlank()) return@mapIndexedNotNull null
            AnthropicToolUse(
                id = b.id.ifBlank { "toolu_$idx" },
                name = b.name,
                inputJson = b.input.toString().ifEmpty { b.initialInput }
            )
        }
        return AnthropicStreamResult(
            content = contentBuilder.toString().trim(),
            reasoning = reasoningBuilder.toString().trim(),
            toolUses = uses,
            streamedText = streamedText,
            contentBlocks = JSONArray().apply {
                blocksByIndex.forEach { (index, source) ->
                    val block = JSONObject(source.toString())
                    toolUsesByIndex[index]?.let { builder ->
                        val use = uses.firstOrNull { it.id == builder.id.ifBlank { "toolu_${toolUsesByIndex.keys.indexOf(index)}" } }
                        if (use != null) {
                            block.put("id", use.id)
                            block.put("input", parseToolArguments(use.inputJson) ?: JSONObject())
                        }
                    }
                    put(block)
                }
            }
        )
    }
}

/**
 * 封装 Anthropic（Claude）原生 API：`/v1/models`、连接测试以及 `/v1/messages` 流式多轮 Tool Calling。
 */
internal class AnthropicRunner(
    private val transport: LlmHttpTransport,
    private val toolRegistry: AuraToolRegistry
) {
    private fun authHeaders(apiKey: String): Map<String, String> = buildMap {
        if (apiKey.isNotBlank()) put("x-api-key", apiKey)
        put("anthropic-version", ANTHROPIC_VERSION)
    }

    fun fetchModels(settings: AiSettings, parseModels: (String) -> List<String>): List<String> {
        if (settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 Anthropic API Key 再获取模型列表。")
        }
        val endpoint = resolveAnthropicModelsEndpoint(settings.effectiveBaseUrl())
        val conn = transport.openConnection(
            url = endpoint,
            method = "GET",
            apiKey = "",
            accept = "application/json",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000,
            useBearerAuth = false,
            extraHeaders = authHeaders(settings.apiKey)
        )
        return try {
            val status = transport.responseCode(conn)
            val body = transport.readResponseBody(conn, status)
            if (status !in 200..299) {
                val errMsg = transport.extractErrorMessage(body).ifBlank { "HTTP $status" }
                throw IllegalStateException("获取 Claude 模型列表失败（$status）：$errMsg")
            }
            parseModels(body)
        } finally {
            transport.clearActiveConnection(conn)
            conn.disconnect()
        }
    }

    fun testConnection(settings: AiSettings): String {
        if (settings.apiKey.isBlank()) {
            throw IllegalStateException("请先填写 Anthropic API Key 再测试连接。")
        }
        val startedAt = System.currentTimeMillis()
        val body = JSONObject()
            .put("model", settings.model)
            .put("max_tokens", 32)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "请只回复 OK")))
            .put("stream", false)

        val endpoint = resolveAnthropicMessagesEndpoint(settings.effectiveBaseUrl())
        val conn = transport.openConnection(
            url = endpoint,
            method = "POST",
            apiKey = "",
            accept = "application/json",
            connectTimeoutMs = 15_000,
            readTimeoutMs = 30_000,
            useBearerAuth = false,
            extraHeaders = authHeaders(settings.apiKey)
        )
        val raw = try {
            transport.writeRequestBody(conn, body)
            val status = transport.responseCode(conn)
            val respBody = transport.readResponseBody(conn, status)
            if (status !in 200..299) {
                val errMsg = transport.extractErrorMessage(respBody).ifBlank { "HTTP $status" }
                throw IllegalStateException("Claude 连接失败（$status）：$errMsg")
            }
            respBody
        } finally {
            transport.clearActiveConnection(conn)
            conn.disconnect()
        }
        val elapsed = System.currentTimeMillis() - startedAt
        val parsed = parseNonStreamAnthropicResponse(raw, onDelta = {}, onReasoningDelta = {})
        val reply = parsed.content.ifBlank { "OK" }.take(40)
        return "Claude 连接成功（${elapsed} ms），模型 ${settings.model} 回复：$reply"
    }

    fun runToolLoop(
        systemPrompt: String,
        historyMessages: List<JSONObject>,
        userMessage: String,
        settings: AiSettings,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit = {},
        isCancelled: () -> Boolean,
        onProposal: (PlaylistProposal) -> Unit,
        onPendingAction: (PendingHostAction) -> Unit = {},
        onActivity: (ConversationActivity) -> Unit = {},
        onDraft: (String) -> Unit = {}
    ): LoopReply {
        val workingMessages = buildAnthropicInitialMessages(historyMessages, userMessage)
        val tools = convertToolsToAnthropicFormat(toolRegistry.buildChatCompletionToolsSchema())
        val phase = ToolPhase(transport.diagnostics)
        var anyStreamed = false
        val allReasoning = StringBuilder()

        for (round in 1..(ToolPhase.MAX_ROUNDS + 1)) {
            transport.checkCancelled(isCancelled)
            onStatus(if (phase.completingPlaylist) "正在核对工具处理结果..." else if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val body = JSONObject()
                .put("model", settings.model)
                .put("max_tokens", DEFAULT_MAX_TOKENS)
                .put("system", "$systemPrompt\n\n${phase.instruction}")
                .put("messages", JSONArray(workingMessages))
                .put("tools", if (phase.completingPlaylist) convertToolsToAnthropicFormat(AuraToolSchemas.playlistCompletionSchema()) else tools)
                .put("stream", true)
            applyAnthropicThinking(body, settings.effectiveReasoningEffort)

            var roundReasoningStarted = false
            val result = postMessagesStream(
                settings = settings,
                body = body,
                // 未归类文字流入过程区，正式工具字段仍是唯一执行依据。
                onDelta = onDraft,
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

            if (result.content.isNotEmpty()) onActivity(ConversationActivity(result.content, isRoundText = true))
            if (result.toolUses.isEmpty()) {
                if (phase.continueAfter(round, hasToolCalls = false)) {
                    if (result.contentBlocks.length() > 0) workingMessages.add(JSONObject().put("role", "assistant").put("content", result.contentBlocks))
                    workingMessages.add(JSONObject().put("role", "user").put("content", PLAYLIST_COMPLETION_CONTINUE))
                    continue
                }
                break
            }

            val assistantBlocks = result.contentBlocks
            val parsedUses = result.toolUses.map { it to parseToolArguments(it.inputJson) }
            workingMessages.add(JSONObject().put("role", "assistant").put("content", assistantBlocks))

            val toolResultBlocks = JSONArray()
            for ((use, args) in parsedUses) {
                transport.checkCancelled(isCancelled)
                val rejected = args == null || !phase.acceptsTool(use.name)
                val toolOutput = phase.executeTool(
                    registry = toolRegistry,
                    name = use.name,
                    args = args,
                    onStatus = onStatus,
                    onProposal = onProposal,
                    onPendingAction = onPendingAction,
                    onActivity = onActivity
                )
                toolResultBlocks.put(
                    JSONObject()
                        .put("type", "tool_result")
                        .put("tool_use_id", use.id)
                        .put("content", toolOutput)
                        .put("is_error", rejected)
                )
            }
            workingMessages.add(JSONObject().put("role", "user").put("content", toolResultBlocks))
            if (!phase.continueAfter(round, hasToolCalls = true)) break
        }

        transport.checkCancelled(isCancelled)
        onStatus("正在整理最终回复...")
        val summaryBody = JSONObject()
            .put("model", settings.model)
            .put("max_tokens", DEFAULT_MAX_TOKENS)
            .put("system", "$systemPrompt\n\n${finalReplyInstruction(phase.limitReached, phase.playlistCreated)}")
            .put("messages", JSONArray(workingMessages))
            .put("stream", true)
        applyAnthropicThinking(summaryBody, settings.effectiveReasoningEffort)
        var finalReasoningStarted = false
        val summary = postMessagesStream(
            settings = settings,
            body = summaryBody,
            onDelta = onDelta,
            onReasoning = { onStatus("正在深度思考...") },
            onReasoningDelta = { piece ->
                if (!finalReasoningStarted && allReasoning.isNotEmpty()) {
                    allReasoning.append("\n\n")
                    onReasoningDelta("\n\n")
                }
                finalReasoningStarted = true
                allReasoning.append(piece)
                onReasoningDelta(piece)
            },
            isCancelled = isCancelled
        )
        if (summary.streamedText) anyStreamed = true
        return LoopReply(
            text = summary.content.ifEmpty { if (phase.limitReached) "本次对话已达到插件的工具处理轮次上限，请查看已有操作结果和卡片。" else "模型未返回回答，请重试。" },
            streamed = anyStreamed,
            reasoning = allReasoning.toString().trim()
        )
    }

    private fun postMessagesStream(
        settings: AiSettings,
        body: JSONObject,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit,
        onReasoningDelta: (String) -> Unit,
        isCancelled: () -> Boolean
    ): AnthropicStreamResult {
        val endpoint = resolveAnthropicMessagesEndpoint(settings.effectiveBaseUrl())
        val conn = transport.openConnection(
            url = endpoint,
            method = "POST",
            apiKey = "",
            accept = "text/event-stream, application/json",
            connectTimeoutMs = 25_000,
            readTimeoutMs = 180_000,
            useBearerAuth = false,
            extraHeaders = authHeaders(settings.apiKey)
        )
        transport.setActiveConnection(conn)
        try {
            transport.checkCancelled(isCancelled)
            transport.writeRequestBody(conn, body)
            val status = transport.responseCode(conn)
            val contentType = conn.contentType.orEmpty().lowercase()

            if (status !in 200..299) {
                val errBody = transport.readResponseBody(conn, status)
                val errMsg = transport.extractErrorMessage(errBody).ifBlank { "HTTP $status" }
                throw IllegalStateException("Claude 请求失败（$status）：$errMsg")
            }

            conn.inputStream.use { inputStream ->
                if (contentType.contains("application/json")) {
                    val raw = inputStream.readBytes().toString(StandardCharsets.UTF_8)
                    return parseNonStreamAnthropicResponse(raw, onDelta, onReasoningDelta)
                }

                val accumulator = AnthropicSseAccumulator()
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
                    return parseNonStreamAnthropicResponse(rawFallback.toString(), onDelta, onReasoningDelta)
                }
                return accumulator.build()
            }
        } finally {
            transport.clearActiveConnection(conn)
            runCatching { conn.disconnect() }
        }
    }

    private fun parseNonStreamAnthropicResponse(
        raw: String,
        onDelta: (String) -> Unit,
        onReasoningDelta: (String) -> Unit
    ): AnthropicStreamResult {
        val json = JSONObject(raw)
        val contentArr = json.optJSONArray("content") ?: JSONArray()
        val textSb = StringBuilder()
        val thinkingSb = StringBuilder()
        val toolUses = mutableListOf<AnthropicToolUse>()

        for (i in 0 until contentArr.length()) {
            val block = contentArr.optJSONObject(i) ?: continue
            when (block.optString("type", "")) {
                "text" -> textSb.append(block.optString("text", ""))
                "thinking" -> thinkingSb.append(block.optString("thinking", ""))
                "tool_use" -> {
                    val name = block.optString("name", "")
                    if (name.isNotBlank()) {
                        toolUses.add(
                            AnthropicToolUse(
                                id = block.optString("id", "toolu_$i"),
                                name = name,
                                inputJson = block.optJSONObject("input")?.toString().orEmpty()
                            )
                        )
                    }
                }
            }
        }
        val thinking = thinkingSb.toString().trim()
        if (thinking.isNotEmpty()) {
            onReasoningDelta(thinking)
        }
        val text = textSb.toString().trim()
        val streamed = if (text.isNotEmpty() && toolUses.isEmpty()) {
            onDelta(text)
            true
        } else {
            false
        }
        return AnthropicStreamResult(
            content = text,
            reasoning = thinking,
            toolUses = toolUses,
            streamedText = streamed,
            contentBlocks = JSONArray(contentArr.toString())
        )
    }

    companion object {
        internal const val ANTHROPIC_VERSION = "2023-06-01"
        private const val DEFAULT_MAX_TOKENS = 4096
    }
}

internal fun buildAnthropicInitialMessages(
    historyMessages: List<JSONObject>,
    userMessage: String
): MutableList<JSONObject> {
    val result = mutableListOf<JSONObject>()
    for (msg in historyMessages) {
        val role = msg.optString("role", "").trim()
        val content = msg.optString("content", "").trim()
        if (role != "user" && role != "assistant") continue
        if (content.isEmpty()) continue
        // Anthropic 要求首条消息必须为 user 且角色严格交替
        if (result.isEmpty() && role != "user") continue
        if (result.isNotEmpty() && result.last().optString("role") == role) {
            val prev = result.last()
            prev.put("content", prev.optString("content") + "\n\n" + content)
        } else {
            result.add(JSONObject().put("role", role).put("content", content))
        }
    }
    if (result.isNotEmpty() && result.last().optString("role") == "user") {
        val prev = result.last()
        prev.put("content", prev.optString("content") + "\n\n" + userMessage)
    } else {
        result.add(JSONObject().put("role", "user").put("content", userMessage))
    }
    return result
}

internal fun convertToolsToAnthropicFormat(chatCompletionTools: JSONArray): JSONArray {
    val result = JSONArray()
    for (i in 0 until chatCompletionTools.length()) {
        val item = chatCompletionTools.optJSONObject(i) ?: continue
        val fn = item.optJSONObject("function") ?: continue
        val name = fn.optString("name", "").trim()
        if (name.isEmpty()) continue
        result.put(
            JSONObject()
                .put("name", name)
                .put("description", fn.optString("description", ""))
                .put(
                    "input_schema",
                    fn.optJSONObject("parameters")
                        ?: JSONObject().put("type", "object").put("properties", JSONObject())
                )
        )
    }
    return result
}

internal fun applyAnthropicThinking(body: JSONObject, effort: ReasoningEffort) {
    when (effort) {
        ReasoningEffort.DEFAULT -> Unit
        ReasoningEffort.OFF -> body.put("thinking", JSONObject().put("type", "disabled"))
        ReasoningEffort.LOW -> {
            body.put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", 2048))
            body.put("max_tokens", 6144)
        }
        ReasoningEffort.MEDIUM -> {
            body.put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", 6144))
            body.put("max_tokens", 10240)
        }
        ReasoningEffort.HIGH -> {
            body.put("thinking", JSONObject().put("type", "enabled").put("budget_tokens", 12288))
            body.put("max_tokens", 16384)
        }
    }
}

internal fun resolveAnthropicMessagesEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim().trimEnd('/')
    return when {
        trimmed.endsWith("/messages") -> trimmed
        trimmed.endsWith("/v1") -> "$trimmed/messages"
        else -> "$trimmed/v1/messages"
    }
}

internal fun resolveAnthropicModelsEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim().trimEnd('/')
    return when {
        trimmed.endsWith("/models") -> trimmed
        trimmed.endsWith("/messages") -> trimmed.removeSuffix("/messages") + "/models"
        trimmed.endsWith("/v1") -> "$trimmed/models"
        else -> "$trimmed/v1/models"
    }
}
