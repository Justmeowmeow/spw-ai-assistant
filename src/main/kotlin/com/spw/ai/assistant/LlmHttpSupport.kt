package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicReference

internal data class StreamCompletionResult(
    val content: String,
    val toolCalls: JSONArray?,
    val streamedText: Boolean,
    val reasoning: String = "",
    val hasUnparsedToolMarkup: Boolean = false
)

internal data class LoopReply(
    val text: String,
    val streamed: Boolean,
    val reasoning: String = ""
)

internal const val UNPARSED_TOOL_NOTICE = "模型返回了无法识别的工具调用格式，这些调用没有执行。请先核实已有的操作结果与确认卡片，不要重复提交已完成的操作。"

internal const val TOOL_PHASE_INSTRUCTION = "当前是工具处理阶段。先完成用户要求的实际工具工作，不生成最终回答。选出候选不等于完成歌单：用户要求即时推荐或整理可播放歌单时，必须通过 propose_playlist 成功提交卡片，再结束工具阶段。其他操作也以真实工具结果或待确认预览为准；用户只要求定时生成时，以成功安排任务为准，不提前生成卡片。任务完成、无需工具或确实无法继续时才结束，最多用一句话说明状态。不要重复执行已完成操作，最终回答将在下一阶段生成。"

internal const val PLAYLIST_COMPLETION_INSTRUCTION = "正在核对本轮工具处理结果，本轮还没有成功生成歌单卡片。如果用户原问题要求即时推荐或整理可播放歌单，而且现有工具结果已给出可用的真实曲库编号，现在调用 propose_playlist 提交卡片；不能把候选已选好当作已完成。保留已选曲目及顺序，不再检索。用户仅提问、没有要求歌单，或没有足够的真实编号时，不调用工具并简短说明状态。用户只要求定时生成且已成功安排任务时，不提前生成卡片。不要为完成核对擅自新增歌单需求。此步只开放歌单卡片提交，不能操作播放器、重放其他操作或安排定时任务。"
internal const val PLAYLIST_COMPLETION_CONTINUE = "请按本阶段指令核对原始用户请求，完成尚未提交的歌单卡片；没有该需求或缺少真实编号时直接结束核对。"
internal const val PLAYLIST_COMPLETION_TOOL_ERROR = "当前仅允许补交尚未生成的歌单卡片，此调用没有执行；请根据已有真实结果回答，不要重试其他操作。"

internal fun finalReplyInstruction(toolLimitReached: Boolean, playlistCreated: Boolean = false): String =
    (if (toolLimitReached && !playlistCreated) "本次对话已达到插件的 ${ToolPhase.MAX_ROUNDS} 轮工具处理上限；这不表示模型服务商的账号额度用尽。" else "工具处理阶段已结束。") +
        (if (playlistCreated) "已通过工具成功生成歌单卡片，等待用户点击播放；不要说卡片未提交。" else "本轮没有成功生成歌单卡片。若用户要求歌单，如实说明已有结果和未完成原因，不要用账号额度不足代替实际原因；用户未要求歌单时无需提及卡片。") +
        "现在直接回答用户原问题，按需使用已有的真实工具结果。明确哪些已执行、哪些待用户确认、哪些尚未处理；不需要工具的问题正常回答。任务已完成时正常交付，不提工具轮次限制，不要求用户再回复一句才交付。不要继续调用或在正文模拟工具，不要声称未执行的操作已完成。"

/** 查询结束或达到轮次上限时，为尚未提交的卡片保留一次只读收尾机会。 */
internal class ToolPhase(private val diagnostics: RequestDiagnostics? = null) {
    companion object { const val MAX_ROUNDS = 18 }
    private var hasLibraryToolResult = false
    var playlistCreated = false
        private set
    var completingPlaylist = false
        private set
    var limitReached = false
        private set

