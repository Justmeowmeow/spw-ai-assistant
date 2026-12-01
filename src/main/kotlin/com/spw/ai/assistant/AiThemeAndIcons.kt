package com.spw.ai.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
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

private val composePathFactory: (() -> Path)? by lazy {
    listOf(
        "androidx.compose.ui.graphics.SkiaBackedPath_skikoKt",
        "androidx.compose.ui.graphics.DesktopPath_desktopKt",
        "androidx.compose.ui.graphics.Path_nonAndroidKt"
    ).firstNotNullOfOrNull { clsName ->
        runCatching {
            val method = Class.forName(clsName).getMethod("Path")
            val factory: () -> Path = { method.invoke(null) as Path }
            factory
        }.getOrNull()
    }
}

private fun newComposePath(): Path =
    composePathFactory?.invoke() ?: error("Compose Path factory unavailable")

/**
 * 重绘的 AI 音乐助手主图标（方案 1：无底框蓝紫渐变八分音符 + 右上角四芒星）
 * 全矢量 Canvas 绘制，在侧边栏（20dp）、顶部标题栏（20dp）、聊天气泡（18dp）和欢迎页（44dp）下均清晰锐利。
 */
@Composable
internal fun AiMusicIcon(
    size: Dp = 20.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height

        val noteBrush = Brush.linearGradient(
            colors = listOf(
                Color(0xFF0A84FF),
                Color(0xFF5E6BFF),
                Color(0xFFA855F7)
            ),
            start = Offset(0f, h),
            end = Offset(w, 0f)
        )
        val sparkleBrush = Brush.linearGradient(
            colors = listOf(
                Color(0xFF38BDF8),
                Color(0xFF818CF8),
                Color(0xFFC084FC)
            ),
            start = Offset(w * 0.55f, h * 0.05f),
            end = Offset(w, h * 0.55f)
        )

        // 1. 圆润音符头（微倾饱满椭圆感）
        val headCenterX = w * 0.31f
        val headCenterY = h * 0.74f
        val headRx = w * 0.21f
        val headRy = h * 0.165f
        drawOval(
            brush = noteBrush,
            topLeft = Offset(headCenterX - headRx, headCenterY - headRy),
            size = Size(headRx * 2f, headRy * 2f)
        )

        // 2. 音符符干 + 流畅弧形符尾
        val stemX = headCenterX + headRx * 0.72f
        val stemTopY = h * 0.20f
        val strokeW = (w * 0.115f).coerceAtLeast(1.8f)

        val stemPath = newComposePath().apply {
            moveTo(stemX, headCenterY - headRy * 0.15f)
            lineTo(stemX, stemTopY)
            cubicTo(
                stemX + w * 0.14f, stemTopY + h * 0.02f,
                stemX + w * 0.26f, stemTopY + h * 0.14f,
                stemX + w * 0.19f, stemTopY + h * 0.30f
            )
        }
        drawPath(
            path = stemPath,
            brush = noteBrush,
            style = Stroke(
                width = strokeW,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        // 3. 右上角 AI 四芒星（Sparkle）
        val sx = w * 0.77f
        val sy = h * 0.27f
        val sr = w * 0.21f
        val inner = sr * 0.26f
        val starPath = newComposePath().apply {
            moveTo(sx, sy - sr)
            cubicTo(sx, sy - inner, sx + inner, sy, sx + sr, sy)
            cubicTo(sx + inner, sy, sx, sy + inner, sx, sy + sr)
            cubicTo(sx, sy + inner, sx - inner, sy, sx - sr, sy)
            cubicTo(sx - inner, sy, sx, sy - inner, sx, sy - sr)
            close()
        }
        drawPath(path = starPath, brush = sparkleBrush)

        // 4. 大尺寸下增加一颗微光辅助星点，增强呼吸感
        if (w >= 48f) {
            val dx = w * 0.80f
            val dy = h * 0.62f
            val dr = w * 0.075f
            val din = dr * 0.30f
            val miniStar = newComposePath().apply {
                moveTo(dx, dy - dr)
                cubicTo(dx, dy - din, dx + din, dy, dx + dr, dy)
                cubicTo(dx + din, dy, dx, dy + din, dx, dy + dr)
                cubicTo(dx, dy + din, dx - din, dy, dx - dr, dy)
                cubicTo(dx - din, dy, dx, dy - din, dx, dy - dr)
                close()
            }
            drawPath(path = miniStar, brush = sparkleBrush)
        }
    }
}

/** 白色极简音符矢量，用于歌单卡片渐变封面徽章 */
@Composable
internal fun WhiteMusicNoteGlyph(
    size: Dp = 20.dp,
    color: Color = Color.White,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokeW = (w * 0.11f).coerceAtLeast(1.6f)

        drawOval(
            color = color,
            topLeft = Offset(w * 0.14f, h * 0.62f),
            size = Size(w * 0.26f, h * 0.21f)
        )
        drawOval(
            color = color,
            topLeft = Offset(w * 0.56f, h * 0.54f),
            size = Size(w * 0.26f, h * 0.21f)
        )
        val path = newComposePath().apply {
            moveTo(w * 0.37f, h * 0.70f)
            lineTo(w * 0.37f, h * 0.24f)
            lineTo(w * 0.79f, h * 0.16f)
            lineTo(w * 0.79f, h * 0.62f)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = strokeW, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
internal fun PlayTriangleIcon(
    color: Color,
    size: Dp = 11.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = newComposePath().apply {
            moveTo(w * 0.20f, h * 0.14f)
            lineTo(w * 0.88f, h * 0.50f)
            lineTo(w * 0.20f, h * 0.86f)
            close()
        }
        drawPath(path = path, color = color)
    }
}

@Composable
internal fun SendArrowIcon(
    color: Color,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.125f).coerceAtLeast(1.8f)
        drawLine(
            color = color,
            start = Offset(w * 0.50f, h * 0.80f),
            end = Offset(w * 0.50f, h * 0.22f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(w * 0.24f, h * 0.46f),
            end = Offset(w * 0.50f, h * 0.20f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(w * 0.76f, h * 0.46f),
            end = Offset(w * 0.50f, h * 0.20f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
internal fun StopSquareIcon(
    color: Color,
    size: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.12f, h * 0.12f),
            size = Size(w * 0.76f, h * 0.76f),
            cornerRadius = CornerRadius(w * 0.20f, h * 0.20f)
        )
    }
}

@Composable
internal fun SparkleIcon(
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.50f
        val cy = h * 0.50f
        val r = w * 0.44f
        val inner = r * 0.26f
        val path = newComposePath().apply {
            moveTo(cx, cy - r)
            cubicTo(cx, cy - inner, cx + inner, cy, cx + r, cy)
            cubicTo(cx + inner, cy, cx, cy + inner, cx, cy + r)
            cubicTo(cx, cy + inner, cx - inner, cy, cx - r, cy)
            cubicTo(cx - inner, cy, cx, cy - inner, cx, cy - r)
            close()
        }
        drawPath(path = path, color = color)
    }
}

/** 自定义绘制的极简设置齿轮矢量图标，用于页面右上角快速进入插件配置 */
@Composable
internal fun SettingsGearIcon(
    color: Color,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val stroke = (w * 0.095f).coerceAtLeast(1.4f)
        val innerR = w * 0.16f
        val ringR = w * 0.30f
        val toothInner = w * 0.34f
        val toothOuter = w * 0.44f

        // 中心孔
        drawCircle(
            color = color,
            radius = innerR,
            center = Offset(cx, cy),
            style = Stroke(width = stroke)
        )
        // 外环
        drawCircle(
            color = color,
            radius = ringR,
            center = Offset(cx, cy),
            style = Stroke(width = stroke)
        )
        // 8 枚均匀齿轮齿
        for (i in 0 until 8) {
            val rad = Math.toRadians(i * 45.0)
            val cos = kotlin.math.cos(rad).toFloat()
            val sin = kotlin.math.sin(rad).toFloat()
            drawLine(
                color = color,
                start = Offset(cx + cos * toothInner, cy + sin * toothInner),
                end = Offset(cx + cos * toothOuter, cy + sin * toothOuter),
                strokeWidth = (stroke * 1.15f),
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
internal fun ChevronIcon(
    expanded: Boolean,
    color: Color
) {
    Canvas(modifier = Modifier.size(width = 10.dp, height = 6.dp)) {
        val stroke = (size.height * 0.24f).coerceAtLeast(1.5f)
        val w = size.width
        val h = size.height
        val inset = stroke * 0.6f
        if (expanded) {
            drawLine(color, Offset(inset, h - inset), Offset(w / 2f, inset), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(color, Offset(w / 2f, inset), Offset(w - inset, h - inset), strokeWidth = stroke, cap = StrokeCap.Round)
        } else {
            drawLine(color, Offset(inset, inset), Offset(w / 2f, h - inset), strokeWidth = stroke, cap = StrokeCap.Round)
            drawLine(color, Offset(w / 2f, h - inset), Offset(w - inset, inset), strokeWidth = stroke, cap = StrokeCap.Round)
        }
    }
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
