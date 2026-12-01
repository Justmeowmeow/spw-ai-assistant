package com.spw.ai.assistant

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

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
            Triple("分析听歌品味", "总结你的曲风、歌手与年代偏好", "请分析一下我的本地音乐库，总结我的听歌品味、偏好的曲风、歌手和年代特征。"),
            Triple("聊聊当前播放", "解读正在听的歌并推荐相似曲目", "帮我看看我现在正在听什么歌？聊聊它的风格和氛围，并从我曲库里找几首风格相近的歌。"),
            Triple("深夜放松歌单", "精选舒缓有氛围感的曲目开播", "从我的曲库里挑一份适合深夜放松听的歌单，偏舒缓、有氛围感。"),
            Triple("节奏提神歌单", "适合工作提神或运动的律动选曲", "从我的曲库里挑一份适合工作提神或运动的歌单，节奏感强一些。")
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
    onPlayPlaylist: (PersistedPlaylistCard, Int) -> Unit
) {
    if (msg.role == "user") {
        // 右对齐紧凑用户气泡（与 AI 卡片统一使用 12.dp 四角圆角）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.userBubbleBg)
                    .border(
                        width = 1.dp,
                        color = palette.userBubbleBorder,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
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
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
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

            if (msg.role == "assistant" && msg.content.isNotBlank()) {
                val copyInteraction = remember { MutableInteractionSource() }
                val copyHovered by copyInteraction.collectIsHoveredAsState()
                BasicText(
                    text = if (copied) "已复制" else "复制",
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = if (copied) palette.success else if (copyHovered) palette.textPrimary else palette.textMuted,
                        fontSize = 11.sp
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .hoverable(interactionSource = copyInteraction)
                        .clickable {
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard
                                    .setContents(StringSelection(msg.content), null)
                                copied = true
                                WorkshopApi.ui.toast("已复制回复内容", WorkshopApi.Ui.ToastType.Success)
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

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

        msg.playlistCard?.let { card ->
            Spacer(Modifier.height(12.dp))
            PlaylistActionBanner(
                card = card,
                palette = palette,
                onPlayAt = { idx -> onPlayPlaylist(card, idx) }
            )
        }
    }
}
