package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.ItemInfo
import com.moriafly.salt.ui.ItemInfoType
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.dialog.DialogDefaults
import kotlin.math.abs

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun EmbeddedSettingsModal(
    controller: EmbeddedUiController,
    palette: SpwPalette,
    onDismiss: () -> Unit
) {
    val initialPreset = controller.activePreset()
    var activeTab by remember(controller.settingsInitialTab) { mutableStateOf(controller.settingsInitialTab) }

    var editingId by remember { mutableStateOf(initialPreset.id) }
    var name by remember { mutableStateOf(initialPreset.name) }
    var provider by remember {
        mutableStateOf(ApiProvider.fromId(initialPreset.providerId) ?: ApiProvider.inferFromBaseUrl(initialPreset.baseUrl))
    }
    var baseUrl by remember { mutableStateOf(initialPreset.baseUrl) }
    var apiKey by remember { mutableStateOf(initialPreset.apiKey) }
    var model by remember { mutableStateOf(initialPreset.model) }
    var systemPrompt by remember { mutableStateOf(initialPreset.systemPrompt) }
    var showKey by remember { mutableStateOf(false) }
    var showModelDropdown by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var closeAfterMemorySave by remember { mutableStateOf(false) }
    var memoryBaseline by remember { mutableStateOf(controller.personalRules) }
    var memoryText by remember { mutableStateOf(controller.personalRules.joinToString("\n")) }
    var mounted by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { mounted = false } }
    val memoryDirty = memoryText != memoryBaseline.joinToString("\n")
    LaunchedEffect(controller.personalRules) {
        if (!memoryDirty) {
            memoryBaseline = controller.personalRules
            memoryText = controller.personalRules.joinToString("\n")
        }
    }

    var baselineId by remember { mutableStateOf(initialPreset.id) }
    var baselineName by remember { mutableStateOf(initialPreset.name) }
    var baselineProvider by remember { mutableStateOf(provider) }
    var baselineBaseUrl by remember { mutableStateOf(if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else initialPreset.baseUrl) }
    var baselineApiKey by remember { mutableStateOf(initialPreset.apiKey) }
    var baselineModel by remember { mutableStateOf(initialPreset.model) }
    var baselineSystemPrompt by remember { mutableStateOf(initialPreset.systemPrompt) }

    fun syncBaseline(
        id: String = editingId,
        n: String = name,
        p: ApiProvider = provider,
        u: String = if (p != ApiProvider.CUSTOM) p.defaultBaseUrl else baseUrl,
        k: String = apiKey,
        m: String = model,
        sp: String = systemPrompt
    ) {
        baselineId = id
        baselineName = n
        baselineProvider = p
        baselineBaseUrl = u
        baselineApiKey = k
        baselineModel = m
        baselineSystemPrompt = sp
    }

    val effectiveBaseUrlNow = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl
    val hasUnsavedChanges = editingId != baselineId ||
        name != baselineName ||
        provider != baselineProvider ||
        effectiveBaseUrlNow != baselineBaseUrl ||
        apiKey != baselineApiKey ||
        model != baselineModel ||
        systemPrompt != baselineSystemPrompt || memoryDirty

    fun presetFromForm(): ApiPreset {
        val existingEffort = controller.presetsState.presets
            .firstOrNull { it.id == editingId }
            ?.reasoningEffort
            ?: ReasoningEffort.DEFAULT.id
        return ApiPreset(
            id = editingId,
            name = name.trim().ifEmpty { provider.displayName },
            providerId = provider.id,
            baseUrl = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl.trim(),
            apiKey = apiKey.trim(),
            model = model.trim().ifEmpty { provider.defaultModel },
            systemPrompt = systemPrompt.trim(),
            reasoningEffort = existingEffort
        )
    }

    fun saveCurrentAndDismiss(shouldDismiss: Boolean) {
        val savedPreset = presetFromForm()
        fun finishSave() {
            controller.savePreset(preset = savedPreset)
            syncBaseline(
                id = savedPreset.id,
                n = savedPreset.name,
                p = provider,
                u = savedPreset.baseUrl,
                k = savedPreset.apiKey,
                m = savedPreset.model,
                sp = savedPreset.systemPrompt
            )
            showDiscardConfirm = false
            if (shouldDismiss) onDismiss()
        }
        // 模型选择只保存预设；只有显式保存并关闭才一并提交记忆草稿。
        if (shouldDismiss && memoryDirty) {
            closeAfterMemorySave = true
            controller.savePersonalPreferences(memoryBaseline, memoryText) { saved ->
                if (!mounted) return@savePersonalPreferences
                val shouldClose = closeAfterMemorySave
                closeAfterMemorySave = false
                if (saved) {
                    memoryBaseline = controller.personalRules
                    memoryText = controller.personalRules.joinToString("\n")
                    // 记忆 IO 期间用户可能已切换模型，旧表单不能覆盖新的选择或关闭新编辑。
                    if (shouldClose && presetFromForm() == savedPreset) finishSave() else showDiscardConfirm = false
                } else {
                    showDiscardConfirm = false
                    activeTab = "memory"
                }
            }
        } else finishSave()
    }

    fun requestClose() {
        if (controller.personalPreferencesBusy) return
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    fun loadPresetIntoForm(p: ApiPreset) {
        controller.resetModelSettings()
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
            sp = p.systemPrompt
        )
    }

    fun buildTempSettings(): AiSettings = AiSettings(
        providerId = provider.id,
        baseUrl = if (provider != ApiProvider.CUSTOM) provider.defaultBaseUrl else baseUrl,
        apiKey = apiKey,
        model = model.ifBlank { provider.defaultModel },
        systemPrompt = systemPrompt,
        defaultPlaylistCount = controller.hostPreferences.defaultPlaylistCount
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = 44.dp, bottom = 88.dp, start = 20.dp, end = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            val modalShape = DialogDefaults.shape
            Card(
                modifier = Modifier
                    .widthIn(max = 640.dp).fillMaxWidth()
                    .fillMaxHeight(0.92f)
                    .dropShadow(shape = modalShape, shadow = DialogDefaults.ambientShadow)
                    .dropShadow(shape = modalShape, shadow = DialogDefaults.keyShadow)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    ),
                shape = modalShape,
                color = palette.popupBg,
                border = DialogDefaults.border ?: BorderStroke(Dp.Hairline, palette.border)
            ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(20.dp)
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
                    AiMusicIcon(size = SaltTheme.dimens.itemIcon)
                    Text(
                        text = when (activeTab) {
                            "agent" -> "Aura · Agent 接入"
                            "memory" -> "Aura · 本地记忆"
                            else -> "Aura · 模型管理"
                        },
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = palette.fontFamily
                    )
                }
                GhostButton("关闭", palette, onClick = { requestClose() })
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf("models" to "模型管理", "memory" to "本地记忆", "agent" to "Agent 接入").forEach { (tabId, label) ->
                    val selected = activeTab == tabId
                    Column(
                        modifier = Modifier
                            .clickable(
                                interactionSource = remember(tabId) { MutableInteractionSource() },
                                indication = null
                            ) { activeTab = tabId }
                            .padding(bottom = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = label,
                            color = if (selected) palette.accentText else palette.textSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            fontFamily = palette.fontFamily,
                            modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp)
                        )
                        Box(
                            modifier = Modifier
                                .width(64.dp)
                                .height(2.5.dp)
                                .clip(CircleShape)
                                .background(if (selected) palette.accent else Color.Transparent)
                        )
                    }
                }
            }
            ItemDivider(color = palette.borderSubtle, startIndent = 0.dp)

            Spacer(Modifier.height(12.dp))

            if (controller.storageWarnings.isNotEmpty()) {
                ItemInfo(
                    text = controller.storageWarnings.joinToString("\n"),
                    infoType = ItemInfoType.Warning,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                )
            }

            if (activeTab == "memory") {
                PersonalPreferencesPanel(memoryText, { memoryText = it }, controller.personalPreferencesReady,
                    controller.personalPreferencesBusy, controller.personalPreferencesFeedback, palette, Modifier.weight(1f)) {
                    controller.savePersonalPreferences(memoryBaseline, memoryText) { saved ->
                        if (!mounted) return@savePersonalPreferences
                        if (saved) {
                            memoryBaseline = controller.personalRules
                            memoryText = controller.personalRules.joinToString("\n")
                        }
                    }
                }
            } else if (activeTab == "agent") {
                EmbeddedAgentAccessPanel(
                    controller = controller,
                    palette = palette,
                    modifier = Modifier.weight(1f)
                )
            } else {
            val presetRowScroll = rememberScrollState()
            HorizontalDragRow(
                scrollState = presetRowScroll,
                fadeEdgeColor = palette.popupBg,
                horizontalSpacing = 6.dp
            ) {
                controller.presetsState.presets.forEach { p ->
                    val active = p.id == editingId
                    SoftTagButton(
                        fontFamily = palette.fontFamily,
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
                    fontFamily = palette.fontFamily,
                    text = "+ 新建预设",
                    bg = if (isCreatingNewPreset) palette.accent else palette.accentSoft,
                    fg = if (isCreatingNewPreset) Color.White else palette.accentText,
                    borderColor = if (isCreatingNewPreset) null else palette.accentBorder
                ) {
                    controller.resetModelSettings()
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
                        fontFamily = palette.fontFamily,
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
                FieldLabel("服务商预设（支持左右拖动浏览，点击快速填充）", palette)
                val providerRowScroll = rememberScrollState()
                HorizontalDragRow(
                    scrollState = providerRowScroll,
                    fadeEdgeColor = palette.popupBg,
                    horizontalSpacing = 6.dp
                ) {
                    ApiProvider.entries.forEach { p ->
                        val active = provider == p
                        SoftTagButton(
                            fontFamily = palette.fontFamily,
                            text = p.displayName,
                            bg = if (active) palette.accent else palette.subtleBg,
                            fg = if (active) Color.White else palette.textPrimary,
                            borderColor = if (active) null else palette.border
                        ) {
                            val changed = provider != p
                            if (changed) controller.resetModelSettings()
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
                            controller.resetModelSettings()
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
                                onValueChange = {
                                    controller.resetModelSettings()
                                    apiKey = it
                                },
                                placeholder = if (provider == ApiProvider.ANTHROPIC) "sk-ant-..." else "sk-...",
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
                Text(
                    text = controller.settingsFeedback,
                    color = fbColor,
                    fontSize = 12.sp,
                    fontFamily = palette.fontFamily,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(8.dp))
                SoftTagButton(
                    fontFamily = palette.fontFamily,
                    text = "保存并启用",
                    bg = palette.accent,
                    fg = Color.White,
                    borderColor = null
                ) {
                    saveCurrentAndDismiss(shouldDismiss = true)
                }
            }
            }
            }
            }
        }

        if (showDiscardConfirm) {
            UnsavedChangesConfirmDialog(
                palette = palette,
                onContinueEditing = {
                    closeAfterMemorySave = false
                    showDiscardConfirm = false
                },
                onDiscard = {
                    showDiscardConfirm = false
                    onDismiss()
                },
                onSaveAndClose = { saveCurrentAndDismiss(shouldDismiss = true) }
            )
        }
    }
}

