package com.spw.ai.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
    onFocusChange: (Boolean) -> Unit
) {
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

        val inputBorderColor = if (inputFocused) palette.accentBorder else palette.border
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(palette.inputBg)
                .border(1.dp, inputBorderColor, RoundedCornerShape(16.dp))
                .padding(start = 14.dp, end = 10.dp, top = 11.dp, bottom = 8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 26.dp, max = 112.dp)
                    .verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.CenterStart
            ) {
                if (inputText.isEmpty()) {
                    BasicText(
                        text = if (controller.isBusy) {
                            "AI 正在回复，继续输入并按 Enter 可加入排队..."
                        } else {
                            "问问 Aura 你的听歌品味，或输入 / 使用快捷指令..."
                        },
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textMuted,
                            fontSize = 13.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = inputText,
                    onValueChange = { onInputChange(it) },
                    textStyle = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    ),
                    cursorBrush = SolidColor(if (palette.isDark) Color.White else palette.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onFocusChange(it.isFocused) }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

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
                                if (inputText.isNotBlank()) {
                                    val exactSlash = AuraSlashCommands.findExactMatch(inputText)
                                    if (exactSlash != null) {
                                        onExecuteSlashCommand(exactSlash)
                                    } else {
                                        val toSend = inputText
                                        onInputChange("")
                                        onDismissAllPopups()
                                        controller.sendMessage(toSend)
                                    }
                                }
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
                    val pickerInteraction = remember { MutableInteractionSource() }
                    val pickerHovered by pickerInteraction.collectIsHoveredAsState()
                    val pickerBg = when {
                        modelPickerExpanded -> if (palette.isDark) Color(0x1CFFFFFF) else Color(0x14000000)
                        pickerHovered -> if (palette.isDark) Color(0x12FFFFFF) else Color(0x0D000000)
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(pickerBg)
                            .hoverable(interactionSource = pickerInteraction)
                            .clickable(
                                interactionSource = pickerInteraction,
                                indication = null
                            ) {
                                if (canSwitchModels) {
                                    onToggleModelPicker()
                                } else {
                                    onDismissAllPopups()
                                    controller.openSettingsOverlay()
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BasicText(
                            text = activePreset.model.ifBlank { activePreset.name },
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (activePreset.name.isNotBlank() && !activePreset.name.equals(activePreset.model, ignoreCase = true)) {
                            BasicText(
                                text = activePreset.name,
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textMuted,
                                    fontSize = 11.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (canSwitchModels) {
                            ChevronIcon(expanded = modelPickerExpanded, color = palette.textMuted)
                        }
                    }

                    // 思考强度快捷胶囊（Antigravity 风格）
                    val effortInteraction = remember { MutableInteractionSource() }
                    val effortHovered by effortInteraction.collectIsHoveredAsState()
                    val isCustomEffort = activeEffort != ReasoningEffort.DEFAULT
                    val effortBg = when {
                        effortPickerExpanded -> if (palette.isDark) Color(0x1CFFFFFF) else Color(0x14000000)
                        effortHovered -> if (palette.isDark) Color(0x12FFFFFF) else Color(0x0D000000)
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(effortBg)
                            .hoverable(interactionSource = effortInteraction)
                            .clickable(
                                interactionSource = effortInteraction,
                                indication = null,
                                onClick = onToggleEffortPicker
                            )
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        ReasoningBulbIcon(
                            color = if (isCustomEffort) palette.accentText else palette.textMuted,
                            size = 13.dp
                        )
                        BasicText(
                            text = "思考 · ${activeEffort.shortLabel}",
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = if (isCustomEffort) palette.textPrimary else palette.textSecondary,
                                fontSize = 11.5.sp,
                                fontWeight = if (isCustomEffort) FontWeight.Medium else FontWeight.Normal
                            ),
                            maxLines = 1
                        )
                        ChevronIcon(expanded = effortPickerExpanded, color = palette.textMuted)
                    }

                    // `/` 快捷指令触发胶囊
                    val slashInteraction = remember { MutableInteractionSource() }
                    val slashHovered by slashInteraction.collectIsHoveredAsState()
                    val slashBg = when {
                        slashPaletteVisible -> if (palette.isDark) Color(0x1CFFFFFF) else Color(0x14000000)
                        slashHovered -> if (palette.isDark) Color(0x12FFFFFF) else Color(0x0D000000)
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(slashBg)
                            .hoverable(interactionSource = slashInteraction)
                            .clickable(
                                interactionSource = slashInteraction,
                                indication = null,
                                onClick = onToggleSlashPalette
                            )
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SlashCommandIcon(
                            color = if (slashPaletteVisible) palette.accentText else palette.textMuted,
                            size = 13.dp
                        )
                        BasicText(
                            text = "指令",
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = if (slashPaletteVisible) palette.textPrimary else palette.textMuted,
                                fontSize = 11.5.sp
                            ),
                            maxLines = 1
                        )
                    }
                }

                val hasInput = inputText.isNotBlank()
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (controller.isBusy) {
                        val stopInteraction = remember { MutableInteractionSource() }
                        val stopHovered by stopInteraction.collectIsHoveredAsState()
                        val stopBg = if (hasInput) {
                            if (stopHovered) palette.errorSoft.copy(alpha = (palette.errorSoft.alpha + 0.08f).coerceAtMost(0.32f))
                            else palette.errorSoft
                        } else {
                            if (stopHovered) palette.error.copy(alpha = 0.86f) else palette.error
                        }
                        val stopIconColor = if (hasInput) palette.error else Color.White
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(stopBg)
                                .hoverable(interactionSource = stopInteraction)
                                .clickable {
                                    onDismissAllPopups()
                                    controller.stopCurrentRequest()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            StopSquareIcon(color = stopIconColor, size = 11.dp)
                        }
                    }

                    if (!controller.isBusy || hasInput) {
                        val btnInteraction = remember { MutableInteractionSource() }
                        val btnHovered by btnInteraction.collectIsHoveredAsState()
                        val btnBg = when {
                            hasInput && btnHovered -> palette.accent.copy(alpha = 0.88f)
                            hasInput -> palette.accent
                            else -> palette.accent.copy(alpha = 0.35f)
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(btnBg)
                                .hoverable(interactionSource = btnInteraction)
                                .clickable {
                                    onDismissAllPopups()
                                    if (inputText.isNotBlank()) {
                                        val exactSlash = AuraSlashCommands.findExactMatch(inputText)
                                        if (exactSlash != null) {
                                            onExecuteSlashCommand(exactSlash)
                                        } else {
                                            val toSend = inputText
                                            onInputChange("")
                                            controller.sendMessage(toSend)
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            SendRightArrowIcon(color = Color.White, size = 15.dp)
                        }
                    }
                }
            }
        }
    }
}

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
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.subtleBg)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(12.dp))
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
                BasicText(
                    text = if (isBusy) {
                        "待发送队列 (${queued.size}) · 当前回复完成后自动依次发送"
                    } else {
                        "待发送队列 (${queued.size})"
                    },
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!isBusy) {
                    val sendNowInteraction = remember { MutableInteractionSource() }
                    val sendNowHovered by sendNowInteraction.collectIsHoveredAsState()
                    BasicText(
                        text = "立即发送",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = if (sendNowHovered) palette.textPrimary else palette.accentText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .hoverable(interactionSource = sendNowInteraction)
                            .clickable(onClick = onSendNextNow)
                            .padding(horizontal = 5.dp, vertical = 1.dp)
                    )
                }
                val clearInteraction = remember { MutableInteractionSource() }
                val clearHovered by clearInteraction.collectIsHoveredAsState()
                BasicText(
                    text = "清空",
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = if (clearHovered) palette.error else palette.textMuted,
                        fontSize = 11.sp
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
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
                        .clip(RoundedCornerShape(7.dp))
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
                                .clip(RoundedCornerShape(4.dp))
                                .background(palette.accentSoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            BasicText(
                                text = "${idx + 1}",
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.accentText,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                        BasicText(
                            text = item.text.replace('\n', ' '),
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textPrimary,
                                fontSize = 12.sp
                            ),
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
                                    .clip(RoundedCornerShape(5.dp))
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
                                .clip(RoundedCornerShape(5.dp))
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

@Composable
internal fun ReasoningEffortMenu(
    activeEffort: ReasoningEffort,
    palette: SpwPalette,
    onSelect: (ReasoningEffort) -> Unit
) {
    Column(
        modifier = Modifier
            .widthIn(min = 240.dp, max = 300.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.popupBg)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ReasoningBulbIcon(color = palette.accentText, size = 12.dp)
            BasicText(
                text = "思考强度（按当前预设保存）",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textMuted,
                    fontSize = 11.sp
                )
            )
        }

        Column(
            modifier = Modifier.padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ReasoningEffort.entries.forEach { effort ->
                val isSelected = effort == activeEffort
                val rowInteraction = remember(effort.id) { MutableInteractionSource() }
                val rowHovered by rowInteraction.collectIsHoveredAsState()
                val rowBg = when {
                    rowHovered -> palette.hoverBg
                    isSelected -> palette.subtleBg
                    else -> Color.Transparent
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(rowBg)
                        .hoverable(interactionSource = rowInteraction)
                        .clickable { onSelect(effort) }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        BasicText(
                            text = effort.displayName,
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            maxLines = 1
                        )
                        BasicText(
                            text = effort.description,
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textMuted,
                                fontSize = 10.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (isSelected) {
                        Spacer(Modifier.width(8.dp))
                        CheckMarkIcon(color = palette.accentText, size = 13.dp)
                    }
                }
            }
        }
    }
}

@Composable
internal fun ModelPickerMenu(
    presets: List<ApiPreset>,
    activePresetId: String,
    palette: SpwPalette,
    onSelect: (ApiPreset) -> Unit,
    onManageModels: () -> Unit
) {
    Column(
        modifier = Modifier
            .widthIn(min = 240.dp, max = 340.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.popupBg)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(vertical = 6.dp)
    ) {
        BasicText(
            text = "模型",
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textMuted,
                fontSize = 11.sp
            ),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )

        Column(
            modifier = Modifier
                .heightIn(max = 240.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            presets.forEach { preset ->
                val isSelected = preset.id == activePresetId
                val rowInteraction = remember(preset.id) { MutableInteractionSource() }
                val rowHovered by rowInteraction.collectIsHoveredAsState()
                val rowBg = when {
                    rowHovered -> palette.hoverBg
                    isSelected -> palette.subtleBg
                    else -> Color.Transparent
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(rowBg)
                        .hoverable(interactionSource = rowInteraction)
                        .clickable { onSelect(preset) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BasicText(
                            text = preset.model.ifBlank { preset.name },
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (preset.name.isNotBlank() && !preset.name.equals(preset.model, ignoreCase = true)) {
                            BasicText(
                                text = preset.name,
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textMuted,
                                    fontSize = 11.sp
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (isSelected) {
                        Spacer(Modifier.width(8.dp))
                        CheckMarkIcon(color = palette.textPrimary, size = 13.dp)
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 6.dp)
                .height(1.dp)
                .background(palette.borderSubtle)
        )

        val manageInteraction = remember { MutableInteractionSource() }
        val manageHovered by manageInteraction.collectIsHoveredAsState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(if (manageHovered) palette.hoverBg else Color.Transparent)
                .hoverable(interactionSource = manageInteraction)
                .clickable(onClick = onManageModels)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "管理模型与预设",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textSecondary,
                    fontSize = 12.sp
                )
            )
            SettingsGearIcon(color = palette.textMuted, size = 13.dp)
        }
    }
}
