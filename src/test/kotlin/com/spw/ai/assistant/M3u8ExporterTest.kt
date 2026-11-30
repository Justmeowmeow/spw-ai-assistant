package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class M3u8ExporterTest {

    private fun entry(index: Int, title: String, artist: String, path: String, duration: Long): TrackEntry =
        TrackEntry(
            index = index,
            item = MediaItem(
                title = title,
                artist = artist,
                album = "",
                albumArtist = artist,
                path = path,
                id = "$index",
                year = 2020,
                genre = "Pop",
                number = 1,
                duration = duration,
                isFavorite = false,
                readable = true
            )
        )

    @Test
    fun `export writes valid UTF-8 EXTM3U and sanitizes illegal filename chars`() {
        val tempDir = Files.createTempDirectory("spw-m3u8-test")
        try {
            val tracks = listOf(
                entry(1, "夜曲", "周杰伦", "D:\\Music\\夜曲.flac", 226_000L),
                entry(2, "NoArtist", "", "D:\\Music\\noartist.mp3", 0L)
            )
            val file = M3u8Exporter.export("深夜:放松/歌单*?", tracks, tempDir)
            assertTrue(Files.exists(file))
            assertTrue(file.fileName.toString().endsWith(".m3u8"))
            assertTrue(!file.fileName.toString().contains(":"))
            assertTrue(!file.fileName.toString().contains("*"))

            val lines = Files.readAllLines(file, StandardCharsets.UTF_8)
            assertEquals("#EXTM3U", lines[0])
            assertTrue(lines[1].startsWith("#PLAYLIST:"))
            assertEquals("#EXTINF:226,周杰伦 - 夜曲", lines[2])
            assertEquals("D:\\Music\\夜曲.flac", lines[3])
            assertEquals("#EXTINF:-1,NoArtist", lines[4])
            assertEquals("D:\\Music\\noartist.mp3", lines[5])

            // Second export in same second should not overwrite first
            val second = M3u8Exporter.export("深夜:放松/歌单*?", tracks, tempDir)
            assertNotEquals(file, second)
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `export rejects empty track list`() {
        val tempDir = Files.createTempDirectory("spw-m3u8-empty")
        try {
            assertFailsWith<IllegalArgumentException> {
                M3u8Exporter.export("Empty", emptyList(), tempDir)
            }
        } finally {
            tempDir.toFile().deleteRecursively()
        }
    }
}
