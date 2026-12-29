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
    val reasoning: String = "",
    val pendingActions: List<PendingHostAction> = emptyList()
)

interface ModelCatalog {
    fun fetchModels(settings: AiSettings): List<String>
    fun testConnection(settings: AiSettings): String
}

class OpenAiClient private constructor(
    private val libraryService: LibraryService,
    private val chatGptTokenProvider: (forceRefresh: Boolean) -> String,
    private val toolRegistry: AuraToolRegistry,
    private val transport: LlmHttpTransport,
    private val diagnosticsSink: (JSONObject) -> Unit = { AuraLog.info("request_metrics $it") }
) : ConversationEngine, ModelCatalog {
    internal constructor(
        libraryService: LibraryService,
        toolRegistry: AuraToolRegistry,
        chatGptTokenProvider: (Boolean) -> String
    ) : this(libraryService, chatGptTokenProvider, toolRegistry, LlmHttpTransport())

    internal constructor(
        libraryService: LibraryService,
        toolRegistry: AuraToolRegistry,
        chatGptTokenProvider: (Boolean) -> String,
        diagnosticsSink: (JSONObject) -> Unit
    ) : this(libraryService, chatGptTokenProvider, toolRegistry, LlmHttpTransport(), diagnosticsSink)

    constructor(
        libraryService: LibraryService,
        chatGptTokenProvider: (forceRefresh: Boolean) -> String = {
            throw IllegalStateException("尚未初始化 ChatGPT OAuth 认证服务。")
        },
        hostActions: AuraHostActions = SpwAuraHostActions
    ) : this(libraryService, chatGptTokenProvider, AuraToolRegistry(libraryService, hostActions), LlmHttpTransport())

    override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
        val diagnostics = RequestDiagnostics()
        val protocol = when {
            request.settings.isAnthropic() -> "anthropic"
            request.settings.usesOpenAiResponses() -> "responses"
            else -> "chat_completions"
        }
        var outcome = "failed"
        try {
            request.cancellation.check()
            libraryService.ensureLoaded()
            request.cancellation.check()
            val snapshot = libraryService.snapshot()
            // 每次请求独占协议运行状态与连接；共享工具端口和提案服务，不共享可变对话历史。
            val session = OpenAiClient(
                libraryService.forSnapshot(snapshot), chatGptTokenProvider,
                toolRegistry.forSnapshot(snapshot, request.sessionId),
                LlmHttpTransport(request.cancellation, diagnostics)
            )
            val reply = session.sendMessage(request.prompt, request.settings, request.history,
                events.onStatus, { piece ->
                    diagnostics.finalText(piece)
                    events.onDelta(piece)
                }, events.onReasoningDelta, events.onActivity, events.onDraft) { request.cancellation.isCancelled }
            request.cancellation.check()
            val result = ConversationResult(reply, request.history + listOf(
                JSONObject().put("role", "user").put("content", request.prompt),
                JSONObject().put("role", "assistant").put("content", reply.text)
            ))
            outcome = "returned"
            return result
        } catch (error: InterruptedException) {
            outcome = "cancelled"
            throw error
        } finally {
            if (request.cancellation.isCancelled || Thread.currentThread().isInterrupted) outcome = "cancelled"
            diagnosticsSink(diagnostics.report(protocol, outcome))
        }
    }
    private val responsesRunner = OpenAiResponsesRunner(transport, toolRegistry, chatGptTokenProvider)
    private val anthropicRunner = AnthropicRunner(transport, toolRegistry)

    internal fun toolRegistry(): AuraToolRegistry = toolRegistry

    override fun fetchModels(settings: AiSettings): List<String> {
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
            val status = transport.responseCode(conn)
            val body = transport.readResponseBody(conn, status)
            if (status !in 200..299) {
                val errMsg = transport.extractErrorMessage(body).ifBlank { "HTTP $status" }
                throw IllegalStateException("获取模型列表失败（$status）：$errMsg")
            }
            parseModelIds(body)
        } finally {
            transport.clearActiveConnection(conn)
            conn.disconnect()
        }
    }

    override fun testConnection(settings: AiSettings): String {
        if (settings.isAnthropic()) {
            return anthropicRunner.testConnection(settings)
        }
        if (settings.usesOpenAiResponses()) {
            if (!settings.isChatGptSubscription() && settings.requiresApiKey() && settings.apiKey.isBlank()) {
                throw IllegalStateException("请先填写 API Key 再测试连接（本地 Ollama 可留空）。")
            }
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

    private fun sendMessage(
        userMessage: String,
        settings: AiSettings,
        history: List<JSONObject>,
        onStatus: (String) -> Unit,
        onDelta: (String) -> Unit = {},
        onReasoningDelta: (String) -> Unit = {},
        onActivity: (ConversationActivity) -> Unit = {},
        onDraft: (String) -> Unit = {},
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
            var latestProposal: PlaylistProposal? = null
            val pendingActions = mutableListOf<PendingHostAction>()
            val loopReply = anthropicRunner.runToolLoop(
                systemPrompt = systemPrompt,
                historyMessages = history,
                userMessage = userMessage,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it },
                onPendingAction = { pendingActions.add(it) },
                onActivity = onActivity,
                onDraft = onDraft
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(loopReply.text)
            }
            return ChatReply(
                text = loopReply.text,
                proposal = latestProposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning,
                pendingActions = pendingActions.toList()
            )
        }

        if (settings.usesOpenAiResponses()) {
            val inputItems = history.toMutableList()
            inputItems.add(userObj)

            var latestProposal: PlaylistProposal? = null
            val pendingActions = mutableListOf<PendingHostAction>()
            val loopReply = responsesRunner.runToolLoop(
                instructions = systemPrompt,
                inputItems = inputItems,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it },
                onPendingAction = { pendingActions.add(it) },
                onActivity = onActivity,
                onDraft = onDraft
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(loopReply.text)
            }
            return ChatReply(
                text = loopReply.text,
                proposal = latestProposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning,
                pendingActions = pendingActions.toList()
            )
        }

        val workingMessages = mutableListOf<JSONObject>()
        workingMessages.add(JSONObject().put("role", "system").put("content", systemPrompt))
        workingMessages.addAll(history)
        workingMessages.add(userObj)

        var latestProposal: PlaylistProposal? = null
        val pendingActions = mutableListOf<PendingHostAction>()

        return try {
            val loopReply = runToolLoop(
                workingMessages = workingMessages,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled,
                onProposal = { latestProposal = it },
                onPendingAction = { pendingActions.add(it) },
                onActivity = onActivity,
                onDraft = onDraft
            )
            if (latestProposal == null) {
                latestProposal = parseFallbackProposal(loopReply.text)
            }
            ChatReply(
                text = loopReply.text,
                proposal = latestProposal,
                streamed = loopReply.streamed,
                reasoning = loopReply.reasoning,
                pendingActions = pendingActions.toList()
            )
        } catch (_: ToolUnsupportedException) {
            transport.diagnostics?.compatibilityRetry()
            onStatus("当前模型不支持 Tool Calling，自动切换为兼容模式...")
            val loopReply = runFallbackMode(
                userMessage = userMessage,
                history = history,
                settings = settings,
                onStatus = onStatus,
                onDelta = onDelta,
                onReasoningDelta = onReasoningDelta,
                isCancelled = isCancelled
            )
            val proposal = parseFallbackProposal(loopReply.text)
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
        onProposal: (PlaylistProposal) -> Unit,
        onPendingAction: (PendingHostAction) -> Unit = {},
        onActivity: (ConversationActivity) -> Unit = {},
        onDraft: (String) -> Unit = {}
    ): LoopReply {
        val baseTools = toolRegistry.buildChatCompletionToolsSchema()
        var webSearchEnabled = ProviderWebSearch.supportsChatCompletionWebSearch(settings.provider)
        val phase = ToolPhase(transport.diagnostics)
        val allReasoning = StringBuilder()

        // 与 Responses / Anthropic 协议一致，将工具阶段指令并入首条 system 消息，避免末尾追加第二条 system 干扰缓存与内置联网工具。
        fun toolPhaseMessages(): JSONArray {
            val result = JSONArray()
            if (workingMessages.isNotEmpty() && workingMessages[0].optString("role") == "system") {
                val mergedSystem = JSONObject(workingMessages[0].toString())
                    .put("content", workingMessages[0].optString("content") + "\n\n" + TOOL_LOOP_INSTRUCTION)
                result.put(mergedSystem)
                for (i in 1 until workingMessages.size) {
                    result.put(workingMessages[i])
                }
            } else {
                result.put(JSONObject().put("role", "system").put("content", TOOL_LOOP_INSTRUCTION))
                for (msg in workingMessages) {
                    result.put(msg)
                }
            }
            return result
        }

        for (round in 1..ToolPhase.MAX_ROUNDS) {
            transport.checkCancelled(isCancelled)
            onStatus(if (round == 1) "正在思考..." else "正在结合曲库数据整理回复（第 $round 步）...")
            val body = JSONObject()
                .put("model", settings.model)
                .put("messages", toolPhaseMessages())
                .put("tools", JSONArray(baseTools.toString()))
                .put("tool_choice", "auto")
                .put("stream", true)
            if (settings.providerId in setOf(ApiProvider.OPENAI.id, ApiProvider.DEEPSEEK.id))
                body.put("stream_options", JSONObject().put("include_usage", true))
            applyChatCompletionReasoningEffort(body, settings.effectiveReasoningEffort)
            if (webSearchEnabled) {
                ProviderWebSearch.applyChatCompletionWebSearch(body, settings.provider)
            }

            var roundReasoningStarted = false
            var roundWebSearchReported = false
            val result = postChatCompletionStream(
                    settings = settings,
                    body = body,
                    allowToolFallback = round == 1,
                    // 本轮普通文字先缓冲，轮末有无工具决定其归属。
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
                            onActivity(ConversationActivity("联网搜索", "web_search_$round", "web_search", ActivityStatus.COMPLETE))
                        }
                    },
                    onWebSearchDisabled = { webSearchEnabled = false },
                    isCancelled = isCancelled
                )
            transport.checkCancelled(isCancelled)
            val toolCalls = result.toolCalls
            val hasTools = toolCalls != null && toolCalls.length() > 0
            val canContinue = phase.continueAfter(round, hasTools)
            if (result.incomplete || !hasTools) {
                val text = if (result.incomplete) listOf(result.content, INCOMPLETE_REPLY_NOTICE).filter { it.isNotBlank() }.joinToString("\n\n")
                    else finishChatText(result) {}
                return transport.commitReply(text, allReasoning.toString(), onDelta, isCancelled)
            }
            if (result.content.isNotBlank()) onActivity(ConversationActivity(result.content, isRoundText = true))

            workingMessages.add(
                JSONObject()
                    .put("role", "assistant")
                    .put("content", result.content.ifEmpty { JSONObject.NULL })
                    .put("tool_calls", toolCalls)
                    .apply { if (result.reasoning.isNotEmpty()) put("reasoning_content", result.reasoning) }
            )

            for (i in 0 until toolCalls.length()) {
                transport.checkCancelled(isCancelled)
                val tc = toolCalls.getJSONObject(i)
                val callId = tc.optString("id", "call_$i")
                val func = tc.getJSONObject("function")
                val funcName = func.getString("name")
                val rawArgs = func.opt("arguments") as? String ?: ""

                // Moonshot 内置 $web_search 协议：由客户端原样回传参数，服务端下一轮自动执行搜索。
                if (settings.provider == ApiProvider.MOONSHOT && funcName == ProviderWebSearch.MOONSHOT_WEB_SEARCH_NAME) {
                    onStatus("正在联网搜索...")
                    onActivity(ConversationActivity("联网搜索", callId, funcName, ActivityStatus.COMPLETE))
                    workingMessages.add(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", callId)
                            .put("name", funcName)
                            .put("content", rawArgs.ifBlank { "{}" })
                    )
                    continue
                }

                val args = parseToolArguments(rawArgs)

                val toolResult = phase.executeTool(
                    registry = toolRegistry,
                    name = funcName,
                    args = args,
                    onStatus = onStatus,
                    onProposal = onProposal,
                    onPendingAction = onPendingAction,
                    onActivity = onActivity
                )
                workingMessages.add(
                    JSONObject()
                        .put("role", "tool")
                        .put("tool_call_id", callId)
                        .put("content", toolResult)
                )
            }
            if (!canContinue) break
        }

        return transport.commitReply(phase.limitReply(), allReasoning.toString(), onDelta, isCancelled)
    }

    private fun runFallbackMode(
        userMessage: String,
        history: List<JSONObject>,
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
        msgs.addAll(history)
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
            onDelta = {},
            onReasoning = { onStatus("正在深度思考...") },
            onReasoningDelta = onReasoningDelta,
            isCancelled = isCancelled
        )
        val text = if (result.incomplete) listOf(result.content, INCOMPLETE_REPLY_NOTICE).filter { it.isNotBlank() }.joinToString("\n\n")
            else finishChatText(result) {}
        return transport.commitReply(text, result.reasoning, onDelta, isCancelled)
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
            val status = transport.responseCode(conn)
            val respBody = transport.readResponseBody(conn, status)
            handleHttpErrorIfNeeded(status, respBody, allowToolFallback)
            JSONObject(respBody)
        } finally {
            transport.clearActiveConnection(conn)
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
        onWebSearch: () -> Unit = {},
        onWebSearchDisabled: () -> Unit = {},
        isCancelled: () -> Boolean
    ): StreamCompletionResult {
        val text = ChatCompletionText { piece -> onDelta(piece) }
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
            val status = transport.responseCode(conn)
            val contentType = conn.contentType.orEmpty().lowercase()

            if (status !in 200..299) {
                val errBody = transport.readResponseBody(conn, status)
                // 若当前模型/网关拒绝内置联网搜索字段，先剥离联网参数并重试一次，避免误触发无工具兼容模式
                if (status in 400..422 && ProviderWebSearch.hasChatCompletionWebSearch(body) &&
                    ProviderWebSearch.isWebSearchCompatibilityError(status, errBody)) {
                    AuraLog.warn("内置联网搜索参数被当前模型/网关拒绝（HTTP $status），已自动剥离并重试。")
                    onWebSearchDisabled()
                    val stripped = ProviderWebSearch.stripChatCompletionWebSearch(body)
                    transport.diagnostics?.compatibilityRetry()
                    transport.finishRequest(conn)
                    return postChatCompletionStream(
                        settings = settings,
                        body = stripped,
                        allowToolFallback = allowToolFallback,
                        onDelta = onDelta,
                        onReasoning = onReasoning,
                        onReasoningDelta = onReasoningDelta,
                        onWebSearch = onWebSearch,
                        onWebSearchDisabled = onWebSearchDisabled,
                        isCancelled = isCancelled
                    )
                }
                // 若当前厂商或模型不接受 reasoning_effort 参数，自动去掉该字段重试一次，避免中断对话
                if (status in 400..422 && body.has("reasoning_effort")) {
                    val lowerErr = errBody.lowercase()
                    if (lowerErr.contains("reasoning") && (lowerErr.contains("unsupported") || lowerErr.contains("not support") ||
                        lowerErr.contains("unknown") || lowerErr.contains("unrecognized") || lowerErr.contains("extra"))) {
                        val stripped = JSONObject(body.toString()).apply { remove("reasoning_effort") }
                        // 失败响应已读完，重试的耗时不能再次计入这次尝试。
                        transport.diagnostics?.compatibilityRetry()
                        transport.finishRequest(conn)
                        return postChatCompletionStream(
                            settings = settings,
                            body = stripped,
                            allowToolFallback = allowToolFallback,
                            onDelta = onDelta,
                            onReasoning = onReasoning,
                            onReasoningDelta = onReasoningDelta,
                            onWebSearch = onWebSearch,
                            onWebSearchDisabled = onWebSearchDisabled,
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
                    transport.recordUsage(conn, JSONObject(raw).optJSONObject("usage") ?: JSONObject(), "chat_completions")
                    return text.finish(parseNonStreamResponse(raw, { piece -> transport.receivedText(conn, piece); text.append(piece) }, onReasoningDelta))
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
                        val done = accumulator.acceptDataLine(data, { piece ->
                            transport.receivedText(conn, piece)
                            text.append(piece)
                        }, onReasoning, onReasoningDelta, { usage -> transport.recordUsage(conn, usage, "chat_completions") }, onWebSearch)
                        if (done) break
                    }
                }

                if (rawFallback.isNotEmpty()) {
                    transport.recordUsage(conn, JSONObject(rawFallback.toString()).optJSONObject("usage") ?: JSONObject(), "chat_completions")
                    return text.finish(parseNonStreamResponse(rawFallback.toString(), { piece -> transport.receivedText(conn, piece); text.append(piece) }, onReasoningDelta))
                }
                return text.finish(accumulator.build())
            }
        } finally {
            transport.clearActiveConnection(conn)
            runCatching { conn.disconnect() }
        }
    }

    private fun finishChatText(result: StreamCompletionResult, onDelta: (String) -> Unit): String {
        if (!result.hasUnparsedToolMarkup) return result.content
        val notice = (if (result.content.isBlank()) "" else "\n\n") + UNPARSED_TOOL_NOTICE
        onDelta(notice)
        return result.content + notice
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
        if (content.isNotEmpty()) onDelta(content)
        val streamed = content.isNotEmpty() && (toolCalls == null || toolCalls.length() == 0)
        return StreamCompletionResult(
            content = content,
            toolCalls = toolCalls,
            streamedText = streamed,
            reasoning = reasoning,
            incomplete = choice.optString("finish_reason", "stop") !in listOf("stop", "tool_calls", "function_call")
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
