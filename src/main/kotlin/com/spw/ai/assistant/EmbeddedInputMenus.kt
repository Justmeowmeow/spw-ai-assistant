package com.spw.ai.assistant

import androidx.compose.runtime.getValue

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp


@Composable
internal fun ReasoningEffortMenu(
    activeEffort: ReasoningEffort,
    palette: SpwPalette,
    onSelect: (ReasoningEffort) -> Unit
) {
    val menuFocus = rememberMenuFocus(ReasoningEffort.entries.size, ReasoningEffort.entries.indexOf(activeEffort))
    Column(
        modifier = Modifier
            .widthIn(min = 240.dp, max = 300.dp)
            .onPreviewKeyEvent(menuFocus::onKey)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.popupBg)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .verticalScroll(rememberScrollState())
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
            ReasoningEffort.entries.forEachIndexed { index, effort ->
                val isSelected = effort == activeEffort
                val rowInteraction = remember(effort.id) { MutableInteractionSource() }
                val rowHovered by rowInteraction.collectIsHoveredAsState()
                val rowBg = when {
                    rowHovered || menuFocus.index == index -> palette.hoverBg
                    isSelected -> palette.subtleBg
                    else -> Color.Transparent
                }
                Row(
                    modifier = menuFocus.item(Modifier, index)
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
    val menuFocus = rememberMenuFocus(presets.size + 1, presets.indexOfFirst { it.id == activePresetId }.coerceAtLeast(0))
    Column(
        modifier = Modifier
            .widthIn(min = 240.dp, max = 340.dp)
            .onPreviewKeyEvent(menuFocus::onKey)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.popupBg)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .verticalScroll(rememberScrollState())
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
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            presets.forEachIndexed { index, preset ->
                val isSelected = preset.id == activePresetId
                val rowInteraction = remember(preset.id) { MutableInteractionSource() }
                val rowHovered by rowInteraction.collectIsHoveredAsState()
                val rowBg = when {
                    rowHovered || menuFocus.index == index -> palette.hoverBg
                    isSelected -> palette.subtleBg
                    else -> Color.Transparent
                }
                Row(
                    modifier = menuFocus.item(Modifier, index)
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
            modifier = menuFocus.item(Modifier, presets.size)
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
