package com.spw.ai.assistant

import org.json.JSONObject

/** 请求内数值诊断。没有提示词、工具参数、曲库内容、地址、模型名或账号标识。 */
internal class RequestDiagnostics(private val nanoTime: () -> Long = System::nanoTime) {
    private val started = nanoTime()
    private var firstFinalTextMs: Long? = null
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
