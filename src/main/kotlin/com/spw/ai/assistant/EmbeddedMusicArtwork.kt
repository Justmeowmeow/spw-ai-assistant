package com.spw.ai.assistant

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.util.concurrent.CompletionStage
import java.util.concurrent.TimeUnit
import kotlin.random.Random

internal data class MusicArtwork(val image: ImageBitmap, val tint: Color?)

/** 页面内共享缩略图，封面仍由宿主按权限和曲目 ID 解析。 */
internal class MusicArtworkLoader(
    private val coverProvider: (String) -> CompletionStage<ByteArray?> = { WorkshopApi.library.getCoverById(it) }
) {
    private val mutex = Mutex()
    private val cache = object : LinkedHashMap<String, MusicArtwork?>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MusicArtwork?>) = size > 32
    }

    suspend fun load(trackId: String): MusicArtwork? = withContext(Dispatchers.IO) {
        if (trackId.isBlank()) return@withContext null
        // 同一张封面不重复请求；解码也串行，避免多张大图同时争抢内存。
        mutex.withLock {
            if (cache.containsKey(trackId)) return@withLock cache[trackId]
            try {
                val bytes = coverProvider(trackId).toCompletableFuture().get(8, TimeUnit.SECONDS)
                val artwork = bytes?.takeIf { it.isNotEmpty() }?.let(::decodeMusicArtwork)
                cache[trackId] = artwork
                artwork
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                AuraLog.warnOnce("music-artwork-load", "读取音乐封面失败，使用占位图（${error.javaClass.simpleName}）")
                null
            }
        }
    }
}

internal fun decodeMusicArtwork(bytes: ByteArray): MusicArtwork {
    SkiaImage.makeFromEncoded(bytes).use { source ->
        Surface.makeRasterN32Premul(192, 192).use { surface ->
            val edge = minOf(source.width, source.height).toFloat()
            val left = (source.width - edge) / 2f
            val top = (source.height - edge) / 2f
            surface.canvas.drawImageRect(source, Rect.makeXYWH(left, top, edge, edge), Rect.makeWH(192f, 192f))
            // ImageBitmap 持有快照；不能随 surface 一起 close 此快照。
            val bitmap = surface.makeImageSnapshot().toComposeImageBitmap()
            val pixels = bitmap.toPixelMap()
            val samples = buildList {
                for (y in 6 until 192 step 12) for (x in 6 until 192 step 12) add(pixels[x, y])
            }
            return MusicArtwork(bitmap, artworkTint(samples))
        }
    }
}

internal fun artworkTint(samples: List<Color>): Color? {
    val groups = samples.filter { it.alpha > 0.5f }.groupBy {
        ((it.red * 7).toInt() shl 6) or ((it.green * 7).toInt() shl 3) or (it.blue * 7).toInt()
    }
    val dominant = groups.values.maxByOrNull { colors ->
        colors.sumOf { color ->
            (0.1f + maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)).toDouble()
        }
    } ?: return null
    return Color(
        dominant.map { it.red }.average().toFloat(),
        dominant.map { it.green }.average().toFloat(),
        dominant.map { it.blue }.average().toFloat()
    )
}

internal fun artworkTrackIds(tracks: List<SavedPlaylistTrack>): List<String> = tracks
    .filter { it.id.isNotBlank() }
    .distinctBy {
        if (it.album.isBlank()) it.id else listOf(it.album.lowercase(), it.albumArtist.ifBlank { it.artist }.lowercase())
    }
    .map { it.id }
    // 用候选身份作种子，滚出视口后重新挂载也不会换图。
    .let { ids -> ids.shuffled(Random(ids.hashCode())).take(8) }

@Composable
internal fun rememberMusicArtwork(tracks: List<SavedPlaylistTrack>, loader: MusicArtworkLoader?): MusicArtwork? {
    val ids = remember(tracks) { artworkTrackIds(tracks) }
    var artwork by remember(ids, loader) { mutableStateOf<MusicArtwork?>(null) }
    LaunchedEffect(ids, loader) {
        if (loader != null) {
            for (id in ids) {
                val loaded = loader.load(id) ?: continue
                artwork = loaded
                break
            }
        }
    }
    return artwork
}

@Composable
internal fun MusicCover(artwork: MusicArtwork?, palette: SpwPalette, size: Dp, description: String) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(palette.subtleBg),
        contentAlignment = Alignment.Center
    ) {
        if (artwork == null) {
            WhiteMusicNoteGlyph(size = size * 0.42f, color = palette.textMuted)
        } else {
            Image(artwork.image, description, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
