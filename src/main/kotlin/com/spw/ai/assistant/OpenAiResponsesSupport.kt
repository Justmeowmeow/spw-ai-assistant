package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

internal data class ResponsesFunctionCall(
    val callId: String,
    val name: String,
    val arguments: String
)

internal data class ResponsesStreamResult(
    val content: String,
    val functionCalls: List<ResponsesFunctionCall>,
    val streamedText: Boolean,
    val reasoning: String = "",
    val outputItems: List<JSONObject> = emptyList(),
    val incomplete: Boolean = false
)

/**
 * 解析 OpenAI Responses API（POST /v1/responses, stream=true）的 SSE 事件流：
 * - `response.output_text.delta`：正文增量
 * - `response.reasoning_summary_text.delta` / `response.reasoning.delta`：深度思考增量
 * - `response.output_item.added` / `response.function_call_arguments.delta` / `done` / `response.output_item.done`：工具调用组装
 * - `response.failed` / `error`：错误抛出
 */
internal class ResponsesSseAccumulator {
    private val contentBuilder = StringBuilder()
    private val reasoningBuilder = StringBuilder()
    private val callsByKey = LinkedHashMap<String, CallBuilder>()
    private val keyByOutputIndex = HashMap<Int, String>()
    private val outputByIndex = java.util.TreeMap<Int, JSONObject>()
    private var completed = false
    private var truncated = false
    var streamedText: Boolean = false
        private set
    var sawReasoning: Boolean = false
        private set

    private class CallBuilder(
        var callId: String = "",
        var name: String = "",
        val arguments: StringBuilder = StringBuilder()
    )

    fun acceptDataLine(
        data: String,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit = {},
        onReasoningDelta: (String) -> Unit = {},
        onUsage: (JSONObject) -> Unit = {},
        onWebSearch: () -> Unit = {}
    ): Boolean {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == "[DONE]") { completed = true; return true }

