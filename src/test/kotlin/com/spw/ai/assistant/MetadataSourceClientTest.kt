package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetadataSourceClientTest {
    private val genres = listOf(HostMetadataGenre("J-Pop", listOf("J-Pop", "JPop")), HostMetadataGenre("Pop", listOf("Pop")))
    private val item = MediaItem("Song", "Artist", "Album", "", "C:/fixture/song.flac", "fixture", 2000, "", 1, 180000, false, true)
    private val entry = TrackEntry(1, item)
    private fun args() = JSONObject().put("track_indices", JSONArray().put(1))
    private val itunes = """{"trackId":123,"trackName":"Song","artistName":"Artist","collectionName":"Album","trackTimeMillis":180250,"releaseDate":"08/03/2004 12:00:00","primaryGenreName":"JPop","trackNumber":2,"trackCount":10,"discNumber":1} """

    @Test
    fun `candidate provenance native genres and match evidence survive without inventing album artist`() {
        val requests = mutableListOf<String>()
        val client = MetadataSourceClient { url, form, _ ->
            requests += url
            if (form == null) JSONObject().put("results", JSONArray().put(JSONObject(itunes).put("artworkUrl100", "https://is1-ssl.mzstatic.com/image/100x100bb.jpg")).put(JSONObject(itunes).put("trackId", 124).put("trackName", "Song (Live)")))
            else JSONObject("""{"code":200,"result":{"songs":[{"id":456,"name":"Song","ar":[{"name":"Artist"},{"name":"Guest"}],"al":{"name":"Other album","picUrl":"https://p1.music.126.net/image.jpg"},"dt":190000}]}}""")
        }
        val result = client.search(entry, args(), genres) {}
        assertTrue(result.ok)
        assertEquals(2, requests.size)
        val candidates = JSONObject(result.message).getJSONArray("candidates")
        val first = candidates.getJSONObject(0)
        assertEquals("itunes", first.getString("source"))
        assertEquals("123", first.getString("source_id"))
        assertEquals("https://is1-ssl.mzstatic.com/image/1000x1000bb.jpg", first.getString("artwork_url"))
        assertEquals(250, first.getJSONObject("match").getInt("duration_difference_ms"))
        assertFalse(first.getBoolean("needs_review"))
        assertEquals("J-Pop", first.getJSONObject("fields").getString("genre"))
        assertEquals("2004", first.getJSONObject("fields").getString("year"))
        assertEquals("10", first.getJSONObject("fields").getString("track_total"))
        assertFalse(first.getJSONObject("fields").has("album_artist"))
        val netease = (0 until candidates.length()).map { candidates.getJSONObject(it) }.single { it.getString("source") == "netease" }
        assertEquals("Artist/Guest", netease.getJSONObject("fields").getString("artist"))
        assertEquals("https://p1.music.126.net/image.jpg", netease.getString("artwork_url"))
        assertTrue(netease.getBoolean("needs_review"))
        assertFalse(netease.getJSONObject("fields").has("year"))
        assertTrue((0 until candidates.length()).map { candidates.getJSONObject(it) }.single {
            it.getJSONObject("fields").getString("title").contains("Live") }.getBoolean("needs_review"))
    }

    @Test
    fun `partial source failure is visible and foreign genre is not turned into a writable native value`() {
        val client = MetadataSourceClient { _, form, _ ->
            if (form != null) throw IOException("private fixture body must not be exposed")
            JSONObject().put("results", JSONArray().put(JSONObject(itunes).put("primaryGenreName", "Some made-up style")))
        }
        val result = client.search(entry, args(), genres) {}
        assertTrue(result.ok)
        val body = JSONObject(result.message)
        assertTrue(body.getJSONObject("source_errors").has("netease"))
        assertFalse(result.message.contains("private fixture"))
        val candidate = body.getJSONArray("candidates").getJSONObject(0)
        assertEquals("Some made-up style", candidate.getString("source_genre"))
        assertFalse(candidate.getJSONObject("fields").has("genre"))
    }

    @Test
    fun `selected sources only are queried and malformed responses are errors rather than empty success`() {
        var calls = 0
        val client = MetadataSourceClient { _, form, _ -> calls++; assertEquals(null, form); JSONObject() }
        val result = client.search(entry, args().put("sources", JSONArray().put("itunes")), genres) {}
        assertFalse(result.ok)
        assertEquals(1, calls)
        assertTrue(JSONObject(result.message).getJSONObject("source_errors").has("itunes"))
        assertEquals(2004, client.parseYear("2004-08-03T00:00:00Z"))
        assertEquals(0, client.parseYear("unknown"))
    }

    @Test
    fun `registry and scheduled calls share the injected source without writes or a model`() {
        val fixture = TimerFixture()
        val library = LibraryService({ true }, { listOf(item) }).apply { ensureLoaded() }
        var calls = 0
        val client = MetadataSourceClient { _, _, _ -> calls++; JSONObject().put("results", JSONArray().put(JSONObject(itunes))) }
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun readMetadataGenres() = Result.success(genres)
        }
        val registry = AuraToolRegistry(library, host, fixture.actions, fixture.timer, client)
        try {
            val arguments = args().put("sources", JSONArray().put("itunes"))
            val immediate = registry.forSnapshot(library.snapshot()).executeDirect("search_metadata_candidates", arguments)
            assertTrue(immediate.ok)
            assertFalse(immediate.requiresConfirmation)
            val scheduled = registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 1)
                .put("tool_name", "search_metadata_candidates").put("arguments", arguments))
            assertTrue(scheduled.ok, scheduled.message)
            assertEquals(1, calls)
            fixture.fire(0)
            assertEquals(2, calls)
            assertFalse(registry.executeDirect("search_metadata_candidates", arguments.put("track_indices", JSONArray().put(1).put(1))).ok)
            assertFalse(registry.executeDirect("search_metadata_candidates", args().put("sources", JSONArray().put("unknown"))).ok)
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 1)
                .put("tool_name", "search_metadata_candidates").put("arguments", args().put("sources", JSONArray().put("unknown")))).ok)
            assertEquals(1, fixture.scheduler.commands.size)
        } finally { registry.close(); fixture.close() }
    }
}
