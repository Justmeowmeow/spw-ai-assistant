package com.spw.ai.assistant

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.runtime.remember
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

/**
 * 重绘圆润播放图标（Apple Music / Fluent 风格圆角等边三角，光学居中）。
 */
@Composable
internal fun PlayTriangleIcon(
    color: Color,
    size: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val path = newComposePath().apply {
            moveTo(w * 0.24f, h * 0.255f)
            quadraticTo(w * 0.24f, h * 0.125f, w * 0.355f, h * 0.192f)
            lineTo(w * 0.775f, h * 0.435f)
            quadraticTo(w * 0.89f, h * 0.50f, w * 0.775f, h * 0.565f)
            lineTo(w * 0.355f, h * 0.808f)
            quadraticTo(w * 0.24f, h * 0.875f, w * 0.24f, h * 0.745f)
            close()
        }
        drawPath(path = path, color = color)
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

private const val OPENAI_OFFICIAL_SVG_PATH =
    "M22.2819 9.8211a5.9847 5.9847 0 0 0-.5157-4.9108 6.0462 6.0462 0 0 0-6.5098-2.9A6.0651 6.0651 0 0 0 4.9807 4.1818a5.9847 5.9847 0 0 0-3.9977 2.9 6.0462 6.0462 0 0 0 .7427 7.0966 5.98 5.98 0 0 0 .511 4.9107 6.051 6.051 0 0 0 6.5146 2.9001A5.9847 5.9847 0 0 0 13.2599 24a6.0557 6.0557 0 0 0 5.7718-4.2058 5.9894 5.9894 0 0 0 3.9977-2.9001 6.0557 6.0557 0 0 0-.7475-7.0729zm-9.022 12.6081a4.4755 4.4755 0 0 1-2.8764-1.0408l.1419-.0804 4.7783-2.7582a.7948.7948 0 0 0 .3927-.6813v-6.7369l2.02 1.1686a.071.071 0 0 1 .038.052v5.5826a4.504 4.504 0 0 1-4.4945 4.4944zm-9.6607-4.1254a4.4708 4.4708 0 0 1-.5346-3.0137l.142.0852 4.783 2.7582a.7712.7712 0 0 0 .7806 0l5.8428-3.3685v2.3324a.0804.0804 0 0 1-.0332.0615L9.74 19.9502a4.4992 4.4992 0 0 1-6.1408-1.6464zM2.3408 7.8956a4.485 4.485 0 0 1 2.3655-1.9728V11.6a.7664.7664 0 0 0 .3879.6765l5.8144 3.3543-2.0201 1.1685a.0757.0757 0 0 1-.071 0l-4.8303-2.7865A4.504 4.504 0 0 1 2.3408 7.872zm16.5963 3.8558L13.1038 8.364 15.1192 7.2a.0757.0757 0 0 1 .071 0l4.8303 2.7913a4.4944 4.4944 0 0 1-.6765 8.1042v-5.6772a.79.79 0 0 0-.407-.667zm2.0107-3.0231l-.142-.0852-4.7735-2.7818a.7759.7759 0 0 0-.7854 0L9.409 9.2297V6.8974a.0662.0662 0 0 1 .0284-.0615l4.8303-2.7866a4.4992 4.4992 0 0 1 6.6802 4.66zM8.3065 12.863l-2.02-1.1638a.0804.0804 0 0 1-.038-.0567V6.0742a4.4992 4.4992 0 0 1 7.3757-3.4537l-.142.0805L8.704 5.459a.7948.7948 0 0 0-.3927.6813zm1.0976-2.3654l2.602-1.4998 2.6069 1.4998v2.9994l-2.5974 1.4997-2.6067-1.4997Z"

/** OpenAI / ChatGPT 官方 24x24 Simple Icons SVG 矢量图标 */
@Composable
internal fun ChatGptLogoIcon(
    color: Color,
    size: Dp = 20.dp,
    modifier: Modifier = Modifier
) {
    val logoPath = remember {
        PathParser().parsePathString(OPENAI_OFFICIAL_SVG_PATH).toPath(target = newComposePath())
    }
    Canvas(modifier = modifier.size(size)) {
        withTransform({
            scale(scaleX = this.size.width / 24f, scaleY = this.size.height / 24f, pivot = Offset.Zero)
        }) {
            drawPath(path = logoPath, color = color)
        }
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
internal fun SendRightArrowIcon(
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.13f).coerceAtLeast(1.6f)
        val cy = h * 0.50f
        drawLine(color, Offset(w * 0.16f, cy), Offset(w * 0.80f, cy), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.54f, h * 0.22f), Offset(w * 0.82f, cy), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.54f, h * 0.78f), Offset(w * 0.82f, cy), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
internal fun CheckMarkIcon(
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.12f).coerceAtLeast(1.5f)
        drawLine(color, Offset(w * 0.18f, h * 0.52f), Offset(w * 0.42f, h * 0.76f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.42f, h * 0.76f), Offset(w * 0.84f, h * 0.26f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

@Composable
internal fun ChevronIcon(
    expanded: Boolean,
    color: Color
) {
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, auraTween(100))
    Canvas(modifier = Modifier.size(width = 10.dp, height = 6.dp).graphicsLayer { rotationZ = rotation }) {
        val stroke = (size.height * 0.24f).coerceAtLeast(1.5f)
        val w = size.width
        val h = size.height
        val inset = stroke * 0.6f
        drawLine(color, Offset(inset, inset), Offset(w / 2f, h - inset), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w / 2f, h - inset), Offset(w - inset, inset), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 思考强度图标（极简灯泡 + 底座微线，Fluent 线框风格） */
@Composable
internal fun ReasoningBulbIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.105f).coerceAtLeast(1.3f)

        val bulb = newComposePath().apply {
            moveTo(w * 0.36f, h * 0.68f)
            cubicTo(w * 0.36f, h * 0.59f, w * 0.22f, h * 0.54f, w * 0.22f, h * 0.38f)
            cubicTo(w * 0.22f, h * 0.21f, w * 0.34f, h * 0.11f, w * 0.50f, h * 0.11f)
            cubicTo(w * 0.66f, h * 0.11f, w * 0.78f, h * 0.21f, w * 0.78f, h * 0.38f)
            cubicTo(w * 0.78f, h * 0.54f, w * 0.64f, h * 0.59f, w * 0.64f, h * 0.68f)
            close()
        }
        drawPath(
            path = bulb,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(color, Offset(w * 0.39f, h * 0.79f), Offset(w * 0.61f, h * 0.79f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.43f, h * 0.89f), Offset(w * 0.57f, h * 0.89f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 双重叠圆角方框复制图标（Fluent / ChatGPT 风格） */
@Composable
internal fun CopySquareIcon(
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.10f).coerceAtLeast(1.3f)
        val r = w * 0.13f

        // 前景完整圆角方块（左下）
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.14f, h * 0.32f),
            size = Size(w * 0.52f, h * 0.54f),
            cornerRadius = CornerRadius(r, r),
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        // 背景露出的右上 L 形圆角轮廓
        val backPath = newComposePath().apply {
            moveTo(w * 0.34f, h * 0.32f)
            lineTo(w * 0.34f, h * 0.24f)
            quadraticTo(w * 0.34f, h * 0.14f, w * 0.44f, h * 0.14f)
            lineTo(w * 0.76f, h * 0.14f)
            quadraticTo(w * 0.86f, h * 0.14f, w * 0.86f, h * 0.24f)
            lineTo(w * 0.86f, h * 0.58f)
            quadraticTo(w * 0.86f, h * 0.68f, w * 0.76f, h * 0.68f)
            lineTo(w * 0.66f, h * 0.68f)
        }
        drawPath(
            path = backPath,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/** 顺时针圆形刷新/重新生成图标（Lucide rotate-cw 几何：圆弧顺时针收口于右上箭头尖端） */
@Composable
internal fun RefreshArcIcon(
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.10f).coerceAtLeast(1.3f)
        val cx = w * 0.50f
        val cy = h * 0.50f
        val r = w * 0.34f

        // 从 4 点钟（30°）顺时针画 295° 至 1:50（325° / -35°），右侧自然留出开口
        val endDeg = -35.0
        drawArc(
            color = color,
            startAngle = 30f,
            sweepAngle = 295f,
            useCenter = false,
            topLeft = Offset(cx - r, cy - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )

        // 箭头尖端精确落在圆弧终点，两翼向正上与正左张开，形成标准顺时针箭头
        val endRad = Math.toRadians(endDeg)
        val tipX = cx + r * kotlin.math.cos(endRad).toFloat()
        val tipY = cy + r * kotlin.math.sin(endRad).toFloat()
        val arm = w * 0.21f

        val arrow = newComposePath().apply {
            moveTo(tipX, tipY - arm)
            lineTo(tipX, tipY)
            lineTo(tipX - arm, tipY)
        }
        drawPath(
            path = arrow,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/** 极简垃圾桶删除图标（Fluent / Lucide 线框风格） */
@Composable
internal fun TrashCanIcon(
    color: Color,
    size: Dp = 14.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.10f).coerceAtLeast(1.3f)

        // 桶盖提手与横杆
        drawLine(color, Offset(w * 0.16f, h * 0.26f), Offset(w * 0.84f, h * 0.26f), strokeWidth = stroke, cap = StrokeCap.Round)
        val handle = newComposePath().apply {
            moveTo(w * 0.38f, h * 0.26f)
            lineTo(w * 0.38f, h * 0.17f)
            quadraticTo(w * 0.38f, h * 0.12f, w * 0.44f, h * 0.12f)
            lineTo(w * 0.56f, h * 0.12f)
            quadraticTo(w * 0.62f, h * 0.12f, w * 0.62f, h * 0.17f)
            lineTo(w * 0.62f, h * 0.26f)
        }
        drawPath(handle, color = color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))

        // 桶身
        val body = newComposePath().apply {
            moveTo(w * 0.24f, h * 0.26f)
            lineTo(w * 0.29f, h * 0.80f)
            quadraticTo(w * 0.30f, h * 0.88f, w * 0.38f, h * 0.88f)
            lineTo(w * 0.62f, h * 0.88f)
            quadraticTo(w * 0.70f, h * 0.88f, w * 0.71f, h * 0.80f)
            lineTo(w * 0.76f, h * 0.26f)
        }
        drawPath(body, color = color, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))

        // 桶身内部两道竖纹
        drawLine(color, Offset(w * 0.43f, h * 0.42f), Offset(w * 0.44f, h * 0.72f), strokeWidth = stroke * 0.9f, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.57f, h * 0.42f), Offset(w * 0.56f, h * 0.72f), strokeWidth = stroke * 0.9f, cap = StrokeCap.Round)
    }
}

/** 编辑铅笔图标（用于编辑重发与重命名会话） */
@Composable
internal fun EditPencilIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.105f).coerceAtLeast(1.3f)

        val body = newComposePath().apply {
            moveTo(w * 0.18f, h * 0.82f)
            lineTo(w * 0.24f, h * 0.60f)
            lineTo(w * 0.68f, h * 0.16f)
            quadraticTo(w * 0.75f, h * 0.10f, w * 0.82f, h * 0.17f)
            lineTo(w * 0.83f, h * 0.18f)
            quadraticTo(w * 0.90f, h * 0.25f, w * 0.84f, h * 0.32f)
            lineTo(w * 0.40f, h * 0.76f)
            close()
        }
        drawPath(
            path = body,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = color,
            start = Offset(w * 0.59f, h * 0.25f),
            end = Offset(w * 0.75f, h * 0.41f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** 搜索放大镜图标 */
@Composable
internal fun SearchGlassIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.11f).coerceAtLeast(1.35f)
        val r = w * 0.27f
        val cx = w * 0.44f
        val cy = h * 0.44f
        drawCircle(
            color = color,
            radius = r,
            center = Offset(cx, cy),
            style = Stroke(width = stroke)
        )
        drawLine(
            color = color,
            start = Offset(cx + r * 0.72f, cy + r * 0.72f),
            end = Offset(w * 0.84f, h * 0.84f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** 圆润关闭/删除叉号图标 */
@Composable
internal fun CloseCrossIcon(
    color: Color,
    size: Dp = 11.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.13f).coerceAtLeast(1.4f)
        drawLine(color, Offset(w * 0.22f, h * 0.22f), Offset(w * 0.78f, h * 0.78f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.78f, h * 0.22f), Offset(w * 0.22f, h * 0.78f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 快捷指令 `/` 徽章图标 */
@Composable
internal fun SlashCommandIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.105f).coerceAtLeast(1.3f)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.11f, h * 0.11f),
            size = Size(w * 0.78f, h * 0.78f),
            cornerRadius = CornerRadius(w * 0.22f, h * 0.22f),
            style = Stroke(width = stroke)
        )
        drawLine(
            color = color,
            start = Offset(w * 0.59f, h * 0.28f),
            end = Offset(w * 0.41f, h * 0.72f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

/** 黑胶唱片图标（/当前 指令） */
@Composable
internal fun VinylDiscIcon(
    color: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val stroke = (w * 0.095f).coerceAtLeast(1.3f)

        drawCircle(color = color, radius = w * 0.40f, center = Offset(cx, cy), style = Stroke(width = stroke))
        drawCircle(color = color, radius = w * 0.13f, center = Offset(cx, cy), style = Stroke(width = stroke))
        drawCircle(color = color, radius = w * 0.045f, center = Offset(cx, cy))
    }
}

/** 播放队列图标（/队列 指令） */
@Composable
internal fun QueueListIcon(
    color: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.105f).coerceAtLeast(1.35f)

        drawLine(color, Offset(w * 0.14f, h * 0.24f), Offset(w * 0.86f, h * 0.24f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.14f, h * 0.50f), Offset(w * 0.86f, h * 0.50f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.14f, h * 0.76f), Offset(w * 0.52f, h * 0.76f), strokeWidth = stroke, cap = StrokeCap.Round)

        val miniPlay = newComposePath().apply {
            moveTo(w * 0.64f, h * 0.65f)
            quadraticTo(w * 0.64f, h * 0.61f, w * 0.68f, h * 0.635f)
            lineTo(w * 0.85f, h * 0.735f)
            quadraticTo(w * 0.89f, h * 0.76f, w * 0.85f, h * 0.785f)
            lineTo(w * 0.68f, h * 0.885f)
            quadraticTo(w * 0.64f, h * 0.91f, w * 0.64f, h * 0.87f)
            close()
        }
        drawPath(path = miniPlay, color = color)
    }
}

/** 宝石图标（/宝藏 指令） */
@Composable
internal fun GemDiamondIcon(
    color: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.095f).coerceAtLeast(1.3f)

        val outline = newComposePath().apply {
            moveTo(w * 0.28f, h * 0.18f)
            lineTo(w * 0.72f, h * 0.18f)
            lineTo(w * 0.88f, h * 0.40f)
            lineTo(w * 0.50f, h * 0.85f)
            lineTo(w * 0.12f, h * 0.40f)
            close()
        }
        drawPath(
            path = outline,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(color, Offset(w * 0.14f, h * 0.40f), Offset(w * 0.86f, h * 0.40f), strokeWidth = stroke * 0.85f)
        drawLine(color, Offset(w * 0.36f, h * 0.19f), Offset(w * 0.50f, h * 0.83f), strokeWidth = stroke * 0.8f)
        drawLine(color, Offset(w * 0.64f, h * 0.19f), Offset(w * 0.50f, h * 0.83f), strokeWidth = stroke * 0.8f)
    }
}

/** 均衡器音律柱图标（/品味 指令） */
@Composable
internal fun EqualizerBarsIcon(
    color: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.135f).coerceAtLeast(1.6f)

        drawLine(color, Offset(w * 0.24f, h * 0.82f), Offset(w * 0.24f, h * 0.44f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.50f, h * 0.82f), Offset(w * 0.50f, h * 0.18f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.76f, h * 0.82f), Offset(w * 0.76f, h * 0.34f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 场景歌单音符图标（/歌单 指令） */
@Composable
internal fun PlaylistNoteIcon(
    color: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.10f).coerceAtLeast(1.3f)

        drawLine(color, Offset(w * 0.14f, h * 0.26f), Offset(w * 0.54f, h * 0.26f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.14f, h * 0.52f), Offset(w * 0.48f, h * 0.52f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.14f, h * 0.78f), Offset(w * 0.42f, h * 0.78f), strokeWidth = stroke, cap = StrokeCap.Round)

        drawOval(
            color = color,
            topLeft = Offset(w * 0.54f, h * 0.64f),
            size = Size(w * 0.26f, h * 0.20f)
        )
        val stem = newComposePath().apply {
            moveTo(w * 0.77f, h * 0.72f)
            lineTo(w * 0.77f, h * 0.24f)
            cubicTo(w * 0.86f, h * 0.25f, w * 0.92f, h * 0.33f, w * 0.88f, h * 0.44f)
        }
        drawPath(
            path = stem,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/** 新建对话加号圆圈图标（/新对话 指令） */
@Composable
internal fun PlusCircleIcon(
    color: Color,
    size: Dp = 15.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.10f).coerceAtLeast(1.3f)
        drawCircle(
            color = color,
            radius = w * 0.39f,
            center = Offset(w * 0.5f, h * 0.5f),
            style = Stroke(width = stroke)
        )
        drawLine(color, Offset(w * 0.5f, h * 0.32f), Offset(w * 0.5f, h * 0.68f), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(color, Offset(w * 0.32f, h * 0.5f), Offset(w * 0.68f, h * 0.5f), strokeWidth = stroke, cap = StrokeCap.Round)
    }
}

/** 回到底部向下箭头矢量图标（对话列表悬浮快捷按钮） */
@Composable
internal fun ScrollToBottomIcon(
    color: Color,
    size: Dp = 16.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.115f).coerceAtLeast(1.5f)
        // 垂直箭杆
        drawLine(
            color = color,
            start = Offset(w * 0.5f, h * 0.22f),
            end = Offset(w * 0.5f, h * 0.74f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        // 向下双翼箭头
        val arrowHead = newComposePath().apply {
            moveTo(w * 0.25f, h * 0.52f)
            lineTo(w * 0.5f, h * 0.77f)
            lineTo(w * 0.75f, h * 0.52f)
        }
        drawPath(
            path = arrowHead,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/** 迷你播控：上一首矢量图标（左侧圆角竖条 + 实心左指三角） */
@Composable
internal fun SkipPreviousIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = (w * 0.13f).coerceAtLeast(1.6f)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.18f, h * 0.22f),
            size = Size(barW, h * 0.56f),
            cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
        )
        val triangle = newComposePath().apply {
            moveTo(w * 0.80f, h * 0.22f)
            lineTo(w * 0.36f, h * 0.50f)
            lineTo(w * 0.80f, h * 0.78f)
            close()
        }
        drawPath(path = triangle, color = color)
    }
}

/** 迷你播控：下一首矢量图标（实心右指三角 + 右侧圆角竖条） */
@Composable
internal fun SkipNextIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = (w * 0.13f).coerceAtLeast(1.6f)
        val triangle = newComposePath().apply {
            moveTo(w * 0.20f, h * 0.22f)
            lineTo(w * 0.64f, h * 0.50f)
            lineTo(w * 0.20f, h * 0.78f)
            close()
        }
        drawPath(path = triangle, color = color)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.82f - barW, h * 0.22f),
            size = Size(barW, h * 0.56f),
            cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f)
        )
    }
}