        val event = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        event.optJSONObject("response")?.optJSONObject("usage")?.let(onUsage)
        when (event.optString("type", "")) {
            "response.output_text.delta" -> {
                val delta = event.optString("delta", "")
                if (delta.isNotEmpty()) {
                    contentBuilder.append(delta)
                    streamedText = true
                    onDelta(delta)
                }
            }

            "response.reasoning_summary_text.delta",
            "response.reasoning.delta" -> {
                val delta = event.optString("delta", "")
                if (!sawReasoning && contentBuilder.isEmpty()) {
                    sawReasoning = true
                    onReasoning()
                }
                if (delta.isNotEmpty()) {
                    reasoningBuilder.append(delta)
                    onReasoningDelta(delta)
                }
            }

            "response.output_item.added" -> {
                val item = event.optJSONObject("item") ?: return false
                when (item.optString("type")) {
                    "web_search_call" -> onWebSearch()
                    "function_call" -> {
                        val outIdx = event.optInt("output_index", -1)
                        val key = item.optString("id", "").ifBlank { "out_$outIdx" }
                        if (outIdx >= 0) keyByOutputIndex[outIdx] = key
                        val b = callsByKey.getOrPut(key) { CallBuilder() }
                        val cid = item.optString("call_id", "")
                        if (cid.isNotBlank()) b.callId = cid
                        val fnName = item.optString("name", "")
                        if (fnName.isNotBlank()) b.name = fnName
                        val initialArgs = item.optString("arguments", "")
                        if (initialArgs.isNotEmpty() && b.arguments.isEmpty()) {
                            b.arguments.append(initialArgs)
                        }
                    }
                }
            }

            "response.web_search_call.in_progress",
            "response.web_search_call.searching" -> onWebSearch()

            "response.function_call_arguments.delta" -> {
                val outIdx = event.optInt("output_index", -1)
                val itemId = event.optString("item_id", "")
                val key = itemId.ifBlank { keyByOutputIndex[outIdx].orEmpty() }.ifBlank { "out_$outIdx" }
                val b = callsByKey.getOrPut(key) { CallBuilder() }
                val delta = event.optString("delta", "")
                if (delta.isNotEmpty()) b.arguments.append(delta)
            }

            "response.function_call_arguments.done" -> {
                val outIdx = event.optInt("output_index", -1)
                val itemId = event.optString("item_id", "")
                val key = itemId.ifBlank { keyByOutputIndex[outIdx].orEmpty() }.ifBlank { "out_$outIdx" }
                val b = callsByKey.getOrPut(key) { CallBuilder() }
                val fullArgs = event.optString("arguments", "")
                if (fullArgs.isNotEmpty()) {
                    b.arguments.setLength(0)
                    b.arguments.append(fullArgs)
                }
                val fnName = event.optString("name", "")
                if (fnName.isNotBlank()) b.name = fnName
            }

            "response.output_item.done" -> {
                val item = event.optJSONObject("item") ?: return false
                val outputIndex = event.optInt("output_index", outputByIndex.size)
                outputByIndex[outputIndex] = JSONObject(item.toString())
                if (item.optString("type") == "function_call") {
                    val outIdx = event.optInt("output_index", -1)
                    val key = item.optString("id", "").ifBlank { keyByOutputIndex[outIdx].orEmpty() }.ifBlank { "out_$outIdx" }
                    val b = callsByKey.getOrPut(key) { CallBuilder() }
                    val cid = item.optString("call_id", "")
                    if (cid.isNotBlank()) b.callId = cid
                    val fnName = item.optString("name", "")
                    if (fnName.isNotBlank()) b.name = fnName
                    val fullArgs = item.optString("arguments", "")
                    if (fullArgs.isNotEmpty()) {
                        b.arguments.setLength(0)
                        b.arguments.append(fullArgs)
                    }
                }
            }

            "response.completed", "response.incomplete" -> {
                completed = true
                truncated = event.optString("type") == "response.incomplete"
                val output = event.optJSONObject("response")?.optJSONArray("output")
                if (output != null) {
                    outputByIndex.clear()
                    callsByKey.clear()
                    keyByOutputIndex.clear()
                    for (i in 0 until output.length()) {
                        val item = output.optJSONObject(i) ?: continue
                        // 完成帧可补全丢失的 done 事件，但不重复展示已有增量。
                        acceptDataLine(JSONObject().put("type", "response.output_item.done").put("output_index", i).put("item", item).toString(), {}, {}, {})
                    }
                    if (contentBuilder.isEmpty()) {
                        for (item in outputByIndex.values) {
                            if (item.optString("type") != "message") continue
                            val parts = item.optJSONArray("content") ?: continue
                            for (i in 0 until parts.length()) {
                                val part = parts.optJSONObject(i) ?: continue
                                if (part.optString("type") == "output_text") {
                                    val text = part.optString("text")
                                    contentBuilder.append(text)
                                    onDelta(text)
                                }
                            }
                        }
                    }
                }
                return true
            }

            "response.failed" -> {
                val errMsg = event.optJSONObject("response")
                    ?.optJSONObject("error")
                    ?.optString("message", "")
                    ?.takeIf { it.isNotBlank() }
                    ?: "ChatGPT Responses 请求执行失败"
                throw IllegalStateException("ChatGPT 请求失败：$errMsg")
            }

            "error" -> {
                val errMsg = event.optJSONObject("error")?.optString("message", "")
                    ?.takeIf { it.isNotBlank() }
                    ?: event.optString("message", "").ifBlank { "未知流式错误" }
                throw IllegalStateException("ChatGPT 请求失败：$errMsg")
            }
        }
        return false
    }

    fun build(): ResponsesStreamResult {
        val calls = callsByKey.entries.mapIndexedNotNull { idx, (_, b) ->
            if (b.name.isBlank()) return@mapIndexedNotNull null
            ResponsesFunctionCall(
                callId = b.callId.ifBlank { "call_$idx" },
                name = b.name,
                arguments = b.arguments.toString()
            )
        }
        return ResponsesStreamResult(
            content = contentBuilder.toString().trim(),
            functionCalls = calls,
            streamedText = streamedText,
            reasoning = reasoningBuilder.toString().trim(),
            outputItems = buildList {
                addAll(outputByIndex.values)
                if (none { it.optString("type") == "message" } && contentBuilder.isNotBlank())
                    add(JSONObject().put("role", "assistant").put("content", contentBuilder.toString()))
                for (call in calls) {
                    if (none { it.optString("type") == "function_call" && it.optString("call_id") == call.callId })
                        add(JSONObject().put("type", "function_call").put("call_id", call.callId).put("name", call.name).put("arguments", call.arguments))
                }
            },
            incomplete = !completed || truncated
        )
    }
}

