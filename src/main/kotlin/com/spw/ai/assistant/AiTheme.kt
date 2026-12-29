package com.spw.ai.assistant

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.BasicButton
import com.moriafly.salt.ui.ButtonColors
import com.moriafly.salt.ui.ButtonDefaults
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.SaltColors
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.screen.BasicScreenDefaults

internal val LocalAuraReducedMotion = staticCompositionLocalOf { false }

@Composable
internal fun <T> auraTween(durationMillis: Int): TweenSpec<T> =
    tween(durationMillis = if (LocalAuraReducedMotion.current) 0 else durationMillis)

/** 减少动效时直接采用目标状态，也终止已经开始的展开/退场，不重建内容作用域。 */
@Composable
internal fun auraVisibilityState(visible: Boolean): MutableTransitionState<Boolean> {
    val reduced = LocalAuraReducedMotion.current
    return remember(reduced, reduced && visible) { MutableTransitionState(visible) }
        .also { it.targetState = visible }
}

/** 只淡入当前内容，不保留可交互的旧会话；正文流式增量不更换 contentKey。 */
@Composable
internal fun Modifier.fadeOnContentChange(contentKey: Any): Modifier {
    val reduced = LocalAuraReducedMotion.current
    val opacity = remember(contentKey) { Animatable(if (reduced) 1f else 0.65f) }
    val spec = auraTween<Float>(140)
    LaunchedEffect(opacity, reduced) {
        if (reduced) opacity.snapTo(1f) else opacity.animateTo(1f, spec)
    }
    return graphicsLayer { alpha = opacity.value }
}

internal data class SpwPalette(
    val isDark: Boolean,
    val fontFamily: FontFamily? = null,
    val canvasBg: Color,
    val cardBg: Color,
    val popupBg: Color,
    val subtleBg: Color,
    val hoverBg: Color,
    val inputBg: Color,
    val sidebarSelectedBg: Color,
    val border: Color,
    val borderSubtle: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val accentSoft: Color,
    val accentBorder: Color,
    val accentText: Color,
    val userBubbleBg: Color,
    val userBubbleBorder: Color,
    val assistantBubbleBg: Color,
    val success: Color,
    val warn: Color,
    val error: Color,
    val errorSoft: Color,
    val scrim: Color
)

private val LightSpwPalette = SpwPalette(
    isDark = false,
    canvasBg = Color(0xFFF8F8F8), // 0x64FFFFFF over SaltTheme.colors.background (#FFF3F3F3)
    cardBg = Color(0x80FFFFFF),
    popupBg = Color(0xFFFFFFFF),
    subtleBg = Color(0x0A000000),
    hoverBg = Color(0x14000000),
    inputBg = Color(0xFFF3F3F3),
    sidebarSelectedBg = Color(0x0D000000), // 与 SPW 原生 SidebarItemLayout 0.05 alpha 一致
    border = Color(0x1F000000),
    borderSubtle = Color(0x12000000),
    textPrimary = Color(0xFF1E1715),
    textSecondary = Color(0xFF686868),
    textMuted = Color(0x80000000),
    accent = Color(0xFF0470E6),
    accentSoft = Color(0x1A0470E6),
    accentBorder = Color(0x4D0470E6),
    accentText = Color(0xFF0470E6),
    userBubbleBg = Color(0x1A0470E6),
    userBubbleBorder = Color(0x380470E6),
    assistantBubbleBg = Color(0xB3FFFFFF),
    success = Color(0xFF16A34A),
    warn = Color(0xFFD97706),
    error = Color(0xFFDC2626),
    errorSoft = Color(0x26DC2626),
    scrim = Color(0x55000000)
)