/**
 * 桌面端单行横向拖动容器：
 * - 鼠标左键按住左右拖动即可平移，超过阈值才进入拖动并消费事件，不误触子按钮点击；
 * - 两侧在存在未显示项时渲染柔和渐变遮罩，提示可继续向左右浏览。
 */
@Composable
private fun HorizontalDragRow(
    scrollState: ScrollState,
    fadeEdgeColor: Color,
    horizontalSpacing: Dp = 6.dp,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(scrollState) {
                var pressDown = false
                var dragging = false
                var startX = 0f
                var lastX = 0f
                val dragSlopPx = viewConfiguration.touchSlop.coerceAtLeast(6f)

                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        when (event.type) {
                            PointerEventType.Press -> {
                                val first = event.changes.firstOrNull()
                                if (first != null && event.buttons.isPrimaryPressed && scrollState.maxValue > 0) {
                                    pressDown = true
                                    dragging = false
                                    startX = first.position.x
                                    lastX = startX
                                } else {
                                    pressDown = false
                                    dragging = false
                                }
                            }

                            PointerEventType.Move -> {
                                if (pressDown) {
                                    val first = event.changes.firstOrNull()
                                    if (first == null || !event.buttons.isPrimaryPressed) {
                                        pressDown = false
                                        dragging = false
                                    } else {
                                        val curX = first.position.x
                                        if (!dragging && abs(curX - startX) > dragSlopPx) {
                                            dragging = true
                                        }
                                        if (dragging) {
                                            val dx = curX - lastX
                                            if (dx != 0f) {
                                                scrollState.dispatchRawDelta(-dx)
                                            }
                                            event.changes.forEach { it.consume() }
                                        }
                                        lastX = curX
                                    }
                                }
                            }

                            PointerEventType.Release -> {
                                if (dragging) {
                                    event.changes.forEach { it.consume() }
                                }
                                pressDown = false
                                dragging = false
                            }

                            else -> Unit
                        }
                    }
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )

        if (scrollState.value > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(22.dp)
                    .height(30.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(fadeEdgeColor, fadeEdgeColor.copy(alpha = 0f))
                        )
                    )
            )
        }
        if (scrollState.maxValue > 0 && scrollState.value < scrollState.maxValue) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(22.dp)
                    .height(30.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(fadeEdgeColor.copy(alpha = 0f), fadeEdgeColor)
                        )
                    )
            )
        }
    }
}