/**
 * 封装 OpenAI SIWC（ChatGPT 订阅 OAuth）所需的 `/v1/models` 与 `/v1/responses` 无状态多轮工具调用。
 */
internal class OpenAiResponsesRunner(
    private val transport: LlmHttpTransport,
    private val toolRegistry: AuraToolRegistry,
    private val forceApiKeyAuth: Boolean,
    private val tokenProvider: (forceRefresh: Boolean) -> String
) {
    constructor(
        transport: LlmHttpTransport,
        toolRegistry: AuraToolRegistry,
        tokenProvider: (forceRefresh: Boolean) -> String
    ) : this(transport, toolRegistry, false, tokenProvider)
    fun fetchModels(endpoint: String, parseModels: (String) -> List<String>): List<String> {
        var attempt = 0
        while (attempt < 2) {
            val token = tokenProvider(attempt > 0)
            val conn = transport.openConnection(
                url = endpoint,
                method = "GET",
                apiKey = token,
                accept = "application/json",
                connectTimeoutMs = 15_000,
                readTimeoutMs = 30_000
            )
            try {
                val status = transport.responseCode(conn)
                val body = transport.readResponseBody(conn, status)
                if (status == 401 && attempt == 0) {
                    transport.diagnostics?.authRetry()
                    attempt++
                    continue
                }
                if (status !in 200..299) {
                    val errMsg = transport.extractErrorMessage(body).ifBlank { "HTTP $status" }
                    throw IllegalStateException("获取 ChatGPT 订阅模型列表失败（$status）：$errMsg")
                }
                return parseModels(body)
            } finally {
                transport.clearActiveConnection(conn)
                conn.disconnect()
            }
        }
        throw IllegalStateException("ChatGPT 登录令牌校验失败，请重新点击「使用 ChatGPT 登录」。")
    }

    private fun usesApiKey(settings: AiSettings): Boolean =
        forceApiKeyAuth || settings.provider == ApiProvider.OPENAI

    private fun resolveToken(settings: AiSettings, forceRefresh: Boolean): String =
        if (usesApiKey(settings)) settings.apiKey else tokenProvider(forceRefresh)

    private fun providerLabel(settings: AiSettings): String =
        if (usesApiKey(settings)) "OpenAI" else "ChatGPT 订阅"

    fun testConnection(settings: AiSettings): String {
        val startedAt = System.currentTimeMillis()
        val body = JSONObject()
            .put("model", settings.model)
            .put("instructions", "你是连接测试助手。")
            .put("input", "请只回复 OK")
            .put("store", false)
            .put("stream", true)
        val result = postResponsesStream(
            settings = settings,
            body = body,
            onDelta = {},
            onReasoning = {},
            isCancelled = { false }
        )
        val elapsed = System.currentTimeMillis() - startedAt
        val reply = result.content.ifBlank { "OK" }.take(40)
        return "${providerLabel(settings)}连接成功（${elapsed} ms），模型 ${settings.model} 回复：$reply"
    }

    fun runToolLoop(
        instructions: String,
        inputItems: MutableList<JSONObject>,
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
        val baseTools = convertToolsToResponsesFormat(toolRegistry.buildChatCompletionToolsSchema())
        var webSearchEnabled = true
        val phase = ToolPhase(transport.diagnostics)
        val allReasoning = StringBuilder()

        for (round in 1..ToolPhase.MAX_ROUNDS) {
            transport.checkCancelled(isCancelled)
            onStatus(if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val tools = if (webSearchEnabled) ProviderWebSearch.appendResponsesWebSearch(baseTools) else baseTools
            val body = JSONObject()
                .put("model", settings.model)
                .put("instructions", "$instructions\n\n$TOOL_LOOP_INSTRUCTION")
                .put("input", JSONArray(inputItems))
                .put("tools", tools)
                .put("store", false)
                .put("include", JSONArray().put("reasoning.encrypted_content"))
                .put("stream", true)
            applyResponsesReasoningEffort(body, settings.effectiveReasoningEffort)

            var roundReasoningStarted = false
            var roundWebSearchReported = false
            val result = postResponsesStream(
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
                onWebSearch = {
                    onStatus("正在联网搜索...")
                    if (!roundWebSearchReported) {
                        roundWebSearchReported = true
                        onActivity(ConversationActivity("联网搜索", "web_search_$round", ProviderWebSearch.RESPONSES_WEB_SEARCH_TYPE, ActivityStatus.COMPLETE))
                    }
                },
                onWebSearchDisabled = { webSearchEnabled = false },
                isCancelled = isCancelled
            )
            transport.checkCancelled(isCancelled)
            val canContinue = phase.continueAfter(round, result.functionCalls.isNotEmpty())
            if (result.incomplete || result.functionCalls.isEmpty()) {
                val text = if (result.incomplete) listOf(result.content, INCOMPLETE_REPLY_NOTICE).filter { it.isNotBlank() }.joinToString("\n\n") else result.content
                return transport.commitReply(text, allReasoning.toString(), onDelta, isCancelled)
            }
            if (result.content.isNotBlank()) onActivity(ConversationActivity(result.content, isRoundText = true))
            // 回传原始协议项（含加密推理）；不从展示摘要重建推理。
            inputItems.addAll(result.outputItems)

            for (fc in result.functionCalls) {
                transport.checkCancelled(isCancelled)
                val args = parseToolArguments(fc.arguments)
                val toolResult = phase.executeTool(
                    registry = toolRegistry,
                    name = fc.name,
                    args = args,
                    onStatus = onStatus,
                    onProposal = onProposal,
                    onPendingAction = onPendingAction,
                    onActivity = onActivity
                )
                inputItems.add(
                    JSONObject()
                        .put("type", "function_call_output")
                        .put("call_id", fc.callId)
                        .put("output", toolResult)
                )
            }
            if (!canContinue) break
        }

        return transport.commitReply(phase.limitReply(), allReasoning.toString(), onDelta, isCancelled)
    }

    private fun postResponsesStream(
        settings: AiSettings,
        body: JSONObject,
        onDelta: (String) -> Unit,
        onReasoning: () -> Unit,
        onReasoningDelta: (String) -> Unit = {},
        onWebSearch: () -> Unit = {},
        onWebSearchDisabled: () -> Unit = {},
        isCancelled: () -> Boolean
    ): ResponsesStreamResult {
        val endpoint = resolveResponsesEndpoint(settings.effectiveBaseUrl())
        val allowOAuthRefresh = !usesApiKey(settings)
        val maxAttempts = if (allowOAuthRefresh) 2 else 1
        var attempt = 0
        while (attempt < maxAttempts) {
            transport.checkCancelled(isCancelled)
            val token = resolveToken(settings, attempt > 0)
            val conn = transport.openConnection(
                url = endpoint,
                method = "POST",
                apiKey = token,
                accept = "text/event-stream",
                connectTimeoutMs = 25_000,
                readTimeoutMs = 180_000
            )
            transport.setActiveConnection(conn)
            try {
                transport.writeRequestBody(conn, body)
                val status = transport.responseCode(conn)
                if (status == 401 && attempt == 0 && allowOAuthRefresh) {
                    transport.readResponseBody(conn, status)
                    transport.diagnostics?.authRetry()
                    attempt++
                    continue
                }
                if (status !in 200..299) {
                    val errBody = transport.readResponseBody(conn, status)
                    if (status in 400..422 && ProviderWebSearch.hasResponsesWebSearch(body) &&
                        ProviderWebSearch.isWebSearchCompatibilityError(status, errBody)) {
                        AuraLog.warn("Responses 内置联网搜索参数被拒绝（HTTP $status），已自动剥离并重试。")
                        onWebSearchDisabled()
                        val stripped = ProviderWebSearch.stripResponsesWebSearch(body)
                        transport.diagnostics?.compatibilityRetry()
                        transport.finishRequest(conn)
                        return postResponsesStream(
                            settings = settings,
                            body = stripped,
                            onDelta = onDelta,
                            onReasoning = onReasoning,
                            onReasoningDelta = onReasoningDelta,
                            onWebSearch = onWebSearch,
                            onWebSearchDisabled = onWebSearchDisabled,
                            isCancelled = isCancelled
                        )
                    }
                    if (status in 400..422 && body.has("reasoning") && errBody.contains("reasoning", ignoreCase = true) &&
                        listOf("unsupported", "not support", "unknown", "unrecognized", "extra").any { errBody.contains(it, ignoreCase = true) }) {
                        val stripped = JSONObject(body.toString()).apply { remove("reasoning") }
                        transport.diagnostics?.compatibilityRetry()
                        transport.finishRequest(conn)
                        return postResponsesStream(
                            settings = settings,
                            body = stripped,
                            onDelta = onDelta,
                            onReasoning = onReasoning,
                            onReasoningDelta = onReasoningDelta,
                            onWebSearch = onWebSearch,
                            onWebSearchDisabled = onWebSearchDisabled,
                            isCancelled = isCancelled
                        )
                    }
                    val errMsg = transport.extractErrorMessage(errBody).ifBlank { "HTTP $status" }
                    throw IllegalStateException("${providerLabel(settings)} Responses 请求失败（$status）：$errMsg")
                }

                val accumulator = ResponsesSseAccumulator()
                BufferedReader(InputStreamReader(conn.inputStream, StandardCharsets.UTF_8)).use { reader ->
                    while (true) {
                        transport.checkCancelled(isCancelled)
                        val line = reader.readLine() ?: break
                        val trimmed = line.trim()
                        if (trimmed.startsWith("data:")) {
                            val data = trimmed.removePrefix("data:").trim()
                            val done = accumulator.acceptDataLine(data, { piece ->
                                transport.receivedText(conn, piece)
                                onDelta(piece)
                            }, onReasoning, onReasoningDelta, { usage -> transport.recordUsage(conn, usage, "responses") }, onWebSearch)
                            if (done) break
                        }
                    }
                }
                return accumulator.build()
            } finally {
                transport.clearActiveConnection(conn)
                runCatching { conn.disconnect() }
            }
        }
        throw IllegalStateException("ChatGPT 登录令牌校验失败，请重新点击「使用 ChatGPT 登录」。")
    }
}

internal fun convertToolsToResponsesFormat(chatCompletionTools: JSONArray): JSONArray {
    val result = JSONArray()
    for (i in 0 until chatCompletionTools.length()) {
        val item = chatCompletionTools.optJSONObject(i) ?: continue
        val fn = item.optJSONObject("function") ?: continue
        result.put(
            JSONObject()
                .put("type", "function")
                .put("name", fn.optString("name"))
                .put("description", fn.optString("description"))
                // 定时工具转发目标工具的开放参数对象，不能被自动收紧为空对象。
                .put("strict", false)
                .put(
                    "parameters",
                    fn.optJSONObject("parameters") ?: JSONObject().put("type", "object").put("properties", JSONObject())
                )
        )
    }
    return result
}

internal fun applyResponsesReasoningEffort(body: JSONObject, effort: ReasoningEffort) {
    when (effort) {
        ReasoningEffort.DEFAULT -> Unit
        ReasoningEffort.OFF -> body.put("reasoning", JSONObject().put("effort", "none"))
        ReasoningEffort.LOW -> body.put("reasoning", JSONObject().put("effort", "low"))
        ReasoningEffort.MEDIUM -> body.put("reasoning", JSONObject().put("effort", "medium"))
        ReasoningEffort.HIGH -> body.put("reasoning", JSONObject().put("effort", "high"))
    }
}

internal fun resolveResponsesEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim().trimEnd('/')
    return when {
        trimmed.endsWith("/responses") -> trimmed
        trimmed.endsWith("/chat/completions") -> trimmed.removeSuffix("/chat/completions") + "/responses"
        else -> "$trimmed/responses"
    }
}
