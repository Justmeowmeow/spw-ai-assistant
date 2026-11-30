@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import java.nio.file.Path
import java.nio.file.Paths

data class AiSettings(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val systemPrompt: String,
    val exportDir: String,
    val defaultPlaylistCount: Int
) {
    fun resolveExportDir(): Path {
        val trimmed = exportDir.trim()
        if (trimmed.isNotEmpty()) {
            return Paths.get(trimmed)
        }
        val home = System.getProperty("user.home") ?: "."
        return Paths.get(home, "Music", "SPW-AI-Playlists")
    }
}

object PluginConfig {
    private const val KEY_BASE_URL = "api.base_url"
    private const val KEY_API_KEY = "api.key"
    private const val KEY_MODEL = "api.model"
    private const val KEY_SYSTEM_PROMPT = "api.system_prompt"
    private const val KEY_EXPORT_DIR = "playlist.export_dir"
    private const val KEY_DEFAULT_COUNT = "playlist.default_count"

    private const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
    private const val DEFAULT_MODEL = "gpt-4o-mini"
    private const val DEFAULT_COUNT = 15

    @Volatile
    private var configHelper: ConfigHelper? = null

    private fun helper(): ConfigHelper {
        val existing = configHelper
        if (existing != null) return existing
        val created = WorkshopApi.manager.createConfigManager().getConfig()
        configHelper = created
        return created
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
        return AiSettings(
            baseUrl = h.get(KEY_BASE_URL, DEFAULT_BASE_URL).trim().ifEmpty { DEFAULT_BASE_URL },
            apiKey = h.get(KEY_API_KEY, "").trim(),
            model = h.get(KEY_MODEL, DEFAULT_MODEL).trim().ifEmpty { DEFAULT_MODEL },
            systemPrompt = h.get(KEY_SYSTEM_PROMPT, "").trim(),
            exportDir = h.get(KEY_EXPORT_DIR, "").trim(),
            defaultPlaylistCount = count
        )
    }

    fun save(settings: AiSettings): Boolean {
        val h = helper()
        h.set(KEY_BASE_URL, settings.baseUrl.trim())
        h.set(KEY_API_KEY, settings.apiKey.trim())
        h.set(KEY_MODEL, settings.model.trim())
        h.set(KEY_SYSTEM_PROMPT, settings.systemPrompt.trim())
        h.set(KEY_EXPORT_DIR, settings.exportDir.trim())
        h.set(KEY_DEFAULT_COUNT, settings.defaultPlaylistCount.toDouble())
        return h.save()
    }
}
