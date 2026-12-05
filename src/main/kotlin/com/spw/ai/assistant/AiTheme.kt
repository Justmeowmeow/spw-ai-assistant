package com.spw.ai.assistant

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    // 与 SPW 1.19.3.0 原生主内容区完全一致的中性炭灰体系（无偏蓝色相）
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

private data class HostSaltColors(
    val highlight: Color,
    val background: Color,
    val subBackground: Color,
    val popup: Color,
    val stroke: Color,
    val text: Color,
    val subText: Color
)

@OptIn(InternalComposeApi::class)
@Composable
private fun rememberHostSaltColors(): HostSaltColors? {
    val composer = currentComposer
    return runCatching {
        val themeCls = HostThemeMembers.type(SpwHostSymbols.SALT_THEME_CLASS)
        val themeInstance = themeCls.hostThemeField(SpwHostSymbols.SALT_THEME_INSTANCE).get(null)
        val colorsObj = themeCls.hostThemeMethod(SpwHostSymbols.SALT_THEME_COLORS_METHOD, Composer::class.java, Int::class.javaPrimitiveType)
            .invoke(themeInstance, composer, 0) ?: return null
        val cls = colorsObj.javaClass
        fun readColor(methodName: String): Color? {
            val raw = (cls.hostThemeMethod(methodName).invoke(colorsObj) as? Long) ?: return null
            if (raw == 0L || raw == 16L) return null
            return Color(raw.toULong())
        }
        val bg = readColor(SpwHostSymbols.SALT_COLORS_BACKGROUND_METHOD) ?: return null
        val subBg = readColor(SpwHostSymbols.SALT_COLORS_SUB_BACKGROUND_METHOD) ?: bg
        val text = readColor(SpwHostSymbols.SALT_COLORS_TEXT_METHOD) ?: return null
        val subText = readColor(SpwHostSymbols.SALT_COLORS_SUB_TEXT_METHOD) ?: text.copy(alpha = 0.72f)
        val highlight = readColor(SpwHostSymbols.SALT_COLORS_HIGHLIGHT_METHOD) ?: Color(0xFF0088FF)
        val popup = readColor(SpwHostSymbols.SALT_COLORS_POPUP_METHOD) ?: bg
        val stroke = readColor(SpwHostSymbols.SALT_COLORS_STROKE_METHOD) ?: text.copy(alpha = 0.12f)
        HostSaltColors(
            highlight = highlight,
            background = bg,
            subBackground = subBg,
            popup = popup,
            stroke = stroke,
            text = text,
            subText = subText
        )
    }.onFailure { err ->
        AuraLog.warnOnce("host-salt-colors", "读取宿主 SaltTheme.colors 失败，回退至内置色板", err)
    }.getOrNull()
}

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

