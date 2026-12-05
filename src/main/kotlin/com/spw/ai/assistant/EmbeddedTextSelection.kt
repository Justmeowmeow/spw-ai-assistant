package com.spw.ai.assistant

import androidx.compose.foundation.ContextMenuState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.LocalTextContextMenu
import androidx.compose.foundation.text.TextContextMenu
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

internal fun isQuoteShortcut(event: KeyEvent): Boolean =
    event.type == KeyEventType.KeyDown && event.key == Key.L && event.isCtrlPressed &&
        !event.isAltPressed && !event.isMetaPressed && !event.isShiftPressed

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
                            offset = popupAnchor ?: IntOffset.Zero,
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
                            offset = popupAnchor,
                            onDismissRequest = { dismissed = true },
                            properties = PopupProperties(focusable = false)
                        ) {
                            QuoteCapsule(currentPalette) {
                                dismissed = true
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
    Row(
        modifier = Modifier.shadow(5.dp, CircleShape).clip(CircleShape)
            .background(if (hovered) palette.popupBg.copy(alpha = 0.97f) else palette.popupBg)
            .border(1.dp, palette.borderSubtle, CircleShape)
            .semantics { contentDescription = "引用选中文字（Ctrl+L）" }
            .hoverable(interaction).clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        BasicText("引用", style = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary,
            fontSize = 12.sp, fontWeight = FontWeight.Medium))
        BasicText("Ctrl+L", style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted,
            fontSize = 11.sp))
    }
}
