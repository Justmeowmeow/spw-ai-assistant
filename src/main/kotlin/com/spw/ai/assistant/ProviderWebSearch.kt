package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject

/**
 * 各主流服务商官方内置联网搜索能力的请求装配、工具识别与兼容回退逻辑。
 *
 * 严格按需触发由系统提示词约束；若特定模型、账号权限或中转代理不支持联网字段，
 * 客户端会在 400..422（Anthropic 含 403）错误时自动剥离联网参数并重试一次，不影响正常本地曲库工具调用。
 */
internal object ProviderWebSearch {
    const val RESPONSES_WEB_SEARCH_TYPE = "web_search"
    const val ANTHROPIC_WEB_SEARCH_TYPE = "web_search_20250305"
    const val ANTHROPIC_WEB_SEARCH_NAME = "web_search"
    const val DEEPSEEK_WEB_SEARCH_TYPE = "deepseek_web_search"
    const val ZHIPU_WEB_SEARCH_TYPE = "web_search"
    const val MOONSHOT_BUILTIN_TYPE = "builtin_function"
    const val MOONSHOT_WEB_SEARCH_NAME = "\$web_search"
    const val OPENROUTER_WEB_SEARCH_TYPE = "openrouter:web_search"
    private const val DEFAULT_MAX_USES = 3

    fun supportsBuiltInWebSearch(provider: ApiProvider): Boolean = when (provider) {
        ApiProvider.OPENAI,
        ApiProvider.CHATGPT_SUBSCRIPTION,
        ApiProvider.ANTHROPIC,
        ApiProvider.DEEPSEEK,
        ApiProvider.GEMINI,
        ApiProvider.QWEN,
        ApiProvider.ZHIPU,
        ApiProvider.MOONSHOT,
        ApiProvider.OPENROUTER -> true

        ApiProvider.SILICONFLOW,
        ApiProvider.OLLAMA,
        ApiProvider.CUSTOM -> false
    }

    fun supportsChatCompletionWebSearch(provider: ApiProvider): Boolean = when (provider) {
        ApiProvider.DEEPSEEK,
        ApiProvider.GEMINI,
        ApiProvider.QWEN,
        ApiProvider.ZHIPU,
        ApiProvider.MOONSHOT,
        ApiProvider.OPENROUTER -> true

        ApiProvider.OPENAI,
        ApiProvider.CHATGPT_SUBSCRIPTION,
        ApiProvider.ANTHROPIC,
        ApiProvider.SILICONFLOW,
        ApiProvider.OLLAMA,
        ApiProvider.CUSTOM -> false
    }

    fun isBuiltInWebSearchTool(tool: JSONObject): Boolean {
        val type = tool.optString("type", "")
        if (type == RESPONSES_WEB_SEARCH_TYPE ||
            type == ANTHROPIC_WEB_SEARCH_TYPE ||
            type == DEEPSEEK_WEB_SEARCH_TYPE ||
            type == OPENROUTER_WEB_SEARCH_TYPE
        ) {
            return true
        }
        if (type == MOONSHOT_BUILTIN_TYPE) {
            return tool.optJSONObject("function")?.optString("name", "") == MOONSHOT_WEB_SEARCH_NAME
        }
        return false
    }

    fun appendResponsesWebSearch(tools: JSONArray): JSONArray {
        val copy = JSONArray(tools.toString())
        copy.put(JSONObject().put("type", RESPONSES_WEB_SEARCH_TYPE))
        return copy
    }

    fun hasResponsesWebSearch(body: JSONObject): Boolean {
        val tools = body.optJSONArray("tools") ?: return false
        for (i in 0 until tools.length()) {
            val item = tools.optJSONObject(i) ?: continue
            if (item.optString("type") == RESPONSES_WEB_SEARCH_TYPE) return true
        }
        return false
    }

    fun stripResponsesWebSearch(body: JSONObject): JSONObject {
        val stripped = JSONObject(body.toString())
        stripToolsMatching(stripped) { it.optString("type") == RESPONSES_WEB_SEARCH_TYPE }
        return stripped
    }

    fun appendAnthropicWebSearch(tools: JSONArray): JSONArray {
        val copy = JSONArray(tools.toString())
        copy.put(
            JSONObject()
                .put("type", ANTHROPIC_WEB_SEARCH_TYPE)
                .put("name", ANTHROPIC_WEB_SEARCH_NAME)
                .put("max_uses", DEFAULT_MAX_USES)
        )
        return copy
    }

    fun hasAnthropicWebSearch(body: JSONObject): Boolean {
        val tools = body.optJSONArray("tools") ?: return false
        for (i in 0 until tools.length()) {
            val item = tools.optJSONObject(i) ?: continue
            if (item.optString("type") == ANTHROPIC_WEB_SEARCH_TYPE) return true
        }
        return false
    }

