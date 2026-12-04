package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import kotlin.test.*

class AuraMaintenanceToolsTest {
    @Test fun `library removal confirms once preserves files and freezes identity`() = fixture { f ->
        val result = f.registry.executeDirect("remove_library_tracks", selected(1, 2))
        val pending = assertNotNull(result.pendingAction)
        assertTrue(result.requiresConfirmation)
        assertTrue(pending.reviewDetails.contains(f.tracks[0].path))
        assertTrue(f.effects.isEmpty())
        assertTrue(f.registry.confirmAction(pending.id).ok)
        assertEquals(listOf("remove:1, 2"), f.effects)
        f.registry.confirmAction(pending.id)
        assertEquals(1, f.effects.size)
        assertTrue(f.files.effects.isEmpty())
    }

    @Test fun `changed identity or permission rejects confirmation`() = fixture { f ->
        val pending = f.registry.executeDirect("remove_library_tracks", selected(1)).pendingAction!!
        f.tracks = f.tracks.map { if (it.id == "1") it.copy(path = f.root.resolve("new.flac").toString()) else it }
        assertFalse(f.registry.confirmAction(pending.id).ok)
        assertTrue(f.effects.isEmpty())
        val second = f.registry.executeDirect("remove_library_tracks", selected(2)).pendingAction!!
        f.permission = false
        assertFalse(f.registry.confirmAction(second.id).ok)
        assertTrue(f.effects.isEmpty())
    }

    @Test fun `batch removal uncertainty is preserved and repeated confirmation never repeats the batch`() = fixture { f ->
        f.failRemoval = true
        val pending = f.registry.executeDirect("remove_library_tracks", selected(1, 2)).pendingAction!!
        val result = f.registry.confirmAction(pending.id)
        assertFalse(result.ok)
        assertTrue(result.outcomeUnknown)
        assertEquals(PendingHostActionStatus.UNKNOWN, result.pendingAction!!.status)
        f.registry.confirmAction(pending.id)
        assertEquals(listOf("remove:1, 2"), f.effects)
        assertTrue(f.files.effects.isEmpty())
    }

    @Test fun `trash uses recycle port then host removal and stops on recycle failure`() = fixture { f ->
        f.files.failRecycle = Path.of(f.tracks[1].path)
        val pending = f.registry.executeDirect("trash_track_files", selected(1, 2, 3)).pendingAction!!
        val done = f.registry.confirmAction(pending.id)
        assertFalse(done.ok); assertTrue(done.outcomeUnknown)
        assertEquals(listOf("recycle:1.flac", "recycle:2.flac"), f.files.effects)
        assertEquals(listOf("remove:1"), f.effects)
        assertTrue(done.message.contains("后续 1 首未执行"))
    }

    @Test fun `file operations reject queued shared stale and colliding targets`() = fixture { f ->
        f.queue = listOf(SavedPlaylistTrack.fromMediaItem(f.tracks[0]))
        assertFalse(f.registry.executeDirect("trash_track_files", selected(1)).ok)
        f.queue = emptyList()
        val pending = f.registry.executeDirect("trash_track_files", selected(1)).pendingAction!!
        f.files.stamps[Path.of(f.tracks[0].path)] = TrackFileStamp(10, "changed", "changed")
        assertFalse(f.registry.confirmAction(pending.id).ok)
        f.tracks = f.tracks + f.tracks[0].copy(id = "shared")
        f.library.ensureLoaded(true)
        assertFalse(f.registry.executeDirect("trash_track_files", selected(1)).ok)
        assertTrue(f.files.effects.isEmpty())
    }

    @Test fun `organizing freezes exact destinations and reports index failure after move`() = fixture { f ->
        val destination = f.root.resolve("renamed.flac")
        val args = selected(1).put("destination_paths", JSONArray(listOf(destination.toString())))
        val pending = f.registry.executeDirect("organize_track_files", args).pendingAction!!
        args.put("destination_paths", JSONArray(listOf(f.root.resolve("wrong.flac").toString())))
        f.failRelocation = true
        val result = f.registry.confirmAction(pending.id)
        assertFalse(result.ok); assertTrue(result.outcomeUnknown)
        assertEquals(listOf("move:1.flac:renamed.flac"), f.files.effects)
        assertTrue(result.message.contains(destination.toString()))
        assertTrue(result.message.contains("曲库同步未确认"))
    }

