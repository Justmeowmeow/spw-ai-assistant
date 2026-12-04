package com.spw.ai.assistant

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MusicArtworkTest {
    private fun png(width: Int = 30, height: Int = 10): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until height) for (x in 0 until width) {
            image.setRGB(x, y, if (x in width / 3 until width * 2 / 3) 0xFFC05030.toInt() else 0xFF102060.toInt())
        }
        return ByteArrayOutputStream().use { output -> ImageIO.write(image, "png", output); output.toByteArray() }
    }

    @Test
    fun `artwork samples different albums with a stable selection and limited requests`() {
        fun track(id: String, album: String, artist: String = "artist") = SavedPlaylistTrack(id, id, artist, album, artist, "preview")
        assertEquals(setOf("1", "3", "4", "5"), artworkTrackIds(listOf(
            track("1", "Album"), track("2", "album"), track("3", "Album", "other artist"),
            track("4", ""), track("5", ""), track("", "unknown")
        )).toSet())
        val tracks = (1..20).map { track("$it", "album $it") }
        val ids = artworkTrackIds(tracks)
        assertEquals(8, ids.size)
        assertEquals(8, ids.toSet().size)
        assertEquals(ids, artworkTrackIds(tracks.map { it.copy() }))
        assertTrue(ids.any { it.toInt() > 8 }, "应从全部专辑抽选，而不只取前八张")
        assertEquals(listOf("1"), artworkTrackIds(listOf(track("1", "Album"))))
        assertTrue(artworkTrackIds(emptyList()).isEmpty())
    }

    @Test
    fun `image is cropped from the center and cached only as a small thumbnail`() {
        val art = decodeMusicArtwork(png())
        assertEquals(192, art.image.width)
        assertEquals(192, art.image.height)
        val pixel = art.image.toPixelMap()[0, 0]
        assertTrue(pixel.red > 0.7f && pixel.blue < 0.3f)
        assertNotNull(art.tint)
        assertTrue(art.tint.red > 0.7f && art.tint.blue < 0.3f)
        assertNull(artworkTint(listOf(Color.Transparent)))
        val tint = artworkTint(List(20) { Color.White } + List(10) { Color.Red })!!
        assertTrue(tint.red > 0.9f && tint.green < 0.1f, "背景白色不应淹没封面的有色主体")
    }

    @Test
    fun `concurrent requests share one host read and missing artwork is remembered`() = runBlocking {
        val pending = CompletableFuture<ByteArray?>()
        val entered = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        val loader = MusicArtworkLoader { id ->
            assertFalse(Thread.currentThread().name == "Test worker")
            reads.incrementAndGet()
            if (id == "missing") CompletableFuture.completedFuture(null) else pending.also { entered.complete(Unit) }
        }
        val first = async { loader.load("one") }
        entered.await()
        val second = async { loader.load("one") }
        pending.complete(png())
        assertSame(first.await(), second.await())
        assertEquals(1, reads.get())
        assertNull(loader.load("missing"))
        assertNull(loader.load("missing"))
        assertEquals(2, reads.get())
        assertNull(loader.load(""))
        assertEquals(2, reads.get())
    }

    @Test
    fun `cache evicts old entries and a damaged cover does not prevent later artwork`() = runBlocking {
        val bytes = png()
        val reads = AtomicInteger()
        val loader = MusicArtworkLoader { id ->
            reads.incrementAndGet()
            CompletableFuture.completedFuture(if (id == "bad") byteArrayOf(1, 2, 3) else bytes)
        }
        assertNull(loader.load("bad"))
        assertNotNull(loader.load("0"))
        for (id in 1..32) assertNotNull(loader.load("$id"))
        assertEquals(34, reads.get())
        assertNotNull(loader.load("0"))
        assertEquals(35, reads.get())
    }

    @Test
    fun `cancelling a waiting artwork request does not reach the host`() = runBlocking {
        val pending = CompletableFuture<ByteArray?>()
        val entered = CompletableDeferred<Unit>()
        val reads = AtomicInteger()
        val loader = MusicArtworkLoader {
            reads.incrementAndGet()
            pending.also { entered.complete(Unit) }
        }
        val first = async { loader.load("one") }
        entered.await()
        val cancelled = async { loader.load("two") }
        cancelled.cancel()
        pending.complete(png())
        first.await()
        cancelled.join()
        assertEquals(1, reads.get())
    }
}
