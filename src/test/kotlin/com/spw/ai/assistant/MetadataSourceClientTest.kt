package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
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
        assertEquals("2", first.getJSONObject("fields").getString("track_number"))
        assertEquals("1", first.getJSONObject("fields").getString("disc_number"))
        val writableKeys = MetadataField.entries.map { it.key }.toSet()
        assertTrue(first.getJSONObject("fields").keySet().all { it in writableKeys })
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
        val library = testLibrary({ true }, { listOf(item) }).apply { ensureLoaded() }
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

    @Test
    fun `catalog requests encode punctuation and unicode without changing the query`() {
        val expected = "夜曲 & Song AC/DC + Guest"
        val queryEntry = TrackEntry(1, item.copy(title = "夜曲 & Song", artist = "AC/DC + Guest"))
        val seen = mutableListOf<String>()
        val client = MetadataSourceClient { url, form, headers ->
            val encoded = if (form == null) java.net.URI(url).rawQuery else form
            val values = encoded.split('&').associate { part ->
                val pair = part.split('=', limit = 2)
                java.net.URLDecoder.decode(pair[0], Charsets.UTF_8) to java.net.URLDecoder.decode(pair[1], Charsets.UTF_8)
            }
            seen.add(values[if (form == null) "term" else "s"]!!)
            if (form == null) {
                assertEquals("song", values["entity"])
                JSONObject().put("results", JSONArray())
            } else {
                assertEquals("https://music.163.com/api/cloudsearch/pc", url)
                assertEquals("https://music.163.com/", headers["Referer"])
                JSONObject("""{"code":200,"result":{"songCount":0}}""")
            }
        }
        val result = client.search(queryEntry, args(), genres) {}
        assertTrue(result.ok)
        assertEquals(listOf(expected, expected), seen)
        assertEquals(0, JSONObject(result.message).getJSONArray("candidates").length())
    }

    @Test
    fun `legacy netease fields and http cover use explicit metadata only`() {
        val client = MetadataSourceClient { _, _, _ ->
            JSONObject("""{"code":200,"result":{"songs":[{"id":8,"name":"Song","artists":[{"name":"Artist"}],"album":{"name":"Album","picUrl":"http://p1.music.126.net/a.jpg"},"duration":180000}]}}""")
        }
        val body = JSONObject(client.search(entry, args().put("sources", JSONArray().put("netease")), genres) {}.message)
        val candidate = body.getJSONArray("candidates").getJSONObject(0)
        assertEquals("https://p1.music.126.net/a.jpg", candidate.getString("artwork_url"))
        assertEquals("Artist", candidate.getJSONObject("fields").getString("artist"))
        assertFalse(candidate.getJSONObject("fields").has("year"))
        assertFalse(candidate.getBoolean("needs_review"))
    }

    @Test
    fun `candidate limit spans sources and a failed source does not hide successful empty results`() {
        val client = MetadataSourceClient { _, form, _ ->
            if (form == null) JSONObject().put("results", JSONArray((1..10).map { id -> JSONObject(itunes).put("trackId", id) }))
            else JSONObject("""{"code":200,"result":{"songs":[]}}""")
        }
        assertEquals(3, JSONObject(client.search(entry, args().put("limit", 3), genres) {}.message).getJSONArray("candidates").length())
        val partial = MetadataSourceClient { _, form, _ ->
            if (form == null) JSONObject().put("results", JSONArray()) else throw IOException("private response")
        }.search(entry, args(), genres) {}
        assertTrue(partial.ok)
        assertEquals(0, JSONObject(partial.message).getJSONArray("candidates").length())
        assertTrue(JSONObject(partial.message).getJSONObject("source_errors").has("netease"))
    }

    @Test
    fun `catalog cancellation and programming errors propagate without becoming empty results`() {
        val client = MetadataSourceClient { _, _, _ -> throw IllegalStateException("fixture defect") }
        kotlin.test.assertFailsWith<IllegalStateException> { client.search(entry, args(), genres) {} }
        Thread.currentThread().interrupt()
        try {
            kotlin.test.assertFailsWith<InterruptedException> { client.search(entry, args(), genres) {} }
        } finally { Thread.interrupted() }
    }

    @Test
    fun `catalog http transport sends utf8 form and rejects redirect oversized and malformed replies`() {
        fun exchange(responseHeaders: String, response: String, run: (String) -> Unit): String =
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 5000
                val received = CompletableFuture.supplyAsync {
                    server.accept().use { socket ->
                        socket.soTimeout = 5000
                        val input = socket.getInputStream()
                        val headers = ByteArrayOutputStream()
                        while (!headers.toString(Charsets.US_ASCII).endsWith("\r\n\r\n")) {
                            val value = input.read()
                            check(value >= 0)
                            headers.write(value)
                        }
                        val head = headers.toString(Charsets.US_ASCII)
                        val size = Regex("(?i)Content-Length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                        val body = input.readNBytes(size).toString(Charsets.UTF_8)
                        socket.getOutputStream().apply {
                            write((responseHeaders + "Connection: close\r\n\r\n" + response).toByteArray(Charsets.UTF_8))
                            flush()
                        }
                        head + body
                    }
                }
                run("http://127.0.0.1:${server.localPort}/catalog")
                received.get(5, TimeUnit.SECONDS)
            }
        val posted = exchange("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n", "{}") { url ->
            assertEquals(0, fetchMusicCatalog(url, "s=%E5%A4%9C%E6%9B%B2", mapOf("Referer" to "https://music.163.com/")).length())
        }
        assertTrue(posted.startsWith("POST /catalog HTTP/1.1"))
        assertTrue(posted.endsWith("s=%E5%A4%9C%E6%9B%B2"))
        exchange("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:1/never\r\nContent-Length: 0\r\n", "") { url ->
            kotlin.test.assertFailsWith<IOException> { fetchMusicCatalog(url, null, emptyMap()) }
        }
        exchange("HTTP/1.1 200 OK\r\nContent-Length: 2097153\r\n", "") { url ->
            kotlin.test.assertFailsWith<IOException> { fetchMusicCatalog(url, null, emptyMap()) }
        }
        exchange("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n", "xx") { url ->
            kotlin.test.assertFailsWith<org.json.JSONException> { fetchMusicCatalog(url, null, emptyMap()) }
        }
        exchange("HTTP/1.1 200 OK\r\nContent-Length: 20\r\n", "{}") { url ->
            kotlin.test.assertFailsWith<IOException> { fetchMusicCatalog(url, null, emptyMap()) }
        }
    }
}
