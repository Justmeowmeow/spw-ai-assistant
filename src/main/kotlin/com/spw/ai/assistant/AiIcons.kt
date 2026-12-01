package com.spw.ai.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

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
 * Aura 主图标（无底框蓝紫渐变八分音符 + 右上角四芒星）
 * 全矢量 Canvas 绘制，在侧边栏（20dp）、顶部标题栏（20dp）、聊天气泡（18dp）和欢迎页（38dp）下均清晰锐利。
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

        // 1. 圆润音符头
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

        // 3. 右上角四芒星（Sparkle）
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

/** 自定义绘制的六齿圆润轮廓设置齿轮（Fluent / Lucide 风格连续外轮廓 + 中心圆孔） */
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

        drawCircle(
            color = color,
            radius = w * 0.145f,
            center = Offset(cx, cy),
            style = Stroke(width = stroke)
        )

        val rOuter = w * 0.43f
        val rInner = w * 0.305f
        val halfToothRad = Math.toRadians(11.5)
        val valleyOffsetRad = Math.toRadians(30.0)

        fun pt(angleRad: Double, r: Float): Offset = Offset(
            cx + kotlin.math.cos(angleRad).toFloat() * r,
            cy + kotlin.math.sin(angleRad).toFloat() * r
        )

        val path = newComposePath().apply {
            for (i in 0 until 6) {
                val base = Math.toRadians(-90.0 + i * 60.0)
                val pStart = pt(base - halfToothRad, rOuter)
                val pPeak = pt(base, rOuter * 1.03f)
                val pEnd = pt(base + halfToothRad, rOuter)
                val pValley = pt(base + valleyOffsetRad, rInner)
                val pShoulderOut = pt(base + halfToothRad + Math.toRadians(6.0), (rOuter + rInner) * 0.5f)
                val nextBase = Math.toRadians(-90.0 + ((i + 1) % 6) * 60.0)
                val pNextStart = pt(nextBase - halfToothRad, rOuter)
                val pShoulderIn = pt(nextBase - halfToothRad - Math.toRadians(6.0), (rOuter + rInner) * 0.5f)

                if (i == 0) {
                    moveTo(pStart.x, pStart.y)
                }
                quadraticTo(pPeak.x, pPeak.y, pEnd.x, pEnd.y)
                quadraticTo(pShoulderOut.x, pShoulderOut.y, pValley.x, pValley.y)
                quadraticTo(pShoulderIn.x, pShoulderIn.y, pNextStart.x, pNextStart.y)
            }
            close()
        }

        drawPath(
            path = path,
            color = color,
            style = Stroke(
                width = stroke,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )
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
