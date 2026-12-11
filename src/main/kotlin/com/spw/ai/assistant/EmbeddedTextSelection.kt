package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.LocalTextContextMenu
import androidx.compose.foundation.text.TextContextMenu
import androidx.compose.foundation.text.selection.SelectionContainer
import com.moriafly.salt.ui.BasicButton
import com.moriafly.salt.ui.ButtonColors
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import kotlin.math.roundToInt

internal fun isQuoteShortcut(event: KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown && event.key == Key.L && event.isCtrlPressed &&
        !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed

/** 键盘引用使用文本容器的可见区域，鼠标引用沿用本次选区末端；两者都避让窗口边缘。 */
internal class QuotePopupPositionProvider(private val pointer: IntOffset?, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize,
                                   layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val visibleTop = anchorBounds.top.coerceIn(0, windowSize.height)
        val visibleBottom = anchorBounds.bottom.coerceIn(visibleTop, windowSize.height)
        val x = pointer?.let { anchorBounds.left + it.x }
            ?: (anchorBounds.left.coerceAtLeast(0) + gap)
        val y = pointer?.let { anchorBounds.top + it.y }
            ?: (visibleTop + (visibleBottom - visibleTop) / 2 + gap)
        val top = if (y + popupContentSize.height > windowSize.height) y - popupContentSize.height - gap else y
        return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            top.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)))
    }
}

/** 仅替换本段可选文字的菜单，不拦截复制快捷键或输入框的编辑事件。 */
@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
internal fun ChatSelectionContainer(
    palette: SpwPalette,
    onQuote: ((String, String) -> Unit)? = null,
    content: @Composable () -> Unit
) {
    var manager by remember { mutableStateOf<TextContextMenu.TextManager?>(null) }
    var dismissed by remember { mutableStateOf(false) }
    var editingSelection by remember { mutableStateOf<String?>(null) }
    var keyboardQuote by remember { mutableStateOf(false) }
    var confirmedQuote by remember { mutableStateOf<Pair<String, String>?>(null) }
    val currentPalette by rememberUpdatedState(palette)
    val currentOnQuote by rememberUpdatedState(onQuote)
    val editorTextMenu by rememberUpdatedState(LocalTextContextMenu.current)
    LaunchedEffect(confirmedQuote) {
        val quote = confirmedQuote ?: return@LaunchedEffect
        confirmedQuote = null
        // 浮层卸载后再回到主输入框，避免弹层关闭时把焦点抢回来源消息。
        currentOnQuote?.invoke(quote.first, quote.second)
    }
    val menu = remember {
        object : TextContextMenu {
            @Composable
            override fun Area(
                textManager: TextContextMenu.TextManager,
                state: ContextMenuState,
                content: @Composable () -> Unit
            ) {
                DisposableEffect(textManager) {
                    manager = textManager
                    onDispose { if (manager === textManager) manager = null }
                }
                var dragging by remember { mutableStateOf(false) }
                var anchor by remember { mutableStateOf<IntOffset?>(null) }
                val selected = textManager.selectedText.text
                val gapPx = with(LocalDensity.current) { 8.dp.roundToPx() }
                Box(Modifier.pointerInput(gapPx) {
                    awaitPointerEventScope {
                        while (true) {
                            // 观察完成后的选区，不消费点击、拖动或滚动。
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            if (event.type == PointerEventType.Press && event.buttons.isPrimaryPressed) {
                                dragging = true
                                dismissed = false
                            }
                            if (event.type == PointerEventType.Release && dragging) {
                                dragging = false
                                event.changes.firstOrNull()?.position?.let {
                                    anchor = IntOffset(it.x.roundToInt(), it.y.roundToInt() + gapPx)
                                }
                            }
                        }
                    }
                }) {
                    content()
                    val popupAnchor = anchor
                    val selectionToEdit = editingSelection
                    if (selectionToEdit != null) {
                        Popup(
                            popupPositionProvider = QuotePopupPositionProvider(if (keyboardQuote) null else popupAnchor, gapPx),
                            onDismissRequest = { editingSelection = null },
                            properties = PopupProperties(focusable = true)
                        ) {
                            // 评论框属于编辑器，不能继承正文菜单再创建自己的引用弹层。
                            CompositionLocalProvider(LocalTextContextMenu provides editorTextMenu) {
                                QuoteCommentEditor(
                                    palette = currentPalette,
                                    onCancel = { editingSelection = null },
                                    onConfirm = { comment ->
                                        editingSelection = null
                                        confirmedQuote = selectionToEdit to comment
                                    }
                                )
                            }
                        }
                    } else if (currentOnQuote != null && selected.isNotBlank() && !dragging && !dismissed && popupAnchor != null) {
                        Popup(
                            popupPositionProvider = QuotePopupPositionProvider(popupAnchor, gapPx),
                            onDismissRequest = { dismissed = true },
                            properties = PopupProperties(focusable = false)
                        ) {
                            QuoteCapsule(currentPalette) {
                                dismissed = true
                                keyboardQuote = false
                                editingSelection = selected
                            }
                        }
                    }
                }
            }
        }
    }
    CompositionLocalProvider(LocalTextContextMenu provides menu) {
        SelectionContainer(Modifier.onPreviewKeyEvent { event ->
            val selected = manager?.selectedText?.text.orEmpty()
            when {
                currentOnQuote != null && selected.isNotBlank() && isQuoteShortcut(event) -> {
                    dismissed = true
                    keyboardQuote = true
                    editingSelection = selected
                    true
                }
                else -> false
            }
        }, content = content)
    }
}

@Composable
internal fun QuoteCapsule(palette: SpwPalette, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val (surfaceBg, borderColor) = resolvePopupSurfaceColors(palette)
    val keyShadow = remember(palette.isDark) {
        Shadow(
            radius = 9.dp,
            color = Color.Black.copy(alpha = if (palette.isDark) 0.24f else 0.08f),
            offset = DpOffset(0.dp, 2.dp)
        )
    }
    val ambientShadow = remember(palette.isDark) {
        Shadow(
            radius = 20.dp,
            color = Color.Black.copy(alpha = if (palette.isDark) 0.24f else 0.05f),
            offset = DpOffset(0.dp, 6.dp)
        )
    }
    BasicButton(
        onClick = onClick,
        modifier = Modifier
            .dropShadow(shape = CircleShape, shadow = ambientShadow)
            .dropShadow(shape = CircleShape, shadow = keyShadow)
            .semantics { contentDescription = "引用选中文字（Ctrl+L）" }
            .hoverable(interaction),
        size = ControlSize.Small,
        shape = CircleShape,
        colors = ButtonColors(
            containerColor = if (hovered) palette.hoverBg else surfaceBg,
            contentColor = palette.textPrimary,
            disabledContainerColor = surfaceBg,
            disabledContentColor = palette.textMuted
        ),
        border = BorderStroke(Dp.Hairline, borderColor),
        contentPadding = PaddingValues(horizontal = 13.dp, vertical = 8.dp),
        interactionSource = interaction,
        indication = LocalIndication.current
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("引用", color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFamily = palette.fontFamily)
            Text("Ctrl+L", color = palette.textMuted, fontSize = 11.sp, fontFamily = palette.fontFamily)
        }
    }
}