private val DarkSpwPalette = SpwPalette(
    isDark = true,
    // 与 SPW 原生主内容区完全一致的中性炭灰体系（无偏蓝色相）
    canvasBg = Color(0xFF232323),          // 0x1E3A3A3A over SaltTheme.colors.background (#FF202020)
    cardBg = Color(0x08FFFFFF),            // SaltTheme.colors.subBackground
    popupBg = Color(0xFF242424),           // 不透明弹窗与菜单底色
    subtleBg = Color(0x0CFFFFFF),
    hoverBg = Color(0x18FFFFFF),
    inputBg = Color(0x10FFFFFF),
    sidebarSelectedBg = Color(0x14FFFFFF), // 与 SPW 深色侧边栏原生选中态一致
    border = Color(0x1AEBEEF1),            // SaltTheme.colors.stroke
    borderSubtle = Color(0x10EBEEF1),
    textPrimary = Color(0xFFEBEEF1),       // SaltTheme.colors.text
    textSecondary = Color(0xBFE1E6EB),     // SaltTheme.colors.subText
    textMuted = Color(0x78E1E6EB),
    accent = Color(0xFF0088FF),            // 高对比按钮主色
    accentSoft = Color(0x244CC2FF),
    accentBorder = Color(0x554CC2FF),
    accentText = Color(0xFF4CC2FF),        // SPW 深色原生 highlight (#FF4CC2FF)
    userBubbleBg = Color(0x260088FF),
    userBubbleBorder = Color(0x4D4CC2FF),
    assistantBubbleBg = Color(0x0EFFFFFF),
    success = Color(0xFF22C55E),
    warn = Color(0xFFF59E0B),
    error = Color(0xFFEF4444),
    errorSoft = Color(0x33EF4444),
    scrim = Color(0x88000000)
)

internal data class HostSidebarStyle(
    val selectedBg: Color,
    val hoverBg: Color,
    val textColor: Color,
    val selectedTextColor: Color,
    val textStyle: TextStyle,
    val selectedTextStyle: TextStyle,
    val showIndicator: Boolean
)

private fun readHostWindowStyleName(): String {
    return runCatching {
        val appConfigCls = HostThemeMembers.type(SpwHostSymbols.APP_CONFIG_CLASS)
        val instance = appConfigCls.hostThemeField("INSTANCE").get(null)
        appConfigCls.hostThemeMethod("getSpwWindowStyle").invoke(instance)?.toString().orEmpty()
    }.getOrDefault("None")
}

private fun hasHostCustomWallpaper(): Boolean {
    return runCatching {
        val appConfigCls = HostThemeMembers.type(SpwHostSymbols.APP_CONFIG_CLASS)
        val instance = appConfigCls.hostThemeField("INSTANCE").get(null)
        val path = appConfigCls.hostThemeMethod("getWallpaperFilePath").invoke(instance) as? String
        path?.isNotBlank() == true
    }.getOrDefault(false)
}

@OptIn(InternalComposeApi::class)
@Composable
private fun rememberHostContentSurfaceTint(): Color? {
    val composer = currentComposer
    return runCatching {
        val cls = HostThemeMembers.type(SpwHostSymbols.MAIN_CONTENT_TINT_CLASS)
        val raw = (cls.hostThemeMethod(SpwHostSymbols.MAIN_CONTENT_TINT_METHOD, Composer::class.java)
            .invoke(null, composer) as? Long) ?: return null
        if (raw == 0L || raw == 16L) return null
        Color(raw.toULong())
    }.onFailure { err ->
        AuraLog.warnOnce("host-content-tint", "读取宿主主内容区画布叠加色失败，回退至内置色值", err)
    }.getOrNull()
}

/**
 * 直接从宿主 SaltUI 的 [SaltTheme] 读取颜色、深浅色与字体族，
 * 仅针对 SPW 特有的窗口材质与主画布叠加色做轻量适配。
 */
