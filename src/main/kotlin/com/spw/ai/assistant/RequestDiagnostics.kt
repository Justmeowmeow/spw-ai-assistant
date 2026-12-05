package com.spw.ai.assistant

import org.json.JSONObject

/** 请求内数值诊断。没有提示词、工具参数、曲库内容、地址、模型名或账号标识。 */
internal class RequestDiagnostics(private val nanoTime: () -> Long = System::nanoTime) {
    private val started = nanoTime()
    private var firstFinalTextMs: Long? = null
    private var firstReceivedTextMs: Long? = null
    private var lastResponseFinishedMs: Long? = null
    private var authRetries = 0
    private var compatibilityRetries = 0
    private var usageAttempts = 0
    private var completeUsageAttempts = 0
    private val tokenTotals = mutableMapOf<String, Long>()
    private var attempts = 0
    private var finishedAttempts = 0
    private var headersReceived = 0
    private var httpErrors = 0
    private var requestBytes = 0L
    private var maxRequestBytes = 0
    private var schemaBytes = 0L
    private var maxSchemaBytes = 0
    private var maxTools = 0
    private var headerMs = 0L
    private var httpMs = 0L
    private var toolMs = 0L
    private var rejectedCalls = 0
    private val toolResults = ActivityStatus.entries.associateWith { 0 }.toMutableMap()
    private var ordinaryRounds = 0
    private var closureUsed = false
    private var limitReached = false
    private var proposals = 0

    inner class HttpAttempt internal constructor() {
        private val startedAt = nanoTime()
        private var sawHeaders = false
        private var finished = false
        private val tokens = mutableMapOf<String, Long>()

        fun receivedText() {
            if (firstReceivedTextMs == null) firstReceivedTextMs = elapsed(started)
        }

        /** 服务端累计快照按字段替换，不能把起始帧/增量帧/完成帧相加。 */
        fun usage(source: JSONObject, protocol: String) {
            if (finished) return
            fun count(obj: JSONObject?, key: String): Long? =
                (obj?.opt(key) as? Number)?.toLong()?.takeIf { it >= 0 }
            fun put(key: String, value: Long?) { if (value != null) tokens[key] = value }
            if (protocol == "chat_completions") {
                put("input_tokens", count(source, "prompt_tokens"))
                put("output_tokens", count(source, "completion_tokens"))
                put("cached_input_tokens", count(source.optJSONObject("prompt_tokens_details"), "cached_tokens"))
                put("reasoning_tokens", count(source.optJSONObject("completion_tokens_details"), "reasoning_tokens"))
            } else {
                put("input_tokens", count(source, "input_tokens"))
                put("output_tokens", count(source, "output_tokens"))
                if (protocol == "anthropic") {
                    // Anthropic 缓存输入单列，不混加为 OpenAI 的 input_tokens 语义。
                    put("cached_input_tokens", count(source, "cache_read_input_tokens"))
                    put("cache_creation_input_tokens", count(source, "cache_creation_input_tokens"))
                } else {
                    put("cached_input_tokens", count(source.optJSONObject("input_tokens_details"), "cached_tokens"))
                }
                put("reasoning_tokens", count(source.optJSONObject("output_tokens_details"), "reasoning_tokens"))
            }
        }

        fun headers(status: Int) {
            if (sawHeaders) return
            sawHeaders = true
            headersReceived++
            headerMs += elapsed(startedAt)
            if (status !in 200..299) httpErrors++
        }

        fun finish() {
            if (finished) return
            finished = true
            finishedAttempts++
            httpMs += elapsed(startedAt)
            lastResponseFinishedMs = elapsed(started)
            if (tokens.isNotEmpty()) usageAttempts++
            if (tokens.containsKey("input_tokens") && tokens.containsKey("output_tokens")) completeUsageAttempts++
            tokens.forEach { (key, value) -> tokenTotals[key] = (tokenTotals[key] ?: 0L) + value }
        }
    }

