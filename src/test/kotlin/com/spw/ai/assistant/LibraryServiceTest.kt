package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LibraryServiceTest {
    @Test
    fun `exact album query excludes similarly named albums and sorts known track numbers first`() {
        val service = LibraryService({ true }, { listOf(
            track("第二首", "歌手", album = " Album ").copy(number = 2),
            track("重制曲目", "歌手", album = "Album Remastered").copy(number = 1),
            track("第一首", "歌手", album = "album").copy(number = 1),
            track("未知曲序", "歌手", album = "Album").copy(number = 0),
            track("其他歌手", "别人", album = "Album").copy(number = 1)
        ) })
        val result = service.searchTracks(album = " ALBUM ", artist = "歌手")
        assertEquals(listOf("#3", "#1", "#4"), result.lines().filter { it.startsWith("#") }.map { it.substringBefore(' ') })
        assertTrue(result.contains("音轨:1"))
        assertTrue(!result.contains("重制曲目") && !result.contains("其他歌手"))
        assertTrue(service.searchTracks(album = "不存在").contains("未检索到"))
    }


    @Test
    fun `welcome metadata follows current selection without loading library and respects permission`() {
        var permitted = true
        var current: MediaItem? = track("第一首", "歌手")
        val service = LibraryService(
            permissionChecker = { permitted }, tracksLoader = { error("欢迎页不应重新扫描曲库") },
            currentMediaProvider = { current }
        )
        assertEquals("第一首", service.currentTrackForDisplay()?.title)
        current = track("第二首", "另一位歌手")
        assertEquals("第二首", service.currentTrackForDisplay()?.title)
        current = null
        assertEquals(null, service.currentTrackForDisplay())
        current = track("无授权", "歌手")
        permitted = false
        assertEquals(null, service.currentTrackForDisplay())
    }

    private fun track(
        title: String,
        artist: String,
        album: String = "",
        genre: String = "",
        year: Int = 0,
        duration: Long = 200_000L,
        isFavorite: Boolean = false,
        path: String = "D:/Music/$title.flac"
    ): MediaItem = MediaItem(
        title = title,
        artist = artist,
        album = album,
        albumArtist = artist,
        path = path,
        id = "$title-$artist",
        year = year,
        genre = genre,
        number = 1,
        duration = duration,
        isFavorite = isFavorite,
        readable = true
    )

    @Test
    fun `searchTracks ranks multi-keyword full matches first`() {
        val service = LibraryService(
            permissionChecker = { true },
            tracksLoader = {
                listOf(
                    track("稻香", "周杰伦", album = "魔杰座", genre = "Pop", year = 2008),
                    track("晴天", "林俊杰翻唱", album = "Live", genre = "Pop", year = 2015),
                    track("晴天", "周杰伦", album = "叶惠美", genre = "Pop", year = 2003, isFavorite = true),
                    track("七里香", "周杰伦", album = "七里香", genre = "Pop", year = 2004)
                )
            }
        )

        val result = service.searchTracks(query = "周杰伦 晴天", limit = 10)
        val lines = result.lines().filter { it.startsWith("#") }
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.first().contains("#3 晴天 - 周杰伦"), "Expected exact multi-token match first, got:\n$result")
    }

    @Test
    fun `ensureLoaded filters blank paths and resolves indices with deduplication`() {
        val service = LibraryService(
            permissionChecker = { true },
            tracksLoader = {
                listOf(
                    track("Valid 1", "A", path = "C:/a.mp3"),
                    track("Invalid", "B", path = "   "),
                    track("Valid 2", "C", path = "C:/c.mp3")
                )
            }
        )

        val loaded = service.ensureLoaded()
        assertEquals(2, loaded.size)
        assertEquals("Valid 1", loaded[0].item.title)
        assertEquals("Valid 2", loaded[1].item.title)

        val resolved = service.resolveIndices(listOf(2, 1, 2, 99, -1))
        assertEquals(listOf(2, 1), resolved.map { it.index })
    }

    @Test
    fun `buildLibrarySummary computes counts, top artists, genres, and decades`() {
        val service = LibraryService(
            permissionChecker = { true },
            tracksLoader = {
                listOf(
                    track("Song 1", "Artist A / Artist B", genre = "Rock", year = 2012, isFavorite = true),
                    track("Song 2", "Artist A", genre = "Rock", year = 2018, isFavorite = false),
                    track("Song 3", "Artist C", genre = "Jazz", year = 2022, isFavorite = true)
                )
            }
        )

        val summary = service.buildLibrarySummary()
        assertTrue(summary.contains("总曲目数：3 首"))
        assertTrue(summary.contains("收藏（喜欢）数：2 首"))
        assertTrue(summary.contains("Artist A(2)"))
        assertTrue(summary.contains("Rock(2)"))
        assertTrue(summary.contains("2010s(2)"))
    }

    @Test
    fun `ensureLoaded throws clear error when permission is missing`() {
        val service = LibraryService(
            permissionChecker = { false },
            tracksLoader = { emptyList() }
        )

        val ex = assertFailsWith<IllegalStateException> {
            service.ensureLoaded()
        }
        assertTrue(ex.message.orEmpty().contains("library-read"))
    }
}
