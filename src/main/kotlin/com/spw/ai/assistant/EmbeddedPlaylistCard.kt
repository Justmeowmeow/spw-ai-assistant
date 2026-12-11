package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.BasicButton
import com.moriafly.salt.ui.ButtonColors
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.lazy.LazyColumn
import com.moriafly.salt.ui.lazy.LazyListState
import com.moriafly.salt.ui.lazy.itemsIndexed

@OptIn(UnstableSaltUiApi::class)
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

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.large,
        color = palette.cardBg,
        border = BorderStroke(1.dp, coverTint?.copy(alpha = 0.24f) ?: palette.borderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(coverTint?.copy(alpha = if (palette.isDark) 0.10f else 0.06f) ?: palette.subtleBg)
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
                    Text(
                        text = card.title,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = palette.fontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(
                        modifier = Modifier
                            .clip(SaltTheme.shapes.small)
                            .background(palette.cardBg)
                            .border(1.dp, palette.accentBorder, SaltTheme.shapes.small)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "${card.tracks.size} 首",
                            color = palette.accentText,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = palette.fontFamily
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = card.description.ifBlank { "支持立即播放、追加队列、存为 SPW 歌单或展开微调曲目" },
                    color = palette.textSecondary,
                    fontSize = 12.sp,
                    fontFamily = palette.fontFamily,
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
            BasicButton(
                onClick = { expanded = !expanded },
                modifier = Modifier.hoverable(interactionSource = toggleInteraction),
                size = ControlSize.Small,
                shape = SaltTheme.shapes.medium,
                colors = ButtonColors(
                    containerColor = if (toggleHovered) palette.hoverBg else palette.cardBg,
                    contentColor = palette.textPrimary,
                    disabledContainerColor = palette.cardBg,
                    disabledContentColor = palette.textMuted
                ),
                border = BorderStroke(1.dp, palette.border),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp),
                interactionSource = toggleInteraction
            ) {
                Text(
                    text = if (expanded) "收起" else "曲目",
                    color = palette.textPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.fontFamily
                )
                Spacer(Modifier.width(6.dp))
                ChevronIcon(expanded = expanded, color = palette.textSecondary)
            }

            val playInteraction = remember { MutableInteractionSource() }
            val playHovered by playInteraction.collectIsHoveredAsState()
            BasicButton(
                onClick = { onPlayAt(0) },
                modifier = Modifier.hoverable(interactionSource = playInteraction),
                size = ControlSize.Small,
                shape = SaltTheme.shapes.medium,
                colors = ButtonColors(
                    containerColor = if (playHovered) palette.accent.copy(alpha = 0.88f) else palette.accent,
                    contentColor = Color.White,
                    disabledContainerColor = palette.accent.copy(alpha = 0.5f),
                    disabledContentColor = Color.White.copy(alpha = 0.6f)
                ),
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 5.dp),
                interactionSource = playInteraction
            ) {
                PlayTriangleIcon(color = Color.White, size = 10.dp)
                Spacer(Modifier.width(5.dp))
                Text(
                    text = "立即播放",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.fontFamily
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
            LazyColumn(
                state = remember(messageId) { LazyListState() },
                contentPadding = PaddingValues(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .heightIn(max = ChatTrackListMaxHeight)
                    .clip(SaltTheme.shapes.large)
                    .background(palette.cardBg)
                    .border(1.dp, palette.borderSubtle, SaltTheme.shapes.large),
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
                            .clip(SaltTheme.shapes.medium)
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
                            Text(
                                text = "${idx + 1}",
                                color = palette.textMuted,
                                fontSize = 12.sp,
                                fontFamily = palette.fontFamily,
                                modifier = Modifier.width(20.dp)
                            )
                            Text(
                                text = track.title.ifBlank { "未知标题" },
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (rowHovered) FontWeight.Medium else FontWeight.Normal,
                                fontFamily = palette.fontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (track.artist.isNotBlank()) {
                                Text(
                                    text = "· ${track.artist}",
                                    color = palette.textSecondary,
                                    fontSize = 12.sp,
                                    fontFamily = palette.fontFamily,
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
                                Text(
                                    text = "下一首",
                                    color = if (nextHovered) palette.accentText else palette.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = palette.fontFamily,
                                    modifier = Modifier
                                        .clip(SaltTheme.shapes.small)
                                        .background(if (nextHovered) palette.subtleBg else Color.Transparent)
                                        .hoverable(interactionSource = nextInteraction)
                                        .clickable { onPlayTrackNext(track) }
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .size(20.dp)
                                        .clip(SaltTheme.shapes.small)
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
}

@Composable
private fun PlaylistSubActionChip(
    text: String,
    palette: SpwPalette,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    BasicButton(
        onClick = onClick,
        modifier = Modifier.hoverable(interactionSource = interaction),
        size = ControlSize.Small,
        shape = SaltTheme.shapes.medium,
        colors = ButtonColors(
            containerColor = if (hovered) palette.hoverBg else palette.cardBg,
            contentColor = if (hovered) palette.textPrimary else palette.textSecondary,
            disabledContainerColor = palette.cardBg,
            disabledContentColor = palette.textMuted
        ),
        border = BorderStroke(1.dp, palette.borderSubtle),
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
        interactionSource = interaction
    ) {
        Text(
            text = text,
            color = if (hovered) palette.textPrimary else palette.textSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            fontFamily = palette.fontFamily
        )
    }
}