@Composable
internal fun rememberSpwPalette(): SpwPalette {
    val systemDark = isSystemInDarkTheme()
    val hostDark = rememberHostDarkTheme(systemDark)
    val fontFamily = rememberHostFontFamily()
    val hostColors = rememberHostSaltColors()
    val contentTint = rememberHostContentSurfaceTint()
    val windowStyle = readHostWindowStyleName()
    val isTranslucentBackdrop = (windowStyle.isNotBlank() && windowStyle != "None") || hasHostCustomWallpaper()
    val useTransparentCanvas = EmbeddedUiHooks.isHostContentHiddenHookActive

    if (!hostDark) {
        val baseBg = hostColors?.background?.takeIf { it.alpha >= 0.95f } ?: Color(0xFFF3F3F3)
        val fallbackCanvas = (contentTint ?: Color(0x64FFFFFF)).compositeOver(baseBg)
        val canvasBg = if (useTransparentCanvas) Color.Transparent else fallbackCanvas
        if (hostColors == null) {
            return LightSpwPalette.copy(fontFamily = fontFamily, canvasBg = canvasBg)
        }
        val highlight = hostColors.highlight
        val border = hostColors.stroke.let { s ->
            if (s.alpha < 0.08f) Color(0x1A000000) else s
        }
        val popupBg = if (hostColors.popup.alpha >= 0.95f) {
            hostColors.popup
        } else {
            hostColors.popup.compositeOver(Color.White)
        }
        // 保留 4 种浅色样式各自的原生半透明卡片色（None #80FFFFFF / Acrylic #33FFFFFF / Mica #B9FFFFFF / MicaAlt #99FFFFFF）
        val cardBg = hostColors.subBackground
        val inputBg = if (isTranslucentBackdrop) Color(0x88FFFFFF) else LightSpwPalette.inputBg
        val assistantBg = if (isTranslucentBackdrop) {
            hostColors.subBackground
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
            textPrimary = hostColors.text,
            textSecondary = hostColors.subText,
            textMuted = hostColors.text.copy(alpha = 0.48f),
            accent = highlight,
            accentSoft = highlight.copy(alpha = 0.12f),
            accentBorder = highlight.copy(alpha = 0.34f),
            accentText = highlight,
            userBubbleBg = highlight.copy(alpha = 0.11f),
            userBubbleBorder = highlight.copy(alpha = 0.25f),
            assistantBubbleBg = assistantBg
        )
    }

    val baseBg = hostColors?.background?.takeIf { it.alpha >= 0.95f } ?: Color(0xFF202020)
    val fallbackCanvas = (contentTint ?: Color(0x1E3A3A3A)).compositeOver(baseBg)
    val canvasBg = if (useTransparentCanvas) Color.Transparent else fallbackCanvas
    if (hostColors == null) {
        return DarkSpwPalette.copy(fontFamily = fontFamily, canvasBg = canvasBg)
    }
    val highlight = hostColors.highlight
    val border = hostColors.stroke.let { s ->
        if (s.alpha < 0.08f) Color(0x1AEBEEF1) else s
    }
    val popupBg = if (hostColors.popup.alpha >= 0.95f) {
        hostColors.popup
    } else {
        hostColors.popup.compositeOver(DarkSpwPalette.popupBg)
    }
    // 保留 4 种深色样式各自的原生半透明卡片色（None #08FFFFFF / Acrylic·Mica·MicaAlt #0DFFFFFF）
    val cardBg = hostColors.subBackground
    return DarkSpwPalette.copy(
        fontFamily = fontFamily,
        canvasBg = canvasBg,
        cardBg = cardBg,
        popupBg = popupBg,
        border = border,
        borderSubtle = border.copy(alpha = (border.alpha * 0.6f).coerceAtLeast(0.06f)),
        textPrimary = hostColors.text,
        textSecondary = hostColors.subText,
        textMuted = hostColors.text.copy(alpha = 0.48f),
        accentSoft = highlight.copy(alpha = 0.16f),
        accentBorder = highlight.copy(alpha = 0.38f),
        accentText = highlight,
        userBubbleBg = Color(0xFF0088FF).copy(alpha = 0.17f),
        userBubbleBorder = highlight.copy(alpha = 0.34f)
    )
}

@OptIn(InternalComposeApi::class)
@Composable
internal fun rememberHostFontFamily(): FontFamily? {
    val composer = currentComposer
    return runCatching {
        val cls = HostThemeMembers.type(SpwHostSymbols.SALT_THEME_CLASS)
        val instance = cls.hostThemeField(SpwHostSymbols.SALT_THEME_INSTANCE).get(null)
        val styles = cls.hostThemeMethod(SpwHostSymbols.SALT_THEME_TEXT_STYLES_METHOD, Composer::class.java, Int::class.javaPrimitiveType)
            .invoke(instance, composer, 0)
        (styles.javaClass.hostThemeMethod(SpwHostSymbols.SALT_TEXT_STYLE_MAIN_METHOD).invoke(styles) as TextStyle).fontFamily
    }.onFailure { err ->
        AuraLog.warnOnce("host-font-family", "读取宿主正文字体失败，回退至默认字体", err)
    }.getOrNull()
}

private fun rememberHostDarkTheme(systemDark: Boolean): Boolean {
    return runCatching {
        val appConfigCls = HostThemeMembers.type(SpwHostSymbols.APP_CONFIG_CLASS)
        val instance = appConfigCls.hostThemeField("INSTANCE").get(null)
        val themeEnum = appConfigCls.hostThemeMethod("getLightDarkTheme").invoke(instance)
        when (themeEnum?.toString()) {
            "Light" -> false
            "Dark" -> true
            else -> systemDark
        }
    }.getOrDefault(systemDark)
}

/**
 * 直接从 SPW 宿主 CompositionLocal 读取原生 SidebarItemStyle 的选中/悬停背景色（Exact 64-bit Color），
 * 确保浅色、深色、壁纸与亚克力主题下与「音乐库 / 设置」等原生侧边栏项 100% 同色。
 */
