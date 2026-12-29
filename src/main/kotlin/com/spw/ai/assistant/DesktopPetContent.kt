package com.spw.ai.assistant

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.delay
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import org.jetbrains.skia.Image as SkiaImage

/** 懒解码并常驻缓存 8 态透明 PNG 精灵图（每张 256x256，仅解码一次）。 */
internal object DesktopPetSprites {
    private val cache = java.util.concurrent.ConcurrentHashMap<DesktopPetMood, ImageBitmap>()

    fun load(mood: DesktopPetMood): ImageBitmap? {
        cache[mood]?.let { return it }
        val stream = DesktopPetSprites::class.java.getResourceAsStream(mood.resourcePath) ?: return null
        val bytes = stream.use { it.readBytes() }
        if (bytes.isEmpty()) return null
        val decoded = runCatching { SkiaImage.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
            ?: return null
        return cache.putIfAbsent(mood, decoded) ?: decoded
    }
}

/**
 * 桌宠本体固定窗口内容（仅包含悬停极简播控条 + 桌宠本体）。
 * 展开/收起聊天小窗或右键菜单时本窗口永不改变尺寸，彻底消除扩窗导致的 Skia 重绘割裂。
 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun DesktopPetBaseSurface(
    mood: DesktopPetMood,
    config: DesktopPetConfig,
    playback: DesktopPetPlaybackState,
    bubbleOpen: Boolean,
    menuOpen: Boolean,
    hasPendingAlert: Boolean,
    reduceMotion: Boolean,
    palette: SpwPalette,
    onToggleBubble: () -> Unit,
    onClosePopovers: () -> Unit,
    onToggleMenu: (Boolean) -> Unit,
    onPlaybackAction: (String) -> Unit,
    onPatPet: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit,
    onOpenMainAura: () -> Unit
) {
    val hoverSource = remember { MutableInteractionSource() }
    val isHovered by hoverSource.collectIsHoveredAsState()
    val showMiniControls = (isHovered || bubbleOpen) && !menuOpen && mood != DesktopPetMood.DRAGGED

    val barEnter = remember(reduceMotion) {
        if (reduceMotion) {
            fadeIn(tween(0))
        } else {
            fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                scaleIn(
                    initialScale = 0.92f,
                    transformOrigin = TransformOrigin(0.5f, 1f),
                    animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMedium)
                ) +
                slideInVertically(
                    initialOffsetY = { it / 3 },
                    animationSpec = tween(160, easing = FastOutSlowInEasing)
                )
        }
    }
    val barExit = remember(reduceMotion) {
        if (reduceMotion) {
            fadeOut(tween(0))
        } else {
            fadeOut(tween(110, easing = FastOutSlowInEasing)) +
                scaleOut(
                    targetScale = 0.94f,
                    transformOrigin = TransformOrigin(0.5f, 1f),
                    animationSpec = tween(110)
                ) +
                slideOutVertically(
                    targetOffsetY = { it / 4 },
                    animationSpec = tween(110)
                )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .hoverable(hoverSource)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom,
            modifier = Modifier.fillMaxWidth()
        ) {
            AnimatedVisibility(
                visible = showMiniControls,
                enter = barEnter,
                exit = barExit
            ) {
                DesktopPetHoverBar(
                    isPlaying = playback.isPlaying,
                    bubbleOpen = bubbleOpen,
                    hasPendingAlert = hasPendingAlert,
                    palette = palette,
                    reduceMotion = reduceMotion,
                    onPrev = { onPlaybackAction("previous") },
                    onTogglePlay = { onPlaybackAction("toggle") },
                    onNext = { onPlaybackAction("next") },
                    onToggleBubble = onToggleBubble,
                    onOpenMainAura = onOpenMainAura
                )
            }

            Spacer(Modifier.height(6.dp))

            DesktopPetSpriteActor(
                mood = mood,
                sizeDp = config.sizeDp,
                petOffsetX = 0,
                isHovered = isHovered,
                reduceMotion = reduceMotion,
                onPatPet = {
                    if (bubbleOpen || menuOpen) onClosePopovers() else onPatPet()
                },
                onDoubleClick = onToggleBubble,
                onSecondaryClick = { onToggleMenu(!menuOpen) },
                onDragStart = onDragStart,
                onDragMove = onDragMove,
                onDragEnd = onDragEnd
            )
        }
    }
}

/**
 * 独立悬浮浮层窗口内容（承载快捷提问 Markdown 气泡与右键菜单），
 * 尺寸固定常驻复用，展开/收起仅做纯合成动效，零窗口尺寸跳变与闪烁。
 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun DesktopPetPopoverSurface(
    config: DesktopPetConfig,
    bubbleState: DesktopPetQuickBubbleState,
    bubbleOpen: Boolean,
    menuOpen: Boolean,
    reduceMotion: Boolean,
    palette: SpwPalette,
    popoverBelow: Boolean = false,
    mood: DesktopPetMood = DesktopPetMood.IDLE,
    playback: DesktopPetPlaybackState = DesktopPetPlaybackState(),
    onSendPrompt: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onNewSession: () -> Unit = {},
    onOpenMainAura: () -> Unit,
    onOpenBubble: () -> Unit,
    onCloseBubble: () -> Unit,
    onCloseMenu: () -> Unit,
    onChangeSize: (DesktopPetSize) -> Unit,
    onToggleAlwaysOnTop: () -> Unit,
    onResetPosition: () -> Unit = {},
    onHidePet: () -> Unit
) {
    val originY = if (popoverBelow) 0f else 1f
    val popoverEnter = remember(reduceMotion, popoverBelow) {
        if (reduceMotion) {
            fadeIn(tween(0))
        } else {
            fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                scaleIn(
                    initialScale = 0.90f,
                    transformOrigin = TransformOrigin(0.5f, originY),
                    animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
                ) +
                slideInVertically(
                    initialOffsetY = { if (popoverBelow) -it / 7 else it / 7 },
                    animationSpec = tween(190, easing = FastOutSlowInEasing)
                )
        }
    }
    val popoverExit = remember(reduceMotion, popoverBelow) {
        if (reduceMotion) {
            fadeOut(tween(0))
        } else {
            fadeOut(tween(130, easing = FastOutSlowInEasing)) +
                scaleOut(
                    targetScale = 0.92f,
                    transformOrigin = TransformOrigin(0.5f, originY),
                    animationSpec = tween(140, easing = FastOutSlowInEasing)
                ) +
                slideOutVertically(
                    targetOffsetY = { if (popoverBelow) -it / 8 else it / 8 },
                    animationSpec = tween(140, easing = FastOutSlowInEasing)
                )
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        contentAlignment = if (popoverBelow) Alignment.TopCenter else Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = bubbleOpen,
            enter = popoverEnter,
            exit = popoverExit
        ) {
            DesktopPetQuickAskBubble(
                bubbleState = bubbleState,
                palette = palette,
                reduceMotion = reduceMotion,
                onSendPrompt = onSendPrompt,
                onStopGeneration = onStopGeneration,
                onNewSession = onNewSession,
                onOpenMainAura = onOpenMainAura,
                onClose = onCloseBubble
            )
        }

        AnimatedVisibility(
            visible = menuOpen && !bubbleOpen,
            enter = popoverEnter,
            exit = popoverExit
        ) {
            DesktopPetContextMenu(
                config = config,
                mood = mood,
                playback = playback,
                reduceMotion = reduceMotion,
                onOpenMainAura = {
                    onCloseMenu()
                    onOpenMainAura()
                },
                onOpenBubble = {
                    onCloseMenu()
                    onOpenBubble()
                },
                onNewSession = {
                    onCloseMenu()
                    onNewSession()
                },
                onChangeSize = onChangeSize,
                onToggleAlwaysOnTop = onToggleAlwaysOnTop,
                onResetPosition = {
                    onCloseMenu()
                    onResetPosition()
                },
                onCloseMenu = onCloseMenu,
                onHidePet = {
                    onCloseMenu()
                    onHidePet()
                }
            )
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun DesktopPetSurface(
    mood: DesktopPetMood,
    config: DesktopPetConfig,
    playback: DesktopPetPlaybackState,
    bubbleState: DesktopPetQuickBubbleState,
    bubbleOpen: Boolean,
    menuOpen: Boolean,
    reduceMotion: Boolean,
    palette: SpwPalette,
    petOffsetX: Int = 0,
    onToggleBubble: () -> Unit,
    onCloseBubble: () -> Unit,
    onToggleMenu: (Boolean) -> Unit,
    onSendPrompt: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onPlaybackAction: (String) -> Unit,
    onPatPet: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit,
    onChangeSize: (DesktopPetSize) -> Unit,
    onToggleAlwaysOnTop: () -> Unit,
    onOpenMainAura: () -> Unit,
    onHidePet: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Bottom
    ) {
        if (bubbleOpen || menuOpen) {
            Box(modifier = Modifier.weight(1f, fill = false)) {
                DesktopPetPopoverSurface(
                    config = config,
                    bubbleState = bubbleState,
                    bubbleOpen = bubbleOpen,
                    menuOpen = menuOpen,
                    reduceMotion = reduceMotion,
                    palette = palette,
                    mood = mood,
                    playback = playback,
                    onSendPrompt = onSendPrompt,
                    onStopGeneration = onStopGeneration,
                    onOpenMainAura = onOpenMainAura,
                    onOpenBubble = onToggleBubble,
                    onCloseBubble = onCloseBubble,
                    onCloseMenu = { onToggleMenu(false) },
                    onChangeSize = onChangeSize,
                    onToggleAlwaysOnTop = onToggleAlwaysOnTop,
                    onHidePet = onHidePet
                )
            }
        }
        DesktopPetBaseSurface(
            mood = mood,
            config = config,
            playback = playback,
            bubbleOpen = bubbleOpen,
            menuOpen = menuOpen,
            hasPendingAlert = bubbleState.pendingActionCount > 0,
            reduceMotion = reduceMotion,
            palette = palette,
            onToggleBubble = onToggleBubble,
            onClosePopovers = {
                onCloseBubble()
                onToggleMenu(false)
            },
            onToggleMenu = onToggleMenu,
            onPlaybackAction = onPlaybackAction,
            onPatPet = onPatPet,
            onDragStart = onDragStart,
            onDragMove = onDragMove,
            onDragEnd = onDragEnd,
            onOpenMainAura = onOpenMainAura
        )
    }
}

@Composable
private fun DesktopPetSpriteActor(
    mood: DesktopPetMood,
    sizeDp: Int,
    petOffsetX: Int,
    isHovered: Boolean,
    reduceMotion: Boolean,
    onPatPet: () -> Unit,
    onDoubleClick: () -> Unit,
    onSecondaryClick: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit
) {
    var patCounter by remember { mutableIntStateOf(0) }
    var patPopActive by remember { mutableStateOf(false) }
    LaunchedEffect(patCounter) {
        if (patCounter > 0 && !reduceMotion) {
            patPopActive = true
            delay(135L)
            patPopActive = false
        }
    }

    // 状态切换时的轻微弹性承接（避免平面叠化显得僵硬）
    var previousMood by remember { mutableStateOf(mood) }
    var moodPulseActive by remember { mutableStateOf(false) }
    LaunchedEffect(mood) {
        if (mood != previousMood) {
            previousMood = mood
            if (!reduceMotion && mood != DesktopPetMood.DRAGGED) {
                moodPulseActive = true
                delay(145L)
                moodPulseActive = false
            }
        }
    }

    // 所有动作参数按状态平滑插值 + 连续相位积分器：状态切换时绝不发生相位跳变或角度突变
    val motionSpec = remember { tween<Float>(durationMillis = 380, easing = FastOutSlowInEasing) }
    val targetOmega = if (reduceMotion) 0f else when (mood) {
        DesktopPetMood.VIBING -> (PI / 0.76).toFloat()
        DesktopPetMood.DRAGGED -> (PI / 0.86).toFloat()
        DesktopPetMood.HAPPY -> (PI / 1.05).toFloat()
        DesktopPetMood.SEARCHING -> (PI / 1.60).toFloat()
        DesktopPetMood.LISTENING -> (PI / 1.85).toFloat()
        DesktopPetMood.THINKING -> (PI / 2.40).toFloat()
        DesktopPetMood.IDLE -> (PI / 3.20).toFloat()
        DesktopPetMood.SLEEPY -> 0f
    }
    val omega by animateFloatAsState(targetValue = targetOmega, animationSpec = motionSpec)

    val sineBobAmp by animateFloatAsState(
        targetValue = if (reduceMotion) 0f else when (mood) {
            DesktopPetMood.LISTENING -> 3.2f
            DesktopPetMood.SEARCHING, DesktopPetMood.IDLE -> 2.8f
            DesktopPetMood.THINKING -> 2.0f
            else -> 0f
        },
        animationSpec = motionSpec
    )
    val bounceAmp by animateFloatAsState(
        targetValue = if (reduceMotion) 0f else when (mood) {
            DesktopPetMood.VIBING -> 8.2f
            DesktopPetMood.HAPPY -> 6.2f
            else -> 0f
        },
        animationSpec = motionSpec
    )
    val swayAmp by animateFloatAsState(
        targetValue = if (reduceMotion) 0f else when (mood) {
            DesktopPetMood.DRAGGED -> 6.8f
            DesktopPetMood.LISTENING -> 3.8f
            DesktopPetMood.THINKING -> 2.6f
            DesktopPetMood.SEARCHING -> 2.2f
            DesktopPetMood.VIBING -> 1.8f
            DesktopPetMood.IDLE, DesktopPetMood.HAPPY -> 0.8f
            DesktopPetMood.SLEEPY -> 0f
        },
        animationSpec = motionSpec
    )
    val baseLiftY by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 0f
            mood == DesktopPetMood.DRAGGED -> -4.5f
            isHovered -> -2.2f
            else -> 0f
        },
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow)
    )
    val stretchAmp by animateFloatAsState(
        targetValue = if (!reduceMotion && mood == DesktopPetMood.VIBING) 0.04f else 0f,
        animationSpec = motionSpec
    )

    var phaseRad by remember { mutableFloatStateOf(0f) }
    val needClock = !reduceMotion && (omega > 0.02f || sineBobAmp > 0.05f || bounceAmp > 0.05f || swayAmp > 0.05f)
    LaunchedEffect(needClock) {
        if (!needClock) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { nowNanos ->
                if (lastNanos != 0L) {
                    val dtSec = ((nowNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    phaseRad = (phaseRad + dtSec * omega) % (2f * PI.toFloat())
                }
                lastNanos = nowNanos
            }
        }
    }

    val wave = sin(phaseRad.toDouble()).toFloat()
    val translationY = baseLiftY + wave * sineBobAmp - abs(wave) * bounceAmp
    val rotationZ = wave * swayAmp
    val vibingScaleY = 1f + (1f - abs(wave)) * stretchAmp

    val hoverLiftScale by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 1f
            mood == DesktopPetMood.DRAGGED -> 1.06f
            patPopActive -> 1.08f
            isHovered -> 1.035f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessMedium)
    )
    val squashX by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 1f
            patPopActive -> 1.06f
            moodPulseActive -> 1.035f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.58f, stiffness = Spring.StiffnessMedium)
    )
    val squashY by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 1f
            patPopActive -> 0.93f
            moodPulseActive -> 0.965f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.58f, stiffness = Spring.StiffnessMedium)
    )

    Box(
        modifier = Modifier
            .offset(x = petOffsetX.dp)
            .requiredSize(sizeDp.dp)
            .graphicsLayer {
                this.translationY = translationY
                this.rotationZ = rotationZ
                this.scaleX = hoverLiftScale * squashX
                this.scaleY = hoverLiftScale * squashY * vibingScaleY
                transformOrigin = TransformOrigin(0.5f, 0.88f)
            }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            event.changes.forEach { it.consume() }
                            onSecondaryClick()
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        patCounter += 1
                        onPatPet()
                    },
                    onDoubleTap = { onDoubleClick() }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { onDragStart() },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                    onDrag = { change, _ ->
                        change.consume()
                        onDragMove()
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = mood,
            transitionSpec = {
                if (reduceMotion) {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                } else {
                    (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                        scaleIn(
                            initialScale = 0.94f,
                            transformOrigin = TransformOrigin(0.5f, 0.86f),
                            animationSpec = spring(dampingRatio = 0.74f, stiffness = Spring.StiffnessMediumLow)
                        )) togetherWith
                        (fadeOut(tween(180, easing = FastOutSlowInEasing)) +
                            scaleOut(
                                targetScale = 0.96f,
                                transformOrigin = TransformOrigin(0.5f, 0.86f),
                                animationSpec = tween(180, easing = FastOutSlowInEasing)
                            ))
                }
            }
        ) { targetMood ->
            val bitmap = remember(targetMood) { DesktopPetSprites.load(targetMood) }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap,
                    contentDescription = "Aura 桌宠（${targetMood.label}）",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    AiMusicIcon(size = (sizeDp * 0.6f).dp)
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun DesktopPetHoverBar(
    isPlaying: Boolean,
    bubbleOpen: Boolean,
    hasPendingAlert: Boolean,
    palette: SpwPalette,
    reduceMotion: Boolean,
    onPrev: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onToggleBubble: () -> Unit,
    onOpenMainAura: () -> Unit
) {
    val askInteraction = remember { MutableInteractionSource() }
    val askHovered by askInteraction.collectIsHoveredAsState()
    val askPressed by askInteraction.collectIsPressedAsState()
    val askScale by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 1f
            askPressed -> 0.93f
            askHovered -> 1.04f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
    )
    val askBg by animateColorAsState(
        targetValue = when {
            hasPendingAlert -> if (askHovered) Color(0xFF8C5A16) else Color(0xFF6B4410)
            bubbleOpen -> Color(0xFF0A84FF)
            askPressed -> Color(0xFF1565C0)
            askHovered -> Color(0xFF216EC4)
            else -> Color(0xFF1E4E82)
        },
        animationSpec = tween(if (reduceMotion) 0 else 150)
    )
    val askBorderColor = when {
        hasPendingAlert -> Color(0x88FFCC66)
        bubbleOpen -> Color(0x8090C8FF)
        else -> Color(0x6664B5FF)
    }
    val askTextColor by animateColorAsState(
        targetValue = when {
            hasPendingAlert -> Color(0xFFFFE4A8)
            bubbleOpen || askHovered -> Color.White
            else -> Color(0xFFEAF4FF)
        },
        animationSpec = tween(if (reduceMotion) 0 else 150)
    )

    Card(
        shape = CircleShape,
        color = Color(0xF01C1D21),
        border = BorderStroke(1.dp, Color(0x30FFFFFF))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            PetIconChip("上一首", palette, reduceMotion, onClick = onPrev) {
                SkipPreviousIcon(color = Color(0xFFF2F4F8), size = 13.dp)
            }
            PetIconChip(if (isPlaying) "暂停" else "播放", palette, reduceMotion, onClick = onTogglePlay) {
                Crossfade(
                    targetState = isPlaying,
                    animationSpec = tween(if (reduceMotion) 0 else 140)
                ) { playing ->
                    if (playing) {
                        PauseBarsIcon(color = Color(0xFFF2F4F8), size = 13.dp)
                    } else {
                        PlaySolidIcon(color = Color(0xFFF2F4F8), size = 13.dp)
                    }
                }
            }
            PetIconChip("下一首", palette, reduceMotion, onClick = onNext) {
                SkipNextIcon(color = Color(0xFFF2F4F8), size = 13.dp)
            }
            Spacer(Modifier.width(2.dp))
            Box(Modifier.width(1.dp).height(14.dp).background(Color(0x2BFFFFFF)))
            Spacer(Modifier.width(4.dp))
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        scaleX = askScale
                        scaleY = askScale
                    }
                    .clip(CircleShape)
                    .background(askBg)
                    .border(1.dp, askBorderColor, CircleShape)
                    .hoverable(askInteraction)
                    .clickable(interactionSource = askInteraction, indication = null, onClick = onToggleBubble)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (hasPendingAlert) "待确认" else "问 Aura",
                    color = askTextColor,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(Modifier.width(2.dp))
            PetIconChip("打开主界面", palette, reduceMotion, onClick = onOpenMainAura) {
                AiMusicIcon(size = 14.dp)
            }
        }
    }
}

@Composable
private fun PetIconChip(
    label: String,
    palette: SpwPalette,
    reduceMotion: Boolean = false,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 1f
            pressed -> 0.88f
            hovered -> 1.08f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium)
    )
    val bg by animateColorAsState(
        targetValue = when {
            pressed -> Color(0x38FFFFFF)
            hovered -> Color(0x26FFFFFF)
            else -> Color.Transparent
        },
        animationSpec = tween(if (reduceMotion) 0 else 120)
    )
    Box(
        modifier = Modifier
            .size(26.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun DesktopPetQuickAskBubble(
    bubbleState: DesktopPetQuickBubbleState,
    palette: SpwPalette,
    reduceMotion: Boolean,
    onSendPrompt: (String) -> Unit,
    onStopGeneration: () -> Unit,
    onNewSession: () -> Unit = {},
    onOpenMainAura: () -> Unit,
    onClose: () -> Unit
) {
    var draft by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { inputFocusRequester.requestFocus() }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500L)
            copied = false
        }
    }
    fun submitDraft() {
        val text = draft.trim()
        if (text.isEmpty() || bubbleState.isBusy) return
        draft = ""
        onSendPrompt(text)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp),
        shape = SaltTheme.shapes.large,
        color = Color(0xF51C1D21),
        border = BorderStroke(1.dp, Color(0x30FFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 顶部：当前播放曲目 + 复制回复 + 新对话 + 打开主窗口 + 关闭
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AiMusicIcon(size = 14.dp)
                    Text(
                        text = bubbleState.headerText,
                        color = Color(0xFFF4F6FA),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (bubbleState.hasReply) {
                        PetIconChip("复制回复", palette, reduceMotion, onClick = {
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard.setContents(
                                    StringSelection(bubbleState.fullReplyText),
                                    null
                                )
                                copied = true
                            }
                        }) {
                            if (copied) {
                                CheckMarkIcon(color = Color(0xFF4ADE80), size = 12.dp)
                            } else {
                                CopySquareIcon(color = Color(0xFFD4DCE8), size = 12.dp)
                            }
                        }
                    }
                    if (!bubbleState.isBusy) {
                        PetIconChip("开启新对话", palette, reduceMotion, onClick = {
                            copied = false
                            onNewSession()
                        }) {
                            PlusCircleIcon(color = Color(0xFFD4DCE8), size = 12.5.dp)
                        }
                    }
                    PetIconChip("在 SPW 中展开", palette, reduceMotion, onClick = onOpenMainAura) {
                        OpenExternalIcon(color = Color(0xFFD4DCE8), size = 12.dp)
                    }
                    PetIconChip("关闭气泡", palette, reduceMotion, onClick = onClose) {
                        CloseCrossIcon(size = 11.dp, color = Color(0xFFD4DCE8))
                    }
                }
            }

            // 中部：Markdown 回复内容 / 处理中状态预览
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp, max = 164.dp)
                    .clip(SaltTheme.shapes.medium)
                    .background(Color(0xFF25272D))
                    .border(1.dp, Color(0x1CFFFFFF), SaltTheme.shapes.medium)
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (bubbleState.isBusy) {
                    Text(
                        text = bubbleState.replyPreview,
                        color = Color(0xFF7CC8FF),
                        fontSize = 12.sp,
                        lineHeight = 18.sp
                    )
                } else {
                    MarkdownContent(
                        raw = bubbleState.replyPreview,
                        palette = palette,
                        compact = true
                    )
                }
            }

            // 歌单/待确认卡片一键跳回 SPW 主窗口审批或播放
            if (bubbleState.showOpenInSpwCta) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SaltTheme.shapes.small)
                        .background(Color(0xFF1E4E82))
                        .border(1.dp, Color(0x5564B5FF), SaltTheme.shapes.small)
                        .clickable(onClick = onOpenMainAura)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val ctaLabel = when {
                        bubbleState.pendingActionCount > 0 -> "前往 Salt Player 审阅并确认操作（${bubbleState.pendingActionCount} 项）"
                        bubbleState.hasPlaylistCard -> "前往 Salt Player 播放推荐歌单卡片"
                        else -> "在 Salt Player 中查看完整回复"
                    }
                    Text(
                        text = ctaLabel,
                        color = Color(0xFFEAF4FF),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            // 快捷提问芯片
            if (!bubbleState.isBusy) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    QuickPromptChip("创作背景", palette, reduceMotion) { onSendPrompt("当前这首歌是在什么背景下写就的？") }
                    QuickPromptChip("续 5 首相似", palette, reduceMotion) { onSendPrompt("结合当前播放歌曲，从我曲库里挑 5 首风格相近的歌") }
                    QuickPromptChip("换换口味", palette, reduceMotion) { onSendPrompt("换个风格，帮我从曲库里挑 8 首轻松耐听的歌") }
                }
            }

            // 底部输入框
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CircleShape)
                    .background(Color(0xFF26282F))
                    .border(1.dp, Color(0x24FFFFFF), CircleShape)
                    .padding(start = 11.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (draft.isEmpty()) {
                        Text(
                            text = if (bubbleState.isBusy) "Aura 正在处理中..." else "向 Aura 快捷提问（Enter 发送 · Esc 关闭）",
                            color = Color(0xFFA6B0C0),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        enabled = !bubbleState.isBusy,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = Color(0xFFF4F6FA),
                            fontSize = 12.sp,
                            fontFamily = palette.fontFamily
                        ),
                        cursorBrush = SolidColor(Color(0xFF4CC2FF)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(inputFocusRequester)
                            .onPreviewKeyEvent { ev ->
                                if (ev.type == KeyEventType.KeyDown && (ev.key == Key.Enter || ev.key == Key.NumPadEnter)) {
                                    submitDraft()
                                    true
                                } else if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                                    onClose()
                                    true
                                } else {
                                    false
                                }
                            }
                    )
                }
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(if (bubbleState.isBusy) palette.errorSoft else palette.accent)
                        .clickable {
                            if (bubbleState.isBusy) onStopGeneration() else submitDraft()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    if (bubbleState.isBusy) {
                        StopSquareIcon(size = 10.dp, color = palette.error)
                    } else {
                        SendRightArrowIcon(size = 12.dp, color = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickPromptChip(
    label: String,
    palette: SpwPalette,
    reduceMotion: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = when {
            reduceMotion -> 1f
            pressed -> 0.94f
            hovered -> 1.03f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium)
    )
    val bg by animateColorAsState(
        targetValue = if (hovered) Color(0xFF353944) else Color(0xFF2B2E36),
        animationSpec = tween(if (reduceMotion) 0 else 120)
    )
    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, Color(0x22FFFFFF), CircleShape)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = Color(0xFFE2E7F0),
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun DesktopPetContextMenu(
    config: DesktopPetConfig,
    mood: DesktopPetMood,
    playback: DesktopPetPlaybackState,
    reduceMotion: Boolean,
    onOpenMainAura: () -> Unit,
    onOpenBubble: () -> Unit,
    onNewSession: () -> Unit,
    onChangeSize: (DesktopPetSize) -> Unit,
    onToggleAlwaysOnTop: () -> Unit,
    onResetPosition: () -> Unit,
    onCloseMenu: () -> Unit,
    onHidePet: () -> Unit
) {
    val currentSize = DesktopPetSize.fromDp(config.sizeDp)
    val menuFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { menuFocusRequester.requestFocus() }
    }
    val isActiveStatus = playback.isPlaying ||
        mood == DesktopPetMood.THINKING ||
        mood == DesktopPetMood.SEARCHING
    val shape = SaltTheme.shapes.large
    val ambientShadow = remember {
        Shadow(
            radius = 24.dp,
            color = Color.Black.copy(alpha = 0.28f),
            offset = DpOffset(0.dp, 8.dp)
        )
    }
    val keyShadow = remember {
        Shadow(
            radius = 9.dp,
            color = Color.Black.copy(alpha = 0.24f),
            offset = DpOffset(0.dp, 2.dp)
        )
    }

    Card(
        modifier = Modifier
            .width(224.dp)
            .padding(bottom = 6.dp)
            .dropShadow(shape = shape, shadow = ambientShadow)
            .dropShadow(shape = shape, shadow = keyShadow)
            .focusRequester(menuFocusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                    onCloseMenu()
                    true
                } else {
                    false
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            ),
        shape = shape,
        color = Color(0xF71C1D21),
        border = BorderStroke(1.dp, Color(0x32FFFFFF))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            // 顶部状态与当前播放曲目摘要
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isActiveStatus) Color(0xFF4CC2FF) else Color(0xFF94A3B8))
                )
                Text(
                    text = mood.label,
                    color = Color(0xFFEAF4FF),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = playback.trackSummary(),
                    color = Color(0xFFB8C2D1),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            ItemDivider(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                color = Color(0x22FFFFFF),
                startIndent = 0.dp
            )

            // 常用操作
            PetMenuActionRow(
                label = "快捷提问气泡",
                reduceMotion = reduceMotion,
                leadingIcon = { SparkleIcon(color = Color(0xFF7CC8FF), size = 13.dp) },
                trailingContent = {
                    Text(
                        text = "双击",
                        color = Color(0xFF9DA7B8),
                        fontSize = 11.sp
                    )
                },
                onClick = onOpenBubble
            )
            PetMenuActionRow(
                label = "打开 Aura 主界面",
                reduceMotion = reduceMotion,
                leadingIcon = { OpenExternalIcon(color = Color(0xFFC4D0E0), size = 13.dp) },
                onClick = onOpenMainAura
            )
            PetMenuActionRow(
                label = "开启新对话",
                reduceMotion = reduceMotion,
                leadingIcon = { PlusCircleIcon(color = Color(0xFFC4D0E0), size = 13.dp) },
                onClick = onNewSession
            )

            ItemDivider(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                color = Color(0x22FFFFFF),
                startIndent = 0.dp
            )

            // 尺寸与窗口设置
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 33.dp)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "尺寸",
                    color = Color(0xFFDCE3EE),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    DesktopPetSize.entries.forEach { size ->
                        val active = size == currentSize
                        val interaction = remember { MutableInteractionSource() }
                        val hovered by interaction.collectIsHoveredAsState()
                        val bgColor by animateColorAsState(
                            targetValue = when {
                                active -> Color(0xFF0A84FF)
                                hovered -> Color(0xFF383D4B)
                                else -> Color(0xFF2B2F3A)
                            },
                            animationSpec = tween(if (reduceMotion) 0 else 110)
                        )
                        val borderColor = if (active) Color(0x6690C8FF) else Color(0x2AFFFFFF)
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(bgColor)
                                .border(1.dp, borderColor, CircleShape)
                                .hoverable(interaction)
                                .clickable(
                                    interactionSource = interaction,
                                    indication = null,
                                    onClick = { onChangeSize(size) }
                                )
                                .padding(horizontal = 9.dp, vertical = 3.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = size.label,
                                color = if (active) Color.White else Color(0xFFE2E8F2),
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium
                            )
                        }
                    }
                }
            }
            PetMenuActionRow(
                label = "窗口置顶",
                reduceMotion = reduceMotion,
                trailingContent = {
                    val pinned = config.alwaysOnTop
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (pinned) Color(0x2E4CC2FF) else Color(0xFF2B2F3A))
                            .border(
                                1.dp,
                                if (pinned) Color(0x664CC2FF) else Color(0x26FFFFFF),
                                CircleShape
                            )
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        if (pinned) {
                            CheckMarkIcon(color = Color(0xFF7AD4FF), size = 10.dp)
                        }
                        Text(
                            text = if (pinned) "已开启" else "已关闭",
                            color = if (pinned) Color(0xFFA8E4FF) else Color(0xFFB8C2D1),
                            fontSize = 11.sp,
                            fontWeight = if (pinned) FontWeight.SemiBold else FontWeight.Medium
                        )
                    }
                },
                onClick = onToggleAlwaysOnTop
            )
            PetMenuActionRow(
                label = "重置默认位置",
                reduceMotion = reduceMotion,
                leadingIcon = { RefreshArcIcon(color = Color(0xFFC4D0E0), size = 13.dp) },
                onClick = onResetPosition
            )

            ItemDivider(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                color = Color(0x22FFFFFF),
                startIndent = 0.dp
            )

            // 显隐操作
            PetMenuActionRow(
                label = "暂时隐藏桌宠",
                labelColor = Color(0xFFE6ECF5),
                reduceMotion = reduceMotion,
                leadingIcon = { CloseCrossIcon(color = Color(0xFFC4D0E0), size = 13.dp) },
                onClick = onHidePet
            )
        }
    }
}

@Composable
private fun PetMenuActionRow(
    label: String,
    reduceMotion: Boolean,
    labelColor: Color = Color(0xFFF4F6FA),
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        targetValue = when {
            pressed -> Color(0x2EFFFFFF)
            hovered -> Color(0x20FFFFFF)
            else -> Color.Transparent
        },
        animationSpec = tween(if (reduceMotion) 0 else 110)
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 33.dp)
            .clip(SaltTheme.shapes.medium)
            .background(bg)
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (leadingIcon != null) {
            Box(
                modifier = Modifier.size(16.dp),
                contentAlignment = Alignment.Center
            ) {
                leadingIcon()
            }
        }
        Text(
            text = label,
            color = labelColor,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (trailingContent != null) {
            trailingContent()
        }
    }
}