    @Test fun `templates sanitize names preserve extensions and reject collisions before moving`() = fixture { f ->
        val args = selected(1, 2).put("destination_folder", f.root.toString()).put("filename_template", "{artist} - {title}")
        val preview = f.registry.executeDirect("organize_track_files", args)
        assertTrue(preview.pendingAction!!.reviewDetails.contains("Artist - Same.flac"))
        assertTrue(f.files.effects.isEmpty())
        f.tracks = f.tracks.map { it.copy(title = "Same", artist = "Artist") }
        f.library.ensureLoaded(true)
        assertFalse(f.registry.executeDirect("organize_track_files", args).ok)
        val occupied = f.root.resolve("occupied.flac").also { Files.writeString(it, "occupied") }
        assertFalse(f.registry.executeDirect("organize_track_files", selected(1).put("destination_paths", JSONArray(listOf(occupied.toString())))).ok)
        f.tracks = f.tracks.map { it.copy(title = "{artist}") }
        f.library.ensureLoaded(true)
        val literal = f.registry.executeDirect("organize_track_files", selected(1).put("destination_folder", f.root.toString()).put("filename_template", "{artist} - {title}"))
        assertTrue(literal.pendingAction!!.reviewDetails.contains("Artist - {artist}.flac"))
    }

    @Test fun `audit separates missing unreadable metadata candidates and exact file equality`() = fixture { f ->
        f.tracks = f.tracks.map { it.copy(title = "Same", artist = "Artist", album = "Album", duration = 1000) }
        f.files.missing = Path.of(f.tracks[2].path)
        f.library.ensureLoaded(true)
        val basic = JSONObject(f.registry.executeDirect("audit_library", JSONObject()).message)
        assertEquals("missing", basic.getJSONArray("issues").getJSONObject(0).getString("kind"))
        assertEquals("metadata_candidate_only", basic.getJSONArray("duplicate_groups").getJSONObject(0).getString("evidence"))
        f.files.hashes[Path.of(f.tracks[0].path)] = "same-hash"
        f.files.hashes[Path.of(f.tracks[1].path)] = "same-hash"
        val hashed = JSONObject(f.registry.executeDirect("audit_library", JSONObject().put("verify_hash", true)).message)
        assertEquals("sha256_equal", hashed.getJSONArray("duplicate_groups").getJSONObject(0).getString("evidence"))
        assertTrue(f.effects.isEmpty()); assertTrue(f.files.effects.isEmpty())
        f.files.missing = null; f.files.unreadable = Path.of(f.tracks[2].path)
        assertEquals("unreadable", JSONObject(f.registry.executeDirect("audit_library", JSONObject()).message).getJSONArray("issues").getJSONObject(0).getString("kind"))
    }

    @Test fun `import resolves relative and BOM paths and requires explicit handling of unmatched entries`() = fixture { f ->
        val source = f.root.resolve("list.m3u8").also { Files.writeString(it, "\uFEFF#EXTM3U\n1.flac\nmissing.flac\n1.flac\n2.flac\n") }
        val args = JSONObject().put("action", "import").put("title", "Imported").put("source_path", source.toString())
        val rejected = f.registry.executeDirect("manage_playlist_content", args)
        assertFalse(rejected.ok); assertNull(rejected.pendingAction)
        assertTrue(rejected.message.contains("missing.flac"))
        val pending = f.registry.executeDirect("manage_playlist_content", args.put("skip_unmatched", true)).pendingAction!!
        assertTrue(pending.summary.contains("新增 2 首"))
        assertTrue(pending.reviewDetails.contains("missing.flac"))
        assertTrue(f.registry.confirmAction(pending.id).ok)
        assertEquals(listOf("create:1,2"), f.effects)
        assertEquals(listOf("one", "two"), AuraPlaylistTransfer.parse("[playlist]\nFile2=two\nFile1=one", f.root.resolve("list.pls")).map { Path.of(it).fileName.toString() })
    }

    @Test fun `import refuses changed source before any native write`() = fixture { f ->
        val source = f.root.resolve("list.m3u").also { Files.writeString(it, "1.flac") }
        val pending = f.registry.executeDirect("manage_playlist_content", JSONObject().put("action", "import").put("title", "Imported").put("source_path", source.toString())).pendingAction!!
        Files.writeString(source, "2.flac")
        assertFalse(f.registry.confirmAction(pending.id).ok)
        assertTrue(f.effects.isEmpty())
    }

