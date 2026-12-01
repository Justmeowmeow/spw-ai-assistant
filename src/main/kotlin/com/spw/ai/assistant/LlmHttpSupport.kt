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
    val reasoning: String = ""
)

internal data class LoopReply(
    val text: String,
    val streamed: Boolean,
    val reasoning: String = ""
)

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
                                    .put("arguments", b.arguments.toString().ifBlank { "{}" })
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
internal class LlmHttpTransport {
    private val activeConnection = AtomicReference<HttpURLConnection?>(null)

    fun setActiveConnection(conn: HttpURLConnection) {
        activeConnection.set(conn)
    }

    fun clearActiveConnection(conn: HttpURLConnection) {
        activeConnection.compareAndSet(conn, null)
    }

    fun cancelActiveConnection() {
        runCatching { activeConnection.getAndSet(null)?.disconnect() }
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
        return conn
    }

    fun writeRequestBody(conn: HttpURLConnection, body: JSONObject) {
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        conn.outputStream.use { os ->
            os.write(bytes)
            os.flush()
        }
    }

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
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw InterruptedException("请求已取消")
        }
    }
}
