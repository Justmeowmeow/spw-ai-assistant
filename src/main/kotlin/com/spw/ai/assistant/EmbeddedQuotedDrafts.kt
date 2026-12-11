package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class ChatQuoteDraft(
    val id: Long,
    val messageId: Long,
    val sender: String,
    val text: String,
    val comment: String = ""
)

/** 到发送时才合并，排队及历史沿现有完整用户消息保存。 */
internal fun composeQuotedPrompt(input: String, quotes: List<ChatQuoteDraft>): String {
    if (quotes.isEmpty()) return input
    return buildString {
        if (input.isNotBlank()) append(input).append("\n\n")
        quotes.forEachIndexed { index, quote ->
            if (index > 0) append("\n\n")
            append("引用 ").append(index + 1).append("（").append(quote.sender).append("）：\n")
            append(quote.text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
                .joinToString("\n") { if (it.isEmpty()) ">" else "> $it" })
            if (quote.comment.isNotBlank()) append("\n评论：").append(quote.comment)
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun QuoteCommentEditor(palette: SpwPalette, onCancel: () -> Unit, onConfirm: (String) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue()) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val shape = RoundedCornerShape(22.dp)
    val (surfaceBg, borderColor) = resolvePopupSurfaceColors(palette)
    val ambientShadow = remember(palette.isDark) {
        Shadow(
            radius = 22.dp,
            color = Color.Black.copy(alpha = if (palette.isDark) 0.26f else 0.06f),
            offset = DpOffset(0.dp, 7.dp)
        )
    }
    val keyShadow = remember(palette.isDark) {
        Shadow(
            radius = 9.dp,
            color = Color.Black.copy(alpha = if (palette.isDark) 0.24f else 0.08f),
            offset = DpOffset(0.dp, 2.dp)
        )
    }
    Card(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .fillMaxWidth()
            .dropShadow(shape = shape, shadow = ambientShadow)
            .dropShadow(shape = shape, shadow = keyShadow),
        shape = shape,
        color = surfaceBg,
        border = BorderStroke(Dp.Hairline, borderColor)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.weight(1f).padding(start = 6.dp)) {
                if (value.text.isEmpty()) Text("添加可选评论…", color = palette.textMuted, fontSize = 12.sp, fontFamily = palette.fontFamily)
                BasicTextField(value, { value = it }, maxLines = 4,
                    textStyle = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary,
                        fontSize = 12.sp, lineHeight = 18.sp),
                    cursorBrush = SolidColor(palette.textPrimary),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || value.composition != null) false
                        else when {
                            event.key == Key.Escape -> { onCancel(); true }
                            (event.key == Key.Enter || event.key == Key.NumPadEnter) && !event.isShiftPressed -> {
                                onConfirm(value.text.trim()); true
                            }
                            else -> false
                        }
                    })
            }
            Box(Modifier.size(28.dp).clip(CircleShape).background(palette.textPrimary)
                .semantics { contentDescription = "确认引用" }.clickable { onConfirm(value.text.trim()) },
                contentAlignment = Alignment.Center) {
                CheckMarkIcon(palette.popupBg, 13.dp)
            }
        }
    }
}

@Composable
internal fun ComposerQuotedDrafts(
    quotes: List<ChatQuoteDraft>,
    palette: SpwPalette,
    onRemove: (Long) -> Unit,
    onCommentChange: (Long, String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.clip(CircleShape).background(palette.subtleBg)
            .border(1.dp, palette.borderSubtle, CircleShape).clickable { expanded = !expanded }
            .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("${quotes.size} 条引用", color = palette.textSecondary, fontSize = 11.sp, fontFamily = palette.fontFamily)
            ChevronIcon(expanded, palette.textMuted)
        }
        if (expanded) {
            Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quotes.forEachIndexed { index, quote ->
                    key(quote.id) {
                        Column(Modifier.fillMaxWidth().clip(SaltTheme.shapes.large).background(palette.subtleBg)
                            .padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("引用 ${index + 1} · ${quote.sender}", color = palette.textMuted, fontSize = 11.sp, fontFamily = palette.fontFamily)
                                Box(Modifier.size(22.dp).clip(CircleShape)
                                    .semantics { contentDescription = "移除引用 ${index + 1}" }
                                    .clickable { onRemove(quote.id) }, contentAlignment = Alignment.Center) {
                                    CloseCrossIcon(palette.textMuted, 9.dp)
                                }
                            }
                            ChatSelectionContainer(palette) {
                                Text(quote.text, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily)
                            }
                            Box(Modifier.fillMaxWidth()) {
                                if (quote.comment.isEmpty()) Text("添加可选评论…", color = palette.textMuted, fontSize = 12.sp, fontFamily = palette.fontFamily)
                                BasicTextField(quote.comment, { onCommentChange(quote.id, it) },
                                    cursorBrush = SolidColor(palette.textPrimary),
                                    textStyle = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary,
                                        fontSize = 12.sp, lineHeight = 18.sp), modifier = Modifier.fillMaxWidth()
                                        .semantics { contentDescription = "引用 ${index + 1} 的评论" })
                            }
                        }
                    }
                }
            }
        }
    }
    Spacer(Modifier.height(9.dp))
}

@Composable
internal fun QuoteSourceMarkers(numbers: List<Int>, palette: SpwPalette) {
    if (numbers.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        numbers.forEach { number ->
            Text(number.toString(), modifier = Modifier.clip(CircleShape).background(palette.accentSoft)
                .semantics { contentDescription = "已添加引用 $number" }.padding(horizontal = 6.dp, vertical = 2.dp),
                color = palette.accentText, fontSize = 10.sp, fontFamily = palette.fontFamily)
        }
    }
}
