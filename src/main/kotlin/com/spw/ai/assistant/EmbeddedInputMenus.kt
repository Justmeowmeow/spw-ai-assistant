package com.spw.ai.assistant

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.popup.PopupMenuDefaults

/** 统一解析 SaltUI PopupMenuDefaults 表面与边框色，供弹出菜单与划词引用浮层共享。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun resolvePopupSurfaceColors(palette: SpwPalette): Pair<Color, Color> {
    val popupStyle = PopupMenuDefaults.style()
    val containerColor = popupStyle.containerColor
        .takeIf { it != Color.Unspecified && it != Color.Transparent }
        ?: palette.popupBg
    val borderColor = popupStyle.borderColor
        .takeIf { it != Color.Unspecified && it != Color.Transparent }
        ?: palette.border
    return containerColor to borderColor
}

/** 复用 SaltUI 3.1.0 桌面弹出菜单视觉令牌（PopupMenuDefaults 表面/细边 + 双层柔和投影 + 4dp 桌面内距），同时保留树内定位与单击切换。 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun AuraPopupMenuSurface(
    palette: SpwPalette,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(vertical = 5.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val (containerColor, borderColor) = resolvePopupSurfaceColors(palette)
    val shape = SaltTheme.shapes.large
    val ambientShadow = remember(palette.isDark) {
        Shadow(
            radius = 24.dp,
            color = Color.Black.copy(alpha = if (palette.isDark) 0.28f else 0.06f),
            offset = DpOffset(0.dp, 8.dp)
        )
    }
    val keyShadow = remember(palette.isDark) {
        Shadow(
            radius = 9.dp,
            color = Color.Black.copy(alpha = if (palette.isDark) 0.24f else 0.075f),
            offset = DpOffset(0.dp, 2.dp)
        )
    }

    Card(
        modifier = modifier
            .dropShadow(shape = shape, shadow = ambientShadow)
            .dropShadow(shape = shape, shadow = keyShadow)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            ),
        shape = shape,
        color = containerColor,
        border = BorderStroke(Dp.Hairline, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

/** 对齐 SaltUI 桌面 MenuRow（32dp 最小行高、medium 圆角、原生 LocalIndication 与平滑悬停反馈），同时保留 Aura 键盘焦点与原图标。 */
@Composable
internal fun AuraPopupMenuRow(
    palette: SpwPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    highlighted: Boolean = false,
    role: Role = Role.Button,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
    contentPadding: PaddingValues = PaddingValues(horizontal = 10.dp, vertical = 7.dp),
    horizontalArrangement: Arrangement.Horizontal = Arrangement.SpaceBetween,
    content: @Composable RowScope.() -> Unit
) {
    val hovered by interactionSource.collectIsHoveredAsState()
    val targetBg = when {
        hovered || highlighted -> palette.hoverBg
        selected -> palette.subtleBg
        else -> Color.Transparent
    }
    val rowBg by animateColorAsState(targetValue = targetBg, animationSpec = auraTween(90))
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp)
            .clip(SaltTheme.shapes.medium)
            .background(rowBg)
            .hoverable(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = role,
                onClick = onClick
            )
            .padding(contentPadding),
        horizontalArrangement = horizontalArrangement,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
internal fun ReasoningEffortMenu(
    activeEffort: ReasoningEffort,
    palette: SpwPalette,
    onSelect: (ReasoningEffort) -> Unit
) {
    val menuFocus = rememberMenuFocus(ReasoningEffort.entries.size, ReasoningEffort.entries.indexOf(activeEffort))
    AuraPopupMenuSurface(
        palette = palette,
        modifier = Modifier
            .widthIn(min = 240.dp, max = 300.dp)
            .onPreviewKeyEvent(menuFocus::onKey)
            .verticalScroll(rememberScrollState())
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ReasoningBulbIcon(color = palette.accentText, size = 12.dp)
            Text(
                text = "思考强度（按当前预设保存）",
                color = palette.textMuted,
                fontSize = 11.sp,
                fontFamily = palette.fontFamily
            )
        }

        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            ReasoningEffort.entries.forEachIndexed { index, effort ->
                val isSelected = effort == activeEffort
                val rowInteraction = remember(effort.id) { MutableInteractionSource() }
                AuraPopupMenuRow(
                    palette = palette,
                    onClick = { onSelect(effort) },
                    modifier = menuFocus.item(Modifier, index),
                    selected = isSelected,
                    highlighted = menuFocus.index == index,
                    role = Role.RadioButton,
                    interactionSource = rowInteraction
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = effort.displayName,
                            color = palette.textPrimary,
                            fontSize = 12.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            fontFamily = palette.fontFamily,
                            maxLines = 1
                        )
                        Text(
                            text = effort.description,
                            color = palette.textMuted,
                            fontSize = 10.5.sp,
                            fontFamily = palette.fontFamily,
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
    AuraPopupMenuSurface(
        palette = palette,
        modifier = Modifier
            .widthIn(min = 240.dp, max = 340.dp)
            .onPreviewKeyEvent(menuFocus::onKey)
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            text = "模型",
            color = palette.textMuted,
            fontSize = 11.sp,
            fontFamily = palette.fontFamily,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
        )

        Column(
            modifier = Modifier.padding(horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            presets.forEachIndexed { index, preset ->
                val isSelected = preset.id == activePresetId
                val rowInteraction = remember(preset.id) { MutableInteractionSource() }
                AuraPopupMenuRow(
                    palette = palette,
                    onClick = { onSelect(preset) },
                    modifier = menuFocus.item(Modifier, index),
                    selected = isSelected,
                    highlighted = menuFocus.index == index,
                    role = Role.RadioButton,
                    interactionSource = rowInteraction,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = preset.model.ifBlank { preset.name },
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            fontFamily = palette.fontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (preset.name.isNotBlank() && !preset.name.equals(preset.model, ignoreCase = true)) {
                            Text(
                                text = preset.name,
                                color = palette.textMuted,
                                fontSize = 11.sp,
                                fontFamily = palette.fontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    if (isSelected) {
                        Spacer(Modifier.width(8.dp))
                        CheckMarkIcon(color = palette.accentText, size = 13.dp)
                    }
                }
            }
        }

        ItemDivider(
            modifier = Modifier.padding(vertical = 5.dp),
            color = palette.borderSubtle,
            startIndent = 0.dp
        )

        val manageInteraction = remember { MutableInteractionSource() }
        AuraPopupMenuRow(
            palette = palette,
            onClick = onManageModels,
            modifier = menuFocus.item(Modifier, presets.size).padding(horizontal = 4.dp),
            highlighted = menuFocus.index == presets.size,
            interactionSource = manageInteraction
        ) {
            Text(
                text = "管理模型与预设",
                color = palette.textSecondary,
                fontSize = 12.sp,
                fontFamily = palette.fontFamily
            )
            SettingsGearIcon(color = palette.textMuted, size = 13.dp)
        }
    }
}
