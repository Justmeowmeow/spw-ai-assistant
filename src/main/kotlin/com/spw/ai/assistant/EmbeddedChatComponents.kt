package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val USER_MSG_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun WelcomeEmptyState(
    palette: SpwPalette,
    trackCount: Int,
    hasPermission: Boolean,
    onSelectPrompt: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val quickCards = remember {
        listOf(
            Triple("分析听歌品味", "结合听歌记录总结曲风与歌手偏好", "请结合我的曲库和听歌记录，分析我的听歌品味、最常听的风格和歌手特征。"),
            Triple("聊聊当前播放", "解读正在听的歌或续写当前队列", "帮我看看我现在正在听什么歌？聊聊它的风格和氛围，并顺着当前播放队列推荐几首相近曲目。"),
            Triple("重温遗忘宝藏", "找出久未重温或播放很少的宝藏歌", "帮我从听歌记录里找出我很久没重温或播放很少的宝藏歌（若有收藏优先参考），整理成一份重温歌单。"),
            Triple("深夜放松歌单", "精选舒缓有氛围感的曲目开播", "从我的曲库里挑一份适合深夜放松听的歌单，偏舒缓、有氛围感。")
        )
    }

    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 600.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(
                            colors = if (palette.isDark) {
                                listOf(Color(0x240A84FF), Color(0x28A855F7))
                            } else {
                                listOf(Color(0x160A84FF), Color(0x1AA855F7))
                            }
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                AiMusicIcon(size = 38.dp)
            }

            Spacer(Modifier.height(14.dp))
            BasicText(
                text = "今天想听点什么？",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
            Spacer(Modifier.height(6.dp))
            val subtitle = if (hasPermission && trackCount > 0) {
                "Aura 已连接本地曲库（$trackCount 首），可直接聊音乐或智能生成临时歌单开播"
            } else {
                "Aura 可结合本地曲库与当前播放歌曲，为你分析品味或智能生成临时歌单开播"
            }
            BasicText(
                text = subtitle,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            )

            Spacer(Modifier.height(22.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                quickCards.chunked(2).forEach { rowCards ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowCards.forEach { (title, desc, prompt) ->
                            PromptSuggestionCard(
                                title = title,
                                subtitle = desc,
                                palette = palette,
                                onClick = { onSelectPrompt(prompt) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PromptSuggestionCard(
    title: String,
    subtitle: String,
    palette: SpwPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (hovered) palette.hoverBg else palette.subtleBg)
            .border(
                width = 1.dp,
                color = if (hovered) palette.accentBorder else palette.borderSubtle,
                shape = RoundedCornerShape(12.dp)
            )
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SparkleIcon(color = palette.accent, size = 13.dp)
            BasicText(
                text = title,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicText(
            text = subtitle,
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun ThinkingIndicatorRow(
    statusText: String,
    palette: SpwPalette
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AiMusicIcon(size = 18.dp)
        BasicText(
            text = statusText.ifBlank { "Aura 正在思考..." },
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textSecondary,
                fontSize = 13.sp
            )
        )
    }
}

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
    onPlayPlaylist: (PersistedPlaylistCard, Int) -> Unit,
    onAppendPlaylist: (PersistedPlaylistCard) -> Unit = {},
    onSaveNativePlaylist: (PersistedPlaylistCard) -> Unit = {},
    onPlayTrackNext: (SavedPlaylistTrack) -> Unit = {},
    onRemoveTrack: (Long, Int) -> Unit = { _, _ -> }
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
                    BasicText(
                        text = msg.content,
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 22.sp
                        )
                    )
                }

                // 固定高度操作行，悬停时平滑呈现 时间 · 复制 · 编辑，零抖动
                Row(
                    modifier = Modifier
                        .height(26.dp)
                        .padding(top = 4.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (showActions) {
                        if (timeText.isNotEmpty()) {
                            BasicText(
                                text = timeText,
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textMuted,
                                    fontSize = 11.5.sp
                                ),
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
    val bubbleBg = when {
        isError -> palette.errorSoft
        isSystem -> palette.subtleBg
        else -> palette.assistantBubbleBg
    }
    val bubbleBorder = when {
        isError -> palette.error.copy(alpha = 0.28f)
        else -> palette.borderSubtle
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
            .clip(RoundedCornerShape(12.dp))
            .background(bubbleBg)
            .border(1.dp, bubbleBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 15.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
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
            BasicText(
                text = displaySender,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = if (isError) palette.error else palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
        }

        if (msg.role == "assistant" && msg.reasoning.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            ReasoningCollapsibleBlock(
                messageId = msg.id,
                reasoning = msg.reasoning,
                durationMs = msg.reasoningDurationMs,
                isThinkingLive = isStreaming && msg.content.isBlank(),
                palette = palette
            )
        }

        if (msg.content.isNotBlank()) {
            Spacer(Modifier.height(7.dp))
            if (msg.role == "assistant") {
                MarkdownContent(raw = msg.content, palette = palette)
            } else {
                BasicText(
                    text = AnnotatedString(msg.content),
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 23.sp
                    )
                )
            }
        }

        msg.playlistCard?.let { card ->
            Spacer(Modifier.height(12.dp))
            PlaylistActionBanner(
                card = card,
                palette = palette,
                onPlayAt = { idx -> onPlayPlaylist(card, idx) },
                onAppendQueue = { onAppendPlaylist(card) },
                onSaveNativePlaylist = { onSaveNativePlaylist(card) },
                onPlayTrackNext = onPlayTrackNext,
                onRemoveTrack = { idx -> onRemoveTrack(msg.id, idx) }
            )
        }

        val showCopyBtn = msg.content.isNotBlank() && (msg.role == "assistant" || isError)
        val showRegenBtn = canRegenerate && (msg.role == "assistant" || isError)
        val showDeleteBtn = canDelete
        if (!isStreaming && (showCopyBtn || showRegenBtn || showDeleteBtn)) {
            Spacer(Modifier.height(8.dp))
            Row(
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
private fun ReasoningCollapsibleBlock(
    messageId: Long,
    reasoning: String,
    durationMs: Long,
    isThinkingLive: Boolean,
    palette: SpwPalette
) {
    var expanded by remember(messageId) { mutableStateOf(false) }
    val headerInteraction = remember(messageId) { MutableInteractionSource() }
    val headerHovered by headerInteraction.collectIsHoveredAsState()

    val titleText = when {
        isThinkingLive && durationMs > 0L -> "深度思考中 · ${formatThinkingDuration(durationMs)}"
        isThinkingLive -> "深度思考中…"
        durationMs > 0L -> "已思考 ${formatThinkingDuration(durationMs)}"
        else -> "思考过程"
    }
    val metaText = if (expanded) {
        "${reasoning.length} 字符 · 点击收起"
    } else {
        "${reasoning.length} 字符"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(palette.subtleBg)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(9.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (headerHovered) palette.hoverBg else Color.Transparent)
                .hoverable(interactionSource = headerInteraction)
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SparkleIcon(color = palette.textSecondary, size = 12.dp)
                BasicText(
                    text = titleText,
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
                BasicText(
                    text = metaText,
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textMuted,
                        fontSize = 11.sp
                    )
                )
            }
            ChevronIcon(expanded = expanded, color = palette.textMuted)
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(140)) + expandVertically(tween(160)),
            exit = shrinkVertically(tween(130)) + fadeOut(tween(110))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 12.dp, bottom = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(palette.borderSubtle)
                )
                Spacer(Modifier.height(8.dp))
                BasicText(
                    text = reasoning,
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textSecondary,
                        fontSize = 12.sp,
                        lineHeight = 19.sp
                    )
                )
            }
        }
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