@Composable
internal fun rememberSpwPalette(): SpwPalette {
    val saltColors: SaltColors = SaltTheme.colors
    val hostDark = SaltTheme.configs.isDarkTheme
    val fontFamily = SaltTheme.textStyles.main.fontFamily
    val contentTint = rememberHostContentSurfaceTint()
    val windowStyle = readHostWindowStyleName()
    val hasCustomWallpaper = hasHostCustomWallpaper()
    val isTranslucentBackdrop = (windowStyle.isNotBlank() && windowStyle != "None") || hasCustomWallpaper
    val useTransparentCanvas = EmbeddedUiHooks.isHostContentHiddenHookActive

    if (!hostDark) {
        val baseBg = saltColors.background.takeIf { it.alpha >= 0.95f } ?: Color(0xFFF3F3F3)
        val fallbackCanvas = (contentTint ?: Color(0x64FFFFFF)).compositeOver(baseBg)
        val canvasBg = if (useTransparentCanvas) Color.Transparent else fallbackCanvas
        val highlight = saltColors.highlight
        val border = saltColors.stroke.let { s ->
            if (s.alpha < 0.08f) Color(0x1A000000) else s
        }
        val popupBg = if (saltColors.popup.alpha >= 0.95f) {
            saltColors.popup
        } else {
            saltColors.popup.compositeOver(Color.White)
        }
        // 保留 4 种浅色样式各自的原生半透明卡片色（None #80FFFFFF / Acrylic #33FFFFFF / Mica #B9FFFFFF / MicaAlt #99FFFFFF）
        val cardBg = saltColors.subBackground
        val inputBg = if (isTranslucentBackdrop) Color(0x88FFFFFF) else LightSpwPalette.inputBg
        val assistantBg = if (isTranslucentBackdrop) {
            saltColors.subBackground
        } else {
            Color(0xCCFFFFFF)
        }
        return LightSpwPalette.copy(
            fontFamily = fontFamily,
            canvasBg = canvasBg,
            cardBg = cardBg,
            popupBg = popupBg,
            inputBg = inputBg,
            border = border,
            borderSubtle = border.copy(alpha = (border.alpha * 0.6f).coerceAtLeast(0.06f)),
            textPrimary = saltColors.text,
            textSecondary = saltColors.subText,
            textMuted = saltColors.text.copy(alpha = 0.48f),
            accent = highlight,
            accentSoft = highlight.copy(alpha = 0.12f),
            accentBorder = highlight.copy(alpha = 0.34f),
            accentText = highlight,
            userBubbleBg = highlight.copy(alpha = 0.11f),
            userBubbleBorder = highlight.copy(alpha = 0.25f),
            assistantBubbleBg = assistantBg,
            success = saltColors.success,
            warn = saltColors.warning,
            error = saltColors.error,
            errorSoft = saltColors.error.copy(alpha = 0.15f)
        )
    }

    val baseBg = saltColors.background.takeIf { it.alpha >= 0.95f } ?: Color(0xFF202020)
    val fallbackCanvas = (contentTint ?: Color(0x1E3A3A3A)).compositeOver(baseBg)
    val canvasBg = if (useTransparentCanvas) Color.Transparent else fallbackCanvas
    val highlight = saltColors.highlight
    val border = saltColors.stroke.let { s ->
        if (s.alpha < 0.08f) Color(0x1AEBEEF1) else s
    }
    val popupBg = if (saltColors.popup.alpha >= 0.95f) {
        saltColors.popup
    } else {
        saltColors.popup.compositeOver(DarkSpwPalette.popupBg)
    }
    // 保留 4 种深色样式各自的原生半透明卡片色（None #08FFFFFF / Acrylic·Mica·MicaAlt #0DFFFFFF）
    val cardBg = saltColors.subBackground
    val darkAccent = if (highlight == DarkSpwPalette.accentText) DarkSpwPalette.accent else highlight
    val darkUserBubbleBg = darkAccent.copy(alpha = 0.17f)
    val darkInputBg = if (hasCustomWallpaper) saltColors.subBackground else DarkSpwPalette.inputBg
    val darkAssistantBg = if (hasCustomWallpaper) saltColors.subBackground else DarkSpwPalette.assistantBubbleBg
    return DarkSpwPalette.copy(
        fontFamily = fontFamily,
        canvasBg = canvasBg,
        cardBg = cardBg,
        popupBg = popupBg,
        inputBg = darkInputBg,
        border = border,
        borderSubtle = border.copy(alpha = (border.alpha * 0.6f).coerceAtLeast(0.06f)),
        textPrimary = saltColors.text,
        textSecondary = saltColors.subText,
        textMuted = saltColors.text.copy(alpha = 0.48f),
        accent = darkAccent,
        accentSoft = highlight.copy(alpha = 0.16f),
        accentBorder = highlight.copy(alpha = 0.38f),
        accentText = highlight,
        userBubbleBg = darkUserBubbleBg,
        userBubbleBorder = highlight.copy(alpha = 0.34f),
        assistantBubbleBg = darkAssistantBg,
        success = saltColors.success,
        warn = saltColors.warning,
        error = saltColors.error,
        errorSoft = saltColors.error.copy(alpha = 0.20f)
    )
}