    @Test fun `merge preserves source order skips existing paths and detects concurrent membership changes`() = fixture { f ->
        f.playlists["target"] = listOf(f.saved(1))
        f.playlists["source"] = listOf(f.saved(2), f.saved(1), f.saved(3))
        val args = JSONObject().put("action", "merge").put("playlist_id", "target").put("source_playlist_ids", JSONArray(listOf("source")))
        val pending = f.registry.executeDirect("manage_playlist_content", args).pendingAction!!
        assertTrue(f.registry.confirmAction(pending.id).ok)
        assertEquals(listOf("add:2,3"), f.effects)
        assertEquals(listOf("2", "1", "3"), f.playlists["source"]!!.map { it.id })
        f.playlists["target"] = listOf(f.saved(1))
        val other = f.registry.executeDirect("manage_playlist_content", args).pendingAction!!
        f.playlists["source"] = listOf(f.saved(2))
        assertFalse(f.registry.confirmAction(other.id).ok)
        assertEquals(1, f.effects.size)
    }

    @Test fun `playlist deduplication uses path or verified bytes and never deletes files`() = fixture { f ->
        f.playlists["target"] = listOf(f.saved(1), f.saved(2), f.saved(3))
        f.files.hashes[Path.of(f.tracks[0].path)] = "equal"
        f.files.hashes[Path.of(f.tracks[1].path)] = "equal"
        val args = JSONObject().put("action", "deduplicate").put("playlist_id", "target")
        assertNull(f.registry.executeDirect("manage_playlist_content", args).pendingAction)
        val pending = f.registry.executeDirect("manage_playlist_content", args.put("verify_hash", true)).pendingAction!!
        assertTrue(f.registry.confirmAction(pending.id).ok)
        assertEquals(listOf("playlist-remove:2"), f.effects)
        assertTrue(f.files.effects.isEmpty())
        assertEquals(3, f.tracks.size)
    }

    @Test fun `cover preview is visible but non executable and write freezes bytes and rereads files`() = fixture { f ->
        val args = selected(1).put("action", "preview").put("image_source", "test-image")
        val shown = f.registry.executeDirect("track_cover", args)
        assertTrue(shown.ok); assertFalse(shown.requiresConfirmation)
        assertTrue(shown.pendingAction!!.coverPreview.isNotBlank())
        assertFalse(f.registry.confirmAction(shown.pendingAction.id).ok)
        val pending = f.registry.executeDirect("track_cover", args.put("action", "write")).pendingAction!!
        f.image = png(0x778899)
        val expectedHash = AuraCoverTools.digest(png(0x123456))
        assertTrue(f.registry.confirmAction(pending.id).ok)
        assertEquals(expectedHash, f.writtenCoverHash)
        assertEquals(listOf("cover:1", "scan:1"), f.effects)
    }

    @Test fun `cover rejects file changes and stops batch at uncertain commit`() = fixture { f ->
        val args = selected(1, 2, 3).put("action", "write").put("image_source", "test-image")
        val pending = f.registry.executeDirect("track_cover", args).pendingAction!!
        f.coverRevision++
        assertFalse(f.registry.confirmAction(pending.id).ok)
        assertTrue(f.effects.isEmpty())
        val next = f.registry.executeDirect("track_cover", args).pendingAction!!
        f.failCoverId = "2"
        val result = f.registry.confirmAction(next.id)
        assertTrue(result.outcomeUnknown)
        assertEquals(listOf("cover:1", "cover:2", "scan:2"), f.effects)
        assertTrue(result.message.contains("后续 1 首未执行"))
    }

    @Test fun `cover source restrictions and parser reject malformed and oversized images`() {
        assertTrue(AuraCoverTools.allowedRemote("https://is1-ssl.mzstatic.com/image.png"))
        assertTrue(AuraCoverTools.allowedRemote("https://p1.music.126.net/image.jpg"))
        listOf("http://is1.mzstatic.com/a", "https://evil.mzstatic.com.evil/a", "https://localhost/a", "https://user@p1.music.126.net/a").forEach { assertFalse(AuraCoverTools.allowedRemote(it)) }
        assertFailsWith<InvalidToolCall> { AuraCoverTools.decode("not-image".toByteArray()) }
        assertFailsWith<InvalidToolCall> { AuraCoverTools.decode(ByteArray(AuraCoverTools.MAX_IMAGE_BYTES + 1)) }
        assertEquals("image/png", AuraCoverTools.decode(png(1)).mime)
    }

