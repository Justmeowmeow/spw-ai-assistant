package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject

internal data class ResponsesFunctionCall(
    val callId: String,
    val name: String,
    val arguments: String
)

internal data class ResponsesStreamResult(
    val content: String,
    val functionCalls: List<ResponsesFunctionCall>,
    val streamedText: Boolean
)

/**
 * 解析 OpenAI Responses API（POST /v1/responses, stream=true）的 SSE 事件流：
 * - `response.output_text.delta`：正文增量
 * - `response.reasoning_summary_text.delta` / `response.reasoning.delta`：深度思考提示
 * - `response.output_item.added` / `response.function_call_arguments.delta` / `done` / `response.output_item.done`：工具调用组装
 * - `response.failed` / `error`：错误抛出
 */
internal class ResponsesSseAccumulator {
    private val contentBuilder = StringBuilder()
    private val callsByKey = LinkedHashMap<String, CallBuilder>()
    private val keyByOutputIndex = HashMap<Int, String>()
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
        onReasoning: () -> Unit = {}
    ): Boolean {
        val trimmed = data.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == "[DONE]") return true

        val event = runCatching { JSONObject(trimmed) }.getOrNull() ?: return false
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
                if (!sawReasoning && contentBuilder.isEmpty()) {
                    sawReasoning = true
                    onReasoning()
                }
            }

            "response.output_item.added" -> {
                val item = event.optJSONObject("item") ?: return false
                if (item.optString("type") == "function_call") {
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

            "response.completed" -> {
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
                arguments = b.arguments.toString().ifBlank { "{}" }
            )
        }
        return ResponsesStreamResult(
            content = contentBuilder.toString().trim(),
            functionCalls = calls,
            streamedText = streamedText
        )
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
                .put("parameters", fn.optJSONObject("parameters") ?: JSONObject().put("type", "object").put("properties", JSONObject()))
        )
    }
    return result
}

internal fun resolveResponsesEndpoint(baseUrl: String): String {
    val trimmed = baseUrl.trim().trimEnd('/')
    return when {
        trimmed.endsWith("/responses") -> trimmed
        trimmed.endsWith("/chat/completions") -> trimmed.removeSuffix("/chat/completions") + "/responses"
        else -> "$trimmed/responses"
    }
}