/**
 * 直接从 SPW 宿主 CompositionLocal 读取原生 SidebarItemStyle（背景色、文字色、字体样式、指示条显隐），
 * 缺失时回退至 SaltUI [SaltTheme] 默认风格，确保与「音乐库 / 设置」等原生侧边栏项 100% 一致。
 */
@Composable
internal fun rememberHostSidebarStyle(palette: SpwPalette): HostSidebarStyle {
    val defaultTextStyle = SaltTheme.textStyles.main.copy(fontWeight = FontWeight.Normal)
    val fallbackSelectedBg = SaltTheme.colors.subText.copy(alpha = 0.05f)
    val fallbackHoverBg = SaltTheme.colors.subText.copy(alpha = 0.05f)
    val fallback = HostSidebarStyle(
        selectedBg = if (fallbackSelectedBg.alpha > 0f) fallbackSelectedBg else palette.sidebarSelectedBg,
        hoverBg = if (fallbackHoverBg.alpha > 0f) fallbackHoverBg else palette.sidebarSelectedBg.copy(alpha = palette.sidebarSelectedBg.alpha * 0.65f),
        textColor = SaltTheme.colors.text,
        selectedTextColor = SaltTheme.colors.text,
        textStyle = defaultTextStyle,
        selectedTextStyle = defaultTextStyle,
        showIndicator = true
    )

    val local = remember {
        runCatching {
            val cls = HostThemeMembers.type(SpwHostSymbols.SIDEBAR_ITEM_LAYOUT_CLASS)
            cls.hostThemeMethod(SpwHostSymbols.SIDEBAR_ITEM_STYLE_LOCAL_GETTER).invoke(null) as? CompositionLocal<*>
        }.getOrNull()
    }
    val style = local?.current ?: return fallback

    return remember(style, fallback) {
        runCatching {
            val cls = style.javaClass
            val bgMethod = cls.hostThemeMethod(
                SpwHostSymbols.SIDEBAR_STYLE_BG_METHOD,
                Boolean::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )
            val textColorMethod = cls.hostThemeMethod(
                SpwHostSymbols.SIDEBAR_STYLE_TEXT_COLOR_METHOD,
                Boolean::class.javaPrimitiveType
            )
            val textStyleMethod = cls.hostThemeMethod(
                SpwHostSymbols.SIDEBAR_STYLE_TEXT_STYLE_METHOD,
                Boolean::class.javaPrimitiveType
            )
            val indicatorMethod = cls.hostThemeMethod(SpwHostSymbols.SIDEBAR_STYLE_INDICATOR_METHOD)

            EmbeddedUiHooks.bypassSidebarStyleMask = true
            try {
                fun decodeColor(raw: Any?, default: Color): Color {
                    val v = (raw as? Long) ?: return default
                    return if (v == 0L || v == 16L) default else Color(v.toULong())
                }
                val selBg = decodeColor(bgMethod.invoke(style, true, false), fallback.selectedBg)
                val hovBg = decodeColor(bgMethod.invoke(style, false, true), fallback.hoverBg)
                val normalTextColor = decodeColor(textColorMethod.invoke(style, false), fallback.textColor)
                val selTextColor = decodeColor(textColorMethod.invoke(style, true), fallback.selectedTextColor)
                val normalTextStyle = (textStyleMethod.invoke(style, false) as? TextStyle) ?: fallback.textStyle
                val selTextStyle = (textStyleMethod.invoke(style, true) as? TextStyle) ?: fallback.selectedTextStyle
                val showIndicator = (indicatorMethod.invoke(style) as? Boolean) ?: fallback.showIndicator
                HostSidebarStyle(
                    selectedBg = selBg,
                    hoverBg = hovBg,
                    textColor = normalTextColor,
                    selectedTextColor = selTextColor,
                    textStyle = normalTextStyle,
                    selectedTextStyle = selTextStyle,
                    showIndicator = showIndicator
                )
            } finally {
                EmbeddedUiHooks.bypassSidebarStyleMask = false
            }
        }.onFailure { err ->
            AuraLog.warnOnce("host-sidebar-style", "读取宿主 SidebarItemStyle 失败，回退至 SaltTheme 默认样式", err)
        }.getOrDefault(fallback)
    }
}

