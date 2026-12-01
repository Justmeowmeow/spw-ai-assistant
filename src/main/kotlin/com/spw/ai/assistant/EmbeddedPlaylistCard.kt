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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun PlaylistActionBanner(
    card: PersistedPlaylistCard,
    palette: SpwPalette,
    onPlayAt: (Int) -> Unit,
    onAppendQueue: () -> Unit = {},
    onSaveNativePlaylist: () -> Unit = {},
    onPlayTrackNext: (SavedPlaylistTrack) -> Unit = {},
    onRemoveTrack: (Int) -> Unit = {}
) {
    var expanded by remember(card.title) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.accentSoft)
            .border(1.dp, palette.accentBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFF0A84FF), Color(0xFF6366F1), Color(0xFFA855F7))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    WhiteMusicNoteGlyph(size = 20.dp)
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BasicText(
                            text = card.title,
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(palette.cardBg)
                                .border(1.dp, palette.accentBorder, RoundedCornerShape(5.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            BasicText(
                                text = "${card.tracks.size} 首",
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.accentText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    BasicText(
                        text = card.description.ifBlank { "支持立即播放、追加队列、存为 SPW 歌单或展开微调曲目" },
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textSecondary,
                            fontSize = 12.sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val toggleInteraction = remember { MutableInteractionSource() }
                val toggleHovered by toggleInteraction.collectIsHoveredAsState()
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (toggleHovered) palette.hoverBg else palette.cardBg)
                        .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                        .hoverable(interactionSource = toggleInteraction)
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BasicText(
                        text = if (expanded) "收起" else "曲目",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                    ChevronIcon(expanded = expanded, color = palette.textSecondary)
                }

                val playInteraction = remember { MutableInteractionSource() }
                val playHovered by playInteraction.collectIsHoveredAsState()
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (playHovered) palette.accent.copy(alpha = 0.88f) else palette.accent)
                        .hoverable(interactionSource = playInteraction)
                        .clickable { onPlayAt(0) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    PlayTriangleIcon(color = Color.White, size = 10.dp)
                    BasicText(
                        text = "立即播放",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }
        }

        // 次级快捷操作条：追加队列 / 存为 SPW 原生歌单
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 9.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlaylistSubActionChip(
                text = "+ 追加到队列",
                palette = palette,
                onClick = onAppendQueue
            )
            PlaylistSubActionChip(
                text = "存为 SPW 歌单",
                palette = palette,
                onClick = onSaveNativePlaylist
            )
        }

        AnimatedVisibility(
            visible = expanded && card.tracks.isNotEmpty(),
            enter = fadeIn(tween(160)) + expandVertically(tween(180)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(130))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.cardBg)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                card.tracks.forEachIndexed { idx, track ->
                    val rowInteraction = remember(track.id, track.path, idx) { MutableInteractionSource() }
                    val rowHovered by rowInteraction.collectIsHoveredAsState()
                    val nextInteraction = remember(track.id, track.path, idx) { MutableInteractionSource() }
                    val nextHovered by nextInteraction.collectIsHoveredAsState()
                    val removeInteraction = remember(track.id, track.path, idx) { MutableInteractionSource() }
                    val removeHovered by removeInteraction.collectIsHoveredAsState()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (rowHovered) palette.hoverBg else Color.Transparent)
                            .hoverable(interactionSource = rowInteraction)
                            .clickable { onPlayAt(idx) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BasicText(
                                text = "${idx + 1}",
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textMuted,
                                    fontSize = 12.sp
                                ),
                                modifier = Modifier.width(20.dp)
                            )
                            BasicText(
                                text = track.title.ifBlank { "未知标题" },
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (rowHovered) FontWeight.Medium else FontWeight.Normal
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (track.artist.isNotBlank()) {
                                BasicText(
                                    text = "· ${track.artist}",
                                    style = TextStyle(
                                        fontFamily = palette.fontFamily,
                                        color = palette.textSecondary,
                                        fontSize = 12.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(Modifier.width(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (rowHovered || nextHovered || removeHovered) {
                                BasicText(
                                    text = "下一首",
                                    style = TextStyle(
                                        fontFamily = palette.fontFamily,
                                        color = if (nextHovered) palette.accentText else palette.textSecondary,
                                        fontSize = 11.sp
                                    ),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (nextHovered) palette.subtleBg else Color.Transparent)
                                        .hoverable(interactionSource = nextInteraction)
                                        .clickable { onPlayTrackNext(track) }
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (removeHovered) palette.errorSoft else Color.Transparent)
                                        .hoverable(interactionSource = removeInteraction)
                                        .clickable { onRemoveTrack(idx) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    CloseCrossIcon(
                                        color = if (removeHovered) palette.error else palette.textMuted,
                                        size = 9.dp
                                    )
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(22.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (rowHovered) palette.accentSoft else Color.Transparent),
                                contentAlignment = Alignment.Center
                            ) {
                                PlayTriangleIcon(
                                    color = if (rowHovered) palette.accent else palette.textMuted,
                                    size = 11.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistSubActionChip(
    text: String,
    palette: SpwPalette,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (hovered) palette.hoverBg else palette.cardBg)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(7.dp))
            .hoverable(interactionSource = interaction)
            .clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = if (hovered) palette.textPrimary else palette.textSecondary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium
            )
        )
    }
}