    fun stripAnthropicWebSearch(body: JSONObject): JSONObject {
        val stripped = JSONObject(body.toString())
        stripToolsMatching(stripped) { it.optString("type") == ANTHROPIC_WEB_SEARCH_TYPE }
        return stripped
    }

    fun applyChatCompletionWebSearch(body: JSONObject, provider: ApiProvider) {
        when (provider) {
            ApiProvider.DEEPSEEK -> appendTool(body, JSONObject().put("type", DEEPSEEK_WEB_SEARCH_TYPE))
            ApiProvider.GEMINI -> {
                val googleTools = JSONArray().put(JSONObject().put("google_search", JSONObject()))
                body.put(
                    "extra_body",
                    JSONObject().put("google", JSONObject().put("tools", googleTools))
                )
            }
            ApiProvider.QWEN -> {
                body.put("enable_search", true)
                body.put("search_options", JSONObject().put("forced_search", false))
            }
            ApiProvider.ZHIPU -> appendTool(
                body,
                JSONObject()
                    .put("type", ZHIPU_WEB_SEARCH_TYPE)
                    .put("web_search", JSONObject().put("enable", true).put("search_result", false))
            )
            ApiProvider.MOONSHOT -> appendTool(
                body,
                JSONObject()
                    .put("type", MOONSHOT_BUILTIN_TYPE)
                    .put("function", JSONObject().put("name", MOONSHOT_WEB_SEARCH_NAME))
            )
            ApiProvider.OPENROUTER -> appendTool(
                body,
                JSONObject()
                    .put("type", OPENROUTER_WEB_SEARCH_TYPE)
                    .put("parameters", JSONObject().put("max_uses", DEFAULT_MAX_USES))
            )
            else -> Unit
        }
    }

    fun hasChatCompletionWebSearch(body: JSONObject): Boolean {
        if (body.has("enable_search") || body.has("search_options")) return true
        if (body.optJSONObject("extra_body")?.optJSONObject("google")?.optJSONArray("tools") != null) return true
        val tools = body.optJSONArray("tools") ?: return false
        for (i in 0 until tools.length()) {
            val item = tools.optJSONObject(i) ?: continue
            if (isBuiltInWebSearchTool(item)) return true
        }
        return false
    }

    fun stripChatCompletionWebSearch(body: JSONObject): JSONObject {
        val stripped = JSONObject(body.toString())
        stripped.remove("enable_search")
        stripped.remove("search_options")
        val extraBody = stripped.optJSONObject("extra_body")
        if (extraBody != null) {
            val google = extraBody.optJSONObject("google")
            if (google != null) {
                google.remove("tools")
                if (google.length() == 0) extraBody.remove("google")
            }
            if (extraBody.length() == 0) stripped.remove("extra_body")
        }
        stripToolsMatching(stripped, ::isBuiltInWebSearchTool)
        return stripped
    }

    fun isWebSearchCompatibilityError(status: Int, errBody: String): Boolean {
        if (status !in 400..422 && status != 403) return false
        val lower = errBody.lowercase()
        val mentionsSearchKeyword = listOf(
            "web_search",
            "google_search",
            "enable_search",
            "search_options",
            "deepseek_web_search",
            "openrouter:web_search",
            "builtin_function",
            "extra_body",
            "\$web_search",
            "grounding"
        ).any { lower.contains(it) }
        if (mentionsSearchKeyword) return true

        val hasRejectionCue = listOf(
            "unsupported",
            "not support",
            "unknown",
            "unrecognized",
            "invalid",
            "extra",
            "not allowed",
            "disabled",
            "not enabled",
            "forbidden",
            "permission",
            "cannot be used",
            "not available",
            "unexpected",
            "must be",
            "enum"
        ).any { lower.contains(it) }
        if (!hasRejectionCue) return false

        return lower.contains("search") ||
            (lower.contains("tool") && (lower.contains("type") || lower.contains("function")))
    }

    private fun appendTool(body: JSONObject, tool: JSONObject) {
        val existing = body.optJSONArray("tools")
        val copy = if (existing != null) JSONArray(existing.toString()) else JSONArray()
        copy.put(tool)
        body.put("tools", copy)
    }

    private fun stripToolsMatching(body: JSONObject, predicate: (JSONObject) -> Boolean) {
        val tools = body.optJSONArray("tools") ?: return
        val kept = JSONArray()
        for (i in 0 until tools.length()) {
            val item = tools.optJSONObject(i) ?: continue
            if (!predicate(item)) kept.put(item)
        }
        if (kept.length() == 0) {
            body.remove("tools")
        } else {
            body.put("tools", kept)
        }
    }
}
