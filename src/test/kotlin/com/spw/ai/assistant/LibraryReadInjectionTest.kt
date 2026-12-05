package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import java.util.concurrent.CompletionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LibraryReadInjectionTest {
    @Test
    fun `constructing the real adapter does not access the host`() {
        val service = createSpwLibraryService()
        assertEquals(0, service.getCachedCount())
    }

    @Test
    fun `frozen numbering retains live injected reads after root refresh`() {
        val a = track("a")
        val b = track("b")
        var tracks = listOf(a, b)
        var current = a
        var playing = false
        var position = 1500L
        var lyrics = listOf(line("旧歌词"))
        var loads = 0
        val reads = mutableListOf<String>()
        val behavior = HostTrackBehavior("", " c:\\music\\A.FLAC ", 7, 1000, 2000, 3000, false)
        val service = LibraryService(
            permissionChecker = { reads += "permission"; true },
            tracksLoader = { reads += "tracks"; loads++; tracks },
            currentMediaProvider = { reads += "current"; current },
            isPlayingProvider = { reads += "playing"; playing },
            queueSnapshotProvider = { reads += "queue"; HostQueueSnapshot("Circle", "列表循环", 0,
                listOf(SavedPlaylistTrack.fromMediaItem(current.copy(id = "", path = current.path.uppercase())))) },
            behaviorSnapshotProvider = { reads += "behavior"; HostBehaviorSnapshot(emptyMap(),
                mapOf(PathRules.normalizePathKey(behavior.path) to behavior), true) },
            lyricsProvider = { reads += "lyrics"; lyrics },
            lyricsPositionProvider = { reads += "position"; position }
        )
        assertTrue(reads.isEmpty())
        service.ensureLoaded()
        val frozen = service.forSnapshot(service.snapshot())
        tracks = listOf(b, a)
        service.ensureLoaded(forceRefresh = true)
        assertEquals(listOf("b", "a"), service.snapshot().tracks.map { it.item.id })
        assertEquals(listOf("a", "b"), frozen.ensureLoaded(forceRefresh = true).map { it.item.id })
        assertEquals(2, loads)
        current = b
        playing = true
        lyrics = listOf(line("实时歌词"))
        assertEquals("b", frozen.currentTrackForDisplay()?.id)
        val summary = frozen.getCurrentPlayingSummary()
        assertTrue(summary.contains("正在播放") && summary.contains("曲库编号：#2") && summary.contains("实时歌词"))
        assertTrue(frozen.getPlaybackQueueSummary().contains("#2 b"))
        assertTrue(frozen.getListeningBehaviorSummary("most_played").contains("#1 a"))
        val lyric = frozen.getLyricsSummary("current", 1, 10, null, null, 0, true).getOrThrow()
        assertTrue(lyric.contains("▶ #1") && lyric.contains("实时歌词"))
        position = 4000L
        assertTrue(frozen.getLyricsSummary("current", 1, 10, null, null, 0, true).getOrThrow().contains("间奏"))
        assertEquals(setOf("permission", "tracks", "current", "playing", "queue", "behavior", "lyrics", "position"), reads.toSet())
    }

    @Test
    fun `permission denial blocks injected reads and refresh failure preserves cached snapshot`() {
        var allowed = false
        var fail = false
        var loads = 0
        var playbackReads = 0
        val service = testLibrary(
            { allowed }, { loads++; if (fail) error("fixture"); listOf(track("a")) },
            currentMediaProvider = { playbackReads++; track("a") }
        )
        assertFailsWith<IllegalStateException> { service.ensureLoaded() }
        assertTrue(service.getCurrentPlayingSummary().contains("未授予"))
        assertEquals(null, service.currentTrackForDisplay())
        assertTrue(service.getLyricsSummary("all", 1, 10, null, null, 0, false).isFailure)
        assertEquals(0, loads)
        assertEquals(0, playbackReads)
        allowed = true
        service.ensureLoaded()
        val original = service.snapshot()
        fail = true
        assertFailsWith<IllegalStateException> { service.ensureLoaded(forceRefresh = true) }
        assertSame(original, service.snapshot())
        assertEquals(listOf("a"), service.ensureLoaded().map { it.item.id })
        assertEquals(2, loads)
    }

    @Test
    fun `injected permission exception and interruption retain original error behavior`() {
        val denial = PluginPermissionDeniedException("fixture", PluginPermission.LIBRARY_READ)
        val denied = testLibrary({ true }, { throw CompletionException(denial) })
        val failure = assertFailsWith<IllegalStateException> { denied.ensureLoaded() }
        assertSame(denial, failure.cause)
        assertTrue(failure.message.orEmpty().contains("权限被拒绝"))
        assertFalse(Thread.currentThread().isInterrupted)
        try {
            val interrupted = testLibrary({ true }, { throw InterruptedException("fixture") })
            assertFailsWith<IllegalStateException> { interrupted.ensureLoaded() }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    private fun track(id: String) = MediaItem(id, "fixture", "", "", "C:/Music/$id.flac", id, 2020, "", 1, 5000, false, true)
    private fun line(text: String) = LyricsLine(1000, 3000, emptyList(), text, null)
}
