package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import kotlinx.coroutines.delay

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
            Text(
                text = track?.title?.ifBlank { "未知标题" } ?: "今天想听点什么？",
                color = palette.textPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.fontFamily
            )
            Spacer(Modifier.height(6.dp))
            val subtitle = if (track != null) {
                listOf(track.artist.ifBlank { "未知歌手" }, track.album).filter { it.isNotBlank() }.joinToString(" · ")
            } else if (hasPermission && trackCount > 0) {
                "Aura 已连接本地曲库（$trackCount 首），可直接聊音乐或智能生成临时歌单开播"
            } else {
                "Aura 可结合本地曲库与当前播放歌曲，为你分析品味或智能生成临时歌单开播"
            }
            Text(
                text = subtitle,
                color = palette.textSecondary,
                fontSize = 13.sp,
                fontFamily = palette.fontFamily,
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

@OptIn(UnstableSaltUiApi::class)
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
    Card(
        modifier = modifier
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick),
        shape = SaltTheme.shapes.large,
        color = if (hovered) palette.hoverBg else palette.subtleBg,
        border = BorderStroke(1.dp, if (hovered) palette.accentBorder else palette.borderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SparkleIcon(color = palette.accent, size = 13.dp)
                Text(
                    text = title,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.fontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = subtitle,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                fontFamily = palette.fontFamily,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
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
        Text(
            text = statusText.ifBlank { "Aura 正在思考..." },
            color = palette.textSecondary,
            fontSize = 13.sp,
            fontFamily = palette.fontFamily
        )
    }
}
