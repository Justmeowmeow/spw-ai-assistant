@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import java.net.URI

enum class ApiProvider(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean = true
) {
    DEEPSEEK("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
    OPENAI("openai", "OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
    GEMINI("gemini", "Gemini（Google）", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
    SILICONFLOW("siliconflow", "SiliconFlow（硅基流动）", "https://api.siliconflow.cn/v1", "Qwen/Qwen2.5-72B-Instruct"),
    QWEN("qwen", "通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus"),
    ZHIPU("zhipu", "智谱 AI（BigModel）", "https://open.bigmodel.cn/api/paas/v4", "glm-4-flash"),
    MOONSHOT("moonshot", "Moonshot（Kimi）", "https://api.moonshot.cn/v1", "moonshot-v1-8k"),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
    OLLAMA("ollama", "本地 Ollama（免 Key）", "http://localhost:11434/v1", "qwen2.5:7b", requiresApiKey = false),
    CUSTOM("custom", "自定义（手动填写 Base URL）", "https://api.openai.com/v1", "gpt-4o-mini");

    override fun toString(): String = displayName

    companion object {
        fun fromId(id: String?): ApiProvider? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

        fun inferFromBaseUrl(baseUrl: String): ApiProvider {
            val normalized = baseUrl.trim().trimEnd('/').lowercase()
            if (normalized.isEmpty()) return DEEPSEEK
            return entries.firstOrNull {
                it != CUSTOM && it.defaultBaseUrl.trimEnd('/').lowercase() == normalized
            } ?: CUSTOM
        }
    }
}

data class AiSettings(
    val providerId: String = ApiProvider.DEEPSEEK.id,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val systemPrompt: String,
    val defaultPlaylistCount: Int,
    val showSidebarEntry: Boolean = true,
    val autoSwitchToListLoop: Boolean = true
) {
    val provider: ApiProvider
        get() = ApiProvider.fromId(providerId) ?: ApiProvider.inferFromBaseUrl(baseUrl)

    fun effectiveBaseUrl(): String {
        val p = provider
        return if (p != ApiProvider.CUSTOM) {
            p.defaultBaseUrl
        } else {
            baseUrl.trim().ifEmpty { PluginConfig.DEFAULT_BASE_URL }
        }
    }

    fun requiresApiKey(): Boolean {
        if (!provider.requiresApiKey) return false
        return !PluginConfig.isLocalEndpoint(effectiveBaseUrl())
    }
}

object PluginConfig {
    private const val KEY_PROVIDER = "api.provider"
    private const val KEY_BASE_URL = "api.base_url"
    private const val KEY_API_KEY = "api.key"
    private const val KEY_MODEL = "api.model"
    private const val KEY_SYSTEM_PROMPT = "api.system_prompt"
    private const val KEY_DEFAULT_COUNT = "playlist.default_count"
    const val KEY_SHOW_SIDEBAR_ENTRY = "ui.show_sidebar_entry"
    const val KEY_AUTO_LIST_LOOP = "playback.auto_list_loop"

    const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
    const val DEFAULT_MODEL = "deepseek-chat"
    const val DEFAULT_COUNT = 15

    @Volatile
    private var configHelper: ConfigHelper? = null

    fun clearCache() {
        configHelper = null
    }

    fun isSidebarEntryEnabled(): Boolean {
        return runCatching {
            val h = helper()
            h.reload()
            h.get(KEY_SHOW_SIDEBAR_ENTRY, true)
        }.getOrDefault(true)
    }

    private fun helper(): ConfigHelper {
        val existing = configHelper
        if (existing != null) return existing
        val created = WorkshopApi.manager.createConfigManager().getConfig()
        configHelper = created
        return created
    }

    fun isLocalEndpoint(baseUrl: String): Boolean {
        val raw = baseUrl.trim()
        if (raw.isEmpty()) return false
        val uri = runCatching { URI.create(raw) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()?.trim('[', ']') ?: return false
        return host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0.0.0.0"
    }

    fun load(): AiSettings {
        val h = helper()
        runCatching { h.reload() }
        val rawCount: Any = runCatching { h.get(KEY_DEFAULT_COUNT, DEFAULT_COUNT.toDouble()) }
            .getOrDefault(DEFAULT_COUNT.toDouble())
        val count = when (rawCount) {
            is Number -> rawCount.toInt().coerceIn(5, 50)
            is String -> rawCount.toDoubleOrNull()?.toInt()?.coerceIn(5, 50) ?: DEFAULT_COUNT
            else -> DEFAULT_COUNT
        }
        val rawBaseUrl = h.get(KEY_BASE_URL, "").trim()
        val rawProvider = h.get(KEY_PROVIDER, "").trim()
        val provider = ApiProvider.fromId(rawProvider)
            ?: if (rawBaseUrl.isNotEmpty()) ApiProvider.inferFromBaseUrl(rawBaseUrl) else ApiProvider.DEEPSEEK
        val resolvedBaseUrl = if (provider != ApiProvider.CUSTOM) {
            provider.defaultBaseUrl
        } else {
            rawBaseUrl.ifEmpty { DEFAULT_BASE_URL }
        }
        val resolvedModel = h.get(KEY_MODEL, "").trim().ifEmpty { provider.defaultModel }
        val showSidebar = runCatching { h.get(KEY_SHOW_SIDEBAR_ENTRY, true) }.getOrDefault(true)
        val autoListLoop = runCatching { h.get(KEY_AUTO_LIST_LOOP, true) }.getOrDefault(true)

        return AiSettings(
            providerId = provider.id,
            baseUrl = resolvedBaseUrl,
            apiKey = h.get(KEY_API_KEY, "").trim(),
            model = resolvedModel,
            systemPrompt = h.get(KEY_SYSTEM_PROMPT, "").trim(),
            defaultPlaylistCount = count,
            showSidebarEntry = showSidebar,
            autoSwitchToListLoop = autoListLoop
        )
    }

    fun save(settings: AiSettings): Boolean {
        val h = helper()
        val p = settings.provider
        h.set(KEY_PROVIDER, p.id)
        h.set(KEY_BASE_URL, settings.effectiveBaseUrl())
        h.set(KEY_API_KEY, settings.apiKey.trim())
        h.set(KEY_MODEL, settings.model.trim().ifEmpty { p.defaultModel })
        h.set(KEY_SYSTEM_PROMPT, settings.systemPrompt.trim())
        h.set(KEY_DEFAULT_COUNT, settings.defaultPlaylistCount.toDouble())
        h.set(KEY_SHOW_SIDEBAR_ENTRY, settings.showSidebarEntry)
        h.set(KEY_AUTO_LIST_LOOP, settings.autoSwitchToListLoop)
        return h.save()
    }

    fun updateModel(model: String): Boolean {
        val current = load()
        return save(current.copy(model = model.trim()))
    }

    fun applyPreset(preset: ApiPreset): AiSettings {
        val current = load()
        val p = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        val updated = current.copy(
            providerId = p.id,
            baseUrl = if (p != ApiProvider.CUSTOM) p.defaultBaseUrl else preset.baseUrl.trim().ifEmpty { DEFAULT_BASE_URL },
            apiKey = preset.apiKey.trim(),
            model = preset.model.trim().ifEmpty { p.defaultModel },
            systemPrompt = preset.systemPrompt.trim()
        )
        save(updated)
        return updated
    }
}