    fun httpAttempt(bytes: Int, tools: Int, toolBytes: Int): HttpAttempt {
        attempts++
        requestBytes += bytes
        maxRequestBytes = maxOf(maxRequestBytes, bytes)
        schemaBytes += toolBytes
        maxSchemaBytes = maxOf(maxSchemaBytes, toolBytes)
        maxTools = maxOf(maxTools, tools)
        return HttpAttempt()
    }

    fun finalText(piece: String) {
        if (piece.isNotEmpty() && firstFinalTextMs == null) firstFinalTextMs = elapsed(started)
    }

    fun authRetry() { authRetries++ }
    fun compatibilityRetry() { compatibilityRetries++ }

    fun toolStarted(): Long = nanoTime()
    fun toolFinished(start: Long, status: ActivityStatus) {
        toolMs += elapsed(start)
        toolResults[status] = toolResults.getValue(status) + 1
    }
    fun rejectedCall() { rejectedCalls++ }
    fun proposalCreated() { proposals++ }
    fun roundCompleted(round: Int, closure: Boolean, limited: Boolean) {
        if (!closure) ordinaryRounds = maxOf(ordinaryRounds, round)
        closureUsed = closureUsed || closure
        limitReached = limitReached || limited
    }

    fun report(protocol: String, outcome: String): JSONObject = JSONObject()
        .put("schema_version", 1).put("protocol", protocol).put("outcome", outcome)
        .put("task_success", "unassessed")
        .put("elapsed_ms", elapsed(started)).put("first_final_text_ms", firstFinalTextMs ?: JSONObject.NULL)
        .put("first_received_text_ms", firstReceivedTextMs ?: JSONObject.NULL)
        .put("last_response_finished_ms", lastResponseFinishedMs ?: JSONObject.NULL)
        .put("auth_retries", authRetries).put("compatibility_retries", compatibilityRetries)
        .put("usage_attempts", usageAttempts).put("usage_complete_attempts", completeUsageAttempts)
        .put("usage_missing_attempts", finishedAttempts - usageAttempts)
        .put("reported_input_tokens", tokenTotals["input_tokens"] ?: JSONObject.NULL)
        .put("reported_output_tokens", tokenTotals["output_tokens"] ?: JSONObject.NULL)
        .put("reported_cached_input_tokens", tokenTotals["cached_input_tokens"] ?: JSONObject.NULL)
        .put("reported_cache_creation_input_tokens", tokenTotals["cache_creation_input_tokens"] ?: JSONObject.NULL)
        .put("reported_reasoning_tokens", tokenTotals["reasoning_tokens"] ?: JSONObject.NULL)
        .put("http_attempts", attempts).put("http_finished", finishedAttempts)
        .put("http_headers_received", headersReceived).put("http_errors", httpErrors)
        .put("request_body_bytes", requestBytes).put("max_request_body_bytes", maxRequestBytes)
        .put("tool_schema_bytes", schemaBytes).put("max_tool_schema_bytes", maxSchemaBytes)
        .put("max_tools", maxTools).put("http_header_ms_total", headerMs).put("http_elapsed_ms_total", httpMs)
        .put("tool_elapsed_ms_total", toolMs).put("rejected_calls", rejectedCalls)
        .put("tools_complete", toolResults.getValue(ActivityStatus.COMPLETE))
        .put("tools_waiting", toolResults.getValue(ActivityStatus.WAITING))
        .put("tools_failed", toolResults.getValue(ActivityStatus.FAILED))
        .put("tools_unknown", toolResults.getValue(ActivityStatus.UNKNOWN))
        .put("ordinary_rounds", ordinaryRounds).put("playlist_closure", closureUsed)
        .put("round_limit_reached", limitReached).put("playlist_cards", proposals)

    private fun elapsed(start: Long): Long = (nanoTime() - start) / 1_000_000
}