    @Test fun `all six new tools support generic timers without mutations during scheduling`() {
        val cases = linkedMapOf(
            "audit_library" to JSONObject(), "remove_library_tracks" to selected(1), "trash_track_files" to selected(1),
            "organize_track_files" to selected(1), "manage_playlist_content" to JSONObject().put("action", "merge").put("title", "Merged").put("source_playlist_ids", JSONArray(listOf("source"))),
            "track_cover" to selected(1).put("action", "write").put("image_source", "test-image"))
        cases.forEach { (name, args) -> fixture { f -> TimerFixture().use { timer ->
            f.playlists["source"] = listOf(f.saved(1))
            if (name == "organize_track_files") args.put("destination_paths", JSONArray(listOf(f.root.resolve("new.flac").toString())))
            val registry = AuraToolRegistry(f.library, f.host, timer.actions, timer.timer, trackFiles = f.files, coverLoader = { f.image.copyOf() })
            val staged = registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 60).put("tool_name", name).put("arguments", args))
            val scheduled = staged.pendingAction?.let { registry.confirmAction(it.id) } ?: staged
            assertTrue(scheduled.ok, "$name: ${scheduled.message}")
            assertTrue(f.effects.isEmpty()); assertTrue(f.files.effects.isEmpty())
            timer.fire(0)
            val done = registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", scheduled.id()))
            assertTrue(done.ok, "$name: ${done.message}")
            assertEquals("succeeded", done.timerTasks!!.single().status, name)
            if (name != "audit_library") {
                assertEquals(PendingHostActionStatus.EXECUTED, done.pendingAction!!.status)
                assertTrue(done.pendingAction.reviewDetails.isNotBlank())
                assertEquals("", done.pendingAction.argsJson)
            }
        } } }
    }

    @Test fun `playlist partial application cannot be reported as complete`() = fixture { f ->
        f.playlists["source"] = listOf(f.saved(1), f.saved(2))
        f.playlists["target"] = emptyList()
        f.skipPlaylistTrack = true
        val staged = f.registry.executeDirect("manage_playlist_content", JSONObject().put("action", "merge")
            .put("playlist_id", "target").put("source_playlist_ids", JSONArray(listOf("source"))))
        val done = f.registry.confirmAction(staged.pendingAction!!.id)
        assertFalse(done.ok)
        assertTrue(done.outcomeUnknown)
        assertEquals(listOf("1"), f.playlists.getValue("target").map { it.id })
        assertEquals(PendingHostActionStatus.UNKNOWN, done.pendingAction!!.status)
    }

    @Test fun `deleting an empty target playlist invalidates its preview`() = fixture { f ->
        f.playlists["source"] = listOf(f.saved(1))
        f.playlists["target"] = emptyList()
        val staged = f.registry.executeDirect("manage_playlist_content", JSONObject().put("action", "merge")
            .put("playlist_id", "target").put("source_playlist_ids", JSONArray(listOf("source"))))
        f.playlists.remove("target")
        assertFalse(f.registry.confirmAction(staged.pendingAction!!.id).ok)
        assertTrue(f.effects.isEmpty())
    }

    companion object {
        private fun selected(vararg indices: Int) = JSONObject().put("track_indices", JSONArray(indices.toList()))
        private fun fixture(block: (Fixture) -> Unit) { Fixture().use(block) }
        private fun png(color: Int): ByteArray {
            val image = java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB)
            image.setRGB(0, 0, color)
            return java.io.ByteArrayOutputStream().also { javax.imageio.ImageIO.write(image, "png", it) }.toByteArray()
        }
    }

    private class Fixture : AutoCloseable {
        val root: Path = Path.of(System.getProperty("aura.test.workspace"), "maintenance", UUID.randomUUID().toString()).toAbsolutePath().also(Files::createDirectories)
        var tracks = (1..3).map { MediaItem(if (it == 1) "Same" else "Song$it", "Artist", "Album", "Artist", root.resolve("$it.flac").toString(), "$it", 2000, "Pop", it, 1000, false, true) }
        var permission = true
        var queue = emptyList<SavedPlaylistTrack>()
        val files = FakeFiles()
        val effects = mutableListOf<String>()
        val playlists = linkedMapOf<String, List<SavedPlaylistTrack>>()
        var failRelocation = false
        var failRemoval = false
        var skipPlaylistTrack = false
        var coverRevision = 0
        var image = png(0x123456)
        var writtenCoverHash = ""
        var failCoverId = ""
        val library = LibraryService({ permission }, { tracks }).apply { ensureLoaded() }
        fun saved(index: Int) = SavedPlaylistTrack.fromMediaItem(tracks[index - 1])
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun readCurrentQueue() = HostQueueSnapshot("Circle", "列表循环", -1, queue)
            override fun removeLibraryTracks(tracks: List<SavedPlaylistTrack>): Result<Int> {
                effects += "remove:${tracks.joinToString { it.id }}"
                if (failRemoval) return Result.failure(java.io.IOException("fixture"))
                this@Fixture.tracks = this@Fixture.tracks.filter { t -> tracks.none { it.id == t.id } }
                return Result.success(tracks.size)
            }
            override fun relocateLibraryTrack(track: SavedPlaylistTrack, destination: String): Result<Unit> {
                if (failRelocation) return Result.failure(java.io.IOException("fixture"))
                effects += "relocate:${track.id}"
                tracks = tracks.map { if (it.id == track.id) it.copy(path = destination) else it }
                return Result.success(Unit)
            }
            override fun listNativePlaylists() = Result.success(playlists.map { (id, tracks) -> HostPlaylistSummary(id, id, "", 0, tracks.size) })
            override fun getNativePlaylistTracks(playlistId: String) = Result.success(playlists.getValue(playlistId))
            override fun createNativePlaylist(title: String, description: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistSaveOutcome> {
                effects += "create:${tracks.joinToString(",") { it.id }}"
                playlists[title] = tracks
                return Result.success(NativePlaylistSaveOutcome(title, tracks.size, 0))
            }
            override fun addTracksToNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistEditOutcome> {
                val accepted = if (skipPlaylistTrack) tracks.dropLast(1) else tracks
                effects += "add:${tracks.joinToString(",") { it.id }}"; playlists[playlistId] = playlists.getValue(playlistId) + accepted
                return Result.success(NativePlaylistEditOutcome(playlistId, playlistId, accepted.size, tracks.size - accepted.size))
            }
            override fun removeTracksFromNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistEditOutcome> {
                effects += "playlist-remove:${tracks.joinToString(",") { it.id }}"
                playlists[playlistId] = playlists.getValue(playlistId).filter { t -> tracks.none { it.id == t.id } }
                return Result.success(NativePlaylistEditOutcome(playlistId, playlistId, tracks.size))
            }
            override fun readTrackCover(track: SavedPlaylistTrack) = Result.success(HostTrackCover(HostTrackMetadata(track, MetadataField.entries.associateWith { listOf("original") }, 1, "$coverRevision", "file-key"), emptyList()))
            override fun writeTrackCover(expected: HostTrackCover, asset: CoverAsset): Result<HostMetadataWriteOutcome> {
                effects += "cover:${expected.metadata.track.id}"; writtenCoverHash = asset.sha256
                return if (expected.metadata.track.id == failCoverId) Result.failure(java.io.IOException("fixture")) else Result.success(HostMetadataWriteOutcome(true, "verified"))
            }
            override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean): Result<ScanPathsOutcome> {
                effects += "scan:${rawPaths.size}"; return Result.success(ScanPathsOutcome(rawPaths.size, rawPaths.size, rawPaths.size, rereadExisting))
            }
        }
        val registry = AuraToolRegistry(library, host, trackFiles = files, coverLoader = { image.copyOf() })
        override fun close() = registry.close()
    }

    private class FakeFiles : TrackFileAccess {
        val effects = mutableListOf<String>()
        val stamps = mutableMapOf<Path, TrackFileStamp>()
        val hashes = mutableMapOf<Path, String>()
        var failRecycle: Path? = null
        var missing: Path? = null
        var unreadable: Path? = null
        override fun stamp(path: Path): TrackFileStamp {
            if (path == missing) throw java.nio.file.NoSuchFileException(path.toString())
            if (path == unreadable) throw java.nio.file.AccessDeniedException(path.toString())
            if (Files.exists(path)) return LocalTrackFiles.stamp(path)
            return stamps.getOrPut(path) { TrackFileStamp(10, "original", path.toString()) }
        }
        override fun hash(path: Path) = if (Files.exists(path)) LocalTrackFiles.hash(path) else hashes.getOrDefault(path, path.toString())
        override fun move(source: Path, destination: Path) { effects += "move:${source.fileName}:${destination.fileName}" }
        override fun recycle(path: Path) { effects += "recycle:${path.fileName}"; if (path == failRecycle) throw java.io.IOException("fixture") }
    }
}
