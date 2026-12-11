package com.spw.ai.assistant

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.BasicButton
import com.moriafly.salt.ui.ButtonColors
import com.moriafly.salt.ui.ButtonDefaults
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


@Composable
internal fun ChatInputArea(
    controller: EmbeddedUiController,
    palette: SpwPalette,
    inputText: String,
    inputFocused: Boolean,
    modelPickerExpanded: Boolean,
    effortPickerExpanded: Boolean,
    slashPaletteVisible: Boolean,
    slashCommands: List<AuraSlashCommand>,
    slashSelectedIndex: Int,
    onToggleModelPicker: () -> Unit,
    onToggleEffortPicker: () -> Unit,
    onToggleSlashPalette: () -> Unit,
    onDismissAllPopups: () -> Unit,
    onSlashMoveSelection: (Int) -> Unit,
    onExecuteSlashCommand: (AuraSlashCommand) -> Unit,
    onInputChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    inputFocusRequester: FocusRequester,
    onCompositionChange: (Boolean) -> Unit,
    onModelBounds: (Rect) -> Unit,
    onEffortBounds: (Rect) -> Unit,
    onSlashBounds: (Rect) -> Unit,
    quotes: List<ChatQuoteDraft> = emptyList(),
    onRemoveQuote: (Long) -> Unit = {},
    onQuoteCommentChange: (Long, String) -> Unit = { _, _ -> },
    onQuotesSubmitted: () -> Unit = {}
) {
    fun submitInput() {
        if (inputText.isBlank() && quotes.isEmpty()) return
        val exactSlash = if (quotes.isEmpty()) AuraSlashCommands.findExactMatch(inputText) else null
        if (exactSlash != null) {
            onExecuteSlashCommand(exactSlash)
        } else {
            val toSend = composeQuotedPrompt(inputText, quotes)
            onInputChange("")
            onQuotesSubmitted()
            onDismissAllPopups()
            controller.sendMessage(toSend)
        }
    }
    var editorValue by remember { mutableStateOf(TextFieldValue(inputText)) }
    LaunchedEffect(inputText) {
        if (editorValue.text != inputText) editorValue = TextFieldValue(inputText, TextRange(inputText.length))
    }
    LaunchedEffect(editorValue.composition) { onCompositionChange(editorValue.composition != null) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp)
    ) {
        if (controller.queuedPrompts.isNotEmpty()) {
            QueuedPromptsStrip(
                queued = controller.queuedPrompts,
                isBusy = controller.isBusy,
                palette = palette,
                onPullToInput = { item ->
                    controller.removeQueuedPrompt(item.id)
                    val merged = if (inputText.isBlank()) item.text else "$inputText\n${item.text}"
                    onInputChange(merged)
                },
                onRemove = { id -> controller.removeQueuedPrompt(id) },
                onSendNextNow = { controller.flushNextQueuedPromptIfIdle() },
                onClearAll = { controller.clearQueuedPrompts() }
            )
            Spacer(Modifier.height(8.dp))
        }

        val inputBorderColor by animateColorAsState(
            if (inputFocused) palette.accentBorder else palette.border, auraTween(100)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(auraTween(140), alignment = Alignment.BottomStart)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.inputBg)
                .border(1.dp, inputBorderColor, RoundedCornerShape(16.dp))
                .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 8.dp)
        ) {
            if (quotes.isNotEmpty()) ComposerQuotedDrafts(quotes, palette, onRemoveQuote, onQuoteCommentChange)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 26.dp, max = 112.dp)
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.CenterStart
            ) {
                if (inputText.isEmpty()) {
                    Text(
                        text = if (quotes.isNotEmpty()) {
                            "补充问题，或直接发送引用…"
                        } else if (controller.isBusy) {
                            "AI 正在回复，继续输入并按 Enter 可加入排队..."
                        } else {
                            "问问 Aura 你的听歌品味，或输入 / 使用快捷指令..."
                        },
                        color = palette.textMuted,
                        fontSize = 13.sp,
                        fontFamily = palette.fontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = editorValue,
                    onValueChange = {
                        editorValue = it
                        onInputChange(it.text)
                    },
                    textStyle = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    ),
                    cursorBrush = SolidColor(if (palette.isDark) Color.White else palette.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocusRequester)
                        .onFocusChanged { onFocusChange(it.isFocused) }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown || editorValue.composition != null) return@onPreviewKeyEvent false

                            if (slashPaletteVisible) {
                                when (event.key) {
                                    Key.DirectionUp -> {
                                        if (slashCommands.isNotEmpty()) {
                                            val next = (slashSelectedIndex - 1 + slashCommands.size) % slashCommands.size
                                            onSlashMoveSelection(next)
                                        }
                                        return@onPreviewKeyEvent true
                                    }

                                    Key.DirectionDown -> {
                                        if (slashCommands.isNotEmpty()) {
                                            val next = (slashSelectedIndex + 1) % slashCommands.size
                                            onSlashMoveSelection(next)
                                        }
                                        return@onPreviewKeyEvent true
                                    }

                                    Key.Tab -> {
                                        if (slashCommands.isNotEmpty()) {
                                            val target = slashCommands[slashSelectedIndex.coerceIn(0, slashCommands.lastIndex)]
                                            onExecuteSlashCommand(target)
                                            return@onPreviewKeyEvent true
                                        }
                                    }

                                    Key.Escape -> {
                                        onDismissAllPopups()
                                        if (inputText == "/") onInputChange("")
                                        return@onPreviewKeyEvent true
                                    }

                                    Key.Enter, Key.NumPadEnter -> {
                                        if (!event.isShiftPressed && slashCommands.isNotEmpty()) {
                                            val target = slashCommands[slashSelectedIndex.coerceIn(0, slashCommands.lastIndex)]
                                            onExecuteSlashCommand(target)
                                            return@onPreviewKeyEvent true
                                        }
                                    }
                                }
                            }

                            if ((event.key == Key.Enter || event.key == Key.NumPadEnter) && !event.isShiftPressed) {
                                submitInput()
                                true
                            } else {
                                false
                            }
                        }
                )
            }

            Spacer(Modifier.height(8.dp))

            val activePreset = controller.activePreset()
            val activeEffort = controller.activeReasoningEffort()
            val configuredPresets = controller.configuredPresets()
            val canSwitchModels = configuredPresets.size > 1 ||
                (configuredPresets.size == 1 && configuredPresets.first().id != activePreset.id)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ComposerTriggerPill(
                        expanded = modelPickerExpanded,
                        palette = palette,
                        onBounds = onModelBounds,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                        horizontalSpacing = 6.dp,
                        onClick = {
                            if (canSwitchModels) {
                                onToggleModelPicker()
                            } else {
                                onDismissAllPopups()
                                controller.openSettingsOverlay()
                            }
                        }
                    ) {
                        Text(
                            text = activePreset.model.ifBlank { activePreset.name },
                            color = palette.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = palette.fontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activePreset.name.isNotBlank() && !activePreset.name.equals(activePreset.model, ignoreCase = true)) {
                            Text(
                                text = activePreset.name,
                                color = palette.textMuted,
                                fontSize = 11.sp,
                                fontFamily = palette.fontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (canSwitchModels) {
                            ChevronIcon(expanded = modelPickerExpanded, color = palette.textMuted)
                        }
                    }

                    // 思考强度快捷胶囊（复用 SaltUI BasicButton 胶囊交互，保留原灯泡与箭头图标）
                    val isCustomEffort = activeEffort != ReasoningEffort.DEFAULT
                    ComposerTriggerPill(
                        expanded = effortPickerExpanded,
                        palette = palette,
                        onBounds = onEffortBounds,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp),
                        horizontalSpacing = 5.dp,
                        onClick = onToggleEffortPicker
                    ) {
                        ReasoningBulbIcon(
                            color = if (isCustomEffort) palette.accentText else palette.textMuted,
                            size = 13.dp
                        )
                        Text(
                            text = "思考 · ${activeEffort.shortLabel}",
                            color = if (isCustomEffort) palette.textPrimary else palette.textSecondary,
                            fontSize = 11.5.sp,
                            fontWeight = if (isCustomEffort) FontWeight.Medium else FontWeight.Normal,
                            fontFamily = palette.fontFamily,
                            maxLines = 1
                        )
                        ChevronIcon(expanded = effortPickerExpanded, color = palette.textMuted)
                    }

                    // `/` 快捷指令触发胶囊
                    ComposerTriggerPill(
                        expanded = slashPaletteVisible,
                        palette = palette,
                        onBounds = onSlashBounds,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp),
                        horizontalSpacing = 4.dp,
                        onClick = onToggleSlashPalette
                    ) {
                        SlashCommandIcon(
                            color = if (slashPaletteVisible) palette.accentText else palette.textMuted,
                            size = 13.dp
                        )
                        Text(
                            text = "指令",
                            color = if (slashPaletteVisible) palette.textPrimary else palette.textMuted,
                            fontSize = 11.5.sp,
                            fontFamily = palette.fontFamily,
                            maxLines = 1
                        )
                    }
                }

                ComposerActionButtons(
                    isBusy = controller.isBusy,
                    hasInput = inputText.isNotBlank() || quotes.isNotEmpty(),
                    palette = palette,
                    onStop = {
                        onDismissAllPopups()
                        controller.stopCurrentRequest()
                    },
                    onSend = ::submitInput
                )
            }
        }
    }
}