/**
 * 直接通过 SaltUI [BasicScreenDefaults.ContentPadding] 读取原生页面顶部安全边距，
 * 搭配 SaltUI DesktopTitleBar 标准高度 56.dp，确保与宿主页面标题垂直位置 100% 对齐。
 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun rememberHostScreenHeaderMetrics(): Pair<Dp, Dp> {
    val topInset = BasicScreenDefaults.ContentPadding.calculateTopPadding()
    return topInset to 56.dp
}

@Composable
internal fun FieldLabel(text: String, palette: SpwPalette) {
    Text(
        text = text,
        color = palette.textSecondary,
        fontSize = 12.sp,
        fontFamily = palette.fontFamily
    )
}

@Composable
internal fun CompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    palette: SpwPalette,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE
) {
    var focused by remember { mutableStateOf(false) }
    val shape = SaltTheme.shapes.medium
    val borderColor by animateColorAsState(
        targetValue = if (focused) palette.accentBorder else palette.border,
        animationSpec = auraTween(100)
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.inputBg)
            .border(
                width = if (focused) 1.dp else Dp.Hairline,
                color = borderColor,
                shape = shape
            )
            .padding(horizontal = 11.dp, vertical = 8.dp)
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = palette.textMuted,
                fontSize = 12.sp,
                fontFamily = palette.fontFamily
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
            minLines = minLines,
            maxLines = maxLines,
            visualTransformation = visualTransformation,
            textStyle = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary, fontSize = 12.sp),
            cursorBrush = SolidColor(if (palette.isDark) Color.White else palette.accent),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
        )
    }
}

@Composable
internal fun GhostButton(
    text: String,
    palette: SpwPalette,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val background by animateColorAsState(
        if (selected || hovered) palette.hoverBg else palette.cardBg, auraTween(100)
    )
    BasicButton(
        onClick = onClick,
        modifier = Modifier.hoverable(interactionSource = interactionSource),
        size = ControlSize.Small,
        shape = ButtonDefaults.shape,
        colors = ButtonColors(
            containerColor = background,
            contentColor = palette.textPrimary,
            disabledContainerColor = palette.cardBg,
            disabledContentColor = palette.textMuted
        ),
        border = BorderStroke(Dp.Hairline, palette.border),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
        interactionSource = interactionSource
    ) {
        Text(
            text = text,
            color = palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = palette.fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun SoftTagButton(
    text: String,
    bg: Color,
    fg: Color,
    borderColor: Color?,
    fontFamily: FontFamily? = null,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val effectiveBg = when {
        !hovered -> bg
        bg.alpha >= 0.6f -> bg.copy(alpha = (bg.alpha * 0.88f).coerceAtLeast(0.75f))
        else -> bg.copy(alpha = (bg.alpha + 0.07f).coerceAtMost(0.24f))
    }
    BasicButton(
        onClick = onClick,
        modifier = Modifier.hoverable(interactionSource = interactionSource),
        size = ControlSize.Small,
        shape = ButtonDefaults.shape,
        colors = ButtonColors(
            containerColor = effectiveBg,
            contentColor = fg,
            disabledContainerColor = bg.copy(alpha = 0.5f),
            disabledContentColor = fg.copy(alpha = 0.55f)
        ),
        border = borderColor?.let { BorderStroke(Dp.Hairline, it) },
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 5.dp),
        interactionSource = interactionSource
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = fontFamily,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
