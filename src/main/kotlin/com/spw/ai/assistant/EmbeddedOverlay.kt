package com.spw.ai.assistant

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** 隐藏底层宿主内容并阻断键盘焦点进入（Tab / 方向键不会穿透到不可见的 SPW 页面）。 */
internal fun Modifier.isolateHiddenHostFocus(hidden: Boolean): Modifier =
    if (!hidden) {
        this
    } else {
        this.alpha(0f)
            .focusProperties {
                canFocus = false
                onEnter = { cancelFocusChange() }
            }
            .focusGroup()
    }

/** 将键盘焦点遍历限制在当前浮层内，防止 Tab / 方向键逃逸到底层宿主控件。 */
internal fun Modifier.trapOverlayFocus(): Modifier =
    this.focusProperties {
        onExit = { cancelFocusChange() }
    }.focusGroup()

/** 放在内容之前，只接收空白处的事件；祖先消费移动事件会取消子控件的点击和拖动。 */
@Composable
internal fun BoxScope.HostInputShield() {
    Box(Modifier.matchParentSize().pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                awaitPointerEvent().changes.forEach { it.consume() }
            }
        }
    })
}

/** 留在同一宿主 Compose 树内，复用事件遮罩；布局算法可独立验证。 */
@Composable
internal fun AnchoredOverlay(anchor: Rect?, viewport: Rect, onBounds: (Rect) -> Unit = {}, content: @Composable () -> Unit) {
    if (anchor == null || viewport.width <= 0f || viewport.height <= 0f) return
    val density = LocalDensity.current
    val margin = with(density) { 6.dp.roundToPx() }
    val gap = margin
    Layout(content = { Box(Modifier.onGloballyPositioned { onBounds(it.boundsInRoot()) }) { content() } },
        modifier = Modifier.fillMaxSize()) { measurables, constraints ->
        val bounds = OverlayAnchor((anchor.left - viewport.left).roundToInt(), (anchor.top - viewport.top).roundToInt(),
            (anchor.right - viewport.left).roundToInt(), (anchor.bottom - viewport.top).roundToInt())
        val availableHeight = maxOf(bounds.top - gap - margin, constraints.maxHeight - bounds.bottom - gap - margin)
            .coerceIn(0, (constraints.maxHeight - margin * 2).coerceAtLeast(0))
        val childConstraints = Constraints(
            maxWidth = (constraints.maxWidth - margin * 2).coerceAtLeast(0),
            maxHeight = availableHeight
        )
        val children = measurables.map { it.measure(childConstraints) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            children.forEach { child ->
                val position = placeAnchoredOverlay(bounds, constraints.maxWidth, constraints.maxHeight,
                    child.width, child.height, margin, gap)
                child.place(position.x, position.y)
            }
        }
    }
}

/** 只拦截菜单外的新按下；触发按钮继续接收原点击，可一次切换菜单。 */
@Composable
internal fun Modifier.dismissOnOutsideMenuPress(
    open: Boolean,
    menuBounds: () -> Rect?,
    triggers: () -> List<Rect?>,
    onDismiss: () -> Unit
): Modifier {
    var origin by remember { androidx.compose.runtime.mutableStateOf(Offset.Zero) }
    val outsidePress by rememberUpdatedState<(Offset) -> Boolean> { position ->
        if (open && menuBounds()?.contains(position) != true && triggers().none { it?.contains(position) == true }) {
            onDismiss()
            true
        } else false
    }
    return onGloballyPositioned { origin = it.boundsInRoot().topLeft }.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.firstOrNull { it.changedToDownIgnoreConsumed() }
                if (pressed != null && outsidePress(pressed.position + origin)) event.changes.forEach { it.consume() }
            }
        }
    }
}

internal class MenuFocus(private val requesters: List<FocusRequester>) {
    var index by mutableIntStateOf(0)
        private set

    fun item(modifier: Modifier, itemIndex: Int): Modifier = modifier
        .focusRequester(requesters[itemIndex])
        .onFocusChanged { if (it.isFocused) index = itemIndex }

    fun focus(itemIndex: Int) { requesters.getOrNull(itemIndex)?.requestFocus() }

    fun onKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || requesters.isEmpty()) return false
        val next = when (event.key) {
            Key.DirectionUp -> (index - 1 + requesters.size) % requesters.size
            Key.DirectionDown -> (index + 1) % requesters.size
            Key.MoveHome -> 0
            Key.MoveEnd -> requesters.lastIndex
            else -> return false
        }
        focus(next)
        return true
    }
}

@Composable
internal fun rememberMenuFocus(count: Int, initialIndex: Int): MenuFocus {
    val menu = remember(count) { MenuFocus(List(count) { FocusRequester() }) }
    LaunchedEffect(menu) { menu.focus(initialIndex.coerceIn(0, (count - 1).coerceAtLeast(0))) }
    return menu
}

internal data class OverlayAnchor(val left: Int, val top: Int, val right: Int, val bottom: Int)
internal data class OverlayPosition(val x: Int, val y: Int)

/** 使用测量后的边界，不假设按钮宽度、字体大小或屏幕密度。 */
internal fun placeAnchoredOverlay(
    anchor: OverlayAnchor,
    viewportWidth: Int,
    viewportHeight: Int,
    popupWidth: Int,
    popupHeight: Int,
    margin: Int,
    gap: Int
): OverlayPosition {
    val left = margin.coerceAtMost((viewportWidth - popupWidth).coerceAtLeast(0))
    val right = (viewportWidth - margin - popupWidth).coerceAtLeast(left)
    val top = margin.coerceAtMost((viewportHeight - popupHeight).coerceAtLeast(0))
    val bottom = (viewportHeight - margin - popupHeight).coerceAtLeast(top)
    val above = anchor.top - gap - popupHeight
    val below = anchor.bottom + gap
    val y = when {
        above >= top -> above
        below + popupHeight <= viewportHeight - margin -> below
        anchor.top > viewportHeight - anchor.bottom -> above
        else -> below
    }
    return OverlayPosition(anchor.left.coerceIn(left, right), y.coerceIn(top, bottom))
}
