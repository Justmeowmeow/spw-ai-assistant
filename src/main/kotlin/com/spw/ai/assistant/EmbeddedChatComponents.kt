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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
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
import kotlinx.coroutines.delay

private val USER_MSG_TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
internal val ChatTextMaxWidth = 840.dp
internal val ChatContentMaxWidth = 1024.dp
internal val ChatTrackListMaxHeight = 340.dp

@Composable
internal fun WelcomeEmptyState(
    palette: SpwPalette,
    trackCount: Int,
    hasPermission: Boolean,
    onSelectPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
    artworkLoader: MusicArtworkLoader? = null,
    currentTrackProvider: suspend () -> SavedPlaylistTrack? = { null },
    refreshCurrentTrack: Boolean = false
) {
    var currentTrack by remember { mutableStateOf<SavedPlaylistTrack?>(null) }
    LaunchedEffect(hasPermission, refreshCurrentTrack) {
        currentTrack = null
        if (hasPermission && refreshCurrentTrack) {
            while (true) {
                currentTrack = currentTrackProvider()
                delay(2000)
            }
        }
    }
    val track = currentTrack
    val artwork = rememberMusicArtwork(listOfNotNull(track), artworkLoader)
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
            MusicCover(
                artwork, palette, size = if (track != null) 144.dp else 64.dp,
                description = track?.let { "《${it.title}》的专辑封面" } ?: "音乐封面占位"
            )

            Spacer(Modifier.height(14.dp))
            BasicText(
                text = track?.title?.ifBlank { "未知标题" } ?: "今天想听点什么？",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
            Spacer(Modifier.height(6.dp))
            val subtitle = if (track != null) {
                listOf(track.artist.ifBlank { "未知歌手" }, track.album).filter { it.isNotBlank() }.joinToString(" · ")
            } else if (hasPermission && trackCount > 0) {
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
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(Modifier.height(22.dp))

            val suggestions = if (track != null) {
                listOf(
                    Triple("聊聊这首", "从正在听的音乐开始聊", "我正在听《${track.title}》（${track.artist}）。帮我看看这首歌，聊聊它的风格和氛围。"),
                    Triple("接着听", "围绕这首歌续一份歌单", "以《${track.title}》（${track.artist}）为起点，从我的曲库推荐风格相近的歌曲，整理成一份可以直接播放的歌单。")
                )
            } else quickCards
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                suggestions.chunked(2).forEach { rowCards ->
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
    artworkLoader: MusicArtworkLoader? = null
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
            BasicText(
                text = displaySender,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = if (isError) palette.error else palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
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
                    BasicText(
                        text = AnnotatedString(msg.content),
                        modifier = Modifier.fillMaxWidth(),
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 23.sp
                        )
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
internal fun PendingHostActionCard(
    action: PendingHostAction,
    palette: SpwPalette,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onReviseMetadata: ((List<MetadataEdit>, (String?) -> Unit) -> Unit)? = null
) {
    val metadata = action.toolName == "edit_track_metadata" || action.metadataPreview.isNotEmpty()
    val reviewed = action.reviewDetails.isNotBlank() || action.coverPreview.isNotBlank()
    val collapsible = metadata || reviewed
    var expanded by remember(action.id) { mutableStateOf(false) }
    var showPaths by remember(action.id) { mutableStateOf(false) }
    var editingMetadata by remember(action.id) { mutableStateOf(false) }
    val headerInteraction = remember(action.id) { MutableInteractionSource() }
    val borderColor = when (action.status) {
        PendingHostActionStatus.PENDING -> palette.warn.copy(alpha = 0.45f)
        PendingHostActionStatus.EXECUTING -> palette.accentBorder
        PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN -> palette.warn.copy(alpha = 0.45f)
        PendingHostActionStatus.EXECUTED -> palette.success.copy(alpha = 0.4f)
        PendingHostActionStatus.FAILED -> palette.error.copy(alpha = 0.45f)
        PendingHostActionStatus.CANCELLED -> palette.border
    }
    val bgColor = when (action.status) {
        PendingHostActionStatus.PENDING -> palette.warn.copy(alpha = if (palette.isDark) 0.10f else 0.08f)
        PendingHostActionStatus.EXECUTING -> palette.accentSoft
        PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN -> palette.subtleBg
        PendingHostActionStatus.EXECUTED -> palette.success.copy(alpha = if (palette.isDark) 0.09f else 0.07f)
        PendingHostActionStatus.FAILED -> palette.errorSoft
        PendingHostActionStatus.CANCELLED -> palette.subtleBg
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bgColor)
            .border(1.dp, borderColor, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().then(if (collapsible && !editingMetadata)
                Modifier.clickable(interactionSource = headerInteraction, indication = null) { expanded = !expanded } else Modifier),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = action.title,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
            val badgeText = when (action.status) {
                PendingHostActionStatus.PENDING -> "待确认"
                PendingHostActionStatus.EXECUTING -> "执行中"
                PendingHostActionStatus.EXPIRED -> "已失效"
                PendingHostActionStatus.UNKNOWN -> "结果待核实"
                PendingHostActionStatus.EXECUTED -> "已执行"
                PendingHostActionStatus.CANCELLED -> "已取消"
                PendingHostActionStatus.FAILED -> "执行失败"
            }
            val badgeColor = when (action.status) {
                PendingHostActionStatus.PENDING -> palette.warn
                PendingHostActionStatus.EXECUTING -> palette.accentText
                PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN -> palette.warn
                PendingHostActionStatus.EXECUTED -> palette.success
                PendingHostActionStatus.CANCELLED -> palette.textMuted
                PendingHostActionStatus.FAILED -> palette.error
            }
            BasicText(
                text = badgeText,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = badgeColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
            if (collapsible) Box(Modifier.padding(start = 8.dp)) {
                ChevronIcon(expanded = expanded, color = palette.textMuted)
            }
        }

        if (!metadata) BasicText(
            text = if (reviewed) action.summary.lineSequence().first().take(180) +
                if (action.resultMessage.isNotBlank()) "\n展开查看结果与原操作范围。" else ""
                else action.resultMessage.ifBlank { action.summary },
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
        )

        if (reviewed) AnimatedVisibility(visibleState = auraVisibilityState(expanded),
            enter = fadeIn(auraTween(140)) + expandVertically(auraTween(160)),
            exit = shrinkVertically(auraTween(130)) + fadeOut(auraTween(110))) {
            Column(Modifier.fillMaxWidth().heightIn(max = ChatTrackListMaxHeight).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ChatSelectionContainer(palette) { BasicText(action.summary, style = TextStyle(fontFamily = palette.fontFamily,
                    color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)) }
                if (action.coverPreview.isNotBlank()) {
                    val artwork = remember(action.coverPreview) { runCatching {
                        org.jetbrains.skia.Image.makeFromEncoded(java.util.Base64.getDecoder().decode(action.coverPreview)).toComposeImageBitmap()
                    }.getOrNull() }
                    artwork?.let { androidx.compose.foundation.Image(it, "封面预览", Modifier.size(192.dp), contentScale = ContentScale.Fit) }
                }
                ChatSelectionContainer(palette) { BasicText(action.reviewDetails, style = TextStyle(fontFamily = palette.fontFamily,
                    color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)) }
                if (action.resultMessage.isNotBlank()) ChatSelectionContainer(palette) { BasicText(action.resultMessage,
                    style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)) }
            }
        }

        if (metadata) {
            val fields = action.metadataPreview.flatMap { it.changes }.map { it.field.label }.distinct()
            val result = action.metadataResult
            val summary = result?.tracks?.groupingBy { it.status }?.eachCount()?.let { counts ->
                MetadataWriteStatus.entries.mapNotNull { status -> counts[status]?.let { "${status.label} $it 首" } }.joinToString(" · ")
            } ?: if (fields.isEmpty()) "展开查看修改详情" else "修改${fields.joinToString("、")}；其他标签与封面保留。"
            BasicText(summary,
                style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp))
            if (result?.refreshMessage?.isNotBlank() == true) BasicText("曲库刷新未完成，展开查看详情。",
                style = TextStyle(fontFamily = palette.fontFamily, color = palette.warn, fontSize = 12.sp))
            AnimatedVisibility(visibleState = auraVisibilityState(expanded && !editingMetadata),
                enter = fadeIn(auraTween(140)) + expandVertically(auraTween(160)),
                exit = shrinkVertically(auraTween(130)) + fadeOut(auraTween(110))) {
                Column(Modifier.fillMaxWidth().heightIn(max = ChatTrackListMaxHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (action.metadataPreview.isEmpty()) {
                        ChatSelectionContainer(palette) { BasicText(action.summary, style = TextStyle(fontFamily = palette.fontFamily,
                            color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp)) }
                    } else {
                        GhostButton(if (showPaths) "隐藏文件路径" else "显示文件路径", palette, onClick = { showPaths = !showPaths })
                        ChatSelectionContainer(palette) {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                action.metadataPreview.forEach { track ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        BasicText("《${track.title}》${track.artist.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}",
                                            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary,
                                                fontSize = 12.sp, fontWeight = FontWeight.Medium))
                                        track.changes.forEach { change ->
                                            BasicText("${change.field.label}：${metadataDisplayValue(change.before)} → ${change.after.ifEmpty { "清空" }}",
                                                style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary,
                                                    fontSize = 12.sp, lineHeight = 18.sp))
                                        }
                                        result?.tracks?.firstOrNull { it.index == track.index }?.let { outcome ->
                                            val color = when (outcome.status) {
                                                MetadataWriteStatus.VERIFIED -> palette.success
                                                MetadataWriteStatus.FAILED -> palette.error
                                                MetadataWriteStatus.UNKNOWN -> palette.warn
                                                MetadataWriteStatus.NOT_EXECUTED -> palette.textMuted
                                            }
                                            BasicText(if (outcome.status == MetadataWriteStatus.VERIFIED) outcome.status.label
                                                else "${outcome.status.label} · ${outcome.message}",
                                                style = TextStyle(fontFamily = palette.fontFamily, color = color,
                                                    fontSize = 11.sp, lineHeight = 17.sp))
                                        }
                                        if (showPaths) BasicText(track.path, style = TextStyle(fontFamily = palette.fontFamily,
                                            color = palette.textMuted, fontSize = 11.sp, lineHeight = 16.sp))
                                    }
                                }
                            }
                        }
                    }
                    val resultDetail = result?.refreshMessage ?: action.resultMessage
                        .takeUnless { action.status == PendingHostActionStatus.EXECUTED }.orEmpty()
                    if (resultDetail.isNotBlank()) ChatSelectionContainer(palette) {
                        BasicText(resultDetail, style = TextStyle(fontFamily = palette.fontFamily,
                            color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp))
                    }
                }
            }
            if (action.status == PendingHostActionStatus.PENDING) BasicText(
                if (action.toolName == "timer") "确认后开始计时，到期写入音频文件；批量操作不支持跨文件撤销。"
                else "确认后直接写入音频文件；批量操作不支持跨文件撤销。",
                style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted, fontSize = 11.sp, lineHeight = 16.sp))
        }

        if (action.status == PendingHostActionStatus.PENDING && editingMetadata && onReviseMetadata != null) {
            MetadataPreviewEditor(action.metadataPreview, palette, onReviseMetadata, onCancel = { editingMetadata = false })
        }
        if (action.status == PendingHostActionStatus.PENDING && !editingMetadata) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SoftTagButton(
                    fontFamily = palette.fontFamily,
                    text = "确认执行",
                    bg = palette.error,
                    fg = Color.White,
                    borderColor = null,
                    onClick = onConfirm
                )
                GhostButton("取消", palette, onClick = onCancel)
                if (action.metadataPreview.isNotEmpty() && onReviseMetadata != null)
                    GhostButton("修改预览", palette, onClick = {
                        expanded = false
                        editingMetadata = true
                    })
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
            BasicText(title, style = TextStyle(fontFamily = palette.fontFamily,
                color = if (headerHovered) palette.textPrimary else palette.textMuted, fontSize = 12.sp))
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
        BasicText("${activity.text} · $status", style = TextStyle(fontFamily = palette.fontFamily,
            color = color, fontSize = 12.sp, lineHeight = 18.sp))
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
