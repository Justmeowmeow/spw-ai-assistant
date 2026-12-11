package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import com.moriafly.salt.ui.Text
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val USER_MSG_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal val ChatTextMaxWidth = 840.dp
internal val ChatContentMaxWidth = 1024.dp
internal val ChatTrackListMaxHeight = 340.dp

@Composable
internal fun ChatBubble(
    msg: UiChatMessage,
    palette: SpwPalette,
    isStreaming: Boolean = false,
    canRegenerate: Boolean = false,
    canEdit: Boolean = false,
    canDelete: Boolean = false,
    onRegenerate: () -> Unit = {},
    onEditAndResend: (String) -> Unit = {},
    onDelete: () -> Unit = {},
    onQuote: ((String, String) -> Unit)? = null,
    quoteNumbers: List<Int> = emptyList(),
    onPlayPlaylist: (PersistedPlaylistCard, Int) -> Unit,
    onAppendPlaylist: (PersistedPlaylistCard) -> Unit = {},
    onSaveNativePlaylist: (PersistedPlaylistCard) -> Unit = {},
    onPlayTrackNext: (SavedPlaylistTrack) -> Unit = {},
    onRemoveTrack: (Long, Int) -> Unit = { _, _ -> },
    onConfirmPendingAction: (Long, String) -> Unit = { _, _ -> },
    onCancelPendingAction: (Long, String) -> Unit = { _, _ -> },
    onReviseMetadataAction: ((Long, String, List<MetadataEdit>, (String?) -> Unit) -> Unit)? = null,
    artworkLoader: MusicArtworkLoader? = null,
    coverPreviewLoader: (PendingHostAction) -> String = { it.coverPreview }
) {
    if (msg.role == "user") {
        var editing by remember(msg.id) { mutableStateOf(false) }
        var copied by remember(msg.id) { mutableStateOf(false) }
        LaunchedEffect(copied) {
            if (copied) {
                kotlinx.coroutines.delay(1800L)
                copied = false
            }
        }
        var draftText by remember(msg.id, msg.content) { mutableStateOf(msg.content) }
        val areaInteraction = remember(msg.id) { MutableInteractionSource() }
        val areaHovered by areaInteraction.collectIsHoveredAsState()
        val copyBtnInteraction = remember(msg.id) { MutableInteractionSource() }
        val copyBtnHovered by copyBtnInteraction.collectIsHoveredAsState()
        val editBtnInteraction = remember(msg.id) { MutableInteractionSource() }
        val editBtnHovered by editBtnInteraction.collectIsHoveredAsState()

        val showActions = !editing && (areaHovered || copyBtnHovered || editBtnHovered || copied)
        val timeText = remember(msg.timestampMs) {
            if (msg.timestampMs > 0L) {
                runCatching {
                    Instant.ofEpochMilli(msg.timestampMs)
                        .atZone(ZoneId.systemDefault())
                        .format(USER_MSG_TIME_FMT)
                }.getOrDefault("")
            } else {
                ""
            }
        }
        val neutralBubbleBg = if (palette.isDark) Color(0x1CFFFFFF) else Color(0x0E000000)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .hoverable(interactionSource = areaInteraction),
            horizontalAlignment = Alignment.End
        ) {
            if (editing) {
                Column(
                    modifier = Modifier
                        .widthIn(min = 320.dp, max = 560.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.inputBg)
                        .border(1.dp, palette.accentBorder, RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    BasicTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        textStyle = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 22.sp
                        ),
                        cursorBrush = SolidColor(if (palette.isDark) Color.White else palette.accent),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown) {
                                    when {
                                        event.key == Key.Escape -> {
                                            editing = false
                                            true
                                        }

                                        (event.key == Key.Enter || event.key == Key.NumPadEnter) && !event.isShiftPressed -> {
                                            val clean = draftText.trim()
                                            if (clean.isNotEmpty()) {
                                                editing = false
                                                onEditAndResend(clean)
                                            }
                                            true
                                        }

                                        else -> false
                                    }
                                } else {
                                    false
                                }
                            }
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GhostButton("取消", palette) {
                            editing = false
                            draftText = msg.content
                        }
                        Spacer(Modifier.size(8.dp))
                        val canSubmit = draftText.isNotBlank()
                        SoftTagButton(
                            fontFamily = palette.fontFamily,
                            text = "发送",
                            bg = if (canSubmit) palette.accent else palette.accent.copy(alpha = 0.35f),
                            fg = Color.White,
                            borderColor = null
                        ) {
                            val clean = draftText.trim()
                            if (clean.isNotEmpty()) {
                                editing = false
                                onEditAndResend(clean)
                            }
                        }
                    }
                }
            } else {
                // 右对齐圆润用户气泡（中性柔和材质 + 下方时间/复制/编辑操作条）
                Box(
                    modifier = Modifier
                        .widthIn(max = 560.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(neutralBubbleBg)
                        .padding(horizontal = 15.dp, vertical = 10.dp)
                ) {
                    ChatSelectionContainer(palette, onQuote) {
                        Text(
                            text = msg.content,
                            color = palette.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            fontFamily = palette.fontFamily
                        )
                    }
                }

                // 固定高度操作行，悬停时平滑呈现 时间 · 复制 · 编辑，零抖动
                Row(
                    modifier = Modifier
                        .height(26.dp)
                        .padding(top = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    QuoteSourceMarkers(quoteNumbers, palette)
                    if (showActions) {
                        if (timeText.isNotEmpty()) {
                            Text(
                                text = timeText,
                                color = palette.textMuted,
                                fontSize = 11.5.sp,
                                fontFamily = palette.fontFamily,
                                modifier = Modifier.padding(end = 2.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (copyBtnHovered) palette.hoverBg else Color.Transparent)
                                .hoverable(interactionSource = copyBtnInteraction)
                                .clickable {
                                    runCatching {
                                        Toolkit.getDefaultToolkit().systemClipboard
                                            .setContents(StringSelection(msg.content), null)
                                        copied = true
                                        WorkshopApi.ui.toast("已复制提问内容", WorkshopApi.Ui.ToastType.Success)
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            if (copied) {
                                CheckMarkIcon(color = palette.success, size = 13.dp)
                            } else {
                                CopySquareIcon(
                                    color = if (copyBtnHovered) palette.textPrimary else palette.textMuted,
                                    size = 13.dp
                                )
                            }
                        }
                        if (canEdit) {
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (editBtnHovered) palette.hoverBg else Color.Transparent)
                                    .hoverable(interactionSource = editBtnInteraction)
                                    .clickable {
                                        draftText = msg.content
                                        editing = true
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                EditPencilIcon(
                                    color = if (editBtnHovered) palette.textPrimary else palette.textMuted,
                                    size = 13.dp
                                )
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val isError = msg.role == "error"
    val isSystem = msg.role == "system"
    val noticeSurface = if (isError || isSystem) {
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (isError) palette.errorSoft else palette.subtleBg)
            .border(
                1.dp,
                if (isError) palette.error.copy(alpha = 0.28f) else palette.borderSubtle,
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 15.dp)
    } else {
        Modifier
    }
    var copied by remember(msg.id) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(1800L)
            copied = false
        }
    }
    val displaySender = if (msg.role == "assistant" && msg.sender == "AI 音乐助手") "Aura" else msg.sender

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(noticeSurface)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.widthIn(max = ChatTextMaxWidth).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (msg.role == "assistant") {
                AiMusicIcon(size = 18.dp)
            } else {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (isError) palette.error else palette.warn)
                )
            }
            Text(
                text = displaySender,
                color = if (isError) palette.error else palette.textPrimary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.fontFamily
            )
            QuoteSourceMarkers(quoteNumbers, palette)
        }

        if (msg.role == "assistant" && (msg.reasoning.isNotBlank() || msg.activities.isNotEmpty())) {
            Spacer(Modifier.height(8.dp))
            ReasoningCollapsibleBlock(
                messageId = msg.id,
                reasoning = msg.reasoning,
                activities = msg.activities,
                durationMs = msg.reasoningDurationMs,
                isThinkingLive = isStreaming && msg.content.isBlank(),
                palette = palette,
                modifier = Modifier.widthIn(max = ChatTextMaxWidth).fillMaxWidth()
            )
        }

        if (msg.content.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            if (msg.role == "assistant") {
                ChatSelectionContainer(palette, onQuote) { MarkdownContent(raw = msg.content, palette = palette) }
            } else {
                ChatSelectionContainer(palette, onQuote) {
                    Text(
                        text = AnnotatedString(msg.content),
                        modifier = Modifier.fillMaxWidth(),
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 23.sp,
                        fontFamily = palette.fontFamily
                    )
                }
            }
        }

        msg.playlistCard?.let { card ->
            Spacer(Modifier.height(12.dp))
            PlaylistActionBanner(
                card = card,
                messageId = msg.id,
                palette = palette,
                artworkLoader = artworkLoader,
                onPlayAt = { idx -> onPlayPlaylist(card, idx) },
                onAppendQueue = { onAppendPlaylist(card) },
                onSaveNativePlaylist = { onSaveNativePlaylist(card) },
                onPlayTrackNext = onPlayTrackNext,
                onRemoveTrack = { idx -> onRemoveTrack(msg.id, idx) }
            )
        }

        if (msg.pendingActions.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier.widthIn(max = ChatTextMaxWidth).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                msg.pendingActions.forEach { pending ->
                    PendingHostActionCard(
                        action = pending,
                        palette = palette,
                        onConfirm = { onConfirmPendingAction(msg.id, pending.id) },
                        onCancel = { onCancelPendingAction(msg.id, pending.id) },
                        coverPreviewLoader = coverPreviewLoader,
                        onReviseMetadata = onReviseMetadataAction?.let { revise ->
                            { edits, complete -> revise(msg.id, pending.id, edits, complete) }
                        }
                    )
                }
            }
        }

        val showCopyBtn = msg.content.isNotBlank() && (msg.role == "assistant" || isError)
        val showRegenBtn = canRegenerate && (msg.role == "assistant" || isError)
        val showDeleteBtn = canDelete
        if (!isStreaming && (showCopyBtn || showRegenBtn || showDeleteBtn)) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.widthIn(max = ChatTextMaxWidth).fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (showCopyBtn) {
                    val copyInteraction = remember(msg.id) { MutableInteractionSource() }
                    val copyHovered by copyInteraction.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (copyHovered) palette.hoverBg else Color.Transparent)
                            .hoverable(interactionSource = copyInteraction)
                            .clickable {
                                runCatching {
                                    Toolkit.getDefaultToolkit().systemClipboard
                                        .setContents(StringSelection(msg.content), null)
                                    copied = true
                                    WorkshopApi.ui.toast("已复制回复内容", WorkshopApi.Ui.ToastType.Success)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (copied) {
                            CheckMarkIcon(color = palette.success, size = 14.dp)
                        } else {
                            CopySquareIcon(
                                color = if (copyHovered) palette.textPrimary else palette.textMuted,
                                size = 14.dp
                            )
                        }
                    }
                }

                if (showRegenBtn) {
                    val regenInteraction = remember(msg.id) { MutableInteractionSource() }
                    val regenHovered by regenInteraction.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (regenHovered) palette.hoverBg else Color.Transparent)
                            .hoverable(interactionSource = regenInteraction)
                            .clickable(onClick = onRegenerate),
                        contentAlignment = Alignment.Center
                    ) {
                        RefreshArcIcon(
                            color = if (regenHovered) palette.textPrimary else palette.textMuted,
                            size = 14.dp
                        )
                    }
                }

                if (showDeleteBtn) {
                    val delInteraction = remember(msg.id) { MutableInteractionSource() }
                    val delHovered by delInteraction.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (delHovered) palette.errorSoft else Color.Transparent)
                            .hoverable(interactionSource = delInteraction)
                            .clickable(onClick = onDelete),
                        contentAlignment = Alignment.Center
                    ) {
                        TrashCanIcon(
                            color = if (delHovered) palette.error else palette.textMuted,
                            size = 14.dp
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReasoningCollapsibleBlock(
    messageId: Long,
    reasoning: String,
    durationMs: Long,
    isThinkingLive: Boolean,
    palette: SpwPalette,
    activities: List<ConversationActivity> = emptyList(),
    modifier: Modifier = Modifier
) {
    // 自动展开当前处理；正文开始或请求结束时重置为收起，手动切换在同一阶段内保留。
    var expanded by remember(messageId, isThinkingLive) { mutableStateOf(isThinkingLive) }
    val headerInteraction = remember(messageId) { MutableInteractionSource() }
    val headerHovered by headerInteraction.collectIsHoveredAsState()
    val title = when {
        isThinkingLive && durationMs > 0L -> "处理中 · ${formatThinkingDuration(durationMs)}"
        isThinkingLive -> "处理中…"
        durationMs > 0L -> "用时 ${formatThinkingDuration(durationMs)}"
        else -> "处理过程"
    }

    Column(modifier) {
        Row(
            modifier = Modifier
                .hoverable(interactionSource = headerInteraction)
                .clickable(interactionSource = headerInteraction, indication = null) { expanded = !expanded }
                .padding(vertical = 5.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(title, color = if (headerHovered) palette.textPrimary else palette.textMuted,
                fontSize = 12.sp, fontFamily = palette.fontFamily)
            Box(Modifier.rotate(if (expanded) 0f else -90f)) {
                ChevronIcon(expanded = false, color = if (headerHovered) palette.textPrimary else palette.textMuted)
            }
        }
        // 阶段切换时立即收起，避免退场中的过程与正文同时出现、挤动正文。
        key(messageId, isThinkingLive) {
            AnimatedVisibility(
                visibleState = auraVisibilityState(expanded),
                enter = fadeIn(auraTween(140)) + expandVertically(auraTween(160)),
                exit = shrinkVertically(auraTween(130)) + fadeOut(auraTween(110))
            ) {
                Column(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (activities.isEmpty()) {
                        MarkdownContent(raw = reasoning, palette = palette)
                    } else {
                        activities.forEach { activity ->
                            if (activity.toolName.isEmpty()) {
                                if (activity.text.isNotBlank()) MarkdownContent(raw = activity.text.trim(), palette = palette)
                            } else {
                                ConversationActivityRow(activity, palette)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConversationActivityRow(activity: ConversationActivity, palette: SpwPalette) {
    val status = when (activity.status) {
        ActivityStatus.RUNNING -> "进行中"
        ActivityStatus.COMPLETE -> "已完成"
        ActivityStatus.FAILED -> "失败"
        ActivityStatus.WAITING -> "已提交确认"
        ActivityStatus.UNKNOWN -> "结果待核实"
    }
    val color = when (activity.status) {
        ActivityStatus.FAILED -> palette.error
        ActivityStatus.WAITING, ActivityStatus.UNKNOWN -> palette.warn
        else -> palette.textMuted
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        QueueListIcon(color = palette.textMuted, size = 14.dp)
        Text("${activity.text} · $status", color = color, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily)
    }
}

internal fun formatThinkingDuration(durationMs: Long): String {
    val safeMs = durationMs.coerceAtLeast(100L)
    return when {
        safeMs < 10_000L -> String.format(java.util.Locale.US, "%.1f 秒", safeMs / 1000.0)
        safeMs < 60_000L -> "${safeMs / 1000L} 秒"
        else -> {
            val mins = safeMs / 60_000L
            val secs = (safeMs % 60_000L) / 1000L
            if (secs == 0L) "${mins} 分" else "${mins} 分 ${secs} 秒"
        }
    }
}