    val instruction: String get() = if (completingPlaylist) PLAYLIST_COMPLETION_INSTRUCTION else TOOL_PHASE_INSTRUCTION
    fun acceptsTool(name: String): Boolean = !completingPlaylist || (name == "propose_playlist" && !playlistCreated)

    fun executeTool(registry: AuraToolRegistry, name: String, args: JSONObject?, onStatus: (String) -> Unit,
                    onProposal: (PlaylistProposal) -> Unit, onPendingAction: (PendingHostAction) -> Unit,
                    onActivity: (ConversationActivity) -> Unit): String {
        if (args == null || !acceptsTool(name)) {
            diagnostics?.rejectedCall()
            return if (args == null) INVALID_TOOL_ARGUMENTS else PLAYLIST_COMPLETION_TOOL_ERROR
        }
        val started = diagnostics?.toolStarted()
        var status = ActivityStatus.UNKNOWN
        try {
            return registry.executeTool(name, args, onStatus, {
                playlistCreated = true
                diagnostics?.proposalCreated()
                onProposal(it)
            }, onPendingAction, {
                if (it.status != ActivityStatus.RUNNING) status = it.status
                onActivity(it)
            }).also {
                if (AuraToolSchemas.requiresLibrary(name, args)) hasLibraryToolResult = true
            }
        } finally {
            if (started != null) diagnostics?.toolFinished(started, status)
        }
    }

    fun continueAfter(round: Int, hasToolCalls: Boolean): Boolean {
        diagnostics?.roundCompleted(round, completingPlaylist, hasToolCalls && !completingPlaylist && round == MAX_ROUNDS)
        if (completingPlaylist) return false
        if (hasToolCalls && round < MAX_ROUNDS) return true
        limitReached = hasToolCalls && round == MAX_ROUNDS
        completingPlaylist = hasLibraryToolResult && !playlistCreated
        return completingPlaylist
    }
}

/** 只隔离已知协议标记，不将正文中的标记或参数解释为可执行工具。 */
internal class ChatCompletionText(private val onDelta: (String) -> Unit) {
    private val markers = listOf("<｜DSML｜", "<|DSML|")
    private val pending = StringBuilder()
    private val content = StringBuilder()
    private var malformed = false

    fun append(piece: String) {
        if (malformed) return
        pending.append(piece)
        val start = markers.map { pending.indexOf(it) }.filter { it >= 0 }.minOrNull()
        if (start != null) {
            emit(pending.substring(0, start))
            pending.setLength(0)
            malformed = true
            return
        }
        // SSE 可在标记中间分帧，仅暂存可能构成标记的短后缀，普通正文继续流式。
        val held = markers.maxOf { marker ->
            (1 until marker.length).lastOrNull { pending.endsWith(marker.take(it)) } ?: 0
        }
        val ready = pending.length - held
        emit(pending.substring(0, ready))
        pending.delete(0, ready)
    }

    fun finish(result: StreamCompletionResult): StreamCompletionResult {
        if (pending.length >= 6) malformed = true // 流在 DSML 标记内部结束，同样不可展示成正常回复。
        if (!malformed) emit(pending.toString())
        pending.setLength(0)
        return result.copy(content = content.toString().trim(), hasUnparsedToolMarkup = malformed)
    }

    private fun emit(piece: String) {
        if (piece.isEmpty()) return
        content.append(piece)
        onDelta(piece)
    }
}

/**
 * 解析标准 OpenAI Chat Completions SSE 增量流（兼容 DeepSeek/Qwen/Kimi `reasoning_content`、`reasoning` 与分片 `tool_calls`）。
 */
