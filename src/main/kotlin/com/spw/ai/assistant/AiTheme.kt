package com.spw.ai.assistant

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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class SpwPalette(
    val isDark: Boolean,
    val fontFamily: FontFamily? = null,
    val canvasBg: Color,
    val cardBg: Color,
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
    canvasBg = Color(0xFFF6F7F9),
    cardBg = Color(0xFFFFFFFF),
    subtleBg = Color(0xFFF3F4F7),
    hoverBg = Color(0xFFECEEF2),
    inputBg = Color(0xFFF5F6F8),
    sidebarSelectedBg = Color(0x0D000000), // 与 SPW 原生 SidebarItemLayout 0.05 alpha 一致
    border = Color(0xFFE4E7EC),
    borderSubtle = Color(0xFFEEF0F4),
    textPrimary = Color(0xFF18181B),
    textSecondary = Color(0xFF667085),
    textMuted = Color(0xFF98A2B3),
    accent = Color(0xFF007AFF),
    accentSoft = Color(0xFFEFF6FF),
    accentBorder = Color(0xFFBFDBFE),
    accentText = Color(0xFF0066D6),
    userBubbleBg = Color(0xFFEAF3FF),
    userBubbleBorder = Color(0xFFD0E4FF),
    assistantBubbleBg = Color(0xFFFAFAFC),
    success = Color(0xFF16A34A),
    warn = Color(0xFFD97706),
    error = Color(0xFFDC2626),
    errorSoft = Color(0xFFFEE2E2),
    scrim = Color(0x55000000)
)

private val DarkSpwPalette = SpwPalette(
    isDark = true,
    canvasBg = Color(0xFF13151B),
    cardBg = Color(0xFF1B1E27),
    subtleBg = Color(0xFF232733),
    hoverBg = Color(0xFF2B3040),
    inputBg = Color(0xFF232834),
    sidebarSelectedBg = Color(0x14FFFFFF), // 与 SPW 深色侧边栏原生选中态一致
    border = Color(0xFF2E3442),
    borderSubtle = Color(0xFF252A36),
    textPrimary = Color(0xFFF1F4F9),
    textSecondary = Color(0xFF9BA3B5),
    textMuted = Color(0xFF6C7486),
    accent = Color(0xFF3B82F6),
    accentSoft = Color(0x263B82F6),
    accentBorder = Color(0x553B82F6),
    accentText = Color(0xFF60A5FA),
    userBubbleBg = Color(0xFF1D2C44),
    userBubbleBorder = Color(0xFF2E4568),
    assistantBubbleBg = Color(0xFF1F232E),
    success = Color(0xFF22C55E),
    warn = Color(0xFFF59E0B),
    error = Color(0xFFEF4444),
    errorSoft = Color(0x33EF4444),
    scrim = Color(0x88000000)
)

@Composable
internal fun rememberSpwPalette(): SpwPalette {
    val systemDark = isSystemInDarkTheme()
    val hostDark = rememberHostDarkTheme(systemDark)
    val fontFamily = rememberHostFontFamily()
    val base = if (hostDark) DarkSpwPalette else LightSpwPalette
    return base.copy(fontFamily = fontFamily)
}

@Composable
internal fun rememberHostFontFamily(): FontFamily? {
    val local = remember {
        runCatching {
            val cls = Class.forName("androidx.compose.ui.\u02B6")
            cls.getMethod("\u0529").invoke(null) as? CompositionLocal<*>
        }.getOrNull()
    } ?: return null
    val saltTextStyles = local.current ?: return null
    return remember(saltTextStyles) {
        runCatching {
            saltTextStyles.javaClass.methods
                .firstOrNull { it.parameterCount == 0 && it.returnType == TextStyle::class.java }
                ?.invoke(saltTextStyles) as? TextStyle
        }.getOrNull()?.fontFamily
    }
}

private fun rememberHostDarkTheme(systemDark: Boolean): Boolean {
    return runCatching {
        val appConfigCls = Class.forName("com.xuncorp.voxzen.util.AppConfig")
        val instance = appConfigCls.getField("INSTANCE").get(null)
        val themeEnum = appConfigCls.getMethod("getLightDarkTheme").invoke(instance)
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
            val cls = Class.forName("androidx.compose.ui.\u04CC")
            cls.getMethod("\u037F").invoke(null) as? CompositionLocal<*>
        }.getOrNull()
    }
    val style = local?.current
    return remember(style, palette.isDark) {
        if (style == null) {
            palette.sidebarSelectedBg to palette.sidebarSelectedBg.copy(alpha = 0.65f)
        } else {
            runCatching {
                val bgMethod = style.javaClass.getMethod(
                    "\u037F",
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
                val hovColor = if (hovRaw != 0L && hovRaw != 16L) Color(hovRaw.toULong()) else selColor.copy(alpha = 0.65f)
                selColor to hovColor
            }.getOrDefault(palette.sidebarSelectedBg to palette.sidebarSelectedBg.copy(alpha = 0.65f))
        }
    }
}

/**
 * 直接从 SPW 宿主 BasicScreenDefaults (0F51) 读取原生页面顶部安全边距与 DesktopTitleBar 高度（56.dp），
 * 确保与「音乐库 / 文件夹 / 设置 / 统计」切换时标题垂直位置 100% 像素级对齐。
 */
@OptIn(InternalComposeApi::class)
@Composable
internal fun rememberHostScreenHeaderMetrics(): Pair<Dp, Dp> {
    val composer = currentComposer
    return runCatching {
        val cls = Class.forName("androidx.compose.ui.\u0F51")
        val instance = cls.getField("\u037F").get(null)
        val titleBarHeight = (cls.getMethod("\u037F").invoke(instance) as? Float)?.dp ?: 56.dp
        val paddingValues = cls.getMethod("\u037F", Composer::class.java)
            .invoke(instance, composer) as? PaddingValues
        val topInset = paddingValues?.calculateTopPadding() ?: 36.dp
        topInset to titleBarHeight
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
    visualTransformation: VisualTransformation = VisualTransformation.None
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
            singleLine = true,
            visualTransformation = visualTransformation,
            textStyle = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary, fontSize = 12.sp),
            cursorBrush = SolidColor(palette.accent),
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
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (hovered) palette.hoverBg else palette.cardBg)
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
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    val effectiveBg = if (hovered) bg.copy(alpha = (bg.alpha * 0.88f).coerceAtLeast(0.75f)) else bg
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
                fontFamily = rememberHostFontFamily(),
                color = fg,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}
