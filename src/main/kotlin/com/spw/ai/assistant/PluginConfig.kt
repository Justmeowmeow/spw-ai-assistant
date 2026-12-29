@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import java.net.URI
import kotlin.math.roundToInt

enum class ApiProvider(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean = true,
    val shortPresetName: String = displayName
) {
    DEEPSEEK("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-flash", shortPresetName = "DeepSeek"),
    OPENAI("openai", "OpenAI", "https://api.openai.com/v1", "gpt-6.2-sol", shortPresetName = "OpenAI"),
    CHATGPT_SUBSCRIPTION("chatgpt_siwc", "ChatGPT 订阅（OAuth）", "https://api.openai.com/v1", "gpt-6.2-sol", requiresApiKey = false, shortPresetName = "ChatGPT"),
    ANTHROPIC("anthropic", "Claude（Anthropic）", "https://api.anthropic.com/v1", "claude-sonnet-5-5", shortPresetName = "Claude"),
    GEMINI("gemini", "Gemini（Google）", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-4-hydrogen", shortPresetName = "Gemini"),
    SILICONFLOW("siliconflow", "SiliconFlow（硅基流动）", "https://api.siliconflow.cn/v1", "Qwen/Qwen3-32B", shortPresetName = "SiliconFlow"),
    QWEN("qwen", "通义千问（阿里云百炼）", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen-plus", shortPresetName = "通义千问"),
    ZHIPU("zhipu", "智谱 AI（BigModel）", "https://open.bigmodel.cn/api/paas/v4", "glm-5", shortPresetName = "智谱 AI"),
    MOONSHOT("moonshot", "Moonshot（Kimi）", "https://api.moonshot.cn/v1", "kimi-k2.6", shortPresetName = "Kimi"),
    OPENROUTER("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-6.2-sol", shortPresetName = "OpenRouter"),
    OLLAMA("ollama", "本地 Ollama（免 Key）", "http://localhost:11434/v1", "qwen3:8b", requiresApiKey = false, shortPresetName = "Ollama"),
    CUSTOM("custom", "自定义（手动填写 Base URL）", "https://api.openai.com/v1", "gpt-6.2-sol", shortPresetName = "自定义");

    override fun toString(): String = displayName

    companion object {
        fun fromId(id: String?): ApiProvider? =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

        fun inferFromBaseUrl(baseUrl: String): ApiProvider {
            val normalized = baseUrl.trim().trimEnd('/').lowercase()
            if (normalized.isEmpty()) return DEEPSEEK
            return entries.firstOrNull {
                it != CUSTOM && it != CHATGPT_SUBSCRIPTION && it.defaultBaseUrl.trimEnd('/').lowercase() == normalized
            } ?: CUSTOM
        }
    }
}

enum class ReasoningEffort(
    val id: String,
    val shortLabel: String,
    val displayName: String,
    val description: String
) {
    DEFAULT("default", "默认", "默认（跟随模型）", "不额外传参，由模型自行决定"),
    OFF("off", "关闭", "关闭思考", "跳过深度思考，回复速度最快"),
    LOW("low", "低", "低强度", "轻度推理，兼顾速度与准确度"),
    MEDIUM("medium", "中", "中强度", "均衡思考深度，适合大多数选歌场景"),
    HIGH("high", "高", "高强度", "充分深度推理，适合复杂品味分析与排单");

    companion object {
        fun fromId(id: String?): ReasoningEffort =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

data class HostPreferences(
    val defaultPlaylistCount: Int = PluginConfig.DEFAULT_COUNT,
    val showSidebarEntry: Boolean = true,
    val autoSwitchToListLoop: Boolean = true,
    val reduceMotion: Boolean = false,
    val showDesktopPet: Boolean = false
)

data class AiSettings(
    val providerId: String = ApiProvider.DEEPSEEK.id,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val systemPrompt: String,
    val defaultPlaylistCount: Int,
    val showSidebarEntry: Boolean = true,
    val autoSwitchToListLoop: Boolean = true,
    val reasoningEffort: String = ReasoningEffort.DEFAULT.id
) {
    val provider: ApiProvider
        get() = ApiProvider.fromId(providerId) ?: ApiProvider.inferFromBaseUrl(baseUrl)

    val effectiveReasoningEffort: ReasoningEffort
        get() = ReasoningEffort.fromId(reasoningEffort)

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

    fun isChatGptSubscription(): Boolean = provider == ApiProvider.CHATGPT_SUBSCRIPTION

    fun usesOpenAiResponses(): Boolean =
        provider == ApiProvider.CHATGPT_SUBSCRIPTION || provider == ApiProvider.OPENAI

    fun isAnthropic(): Boolean = provider == ApiProvider.ANTHROPIC
}

object PluginConfig {
    // 旧版（v1.0.x）遗留 API 键，仅首次未生成 presets.json 时用于单向迁移种子
    private const val LEGACY_KEY_PROVIDER = "api.provider"
    private const val LEGACY_KEY_BASE_URL = "api.base_url"
    private const val LEGACY_KEY_API_KEY = "api.key"
    private const val LEGACY_KEY_MODEL = "api.model"
    private const val LEGACY_KEY_SYSTEM_PROMPT = "api.system_prompt"

    // 宿主偏好只在此读取，由控制器投影给界面。
    const val KEY_DEFAULT_COUNT = "playlist.default_count"
    const val KEY_SHOW_SIDEBAR_ENTRY = "ui.show_sidebar_entry"
    const val KEY_SHOW_DESKTOP_PET = "ui.show_desktop_pet"
    const val KEY_AUTO_LIST_LOOP = "playback.auto_list_loop"
    const val KEY_REDUCE_MOTION = "ui.reduce_motion"

    const val DEFAULT_BASE_URL = "https://api.deepseek.com/v1"
    const val DEFAULT_MODEL = "deepseek-flash"
    const val DEFAULT_COUNT = 15

    @Volatile
    private var configHelper: ConfigHelper? = null

    fun clearCache() {
        configHelper = null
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

    internal fun parsePlaylistCount(raw: Any?): Int {
        val parsed = when (raw) {
            is Int -> raw
            is Number -> raw.toDouble().roundToInt()
            is String -> raw.trim().let { s -> s.toIntOrNull() ?: s.toDoubleOrNull()?.roundToInt() }
            else -> null
        }
        return (parsed ?: DEFAULT_COUNT).coerceIn(5, 50)
    }

    fun readHostPreferences(h: ConfigHelper): HostPreferences {
        // 新版使用 list 控件存字符串整数，兼容旧版 seekbar 遗留的浮点数值
        val strVal = runCatching { h.get(KEY_DEFAULT_COUNT, "") }.getOrDefault("").trim()
        val count = if (strVal.isNotEmpty()) {
            parsePlaylistCount(strVal)
        } else {
            val numVal: Any = runCatching { h.get(KEY_DEFAULT_COUNT, DEFAULT_COUNT.toDouble()) }
                .getOrDefault(DEFAULT_COUNT.toDouble())
            parsePlaylistCount(numVal)
        }
        val showSidebar = runCatching { h.get(KEY_SHOW_SIDEBAR_ENTRY, true) }.getOrDefault(true)
        val showDesktopPet = runCatching { h.get(KEY_SHOW_DESKTOP_PET, false) }.getOrDefault(false)
        val autoListLoop = runCatching { h.get(KEY_AUTO_LIST_LOOP, true) }.getOrDefault(true)
        return HostPreferences(
            defaultPlaylistCount = count,
            showSidebarEntry = showSidebar,
            autoSwitchToListLoop = autoListLoop,
            reduceMotion = h.get(KEY_REDUCE_MOTION, false),
            showDesktopPet = showDesktopPet
        )
    }

    fun loadHostPreferences(): HostPreferences {
        val h = helper()
        runCatching { h.reload() }
        return readHostPreferences(h)
    }

    /**
     * 仅在 `~/.spw-ai-assistant/presets.json` 尚不存在时调用，
     * 读取旧版 SPW `config.json` 中可能遗留的 API 字段作为初始默认预设种子。
     */
    fun loadLegacySeed(): AiSettings {
        val h = helper()
        runCatching { h.reload() }
        val prefs = readHostPreferences(h)
        val rawBaseUrl = h.get(LEGACY_KEY_BASE_URL, "").trim()
        val rawProvider = h.get(LEGACY_KEY_PROVIDER, "").trim()
        val provider = ApiProvider.fromId(rawProvider)
            ?: if (rawBaseUrl.isNotEmpty()) ApiProvider.inferFromBaseUrl(rawBaseUrl) else ApiProvider.DEEPSEEK
        val resolvedBaseUrl = if (provider != ApiProvider.CUSTOM) {
            provider.defaultBaseUrl
        } else {
            rawBaseUrl.ifEmpty { DEFAULT_BASE_URL }
        }
        val resolvedModel = h.get(LEGACY_KEY_MODEL, "").trim().ifEmpty { provider.defaultModel }
        return AiSettings(
            providerId = provider.id,
            baseUrl = resolvedBaseUrl,
            apiKey = h.get(LEGACY_KEY_API_KEY, "").trim(),
            model = resolvedModel,
            systemPrompt = h.get(LEGACY_KEY_SYSTEM_PROMPT, "").trim(),
            defaultPlaylistCount = prefs.defaultPlaylistCount,
            showSidebarEntry = prefs.showSidebarEntry,
            autoSwitchToListLoop = prefs.autoSwitchToListLoop
        )
    }
}
