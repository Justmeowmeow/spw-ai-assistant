package com.spw.ai.assistant

internal data class SettingsFeedback(val text: String, val tone: StatusTone)

internal data class PresetEdit(
    val state: PresetsState,
    val feedback: SettingsFeedback? = null,
    val status: SettingsFeedback? = null
)

internal data class ModelSettingsResult(
    val feedback: SettingsFeedback,
    val models: List<String>? = null
)

/** 无 UI 状态或执行器；编辑使用调用方的当前预设，磁盘写入由原 FIFO 调度。 */
internal class PresetSettingsFlow(
    private val dataStore: LocalDataStore,
    private val modelCatalog: ModelCatalog
) {
    fun save(state: PresetsState, preset: ApiPreset): PresetEdit = PresetEdit(
        dataStore.withUpsertedPreset(state, preset, setActive = true),
        SettingsFeedback("预设已更新，正在保存…", StatusTone.NORMAL),
        SettingsFeedback("正在保存配置…", StatusTone.NORMAL)
    )

    fun delete(state: PresetsState, presetId: String): PresetEdit {
        if (state.presets.size <= 1) {
            return PresetEdit(state, SettingsFeedback("至少保留一个预设", StatusTone.WARN))
        }
        if (state.presets.none { it.id == presetId }) return PresetEdit(state)
        return PresetEdit(dataStore.withDeletedPreset(state, presetId), SettingsFeedback("已删除预设", StatusTone.NORMAL))
    }

    fun select(state: PresetsState, presetId: String): PresetEdit {
        val target = state.presets.firstOrNull { it.id == presetId } ?: return PresetEdit(state)
        if (state.activePresetId == presetId) return PresetEdit(state)
        return PresetEdit(state.copy(activePresetId = presetId),
            status = SettingsFeedback("已切换模型：${target.name} · ${target.model}", StatusTone.NORMAL))
    }

    fun setReasoningEffort(state: PresetsState, effort: ReasoningEffort): PresetEdit {
        val current = state.activePreset()
        if (ReasoningEffort.fromId(current.reasoningEffort) == effort) return PresetEdit(state)
        val updated = dataStore.withUpsertedPreset(state, current.copy(reasoningEffort = effort.id), setActive = true)
        return PresetEdit(updated, status = SettingsFeedback("已调整思考强度：${effort.displayName}", StatusTone.NORMAL))
    }

    fun isConfigured(preset: ApiPreset, signedIn: Boolean): Boolean {
        val provider = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        return when {
            provider == ApiProvider.CHATGPT_SUBSCRIPTION -> signedIn
            !provider.requiresApiKey -> true
            PluginConfig.isLocalEndpoint(preset.baseUrl) -> true
            else -> preset.apiKey.isNotBlank()
        }
    }

    fun effectiveSettings(state: PresetsState, prefs: HostPreferences): AiSettings {
        val preset = state.activePreset()
        val provider = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        return AiSettings(
            providerId = provider.id,
            baseUrl = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else preset.baseUrl,
            apiKey = preset.apiKey,
            model = preset.model,
            systemPrompt = preset.systemPrompt,
            defaultPlaylistCount = prefs.defaultPlaylistCount,
            showSidebarEntry = prefs.showSidebarEntry,
            autoSwitchToListLoop = prefs.autoSwitchToListLoop,
            reasoningEffort = preset.reasoningEffort
        )
    }

    fun persist(state: PresetsState): Result<Unit> = try {
        dataStore.savePresets(state)
        Result.success(Unit)
    } catch (error: Exception) {
        if (error is InterruptedException) Thread.currentThread().interrupt()
        Result.failure(error)
    }

    fun fetchModels(settings: AiSettings): ModelSettingsResult = try {
        val models = modelCatalog.fetchModels(settings)
        ModelSettingsResult(SettingsFeedback("已拉取 ${models.size} 个可用模型", StatusTone.SUCCESS), models)
    } catch (error: Exception) {
        if (error is InterruptedException) Thread.currentThread().interrupt()
        ModelSettingsResult(SettingsFeedback(error.message ?: "获取模型失败", StatusTone.ERROR))
    }

    fun testConnection(settings: AiSettings): ModelSettingsResult = try {
        ModelSettingsResult(SettingsFeedback(modelCatalog.testConnection(settings), StatusTone.SUCCESS))
    } catch (error: Exception) {
        if (error is InterruptedException) Thread.currentThread().interrupt()
        ModelSettingsResult(SettingsFeedback(error.message ?: "连接失败", StatusTone.ERROR))
    }
}
