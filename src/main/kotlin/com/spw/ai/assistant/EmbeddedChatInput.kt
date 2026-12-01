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
    onToggleModelPicker: () -> Unit,
    onDismissModelPicker: () -> Unit,
    onInputChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp)
    ) {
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
                        text = "问问 Aura 你的听歌品味，或让它从曲库挑歌直接生成临时歌单播放...",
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
                    onValueChange = { if (!controller.isBusy) onInputChange(it) },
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
                            if (event.type == KeyEventType.KeyDown &&
                                (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                                !event.isShiftPressed
                            ) {
                                if (!controller.isBusy && inputText.isNotBlank()) {
                                    val toSend = inputText
                                    onInputChange("")
                                    onDismissModelPicker()
                                    controller.sendMessage(toSend)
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
            val configuredPresets = controller.configuredPresets()
            val canSwitchModels = configuredPresets.size > 1 ||
                (configuredPresets.size == 1 && configuredPresets.first().id != activePreset.id)

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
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
                                onDismissModelPicker()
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

                val canSend = !controller.isBusy && inputText.isNotBlank()
                val btnInteraction = remember { MutableInteractionSource() }
                val btnHovered by btnInteraction.collectIsHoveredAsState()
                val btnBg = when {
                    controller.isBusy -> palette.error
                    canSend && btnHovered -> palette.accent.copy(alpha = 0.88f)
                    canSend -> palette.accent
                    else -> palette.accent.copy(alpha = 0.35f)
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(btnBg)
                        .hoverable(interactionSource = btnInteraction)
                        .clickable {
                            onDismissModelPicker()
                            if (controller.isBusy) {
                                controller.stopCurrentRequest()
                            } else if (inputText.isNotBlank()) {
                                val toSend = inputText
                                onInputChange("")
                                controller.sendMessage(toSend)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (controller.isBusy) {
                        StopSquareIcon(color = Color.White, size = 11.dp)
                    } else {
                        SendRightArrowIcon(color = Color.White, size = 15.dp)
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