/** 迷你播控：暂停双竖条矢量图标 */
@Composable
internal fun PauseBarsIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val barW = (w * 0.18f).coerceAtLeast(2.0f)
        val radius = CornerRadius(barW * 0.45f, barW * 0.45f)
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.26f, h * 0.20f),
            size = Size(barW, h * 0.60f),
            cornerRadius = radius
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.74f - barW, h * 0.20f),
            size = Size(barW, h * 0.60f),
            cornerRadius = radius
        )
    }
}

/** 迷你播控：光学居中实心播放三角矢量图标 */
@Composable
internal fun PlaySolidIcon(
    color: Color,
    size: Dp = 13.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val triangle = newComposePath().apply {
            moveTo(w * 0.28f, h * 0.18f)
            lineTo(w * 0.82f, h * 0.50f)
            lineTo(w * 0.28f, h * 0.82f)
            close()
        }
        drawPath(path = triangle, color = color)
    }
}

/** 桌宠小窗：在主窗口中展开（右上箭头 + 缺角方框）矢量图标 */
@Composable
internal fun OpenExternalIcon(
    color: Color,
    size: Dp = 12.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = (w * 0.115f).coerceAtLeast(1.3f)
        val boxPath = newComposePath().apply {
            moveTo(w * 0.52f, h * 0.22f)
            lineTo(w * 0.24f, h * 0.22f)
            lineTo(w * 0.24f, h * 0.78f)
            lineTo(w * 0.78f, h * 0.78f)
            lineTo(w * 0.78f, h * 0.48f)
        }
        drawPath(
            path = boxPath,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(
            color = color,
            start = Offset(w * 0.48f, h * 0.52f),
            end = Offset(w * 0.80f, h * 0.20f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        val head = newComposePath().apply {
            moveTo(w * 0.58f, h * 0.20f)
            lineTo(w * 0.80f, h * 0.20f)
            lineTo(w * 0.80f, h * 0.42f)
        }
        drawPath(
            path = head,
            color = color,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