/** 复用 SaltUI BasicButton 的胶囊交互、无障碍角色与键盘焦点框，承载输入栏底部触发器并保留原有图标。 */
@Composable
private fun ComposerTriggerPill(
    expanded: Boolean,
    palette: SpwPalette,
    onBounds: (Rect) -> Unit,
    contentPadding: PaddingValues,
    horizontalSpacing: Dp,
    onClick: () -> Unit,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val containerColor by animateColorAsState(
        targetValue = when {
            expanded -> palette.hoverBg
            hovered -> palette.subtleBg
            else -> Color.Transparent
        },
        animationSpec = auraTween(100)
    )
    BasicButton(
        onClick = onClick,
        modifier = Modifier
            .onGloballyPositioned { onBounds(it.boundsInRoot()) }
            .hoverable(interactionSource = interactionSource),
        size = ControlSize.Small,
        shape = ButtonDefaults.shape,
        colors = ButtonColors(
            containerColor = containerColor,
            contentColor = palette.textSecondary,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = palette.textMuted
        ),
        contentPadding = contentPadding,
        interactionSource = interactionSource
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
            content = content
        )
    }
}

/** 主按钮保留同一点击节点，图标过渡不保留旧的发送/停止行为。 */
@Composable
internal fun ComposerActionButtons(
    isBusy: Boolean,
    hasInput: Boolean,
    palette: SpwPalette,
    onSend: () -> Unit,
    onStop: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (isBusy && hasInput) {
            val interaction = remember { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val background by animateColorAsState(
                if (hovered) palette.errorSoft.copy(alpha = (palette.errorSoft.alpha + 0.08f).coerceAtMost(0.32f)) else palette.errorSoft,
                auraTween(100)
            )
            Box(Modifier.size(30.dp).clip(CircleShape).background(background)
                .semantics { contentDescription = "停止生成" }
                .hoverable(interactionSource = interaction).clickable(onClick = onStop),
                contentAlignment = Alignment.Center) {
                StopSquareIcon(color = palette.error, size = 11.dp)
            }
        }
        val showStop = isBusy && !hasInput
        val interaction = remember { MutableInteractionSource() }
        val hovered by interaction.collectIsHoveredAsState()
        val background by animateColorAsState(when {
            showStop && hovered -> palette.error.copy(alpha = 0.86f)
            showStop -> palette.error
            hasInput && hovered -> palette.accent.copy(alpha = 0.88f)
            hasInput -> palette.accent
            else -> palette.accent.copy(alpha = 0.35f)
        }, auraTween(100))
        Box(Modifier.size(30.dp).clip(CircleShape).background(background)
            .semantics { contentDescription = if (showStop) "停止生成" else if (isBusy) "加入排队" else "发送消息" }
            .hoverable(interactionSource = interaction)
            .clickable(enabled = showStop || hasInput, onClick = if (showStop) onStop else onSend),
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(30.dp).fadeOnContentChange(showStop), contentAlignment = Alignment.Center) {
                if (showStop) StopSquareIcon(color = Color.White, size = 11.dp)
                else SendRightArrowIcon(color = Color.White, size = 15.dp)
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun QueuedPromptsStrip(
    queued: List<QueuedPrompt>,
    isBusy: Boolean,
    palette: SpwPalette,
    onPullToInput: (QueuedPrompt) -> Unit,
    onRemove: (Long) -> Unit,
    onSendNextNow: () -> Unit,
    onClearAll: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.large,
        color = palette.subtleBg,
        border = BorderStroke(1.dp, palette.borderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                QueueListIcon(color = palette.accentText, size = 12.dp)
                Text(
                    text = if (isBusy) {
                        "待发送队列 (${queued.size}) · 当前回复完成后自动依次发送"
                    } else {
                        "待发送队列 (${queued.size})"
                    },
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.fontFamily
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isBusy) {
                    val sendNowInteraction = remember { MutableInteractionSource() }
                    val sendNowHovered by sendNowInteraction.collectIsHoveredAsState()
                    Text(
                        text = "立即发送",
                        color = if (sendNowHovered) palette.textPrimary else palette.accentText,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = palette.fontFamily,
                        modifier = Modifier
                            .clip(SaltTheme.shapes.small)
                            .hoverable(interactionSource = sendNowInteraction)
                            .clickable(onClick = onSendNextNow)
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                val clearInteraction = remember { MutableInteractionSource() }
                val clearHovered by clearInteraction.collectIsHoveredAsState()
                Text(
                    text = "清空",
                    color = if (clearHovered) palette.error else palette.textMuted,
                    fontSize = 11.sp,
                    fontFamily = palette.fontFamily,
                    modifier = Modifier
                        .clip(SaltTheme.shapes.small)
                        .hoverable(interactionSource = clearInteraction)
                        .clickable(onClick = onClearAll)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 104.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            queued.forEachIndexed { idx, item ->
                val rowInteraction = remember(item.id) { MutableInteractionSource() }
                val rowHovered by rowInteraction.collectIsHoveredAsState()
                val editInteraction = remember(item.id) { MutableInteractionSource() }
                val editHovered by editInteraction.collectIsHoveredAsState()
                val removeInteraction = remember(item.id) { MutableInteractionSource() }
                val removeHovered by removeInteraction.collectIsHoveredAsState()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SaltTheme.shapes.medium)
                        .background(if (rowHovered) palette.hoverBg else Color.Transparent)
                        .hoverable(interactionSource = rowInteraction)
                        .clickable { onPullToInput(item) }
                        .padding(horizontal = 7.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(SaltTheme.shapes.small)
                                .background(palette.accentSoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "${idx + 1}",
                                color = palette.accentText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFamily = palette.fontFamily
                            )
                        }
                        Text(
                            text = item.text.replace('\n', ' '),
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontFamily = palette.fontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(Modifier.width(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (rowHovered || editHovered || removeHovered) {
                            Box(
                                modifier = Modifier
                                    .size(20.dp)
                                    .clip(SaltTheme.shapes.small)
                                    .background(if (editHovered) palette.subtleBg else Color.Transparent)
                                    .hoverable(interactionSource = editInteraction)
                                    .clickable { onPullToInput(item) },
                                contentAlignment = Alignment.Center
                            ) {
                                EditPencilIcon(
                                    color = if (editHovered) palette.textPrimary else palette.textMuted,
                                    size = 10.dp
                                )
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(20.dp)
                                .clip(SaltTheme.shapes.small)
                                .background(if (removeHovered) palette.errorSoft else Color.Transparent)
                                .hoverable(interactionSource = removeInteraction)
                                .clickable { onRemove(item.id) },
                            contentAlignment = Alignment.Center
                        ) {
                            CloseCrossIcon(
                                color = if (removeHovered) palette.error else palette.textMuted,
                                size = 8.5.dp
                            )
                        }
                    }
                }
            }
        }
        }
    }
}