@Composable
internal fun rememberHostSidebarBgColors(palette: SpwPalette): Pair<Color, Color> {
    val local = remember {
        runCatching {
            val cls = HostThemeMembers.type(SpwHostSymbols.SIDEBAR_ITEM_LAYOUT_CLASS)
            cls.hostThemeMethod(SpwHostSymbols.SIDEBAR_ITEM_STYLE_LOCAL_GETTER).invoke(null) as? CompositionLocal<*>
        }.getOrNull()
    }
    val style = local?.current
    return remember(style, palette) {
        val fallbackHover = palette.sidebarSelectedBg.copy(alpha = palette.sidebarSelectedBg.alpha * 0.65f)
        if (style == null) {
            palette.sidebarSelectedBg to fallbackHover
        } else {
            runCatching {
                val bgMethod = style.javaClass.hostThemeMethod(
                    SpwHostSymbols.SIDEBAR_STYLE_BG_METHOD,
                    Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                )
                EmbeddedUiHooks.bypassSidebarStyleMask = true
                val (selRaw, hovRaw) = try {
                    val s = (bgMethod.invoke(style, true, false) as? Long) ?: 0L
                    val h = (bgMethod.invoke(style, false, true) as? Long) ?: 0L
                    s to h
                } finally {
                    EmbeddedUiHooks.bypassSidebarStyleMask = false
                }
                val selColor = if (selRaw != 0L && selRaw != 16L) Color(selRaw.toULong()) else palette.sidebarSelectedBg
                val hovColor = if (hovRaw != 0L && hovRaw != 16L) Color(hovRaw.toULong()) else selColor.copy(alpha = selColor.alpha * 0.65f)
                selColor to hovColor
            }.onFailure { err ->
                AuraLog.warnOnce("host-sidebar-bg", "读取宿主 SidebarItemStyle 背景色失败，回退至内置色板", err)
            }.getOrDefault(palette.sidebarSelectedBg to fallbackHover)
        }
    }
}

/**
 * 直接从 SPW 宿主 BasicScreenDefaults 读取原生页面顶部安全边距与 DesktopTitleBar 高度，
 * 确保与「音乐库 / 文件夹 / 设置 / 统计」切换时标题垂直位置 100% 像素级对齐。
 */
@OptIn(InternalComposeApi::class)
@Composable
internal fun rememberHostScreenHeaderMetrics(): Pair<Dp, Dp> {
    val composer = currentComposer
    return runCatching {
        val cls = HostThemeMembers.type(SpwHostSymbols.BASIC_SCREEN_DEFAULTS_CLASS)
        val instance = cls.hostThemeField(SpwHostSymbols.BASIC_SCREEN_DEFAULTS_INSTANCE).get(null)
        val titleBarHeight = (cls.hostThemeMethod(SpwHostSymbols.BASIC_SCREEN_TITLE_BAR_HEIGHT_METHOD).invoke(instance) as? Float)?.dp ?: 56.dp
        val paddingValues = cls.hostThemeMethod(SpwHostSymbols.BASIC_SCREEN_CONTENT_PADDING_METHOD, Composer::class.java, Int::class.javaPrimitiveType)
            .invoke(instance, composer, 0) as? PaddingValues
        val topInset = paddingValues?.calculateTopPadding() ?: 36.dp
        topInset to titleBarHeight
    }.onFailure { err ->
        AuraLog.warnOnce("host-header-metrics", "读取宿主 BasicScreenDefaults 失败，回退至默认顶栏尺寸", err)
    }.getOrDefault(36.dp to 56.dp)
}

@Composable
internal fun FieldLabel(text: String, palette: SpwPalette) {
    BasicText(
        text = text,
        style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 12.sp)
    )
}

@Composable
internal fun CompactTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    palette: SpwPalette,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    singleLine: Boolean = true
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(palette.inputBg)
            .border(
                width = 1.dp,
                color = if (focused) palette.accentBorder else palette.border,
                shape = RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        if (value.isEmpty()) {
            BasicText(
                text = placeholder,
                style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted, fontSize = 12.sp)
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = singleLine,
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
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .border(1.dp, palette.border, RoundedCornerShape(8.dp))
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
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
    val baseMod = Modifier
        .clip(RoundedCornerShape(8.dp))
        .background(effectiveBg)
    val mod = if (borderColor != null) {
        baseMod.border(1.dp, borderColor, RoundedCornerShape(8.dp))
    } else {
        baseMod
    }
    Box(
        modifier = mod
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                fontFamily = fontFamily,
                color = fg,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}
