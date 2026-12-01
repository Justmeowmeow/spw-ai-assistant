package com.spw.ai.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun EmbeddedStandaloneSettingsOverlay(
    controller: EmbeddedUiController
) {
    val palette = rememberSpwPalette()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = 36.dp, bottom = 72.dp, start = 20.dp, end = 20.dp)
    ) {
        EmbeddedSettingsModal(
            controller = controller,
            palette = palette,
            onDismiss = { controller.closeSettingsOverlay() }
        )
    }
}

@Composable
internal fun EmbeddedSettingsModal(
    controller: EmbeddedUiController,
    palette: SpwPalette,
    onDismiss: () -> Unit
) {
    val initialPreset = controller.activePreset()
    val initialConfig = PluginConfig.load()

    var editingId by remember { mutableStateOf(initialPreset.id) }
    var name by remember { mutableStateOf(initialPreset.name) }
    var provider by remember {
        mutableStateOf(ApiProvider.fromId(initialPreset.providerId) ?: ApiProvider.inferFromBaseUrl(initialPreset.baseUrl))
    }
    var baseUrl by remember { mutableStateOf(initialPreset.baseUrl) }
    var apiKey by remember { mutableStateOf(initialPreset.apiKey) }
    var model by remember { mutableStateOf(initialPreset.model) }
    var systemPrompt by remember { mutableStateOf(initialPreset.systemPrompt) }
    var defaultCountText by remember { mutableStateOf(initialConfig.defaultPlaylistCount.toString()) }
    var showKey by remember { mutableStateOf(false) }
    var showModelDropdown by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }

    var baselineId by remember { mutableStateOf(initialPreset.id) }
    var baselineName by remember { mutableStateOf(initialPreset.name) }
    var baselineProvider by remember { mutableStateOf(provider) }
    var baselineBaseUrl by remember { mutableStateOf(if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else initialPreset.baseUrl) }
    var baselineApiKey by remember { mutableStateOf(initialPreset.apiKey) }
    var baselineModel by remember { mutableStateOf(initialPreset.model) }
    var baselineSystemPrompt by remember { mutableStateOf(initialPreset.systemPrompt) }
    var baselineDefaultCount by remember { mutableStateOf(initialConfig.defaultPlaylistCount.toString()) }

    fun syncBaseline(
        id: String = editingId,
        n: String = name,
        p: ApiProvider = provider,
        u: String = if (p != ApiProvider.CUSTOM) p.defaultBaseUrl else baseUrl,
        k: String = apiKey,
        m: String = model,
        sp: String = systemPrompt,
        dc: String = defaultCountText
    ) {
        baselineId = id
        baselineName = n
        baselineProvider = p
        baselineBaseUrl = u
        baselineApiKey = k
        baselineModel = m
        baselineSystemPrompt = sp
        baselineDefaultCount = dc
    }

    val effectiveBaseUrlNow = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl
    val hasUnsavedChanges = editingId != baselineId ||
        name != baselineName ||
        provider != baselineProvider ||
        effectiveBaseUrlNow != baselineBaseUrl ||
        apiKey != baselineApiKey ||
        model != baselineModel ||
        systemPrompt != baselineSystemPrompt ||
        defaultCountText != baselineDefaultCount

    fun saveCurrentAndDismiss(shouldDismiss: Boolean) {
        val savedPreset = ApiPreset(
            id = editingId,
            name = name.trim().ifEmpty { provider.displayName },
            providerId = provider.id,
            baseUrl = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl.trim(),
            apiKey = apiKey.trim(),
            model = model.trim().ifEmpty { provider.defaultModel },
            systemPrompt = systemPrompt.trim()
        )
        val count = defaultCountText.toIntOrNull()?.coerceIn(5, 50) ?: PluginConfig.DEFAULT_COUNT
        controller.savePreset(
            preset = savedPreset,
            defaultCount = count
        )
        defaultCountText = count.toString()
        syncBaseline(
            id = savedPreset.id,
            n = savedPreset.name,
            p = provider,
            u = savedPreset.baseUrl,
            k = savedPreset.apiKey,
            m = savedPreset.model,
            sp = savedPreset.systemPrompt,
            dc = count.toString()
        )
        showDiscardConfirm = false
        if (shouldDismiss) onDismiss()
    }

    fun requestClose() {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    fun loadPresetIntoForm(p: ApiPreset) {
        val resolvedProvider = ApiProvider.fromId(p.providerId) ?: ApiProvider.inferFromBaseUrl(p.baseUrl)
        editingId = p.id
        name = p.name
        provider = resolvedProvider
        baseUrl = p.baseUrl
        apiKey = p.apiKey
        model = p.model
        systemPrompt = p.systemPrompt
        syncBaseline(
            id = p.id,
            n = p.name,
            p = resolvedProvider,
            u = if (resolvedProvider != ApiProvider.CUSTOM) resolvedProvider.defaultBaseUrl else p.baseUrl,
            k = p.apiKey,
            m = p.model,
            sp = p.systemPrompt,
            dc = defaultCountText
        )
    }

    fun buildTempSettings(): AiSettings = AiSettings(
        providerId = provider.id,
        baseUrl = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl,
        apiKey = apiKey,
        model = model.ifBlank { provider.defaultModel },
        systemPrompt = systemPrompt,
        defaultPlaylistCount = defaultCountText.toIntOrNull()?.coerceIn(5, 50) ?: PluginConfig.DEFAULT_COUNT
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { requestClose() }
            ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .width(640.dp)
                .fillMaxHeight(0.92f)
                .clip(RoundedCornerShape(14.dp))
                .background(palette.cardBg)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AiMusicIcon(size = 20.dp)
                    BasicText(
                        text = "Aura · 模型与预设管理",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
                GhostButton("关闭", palette, onClick = { requestClose() })
            }

            Spacer(Modifier.height(12.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                controller.presetsState.presets.forEach { p ->
                    val active = p.id == editingId
                    SoftTagButton(
                        text = p.name,
                        bg = if (active) palette.accent else palette.subtleBg,
                        fg = if (active) Color.White else palette.textPrimary,
                        borderColor = if (active) null else palette.border
                    ) {
                        loadPresetIntoForm(p)
                    }
                }
                val isCreatingNewPreset = controller.presetsState.presets.none { it.id == editingId }
                SoftTagButton(
                    text = "+ 新建预设",
                    bg = if (isCreatingNewPreset) palette.accent else palette.accentSoft,
                    fg = if (isCreatingNewPreset) Color.White else palette.accentText,
                    borderColor = if (isCreatingNewPreset) null else palette.accentBorder
                ) {
                    editingId = LocalDataStore.newId()
                    provider = ApiProvider.DEEPSEEK
                    name = provider.shortPresetName
                    baseUrl = provider.defaultBaseUrl
                    apiKey = ""
                    model = provider.defaultModel
                    systemPrompt = ""
                }
                if (controller.presetsState.presets.size > 1) {
                    SoftTagButton(
                        text = "删除当前",
                        bg = palette.errorSoft,
                        fg = palette.error,
                        borderColor = null
                    ) {
                        controller.deletePreset(editingId)
                        loadPresetIntoForm(controller.activePreset())
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                FieldLabel("服务商预设（点击快速填充 Base URL 与默认模型）", palette)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ApiProvider.entries.forEach { p ->
                        val active = provider == p
                        SoftTagButton(
                            text = p.displayName,
                            bg = if (active) palette.accent else palette.subtleBg,
                            fg = if (active) Color.White else palette.textPrimary,
                            borderColor = if (active) null else palette.border
                        ) {
                            val changed = provider != p
                            val trimmedName = name.trim()
                            val isDefaultPresetName = trimmedName.isEmpty() ||
                                trimmedName == "新预设" ||
                                ApiProvider.entries.any {
                                    it.shortPresetName.equals(trimmedName, ignoreCase = true) ||
                                        it.displayName.equals(trimmedName, ignoreCase = true)
                                }
                            provider = p
                            if (changed && isDefaultPresetName) {
                                name = p.shortPresetName
                            }
                            if (p != ApiProvider.CUSTOM) {
                                baseUrl = p.defaultBaseUrl
                                if (changed || model.isBlank()) {
                                    model = p.defaultModel
                                }
                            } else if (model.isBlank()) {
                                model = p.defaultModel
                            }
                        }
                    }
                }

                FieldLabel("预设名称", palette)
                CompactTextField(name, { name = it }, "例如：DeepSeek 主力 / ChatGPT 订阅", palette)

                if (provider == ApiProvider.CHATGPT_SUBSCRIPTION) {
                    FieldLabel("ChatGPT 订阅授权（Sign in with ChatGPT）", palette)
                    ChatGptAuthCard(
                        authState = controller.chatGptAuthState,
                        authBusy = controller.chatGptAuthBusy,
                        palette = palette,
                        onSignIn = {
                            controller.signInWithChatGptAsync { loadedModels ->
                                if (loadedModels.isNotEmpty() && model !in loadedModels) {
                                    model = loadedModels.first()
                                }
                            }
                        },
                        onCancelSignIn = { controller.cancelChatGptSignIn() },
                        onSignOut = { controller.signOutChatGpt() }
                    )
                } else {
                    FieldLabel("API Base URL", palette)
                    CompactTextField(
                        value = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl,
                        onValueChange = {
                            provider = ApiProvider.CUSTOM
                            baseUrl = it
                        },
                        placeholder = "https://api.deepseek.com/v1",
                        palette = palette
                    )

                    FieldLabel(if (provider.requiresApiKey) "API Key" else "API Key（当前服务商可留空）", palette)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(modifier = Modifier.weight(1f)) {
                            CompactTextField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                placeholder = "sk-...",
                                palette = palette,
                                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation()
                            )
                        }
                        GhostButton(if (showKey) "隐藏" else "显示", palette) {
                            showKey = !showKey
                        }
                    }
                }

                FieldLabel("模型（点击下拉自动拉取并选择，选中后直接启用）", palette)
                ModelPickerSection(
                    model = model,
                    defaultModel = provider.defaultModel,
                    availableModels = controller.availableModels,
                    settingsBusy = controller.settingsBusy,
                    expanded = showModelDropdown,
                    palette = palette,
                    onToggleExpanded = {
                        showModelDropdown = !showModelDropdown
                        if (showModelDropdown && controller.availableModels.isEmpty() && !controller.settingsBusy) {
                            controller.fetchModelsAsync(buildTempSettings())
                        }
                    },
                    onRefreshModels = { controller.fetchModelsAsync(buildTempSettings()) },
                    onTestConnection = { controller.testConnectionAsync(buildTempSettings()) },
                    onSelectModel = { selected ->
                        model = selected
                        showModelDropdown = false
                        saveCurrentAndDismiss(shouldDismiss = false)
                    }
                )

                FieldLabel("默认推荐歌曲数（5~50）", palette)
                CompactTextField(defaultCountText, { defaultCountText = it.filter(Char::isDigit) }, "15", palette)

                FieldLabel("自定义系统提示词（可选）", palette)
                CompactTextField(systemPrompt, { systemPrompt = it }, "留空使用内置 Aura 提示词", palette)
            }

            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val fbColor = when (controller.settingsFeedbackTone) {
                    StatusTone.NORMAL -> palette.textSecondary
                    StatusTone.SUCCESS -> palette.success
                    StatusTone.WARN -> palette.warn
                    StatusTone.ERROR -> palette.error
                }
                BasicText(
                    text = controller.settingsFeedback,
                    style = TextStyle(fontFamily = palette.fontFamily, color = fbColor, fontSize = 12.sp),
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                SoftTagButton(
                    text = "保存并启用",
                    bg = palette.accent,
                    fg = Color.White,
                    borderColor = null
                ) {
                    saveCurrentAndDismiss(shouldDismiss = true)
                }
            }
        }

        if (showDiscardConfirm) {
            UnsavedChangesConfirmDialog(
                palette = palette,
                onContinueEditing = { showDiscardConfirm = false },
                onDiscard = {
                    showDiscardConfirm = false
                    onDismiss()
                },
                onSaveAndClose = { saveCurrentAndDismiss(shouldDismiss = true) }
            )
        }
    }
}
