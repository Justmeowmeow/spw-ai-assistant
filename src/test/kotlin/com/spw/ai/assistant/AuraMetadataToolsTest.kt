package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AuraMetadataToolsTest {
    @Test
    fun `revised subset gets a new preview and revoked original cannot write`() {
        val f = Fixture()
        try {
            val original = f.registry.executeDirect("edit_track_metadata", JSONObject().put("edits", JSONArray()
                .put(change(1, JSONObject().put("year", "2025").put("title", "First")))
                .put(change(2, JSONObject().put("title", "Second"))))).pendingAction!!
            val revised = f.registry.reviseMetadataAction(original.id,
                listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "2024", MetadataField.TITLE to "Corrected"))))
            assertTrue(revised.ok)
            assertTrue(revised.requiresConfirmation)
            val next = revised.pendingAction!!
            assertTrue(next.id != original.id)
            assertEquals(listOf(1), next.metadataPreview.map { it.index })
            assertTrue(f.host.writes.isEmpty())
            assertEquals(PendingHostActionStatus.CANCELLED, f.registry.confirmAction(original.id).pendingAction!!.status)
            assertTrue(f.registry.confirmAction(next.id).ok)
            assertTrue(f.registry.confirmAction(next.id).ok)
            assertEquals(1, f.host.writes.size)
            assertEquals(mapOf(MetadataField.YEAR to "2024", MetadataField.TITLE to "Corrected"), f.host.writes.single().second)
        } finally { f.registry.close() }
    }

    @Test
    fun `revisions cannot expand targets add fields bypass validation or use stale capabilities`() {
        val f = Fixture()
        try {
            val original = f.registry.executeDirect("edit_track_metadata", edit(1, "year", "2025")).pendingAction!!
            val invalid = listOf(emptyList(), listOf(MetadataEdit(2, mapOf(MetadataField.YEAR to "2024"))),
                listOf(MetadataEdit(1, mapOf(MetadataField.ARTIST to "Other"))),
                listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "invalid"))),
                listOf(MetadataEdit(1, emptyMap())),
                listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "2024")), MetadataEdit(1, mapOf(MetadataField.YEAR to "2023"))))
            invalid.forEach { assertFalse(f.registry.reviseMetadataAction(original.id, it).ok) }
            assertEquals(PendingHostActionStatus.PENDING, f.registry.actionService.find(original.id)!!.status)
            f.host.version++
            assertFalse(f.registry.reviseMetadataAction(original.id, listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "2024")))).ok)
            f.registry.cancelAction(original.id)
            assertFalse(f.registry.reviseMetadataAction(original.id, listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "2024")))).ok)
            assertTrue(f.host.writes.isEmpty())
        } finally { f.registry.close() }
    }

    @Test
    fun `revised genre still uses native catalog and delayed edits keep their schedule`() {
        TimerFixture().use { timer ->
            val f = Fixture(timer = timer)
            try {
                val original = f.registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 60)
                    .put("tool_name", "edit_track_metadata").put("arguments", edit(1, "genre", "Jazz"))).pendingAction!!
                assertFalse(f.registry.reviseMetadataAction(original.id,
                    listOf(MetadataEdit(1, mapOf(MetadataField.GENRE to "Imaginary")))).ok)
                val next = f.registry.reviseMetadataAction(original.id,
                    listOf(MetadataEdit(1, mapOf(MetadataField.GENRE to "rock")))).pendingAction!!
                assertEquals("Rock", next.metadataPreview.single().changes.single().after)
                assertEquals("timer", next.toolName)
                assertTrue(timer.scheduler.commands.isEmpty())
                assertFalse(f.registry.confirmAction(original.id).ok)
                assertTrue(f.registry.confirmAction(next.id).ok)
                assertTrue(f.host.writes.isEmpty())
                timer.fire(0)
                assertEquals("Rock", f.host.writes.single().second[MetadataField.GENRE])
            } finally { f.registry.close() }
        }
    }

    @Test
    fun `native genre whitelist rejects invented names before reading files and preserves unrelated edits`() {
        val f = Fixture()
        try {
            val bad = f.registry.executeDirect("edit_track_metadata", edit(1, "genre", "国际流行"))
            assertFalse(bad.ok)
            assertTrue(bad.message.contains("get_metadata_genres"))
            assertEquals(0, f.host.reads)
            assertTrue(f.host.writes.isEmpty())
            val native = f.registry.executeDirect("get_metadata_genres", JSONObject())
            assertTrue(native.ok)
            assertTrue(native.message.contains("Jazz"))
            val preview = f.registry.executeDirect("edit_track_metadata", edit(1, "genre", "jazz / Soul"))
            assertTrue(preview.requiresConfirmation)
            assertEquals("Jazz/Soul", preview.pendingAction!!.metadataPreview.single().changes.single().after)
            assertTrue(f.registry.confirmAction(preview.pendingAction.id).ok)
            assertEquals("Jazz/Soul", f.host.writes.single().second[MetadataField.GENRE])
            assertTrue(f.registry.executeDirect("edit_track_metadata", edit(1, "genre", "")).requiresConfirmation)
            assertTrue(f.registry.executeDirect("edit_track_metadata", edit(1, "title", "Custom title")).requiresConfirmation)
        } finally { f.registry.close() }
    }

    @Test
    fun `native aliases normalize without language guessing and previews round trip as display data`() {
        val genres = listOf(HostMetadataGenre("J-Pop", listOf("J-Pop", "JPop")))
        assertEquals("J-Pop", AuraMetadataTools.normalizeGenre("JPop/J-Pop", genres))
        assertFailsWith<InvalidToolCall> { AuraMetadataTools.normalizeGenre("日语流行", genres) }
        val preview = listOf(MetadataTrackPreview(1, "歌曲", "Artist", "C:/fixture.flac",
            listOf(MetadataFieldChange(MetadataField.ARTIST, listOf("AC/DC", "Guest"), "Artist"))))
        assertEquals(preview, parseMetadataPreview(metadataPreviewJson(preview)))
        assertEquals("AC/DC、Guest", metadataDisplayValue(preview.single().changes.single().before))
        assertEquals("未填写", metadataDisplayValue(emptyList()))
    }
    @Test
    fun `scan refresh never turns a boxed failure or missing return into a successful count`() {
        assertEquals(1, SpwLibraryFolderBridge.scannedTrackCount(listOf("track")))
        assertEquals(1, SpwLibraryFolderBridge.scannedTrackCount(Result.success(listOf("track"))))
        assertEquals(0, SpwLibraryFolderBridge.scannedTrackCount(Result.success(emptyList<Any>())))
        assertFailsWith<IllegalArgumentException> { SpwLibraryFolderBridge.scannedTrackCount(Result.failure<Any>(IllegalArgumentException("fixture"))) }
        assertFailsWith<IllegalStateException> { SpwLibraryFolderBridge.scannedTrackCount(null) }
    }

    @Test
    fun `read reports real multivalued tags without changing the file`() {
        val f = Fixture()
        val result = f.registry.executeDirect("get_track_metadata", JSONObject().put("track_indices", JSONArray(listOf(1))))
        assertTrue(result.ok)
        assertTrue(result.message.contains("[\"AC/DC\",\"Guest\"]"))
        assertTrue(result.message.contains("title：[\"File title\"]"))
        assertTrue(f.host.writes.isEmpty())
        f.registry.close()
    }

    @Test
    fun `edit freezes each patch previews old and new and confirms original ID once`() {
        val f = Fixture()
        val args = edit(1, "title", "New title").put("edits", JSONArray()
            .put(change(1, JSONObject().put("title", "New title").put("comment", "")))
            .put(change(2, JSONObject().put("track_number", "2").put("artist", "AC/DC"))))
        val preview = f.registry.executeDirect("edit_track_metadata", args)
        assertTrue(preview.requiresConfirmation)
        assertTrue(preview.message.contains("File title"))
        assertTrue(preview.message.contains("New title"))
        assertTrue(preview.message.contains("清空"))
        assertTrue(preview.message.contains("#2"))
        assertTrue(f.host.writes.isEmpty())
        args.getJSONArray("edits").getJSONObject(0).getJSONObject("fields").put("title", "Tampered")
        val id = preview.pendingAction!!.id
        val completed = f.registry.confirmAction(id)
        assertTrue(completed.ok)
        assertEquals(preview.pendingAction.metadataPreview, completed.pendingAction!!.metadataPreview)
        assertEquals(listOf(1, 2), completed.metadataResult!!.tracks.map { it.index })
        assertTrue(completed.metadataResult.tracks.all { it.status == MetadataWriteStatus.VERIFIED })
        assertEquals(completed.metadataResult, completed.pendingAction.metadataResult)
        assertEquals("New title", f.host.writes[0].second[MetadataField.TITLE])
        assertEquals("", f.host.writes[0].second[MetadataField.COMMENT])
        assertEquals(setOf(MetadataField.TITLE, MetadataField.COMMENT), f.host.writes[0].second.keys)
        assertEquals("AC/DC", f.host.writes[1].second[MetadataField.ARTIST])
        assertEquals(listOf("C:/fixture/1.flac", "C:/fixture/2.flac"), f.host.refreshed.single())
        assertEquals(completed.metadataResult, f.registry.confirmAction(id).metadataResult)
        assertEquals(2, f.host.writes.size)
        f.registry.close()
    }

    @Test
    fun `invalid nested fields indices clearing and batch sizes never read or write files`() {
        val f = Fixture()
        val invalid = listOf(
            edit(1, "title", JSONObject.NULL), edit(1, "title", 123), edit(1, "year", "2025-01"),
            edit(1, "track_number", "1/12"), edit(1, "disc_total", "0"), edit(1, "cover", "https://fixture"),
            edit(1, "title", "   "), edit(1, "title", "bad\u0000value"), edit(1, "title", "a".repeat(513)),
            JSONObject().put("edits", JSONArray()), edit(0, "title", "X"), edit(3, "title", "X"),
            JSONObject().put("edits", JSONArray().put(change(1, JSONObject()))),
            JSONObject().put("edits", JSONArray().put(change(1, JSONObject().put("title", "X"))).put(change(1, JSONObject().put("year", "2025")))),
            JSONObject().put("edits", JSONArray((1..21).map { change(it, JSONObject().put("title", "X")) })),
            JSONObject().put("edits", JSONArray().put(change(1, JSONObject().put("title", "X")).put("unexpected", true))))
        invalid.forEach { args ->
            val result = f.registry.executeDirect("edit_track_metadata", args)
            assertFalse(result.ok, args.toString())
            assertFalse(result.requiresConfirmation)
        }
        assertEquals(0, f.host.reads)
        assertTrue(f.host.writes.isEmpty())
        f.registry.close()
    }

    @Test
    fun `a changed file invalidates the preview before any write`() {
        val f = Fixture()
        val preview = f.registry.executeDirect("edit_track_metadata", edit(1, "genre", "Jazz/Soul"))
        f.host.version++
        val result = f.registry.confirmAction(preview.pendingAction!!.id)
        assertFalse(result.ok)
        assertFalse(result.outcomeUnknown)
        assertEquals(PendingHostActionStatus.EXPIRED, result.pendingAction!!.status)
        assertTrue(f.host.writes.isEmpty())
        f.registry.close()
    }

    @Test
    fun `permission removal and missing library identity prevent file writes`() {
        val f = Fixture()
        val first = f.registry.executeDirect("edit_track_metadata", edit(1, "year", "2025"))
        f.allowed = false
        assertFalse(f.registry.confirmAction(first.pendingAction!!.id).ok)
        f.allowed = true
        val second = f.registry.executeDirect("edit_track_metadata", edit(1, "year", "2025"))
        f.items = f.items.drop(1)
        f.library.ensureLoaded(forceRefresh = true)
        assertFalse(f.registry.confirmAction(second.pendingAction!!.id).ok)
        assertTrue(f.host.writes.isEmpty())
        f.registry.close()
    }

    @Test
    fun `unknown commit stops subsequent files refreshes attempted files and never retries`() {
        val f = Fixture(3)
        f.host.failAt = 2
        val args = JSONObject().put("edits", JSONArray((1..3).map { change(it, JSONObject().put("genre", "Jazz")) }))
        val preview = f.registry.executeDirect("edit_track_metadata", args)
        val result = f.registry.confirmAction(preview.pendingAction!!.id)
        assertFalse(result.ok)
        assertTrue(result.outcomeUnknown)
        assertEquals(PendingHostActionStatus.UNKNOWN, result.pendingAction!!.status)
        assertEquals(listOf(MetadataWriteStatus.VERIFIED, MetadataWriteStatus.UNKNOWN, MetadataWriteStatus.NOT_EXECUTED),
            result.pendingAction.metadataResult!!.tracks.map { it.status })
        assertEquals(listOf(1, 2, 3), result.metadataResult!!.tracks.map { it.index })
        assertEquals(listOf("1", "2"), f.host.writes.map { it.first.track.id })
        assertEquals(listOf("C:/fixture/1.flac", "C:/fixture/2.flac"), f.host.refreshed.single())
        assertTrue(result.message.contains("#1 已写入"))
        assertTrue(result.message.contains("剩余文件未执行"))
        f.registry.confirmAction(preview.pendingAction!!.id)
        assertEquals(2, f.host.writes.size)
        f.registry.close()
    }

    @Test
    fun `refresh failure preserves successful write report without marking file result unknown`() {
        val f = Fixture()
        f.host.failRefresh = true
        val preview = f.registry.executeDirect("edit_track_metadata", edit(1, "album", "New album"))
        val result = f.registry.confirmAction(preview.pendingAction!!.id)
        assertFalse(result.ok)
        assertFalse(result.outcomeUnknown)
        assertEquals(1, f.host.writes.size)
        assertTrue(result.message.contains("#1 已写入"))
        assertTrue(result.message.contains("曲库刷新失败"))
        assertEquals(MetadataWriteStatus.VERIFIED, result.pendingAction!!.metadataResult!!.tracks.single().status)
        assertTrue(result.metadataResult!!.refreshMessage.contains("曲库刷新失败"))
        f.registry.close()
    }

    @Test
    fun `a rejected file keeps successful and unattempted songs distinct`() {
        val f = Fixture(3)
        f.host.rejectAt = 2
        try {
            val preview = f.registry.executeDirect("edit_track_metadata", JSONObject().put("edits",
                JSONArray((1..3).map { change(it, JSONObject().put("album", "New album")) })))
            val result = f.registry.confirmAction(preview.pendingAction!!.id)
            assertEquals(PendingHostActionStatus.FAILED, result.pendingAction!!.status)
            assertFalse(result.outcomeUnknown)
            val batch = result.metadataResult!!
            assertEquals(listOf(MetadataWriteStatus.VERIFIED, MetadataWriteStatus.FAILED, MetadataWriteStatus.NOT_EXECUTED),
                batch.tracks.map { it.status })
            assertEquals("文件变化，未写入", batch.tracks[1].message)
            assertEquals(batch, parseMetadataResult(metadataResultJson(batch)))
            assertEquals(batch, f.registry.confirmAction(preview.pendingAction.id).metadataResult)
            assertEquals(2, f.host.writes.size)
        } finally { f.registry.close() }
    }

    @Test
    fun `timer uses the same confirmation and original file values at due time`() {
        TimerFixture().use { timer ->
            val f = Fixture(timer = timer)
            val args = JSONObject().put("action", "start").put("seconds", 60)
                .put("tool_name", "edit_track_metadata").put("arguments", edit(1, "genre", "Jazz"))
            val preview = f.registry.executeDirect("timer", args)
            assertTrue(preview.requiresConfirmation)
            assertTrue(timer.scheduler.commands.isEmpty())
            val staged = f.registry.confirmAction(preview.pendingAction!!.id)
            assertTrue(staged.ok)
            assertTrue(f.host.writes.isEmpty())
            f.host.version++
            timer.fire(0)
            val status = f.registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", staged.id()))
            assertFalse(status.ok)
            assertTrue(f.host.writes.isEmpty())
            val second = f.registry.executeDirect("timer", args)
            val confirmed = f.registry.confirmAction(second.pendingAction!!.id)
            assertTrue(confirmed.ok)
            timer.fire(1)
            assertEquals("Jazz", f.host.writes.single().second[MetadataField.GENRE])
            assertTrue(f.registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", confirmed.id())).ok)
        }
    }

    @Test
    fun `batch refuses duplicate files and unsupported input fails without preparing a write`() {
        val f = Fixture()
        f.items = f.items.map { it.copy(path = "C:/fixture/same.flac") }
        f.library.ensureLoaded(forceRefresh = true)
        val result = f.registry.executeDirect("edit_track_metadata", JSONObject().put("edits", JSONArray()
            .put(change(1, JSONObject().put("title", "A"))).put(change(2, JSONObject().put("title", "B")))))
        assertFalse(result.ok)
        assertEquals(0, f.host.reads)
        val single = f.registry.executeDirect("edit_track_metadata", edit(1, "title", "One cue track"))
        assertFalse(single.ok)
        assertEquals(0, f.host.reads)
        assertTrue(SpwMetadataBridge.read(SavedPlaylistTrack("x", "x", "", "", "", "https://fixture/a.flac")).isFailure)
        assertTrue(SpwMetadataBridge.read(SavedPlaylistTrack("x", "x", "", "", "", "C:/fixture/a.cue")).isFailure)
        f.registry.close()
    }

    @Test
    fun `nebula field extraction prefers DATE and splits combined track and disc numbers`() {
        val extracted = SpwMetadataBridge.extractMetadataFields(
            mapOf(
                "title" to listOf("Song"),
                "ALBUM ARTIST" to listOf("VA"),
                "DATE" to listOf("2025"),
                "YEAR" to listOf("2020"),
                "TRACKNUMBER" to listOf("4/10"),
                "DISCNUMBER" to listOf("0/3"),
                "COMMENT" to listOf("note")
            )
        )
        assertEquals(listOf("Song"), extracted[MetadataField.TITLE])
        assertEquals(listOf("VA"), extracted[MetadataField.ALBUM_ARTIST])
        assertEquals(listOf("2025"), extracted[MetadataField.YEAR])
        assertEquals(listOf("4"), extracted[MetadataField.TRACK_NUMBER])
        assertEquals(listOf("10"), extracted[MetadataField.TRACK_TOTAL])
        assertEquals(emptyList(), extracted[MetadataField.DISC_NUMBER])
        assertEquals(listOf("3"), extracted[MetadataField.DISC_TOTAL])
        assertEquals(listOf("note"), extracted[MetadataField.COMMENT])

        val fallbackYear = SpwMetadataBridge.extractMetadataFields(mapOf("YEAR" to listOf("1999")))
        assertEquals(listOf("1999"), fallbackYear[MetadataField.YEAR])

        val separateTotal = SpwMetadataBridge.extractMetadataFields(
            mapOf("TRACKNUMBER" to listOf("2"), "TOTALTRACKS" to listOf("12"))
        )
        assertEquals(listOf("2"), separateTotal[MetadataField.TRACK_NUMBER])
        assertEquals(listOf("12"), separateTotal[MetadataField.TRACK_TOTAL])
    }

    @Test
    fun `nebula edit ops format track pairs by container and delete stale aliases`() {
        val mp3Track = SavedPlaylistTrack("1", "t", "a", "b", "aa", "C:/fixture/a.mp3")
        val mp3Raw = mapOf("YEAR" to listOf("2020"), "TRACKNUMBER" to listOf("4/10"), "COMMENT" to listOf("old"))
        val mp3Expected = HostTrackMetadata(mp3Track, SpwMetadataBridge.extractMetadataFields(mp3Raw), 10, "t", "k")
        val mp3Ops = SpwMetadataBridge.buildMetadataEditOps(
            mp3Track.path, mp3Raw, mp3Expected,
            mapOf(MetadataField.YEAR to "2024", MetadataField.TRACK_NUMBER to "5", MetadataField.COMMENT to "")
        )
        assertEquals(
            listOf(
                SpwMetadataBridge.EDIT_OP_SET_PROPERTY to ("DATE" to "2024"),
                SpwMetadataBridge.EDIT_OP_DELETE_PROPERTY to ("YEAR" to ""),
                SpwMetadataBridge.EDIT_OP_DELETE_PROPERTY to ("COMMENT" to ""),
                SpwMetadataBridge.EDIT_OP_SET_PROPERTY to ("TRACKNUMBER" to "5/10")
            ),
            mp3Ops.map { it.op to (String(it.arg0, Charsets.UTF_8) to String(it.arg1, Charsets.UTF_8)) }
        )

        val flacTrack = SavedPlaylistTrack("2", "t", "a", "b", "aa", "C:/fixture/a.flac")
        val flacRaw = mapOf("TRACKNUMBER" to listOf("4"), "TRACKTOTAL" to listOf("10"), "ALBUM ARTIST" to listOf("Old"))
        val flacExpected = HostTrackMetadata(flacTrack, SpwMetadataBridge.extractMetadataFields(flacRaw), 10, "t", "k")
        val flacOps = SpwMetadataBridge.buildMetadataEditOps(
            flacTrack.path, flacRaw, flacExpected,
            mapOf(MetadataField.TRACK_NUMBER to "5", MetadataField.ALBUM_ARTIST to "New")
        )
        assertEquals(
            listOf(
                SpwMetadataBridge.EDIT_OP_SET_PROPERTY to ("ALBUMARTIST" to "New"),
                SpwMetadataBridge.EDIT_OP_DELETE_PROPERTY to ("ALBUM ARTIST" to ""),
                SpwMetadataBridge.EDIT_OP_SET_PROPERTY to ("TRACKNUMBER" to "5"),
                SpwMetadataBridge.EDIT_OP_SET_PROPERTY to ("TRACKTOTAL" to "10")
            ),
            flacOps.map { it.op to (String(it.arg0, Charsets.UTF_8) to String(it.arg1, Charsets.UTF_8)) }
        )

        val clearYearOps = SpwMetadataBridge.buildMetadataEditOps(
            mp3Track.path, mp3Raw, mp3Expected, mapOf(MetadataField.YEAR to "")
        )
        assertEquals(
            listOf(
                SpwMetadataBridge.EDIT_OP_DELETE_PROPERTY to ("DATE" to ""),
                SpwMetadataBridge.EDIT_OP_DELETE_PROPERTY to ("YEAR" to "")
            ),
            clearYearOps.map { it.op to (String(it.arg0, Charsets.UTF_8) to String(it.arg1, Charsets.UTF_8)) }
        )
    }

    private class Fixture(count: Int = 2, timer: TimerFixture? = null) {
        var allowed = true
        var items = (1..count).map { MediaItem("Library title $it", "Artist", "Album", "Artist", "C:/fixture/$it.flac", "$it", 2000, "Pop", it, 1000, true, false) }
        val library = testLibrary({ allowed }, { items }).apply { ensureLoaded() }
        val host = MetadataHost()
        val registry = if (timer == null) AuraToolRegistry(library, host) else AuraToolRegistry(library, host, timer.actions, timer.timer)
    }

    private class MetadataHost : AuraHostActions by SpwAuraHostActions {
        override fun readMetadataGenres() = Result.success(listOf("Pop", "Jazz", "Soul", "Rock").map { HostMetadataGenre(it, listOf(it)) })
        var reads = 0
        var version = 0
        var failAt = 0
        var rejectAt = 0
        var failRefresh = false
        val writes = mutableListOf<Pair<HostTrackMetadata, Map<MetadataField, String>>>()
        val refreshed = mutableListOf<List<String>>()
        override fun readTrackMetadata(track: SavedPlaylistTrack): Result<HostTrackMetadata> {
            reads++
            return Result.success(HostTrackMetadata(track, mapOf(MetadataField.TITLE to listOf("File title"),
                MetadataField.ARTIST to listOf("AC/DC", "Guest"), MetadataField.COMMENT to listOf("Old comment")), 100, "$version", track.id))
        }
        override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome> {
            writes.add(expected to patch)
            return when (writes.size) {
                failAt -> Result.failure(IllegalStateException("fixture commit"))
                rejectAt -> Result.success(HostMetadataWriteOutcome(false, "文件变化，未写入"))
                else -> Result.success(HostMetadataWriteOutcome(true, "已写入并核实"))
            }
        }
        override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean): Result<ScanPathsOutcome> {
            assertTrue(rereadExisting)
            refreshed.add(rawPaths)
            return if (failRefresh) Result.failure(IllegalStateException("fixture refresh")) else Result.success(ScanPathsOutcome(rawPaths.size, rawPaths.size, rawPaths.size, true))
        }
    }

    private fun edit(index: Int, field: String, value: Any) = JSONObject().put("edits", JSONArray().put(change(index, JSONObject().put(field, value))))
    private fun change(index: Int, fields: JSONObject) = JSONObject().put("track_index", index).put("fields", fields)
}