internal class SseAccumulator {
    private val contentBuilder = StringBuilder()
    private val reasoningBuilder = StringBuilder()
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
        onReasoning: () -> Unit = {},
        onReasoningDelta: (String) -> Unit = {}
    ): Boolean {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == "[DONE]") return true

        val chunk = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
        val choices = chunk.optJSONArray("choices") ?: return false
        if (choices.length() == 0) return false

        val choice = choices.optJSONObject(0) ?: return false
        val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return false

        val reasoning = when {
            !delta.isNull("reasoning_content") -> delta.optString("reasoning_content", "")
            !delta.isNull("reasoning") -> delta.optString("reasoning", "")
            else -> ""
        }
        if (reasoning.isNotEmpty()) {
            reasoningBuilder.append(reasoning)
            if (!sawReasoning && contentBuilder.isEmpty()) {
                sawReasoning = true
                onReasoning()
            }
            onReasoningDelta(reasoning)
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
                                    .put("arguments", b.arguments.toString())
                            )
                    )
                }
            }
        }
        return StreamCompletionResult(
            content = contentBuilder.toString().trim(),
            toolCalls = toolCalls,
            streamedText = streamedText,
            reasoning = reasoningBuilder.toString().trim()
        )
    }
}

/**
 * 纯 JDK `HttpURLConnection` 传输层，被 Chat Completions、Responses API 与 Anthropic Messages API 共用，
 * 统一管理连接超时、鉴权头、JSON 读写、错误信息抽取与活跃流式连接中断。
 */
internal class LlmHttpTransport(
    private val cancellation: RequestCancellation? = null,
    internal val diagnostics: RequestDiagnostics? = null
) {
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)
    private val attempts = java.util.IdentityHashMap<HttpURLConnection, RequestDiagnostics.HttpAttempt>()

    init {
        cancellation?.onCancel { runCatching { activeConnection.getAndSet(null)?.disconnect() } }
    }

    fun setActiveConnection(conn: HttpURLConnection) {
        activeConnection.set(conn)
        if (cancellation?.isCancelled == true) {
            conn.disconnect()
            cancellation.check()
        }
    }

    fun clearActiveConnection(conn: HttpURLConnection) {
        activeConnection.compareAndSet(conn, null)
        finishRequest(conn)
    }

    fun finishRequest(conn: HttpURLConnection) {
        attempts.remove(conn)?.finish()
    }

    fun openConnection(
        url: String,
        method: String,
        apiKey: String,
        accept: String,
        connectTimeoutMs: Int = 20_000,
        readTimeoutMs: Int = 120_000,
        useBearerAuth: Boolean = true,
        extraHeaders: Map<String, String> = emptyMap()
    ): HttpURLConnection {
        cancellation?.check()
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
        if (useBearerAuth && apiKey.isNotBlank()) {
            conn.setRequestProperty("Authorization", "Bearer $apiKey")
        }
        for ((k, v) in extraHeaders) {
            conn.setRequestProperty(k, v)
        }
        setActiveConnection(conn)
        return conn
    }

    fun writeRequestBody(conn: HttpURLConnection, body: JSONObject) {
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        diagnostics?.let { metrics ->
            val tools = body.optJSONArray("tools")
            attempts[conn] = metrics.httpAttempt(bytes.size, tools?.length() ?: 0,
                tools?.toString()?.toByteArray(StandardCharsets.UTF_8)?.size ?: 0)
        }
        conn.outputStream.use { os ->
            os.write(bytes)
            os.flush()
        }
    }

    fun responseCode(conn: HttpURLConnection): Int = conn.responseCode.also { attempts[conn]?.headers(it) }

    fun readResponseBody(conn: HttpURLConnection, status: Int): String {
        val stream: InputStream? = if (status in 200..299) conn.inputStream else conn.errorStream
        if (stream == null) return ""
        return stream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
    }

    fun extractErrorMessage(raw: String): String {
        return runCatching {
            val obj = JSONObject(raw)
            obj.optJSONObject("error")?.optString("message")
                ?: obj.optString("message")
                ?: raw.take(300)
        }.getOrDefault(raw.take(300))
    }

    fun checkCancelled(isCancelled: () -> Boolean) {
        cancellation?.check()
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw InterruptedException("请求已取消")
        }
    }
}
