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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
    onRemoveTrack: (Int) -> Unit = {},
    artworkLoader: MusicArtworkLoader? = null,
    messageId: Long = 0L
) {
    var expanded by remember(messageId) { mutableStateOf(false) }
    val artwork = rememberMusicArtwork(card.tracks, artworkLoader)
    val coverTint = artwork?.tint

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.cardBg)
            .background(coverTint?.copy(alpha = if (palette.isDark) 0.10f else 0.06f) ?: palette.subtleBg)
            .border(1.dp, coverTint?.copy(alpha = 0.24f) ?: palette.borderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            MusicCover(artwork, palette, size = 64.dp, description = "《${card.title}》的专辑封面")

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

        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically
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
            visibleState = auraVisibilityState(expanded && card.tracks.isNotEmpty()),
            enter = fadeIn(auraTween(160)) + expandVertically(auraTween(180)),
            exit = shrinkVertically(auraTween(150)) + fadeOut(auraTween(130))
        ) {
            CompatLazyColumn(
                state = remember(messageId) { LazyListState() },
                contentPadding = PaddingValues(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .heightIn(max = ChatTrackListMaxHeight)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.cardBg)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(10.dp)),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(card.tracks, key = { index, track -> "$index:${track.id.length}:${track.id}${track.path}" }) { idx, track ->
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
