package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuraToolRegistryTest {
    @Test
    fun `timer generates a card with frozen tracks without starting playback even with legacy flags`() {
        TimerFixture().use { f ->
            val library = sampleLibrary().apply { ensureLoaded() }
            val played = mutableListOf<Triple<List<String>, Int, Boolean>>()
            val host = object : AuraHostActions by SpwAuraHostActions {
                override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> {
                    played.add(Triple(tracks.map { it.id }, startIndex, ensureListLoop))
                    return Result.success(QueuePlayOutcome(tracks.size))
                }
            }
            val registry = AuraToolRegistry(library, host, f.actions, f.timer).forSnapshot(library.snapshot())
            val args = JSONObject().put("track_indices", JSONArray(listOf(2, 1))).put("play_now", true).put("start_index", 1)
            val completions = mutableListOf<TimerCompletion>()
            registry.observeTimer(completions::add).use {
                val result = registry.executeDirect("timer", scheduled("propose_playlist", args))
                assertTrue(result.ok)
                assertTrue(played.isEmpty())
                args.put("track_indices", JSONArray(listOf(3)))
                f.fire(0)
                assertTrue(played.isEmpty(), "定时生成卡片不能起播")
                assertEquals("succeeded", completions.single().task.status)
                assertEquals(listOf("2", "1"), completions.single().result.proposal!!.tracks.map { it.item.id })
            }
        }
    }

    @Test
    fun `playlist proposal never starts playback including legacy play now arguments`() {
        val library = sampleLibrary().apply { ensureLoaded() }
        val played = mutableListOf<Triple<List<String>, Int, Boolean>>()
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> {
                played.add(Triple(tracks.map { it.id }, startIndex, ensureListLoop))
                return Result.success(QueuePlayOutcome(tracks.size, if (ensureListLoop) "单曲循环" else null))
            }
        }
        val root = AuraToolRegistry(library, host)
        try {
            val args = JSONObject().put("title", "专辑").put("track_indices", JSONArray(listOf(2, 1)))
            assertNotNull(root.executeDirect("propose_playlist", args).proposal)
            assertTrue(played.isEmpty(), "只推荐时不能自动播放")
            args.put("play_now", true).put("start_index", 1)
            val result = root.executeDirect("propose_playlist", args)
            assertTrue(result.ok)
            assertEquals(listOf("2", "1"), result.proposal!!.tracks.map { it.item.id })
            assertTrue(played.isEmpty(), "旧客户端传入 play_now=true 也不能起播")
            assertTrue(result.message.contains("尚未播放"))
            assertTrue(root.forSnapshot(library.snapshot()).executeDirect("propose_playlist", args).ok)
            assertFalse(AuraToolSchemas.writesHost("propose_playlist", args))
            val schemas = root.buildChatCompletionToolsSchema()
            val properties = (0 until schemas.length()).map { schemas.getJSONObject(it).getJSONObject("function") }
                .single { it.getString("name") == "propose_playlist" }.getJSONObject("parameters").getJSONObject("properties")
            assertFalse(properties.has("play_now"))
            assertFalse(properties.has("start_index"))
            assertTrue(played.isEmpty())
        } finally { root.close() }
    }

    @Test
    fun `playlist generation remains read only while another host mutation is running`() {
        val library = sampleLibrary().apply { ensureLoaded() }
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val attempted = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> {
                calls.incrementAndGet()
                return Result.failure(IllegalStateException("fixture"))
            }
        }
        val registry = AuraToolRegistry(library, host)
        val blocking = java.util.concurrent.CompletableFuture.runAsync {
            registry.actionService.mutate { entered.countDown(); release.await(3, java.util.concurrent.TimeUnit.SECONDS) }
        }
        try {
            assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
            val future = java.util.concurrent.CompletableFuture.supplyAsync {
                attempted.countDown()
                registry.executeDirect("propose_playlist", JSONObject().put("track_indices", JSONArray(listOf(1, 2))).put("play_now", true))
            }
            assertTrue(attempted.await(3, java.util.concurrent.TimeUnit.SECONDS))
            val result = future.get(3, java.util.concurrent.TimeUnit.SECONDS)
            assertTrue(result.ok)
            assertFalse(result.outcomeUnknown)
            assertNotNull(result.proposal)
            assertEquals(0, calls.get())
        } finally { release.countDown(); blocking.get(3, java.util.concurrent.TimeUnit.SECONDS); registry.close() }
    }

    @Test
    fun `tool activity reflects actual success validation failure confirmation and unknown mutation`() {
        val library = sampleLibrary().apply { ensureLoaded() }
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun clearPlaybackQueue(): Result<Unit> = Result.success(Unit)
            override fun readCurrentQueue() = HostQueueSnapshot("Circle", "列表循环", 0,
                listOf(SavedPlaylistTrack("1", "晴天", "周杰伦", "叶惠美", "周杰伦", "D:/Music/qingtian.flac")))
            override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> =
                Result.failure(IllegalStateException("private fixture must not appear in activity"))
        }
        val registry = AuraToolRegistry(library, host)
        try {
            for ((name, args, expected) in listOf(
                Triple("search_tracks", JSONObject().put("query", "晴天"), ActivityStatus.COMPLETE),
                Triple("propose_playlist", JSONObject().put("track_indices", JSONArray(listOf(999))), ActivityStatus.FAILED),
                Triple("edit_playback_queue", JSONObject().put("action", "clear"), ActivityStatus.WAITING),
                Triple("control_playback", JSONObject().put("action", "pause"), ActivityStatus.UNKNOWN)
            )) {
                val activities = mutableListOf<ConversationActivity>()
                registry.executeTool(name, args, {}, {}, {}, activities::add)
                assertEquals(listOf(ActivityStatus.RUNNING, expected), activities.map { it.status })
                assertEquals(activities.first().id, activities.last().id)
                assertEquals(name, activities.last().toolName)
                assertFalse(activities.any { it.text.contains("private fixture") })
            }
        } finally { registry.close() }
    }


    private fun sampleLibrary(): LibraryService {
        val tracks = listOf(
            MediaItem(
                title = "晴天",
                artist = "周杰伦",
                album = "叶惠美",
                albumArtist = "周杰伦",
                path = "D:/Music/qingtian.flac",
                id = "1",
                year = 2003,
                genre = "Pop",
                number = 1,
                duration = 269_000L,
                isFavorite = true,
                readable = true
            ),
            MediaItem(
                title = "江南",
                artist = "林俊杰",
                album = "第二天堂",
                albumArtist = "林俊杰",
                path = "D:/Music/jiangnan.flac",
                id = "2",
                year = 2004,
                genre = "Pop",
                number = 2,
                duration = 267_000L,
                isFavorite = false,
                readable = true
            ),
            MediaItem(
                title = "海阔天空",
                artist = "Beyond",
                album = "乐与怒",
                albumArtist = "Beyond",
                path = "D:/Music/haikuotiankong.flac",
                id = "3",
                year = 1993,
                genre = "Rock",
                number = 3,
                duration = 326_000L,
                isFavorite = true,
                readable = true
            )
        )
        val queueSnapshot = HostQueueSnapshot(
            modeName = "Circle",
            modeLabel = "列表循环",
            currentIndex = 1,
            items = listOf(
                SavedPlaylistTrack("1", "晴天", "周杰伦", "叶惠美", "周杰伦", "D:/Music/qingtian.flac", true),
                SavedPlaylistTrack("3", "海阔天空", "Beyond", "乐与怒", "Beyond", "D:/Music/haikuotiankong.flac", true)
            )
        )
        val behaviors = listOf(
            HostTrackBehavior("1", "D:/Music/qingtian.flac", playCount = 25, addedTimeMs = 1_700_000_000_000L, lastPlayedAtMs = 1_760_000_000_000L, totalListenDurationMs = 6_000_000L, isFavorite = true),
            HostTrackBehavior("2", "D:/Music/jiangnan.flac", playCount = 3, addedTimeMs = 1_770_000_000_000L, lastPlayedAtMs = 1_750_000_000_000L, totalListenDurationMs = 500_000L, isFavorite = false),
            HostTrackBehavior("3", "D:/Music/haikuotiankong.flac", playCount = 0, addedTimeMs = 1_690_000_000_000L, lastPlayedAtMs = 0L, totalListenDurationMs = 0L, isFavorite = true)
        )
        val behaviorSnapshot = HostBehaviorSnapshot(
            byId = behaviors.associateBy { it.trackId },
            byNormalizedPath = behaviors.associateBy { PathRules.normalizePathKey(it.path) },
            hasListenTableData = true
        )
        return testLibrary(
            permissionChecker = { true },
            tracksLoader = { tracks },
            currentMediaProvider = { tracks.first() },
            isPlayingProvider = { true },
            queueSnapshotProvider = { queueSnapshot },
            behaviorSnapshotProvider = { behaviorSnapshot },
            lyricsProvider = { emptyList() }, lyricsPositionProvider = { 0L }
        )
    }

    @Test
    fun `tools schema exposes all built-in tools`() {
        val registry = AuraToolRegistry(sampleLibrary())
        val schema = registry.buildChatCompletionToolsSchema()
        val names = (0 until schema.length()).map {
            schema.getJSONObject(it).getJSONObject("function").getString("name")
        }
        assertEquals(
            listOf(
                "get_library_summary",
                "get_current_playing",
                "get_playback_queue",
                "get_lyrics",
                "output_device",
                "diagnose_playback",
                "get_listening_stats",
                "search_tracks",
                "sample_tracks",
                "propose_playlist",
                "control_playback",
                "timer",
                "edit_playback_queue",
                "list_playlists",
                "get_playlist_tracks",
                "create_playlist",
                "modify_playlist",
                "delete_playlist",
                "set_track_favorite",
                "list_library_folders",
                "get_tracks_in_folder",
                "create_playlists_by_subfolders",
                "add_library_folder",
                "remove_library_folder",
                "scan_library",
                "get_track_metadata",
                "edit_track_metadata",
                "get_metadata_genres",
                "search_metadata_candidates", "remove_library_tracks", "trash_track_files", "audit_library",
                "organize_track_files", "manage_playlist_content", "track_cover", "personal_preferences"
            ),
            names
        )
    }

    @Test
    fun `timer validates arguments and is shared by request snapshots without loading library`() {
        val library = testLibrary({ false }, { error("timer must not load tracks") })
        val registry = AuraToolRegistry(library, FakeAuraHostActions())
        try {
            for (seconds in listOf<Any>(0, -1, 86401, 1.5, "60", true, JSONObject.NULL)) {
                assertFalse(registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", seconds)).ok)
            }
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "start")).ok)
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 60)
                .put("playback_action", "shutdown")).ok)
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "unknown")).ok)
            assertTrue(registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 60)).ok)
            val request = registry.forSnapshot(library.snapshot())
            assertTrue(request.executeDirect("timer", JSONObject().put("action", "status")).message.contains("等待中"))
            assertTrue(request.executeDirect("timer", JSONObject().put("action", "cancel")).ok)
            assertTrue(registry.executeDirect("timer", JSONObject().put("action", "status")).message.contains("已取消"))
        } finally { registry.close() }
    }

    @Test
    fun `executeTool dispatches all tools and validates playlist proposals`() {
        val library = sampleLibrary()
        library.ensureLoaded()
        val registry = AuraToolRegistry(library)
        val statuses = mutableListOf<String>()
        var capturedProposal: PlaylistProposal? = null

        val summary = registry.executeTool("get_library_summary", JSONObject(), statuses::add) {}
        assertTrue(summary.contains("3"))

        val playing = registry.executeTool("get_current_playing", JSONObject(), statuses::add) {}
        assertTrue(playing.contains("晴天"))
        assertTrue(playing.contains("正在播放"))

        val queue = registry.executeTool("get_playback_queue", JSONObject().put("limit", 10), statuses::add) {}
        assertTrue(queue.contains("列表循环"))
        assertTrue(queue.contains("▶[当前]"))
        assertTrue(queue.contains("#3 海阔天空"))

        val mostPlayed = registry.executeTool(
            "get_listening_stats",
            JSONObject().put("mode", "most_played").put("limit", 5),
            statuses::add
        ) {}
        assertTrue(mostPlayed.contains("#1 晴天"))
        assertTrue(mostPlayed.contains("播放:25次"))

        val forgotten = registry.executeTool(
            "get_listening_stats",
            JSONObject().put("mode", "forgotten_favorites").put("limit", 5),
            statuses::add
        ) {}
        assertTrue(forgotten.indexOf("#3 海阔天空") < forgotten.indexOf("#1 晴天"))

        val recentAdded = registry.executeTool(
            "get_listening_stats",
            JSONObject().put("mode", "recently_added").put("limit", 5),
            statuses::add
        ) {}
        assertTrue(recentAdded.indexOf("#2 江南") < recentAdded.indexOf("#1 晴天"))

        val search = registry.executeTool(
            "search_tracks",
            JSONObject().put("genre", "Rock").put("limit", 10),
            statuses::add
        ) {}
        assertTrue(search.contains("海阔天空"))

        val sampled = registry.executeTool(
            "sample_tracks",
            JSONObject().put("count", 2).put("favorites_only", true),
            statuses::add
        ) {}
        assertTrue(sampled.contains("#"))

        val invalidProposal = registry.executeTool(
            "propose_playlist",
            JSONObject().put("title", "无效歌单").put("track_indices", JSONArray().put(999)),
            statuses::add
        ) { capturedProposal = it }
        assertNull(capturedProposal)
        assertTrue(invalidProposal.contains("无效的曲库编号"))

        val validProposal = registry.executeTool(
            "propose_playlist",
            JSONObject()
                .put("title", "经典华语")
                .put("description", "青春回忆")
                .put("track_indices", JSONArray().put(1).put(3).put(1)),
            statuses::add
        ) { capturedProposal = it }
        assertTrue(validProposal.contains("经典华语"))
        assertNotNull(capturedProposal)
        assertEquals("经典华语", capturedProposal!!.title)
        assertEquals(listOf(1, 3), capturedProposal!!.tracks.map { it.index })

        val unknown = registry.executeTool("non_existent_tool", JSONObject(), statuses::add) {}
        assertTrue(unknown.contains("未知工具"))
    }

    @Test
    fun `parseFallbackProposal extracts deduplicated indices from TRACKS tag`() {
        val library = sampleLibrary()
        library.ensureLoaded()
        val registry = AuraToolRegistry(library)

        val proposal = registry.parseFallbackProposal("推荐这几首：\n[TRACKS: #3, 1, 3, 999]")
        assertNotNull(proposal)
        assertEquals(listOf(3, 1), proposal.tracks.map { it.index })

        assertNull(registry.parseFallbackProposal("普通聊天回复，没有歌单标记"))
    }

    @Test
    fun `CRUD tools dispatch host actions and guard destructive ops with confirmation`() {
        val library = sampleLibrary()
        library.ensureLoaded()
        val fakeHost = FakeAuraHostActions()
        val registry = AuraToolRegistry(library, fakeHost)
        val pending = mutableListOf<PendingHostAction>()

        val playMsg = registry.executeTool(
            "control_playback",
            JSONObject().put("action", "mode").put("mode", "random"),
            onStatus = {},
            onProposal = {},
            onPendingAction = pending::add
        )
        assertTrue(playMsg.contains("mode=random"))

        val listMsg = registry.executeTool("list_playlists", JSONObject(), {}, {})
        assertTrue(listMsg.contains("pl-1"))
        assertTrue(listMsg.contains("夜晚歌单"))

        val createMsg = registry.executeTool(
            "create_playlist",
            JSONObject()
                .put("title", "新歌单")
                .put("description", "测试")
                .put("track_indices", JSONArray().put(1).put(2)),
            {},
            {}
        )
        assertTrue(createMsg.contains("新歌单"))
        assertEquals(1, fakeHost.createdPlaylists.size)

        // Destructive: delete_playlist without confirm -> emits PendingHostAction, does NOT delete yet
        val deleteGuard = registry.executeTool(
            "delete_playlist",
            JSONObject().put("playlist_id", "pl-1"),
            onStatus = {},
            onProposal = {},
            onPendingAction = pending::add
        )
        assertTrue(deleteGuard.contains("待确认"))
        assertTrue(deleteGuard.contains("尚未执行"))
        assertEquals(1, pending.size)
        assertTrue(fakeHost.deletedPlaylistIds.isEmpty())

        // Execute after user confirmation
        val confirmed = registry.executeConfirmedAction(pending.first())
        assertTrue(confirmed.ok)
        assertEquals(listOf("pl-1"), fakeHost.deletedPlaylistIds)

        // Destructive: clear queue without confirm -> blocked until confirmed
        val clearGuard = registry.executeDirect(
            "edit_playback_queue",
            JSONObject().put("action", "clear")
        )
        assertTrue(clearGuard.requiresConfirmation)
        assertEquals(0, fakeHost.clearQueueCalls)

        val clearConfirmed = registry.executeConfirmedAction(clearGuard.pendingAction!!)
        assertTrue(clearConfirmed.ok)
        assertEquals(1, fakeHost.clearQueueCalls)

        // Batch unfavorite >= 3 tracks requires confirmation; favorite=true executes directly
        val favOk = registry.executeDirect(
            "set_track_favorite",
            JSONObject().put("track_indices", JSONArray().put(1).put(2).put(3)).put("favorite", true)
        )
        assertTrue(favOk.ok)
        assertEquals(3, fakeHost.favoriteUpdates.last().first)

        val unfavGuard = registry.executeDirect(
            "set_track_favorite",
            JSONObject().put("track_indices", JSONArray().put(1).put(2).put(3)).put("favorite", false)
        )
        assertTrue(unfavGuard.requiresConfirmation)
    }

    @Test
    fun `folder and scan tools support subfolder playlists, folder listing, add, remove guard and scan`() {
        val tracks = listOf(
            MediaItem("晴天", "周杰伦", "叶惠美", "周杰伦", "D:/Music/华语/周杰伦/晴天.flac", "1", 2003, "Pop", 1, 269_000L, true, true),
            MediaItem("旋木", "王菲", "将爱", "王菲", "D:/Music/华语/王菲/旋木.flac", "2", 2003, "Pop", 2, 240_000L, true, true),
            MediaItem("七里香", "周杰伦", "七里香", "周杰伦", "D:/Music/华语/周杰伦/Live/七里香.flac", "3", 2004, "Pop", 3, 290_000L, false, true)
        )
        val lib = testLibrary(
            permissionChecker = { true },
            tracksLoader = { tracks },
            currentMediaProvider = { tracks.first() },
            isPlayingProvider = { false }
        ).apply { ensureLoaded() }
        val fakeHost = FakeAuraHostActions()
        val registry = AuraToolRegistry(lib, fakeHost)

        val foldersRes = registry.executeDirect("list_library_folders", JSONObject().put("parent_path", "D:/Music/华语"))
        assertTrue(foldersRes.ok)
        assertTrue(foldersRes.message.contains("周杰伦"))
        assertTrue(foldersRes.message.contains("王菲"))

        val inFolder = registry.executeDirect(
            "get_tracks_in_folder",
            JSONObject().put("folder_path", "周杰伦").put("recursive", true)
        )
        assertTrue(inFolder.ok)
        assertTrue(inFolder.message.contains("#1 晴天"))
        assertTrue(inFolder.message.contains("#3 七里香"))

        val nonRecursive = registry.executeDirect(
            "get_tracks_in_folder",
            JSONObject().put("folder_path", "D:/Music/华语/周杰伦").put("recursive", false)
        )
        assertTrue(nonRecursive.ok)
        assertTrue(nonRecursive.message.contains("#1 晴天"))
        assertTrue(!nonRecursive.message.contains("#3 七里香"))

        val dryRun = registry.executeDirect(
            "create_playlists_by_subfolders",
            JSONObject().put("parent_folder", "D:/Music/华语").put("dry_run", true)
        )
        assertTrue(dryRun.ok)
        assertTrue(dryRun.message.contains("预览"))
        assertTrue(fakeHost.createdPlaylists.isEmpty())

        val batchCreate = registry.executeDirect(
            "create_playlists_by_subfolders",
            JSONObject().put("parent_folder", "D:/Music/华语").put("title_prefix", "目录-")
        )
        assertTrue(batchCreate.ok)
        assertEquals(listOf("目录-周杰伦", "目录-王菲"), fakeHost.createdPlaylists)

        val addRes = registry.executeDirect(
            "add_library_folder",
            JSONObject().put("folder_path", "E:/NewMusic").put("scan_immediately", true)
        )
        assertTrue(addRes.ok)
        assertEquals(listOf("E:/NewMusic"), fakeHost.addedFolders)

        val removeGuard = registry.executeDirect(
            "remove_library_folder",
            JSONObject().put("folder_path", "D:/Music")
        )
        assertTrue(removeGuard.requiresConfirmation)
        assertTrue(fakeHost.removedFolders.isEmpty())

        val removeOk = registry.executeConfirmedAction(removeGuard.pendingAction!!)
        assertTrue(removeOk.ok)
        assertEquals(listOf("D:/Music"), fakeHost.removedFolders)

        val scanPaths = registry.executeDirect(
            "scan_library",
            JSONObject().put("mode", "paths").put("paths", JSONArray().put("E:/NewMusic/a.flac"))
        )
        assertTrue(scanPaths.ok)
        assertTrue(scanPaths.message.contains("1 个音频文件"))
    }

    @Test
    fun `timer composes next volume and pause without immediate effects or replacement`() {
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            val registry = AuraToolRegistry(sampleLibrary(), host, f.actions, f.timer)
            val args = JSONObject().put("action", "next")
            val first = registry.executeDirect("timer", scheduled("control_playback", args)).id()
            args.put("action", "stop")
            val second = registry.executeDirect("timer", scheduled("control_playback", JSONObject().put("action", "volume").put("volume", 0.2))).id()
            registry.executeDirect("timer", scheduled("control_playback", JSONObject().put("action", "pause")))
            assertTrue(host.controls.isEmpty())
            assertEquals(3, registry.executeDirect("timer", JSONObject().put("action", "list")).timerTasks!!.size)
            f.fire(0); f.fire(1); f.fire(2)
            assertEquals(listOf("next", "volume", "pause"), host.controls)
            assertTrue(registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", first)).ok)
            assertTrue(registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", second)).ok)
        }
    }

    @Test
    fun `timer confirmation authorizes scheduling only and due time is independent from preview expiry`() {
        var now = 0L
        val actions = HostActionService(clock = { now })
        TimerFixture(actions).use { f ->
            val host = FakeAuraHostActions()
            val registry = AuraToolRegistry(sampleLibrary(), host, actions, f.timer)
            val preview = registry.executeDirect("timer", scheduled("delete_playlist", JSONObject().put("playlist_id", "pl-1")).put("seconds", 1800))
            assertTrue(preview.requiresConfirmation)
            assertTrue(f.scheduler.commands.isEmpty())
            val confirmed = registry.confirmAction(preview.pendingAction!!.id)
            assertTrue(confirmed.ok)
            assertTrue(host.deletedPlaylistIds.isEmpty())
            assertTrue(registry.confirmAction(preview.pendingAction.id).ok)
            assertEquals(1, f.scheduler.commands.size)
            now = 31 * 60_000L
            f.fire(0)
            assertEquals(listOf("pl-1"), host.deletedPlaylistIds)
            assertEquals("succeeded", registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", confirmed.id())).timerTasks!!.single().status)
        }
    }

    @Test
    fun `delayed targets keep identity across renumbering and reject removed tracks`() {
        var tracks = listOf(
            MediaItem("First", "Artist", "Album", "Artist", "D:/Music/A/1.flac", "1", 2000, "Pop", 1, 1000, false, true),
            MediaItem("Second", "Artist", "Album", "Artist", "D:/Music/B/2.flac", "2", 2000, "Pop", 1, 1000, false, true))
        val library = testLibrary({ true }, { tracks }, currentMediaProvider = { tracks.first() },
            lyricsProvider = { emptyList() }, lyricsPositionProvider = { 0L }).apply { ensureLoaded() }
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            val registry = AuraToolRegistry(library, host, f.actions, f.timer)
            val favorite = JSONObject().put("track_indices", JSONArray().put(1)).put("favorite", true)
            registry.executeDirect("timer", scheduled("set_track_favorite", favorite))
            tracks = tracks.reversed()
            library.ensureLoaded(forceRefresh = true)
            f.fire(0)
            assertEquals(listOf(listOf("1")), host.favoriteTrackIds)
            val removed = registry.executeDirect("timer", scheduled("set_track_favorite", favorite)).id()
            tracks = tracks.filterNot { it.id == "2" }
            f.fire(1)
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", removed)).ok)
            assertEquals(1, host.favoriteTrackIds.size)
        }
    }

    @Test
    fun `delayed query reads fresh library while queue positions expire on changes`() {
        var tracks = listOf(MediaItem("Before", "Artist", "Album", "Artist", "D:/Music/A/1.flac", "1", 2000, "Pop", 1, 1000, false, true))
        val library = testLibrary({ true }, { tracks }).apply { ensureLoaded() }
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            host.queue = HostQueueSnapshot("Circle", "列表循环", 0, listOf(SavedPlaylistTrack.fromMediaItem(tracks.first())))
            val registry = AuraToolRegistry(library, host, f.actions, f.timer)
            val query = registry.executeDirect("timer", scheduled("search_tracks", JSONObject().put("query", "Later"))).id()
            val jump = registry.executeDirect("timer", scheduled("edit_playback_queue", JSONObject().put("action", "jump").put("queue_index", 0))).id()
            tracks = tracks + tracks.first().copy(title = "Later", id = "2", path = "D:/Music/B/2.flac")
            host.queue = host.queue.copy(items = emptyList())
            f.fire(0); f.fire(1)
            assertTrue(registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", query)).message.contains("Later"))
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", jump)).ok)
            assertEquals(0, host.jumps)
        }
    }

    @Test
    fun `invalid delayed calls are rejected before scheduling or mutating`() {
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            val registry = AuraToolRegistry(sampleLibrary(), host, f.actions, f.timer)
            val bad = listOf(
                scheduled("timer", JSONObject().put("action", "start")),
                scheduled("missing_tool", JSONObject()),
                scheduled("control_playback", JSONObject().put("action", "shutdown")),
                scheduled("control_playback", JSONObject().put("action", "volume")),
                scheduled("control_playback", JSONObject().put("action", "volume").put("volume", 2)),
                scheduled("create_playlist", JSONObject().put("title", "test").put("track_indices", JSONArray().put(4_294_967_297L))),
                scheduled("modify_playlist", JSONObject().put("playlist_id", "pl-1").put("action", "remove_tracks")),
                scheduled("scan_library", JSONObject().put("mode", "paths")),
                scheduled("control_playback", JSONObject().put("action", "next")).put("arguments", "wrong")
            )
            bad.forEach { assertFalse(registry.executeDirect("timer", it).ok, it.toString()) }
            assertTrue(f.scheduler.commands.isEmpty())
            assertTrue(host.controls.isEmpty())
        }
    }

    @Test
    fun `every business tool can be scheduled through the same preparation path`() {
        val tracks = listOf(
            MediaItem("First", "Artist", "Album", "Artist", "D:/Music/A/1.flac", "1", 2000, "Pop", 1, 1000, true, true),
            MediaItem("Second", "Artist", "Album", "Artist", "D:/Music/B/2.flac", "2", 2000, "Pop", 1, 1000, true, true))
        val library = testLibrary({ true }, { tracks }, currentMediaProvider = { null },
            isPlayingProvider = { false }, lyricsProvider = { emptyList() }).apply { ensureLoaded() }
        val target = JSONArray().put(1)
        val cases = linkedMapOf(
            "personal_preferences" to JSONObject().put("action", "list"),
            "get_metadata_genres" to JSONObject(),
            "search_metadata_candidates" to JSONObject().put("track_indices", target),
            "get_track_metadata" to JSONObject().put("track_indices", target),
            "edit_track_metadata" to JSONObject().put("edits", JSONArray().put(JSONObject().put("track_index", 1).put("fields", JSONObject().put("title", "Updated")))),
            "get_library_summary" to JSONObject(), "get_current_playing" to JSONObject(), "get_playback_queue" to JSONObject(),
            "get_lyrics" to JSONObject(), "output_device" to JSONObject().put("action", "list"), "diagnose_playback" to JSONObject(),
            "get_listening_stats" to JSONObject(), "search_tracks" to JSONObject(), "sample_tracks" to JSONObject(),
            "propose_playlist" to JSONObject().put("title", "Later").put("track_indices", target),
            "control_playback" to JSONObject().put("action", "next"),
            "edit_playback_queue" to JSONObject().put("action", "append").put("track_indices", target),
            "list_playlists" to JSONObject(), "get_playlist_tracks" to JSONObject().put("playlist_id", "pl-1"),
            "create_playlist" to JSONObject().put("title", "Later").put("track_indices", target),
            "modify_playlist" to JSONObject().put("playlist_id", "pl-1").put("action", "add_tracks").put("track_indices", target),
            "delete_playlist" to JSONObject().put("playlist_id", "pl-1"),
            "set_track_favorite" to JSONObject().put("track_indices", target).put("favorite", true),
            "list_library_folders" to JSONObject(), "get_tracks_in_folder" to JSONObject().put("folder_path", "D:/Music"),
            "create_playlists_by_subfolders" to JSONObject().put("parent_folder", "D:/Music").put("skip_existing", false),
            "add_library_folder" to JSONObject().put("folder_path", "D:/NewMusic").put("scan_immediately", false),
            "remove_library_folder" to JSONObject().put("folder_path", "D:/Music"),
            "scan_library" to JSONObject().put("mode", "refresh"))
        // 新增维护工具的文件/封面夹具及定时执行见 AuraMaintenanceToolsTest。
        assertEquals(AuraToolSchemas.toolNames() - setOf("timer", "audit_library", "remove_library_tracks", "trash_track_files",
            "organize_track_files", "manage_playlist_content", "track_cover"), cases.keys)
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            var metadataRequests = 0
            val metadataSources = MetadataSourceClient { _, form, _ ->
                metadataRequests++
                if (form == null) JSONObject().put("results", JSONArray())
                else JSONObject().put("code", 200).put("result", JSONObject().put("songCount", 0))
            }
            val registry = AuraToolRegistry(library, host, f.actions, f.timer, metadataSources)
            cases.entries.forEachIndexed { index, (name, args) ->
                val before = host.effectCount()
                val staged = registry.executeDirect("timer", scheduled(name, args))
                assertEquals(before, host.effectCount(), "Preparing $name must not mutate")
                val scheduled = staged.pendingAction?.let { registry.confirmAction(it.id) } ?: staged
                assertTrue(scheduled.ok, "$name: ${scheduled.message}")
                assertEquals(before, host.effectCount(), "Confirming $name only schedules")
                f.fire(index)
                val done = registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", scheduled.id()))
                assertTrue(done.ok, "$name: ${done.message}")
                if (name == "propose_playlist") assertNotNull(done.proposal)
            }
            assertEquals(2, metadataRequests)
        }
    }

    @Test
    fun `device selection validates real IDs again at timer execution and reports uncertain writes`() {
        val library = testLibrary({ false }, { error("must not load library") })
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            val registry = AuraToolRegistry(library, host, f.actions, f.timer)
            fun select(id: String) = JSONObject().put("action", "select").put("device_id", id)
            assertTrue(registry.executeDirect("output_device", JSONObject().put("action", "list")).ok)
            assertFalse(registry.executeDirect("output_device", select("missing")).ok)
            host.output = HostOutputDevices("system", listOf(
                HostOutputDevice("disabled", "耳机", "耳机", false, false),
                HostOutputDevice("input", "麦克风", "麦克风", true, true),
                HostOutputDevice("duplicate", "耳机", "A", true, false),
                HostOutputDevice("duplicate", "耳机", "B", true, false)))
            listOf("disabled", "input", "duplicate").forEach { assertFalse(registry.executeDirect("output_device", select(it)).ok) }
            host.deviceFailure = true
            assertFalse(registry.executeDirect("output_device", select("system")).ok)
            host.deviceFailure = false
            host.output = HostOutputDevices("system", listOf(HostOutputDevice("system", "默认", "默认", true, false)))
            val staged = registry.executeDirect("timer", scheduled("output_device", select("system")))
            assertTrue(staged.ok)
            assertTrue(host.selectedDevices.isEmpty())
            host.output = host.output.copy(devices = emptyList())
            f.fire(0)
            assertTrue(host.selectedDevices.isEmpty())
            assertFalse(registry.executeDirect("timer", JSONObject().put("action", "status").put("task_id", staged.id())).ok)
            host.output = HostOutputDevices("system", listOf(HostOutputDevice("system", "默认", "默认", true, false)))
            host.writeFailure = true
            assertTrue(registry.executeDirect("output_device", select("system")).outcomeUnknown)
        }
    }

    @Test
    fun `native sorting uses existing mutation port and supports delayed custom restore without library`() {
        TimerFixture().use { f ->
            val host = FakeAuraHostActions()
            val registry = AuraToolRegistry(testLibrary({ false }, { error("must not load library") }), host, f.actions, f.timer)
            fun sort(by: String) = JSONObject().put("action", "sort").put("playlist_id", "pl-1").put("sort_by", by).put("descending", true)
            assertFalse(registry.executeDirect("modify_playlist", sort("invalid")).ok)
            assertFalse(registry.executeDirect("modify_playlist", sort("title").apply { remove("sort_by") }).ok)
            assertTrue(host.sorts.isEmpty())
            assertTrue(registry.executeDirect("modify_playlist", sort("title")).ok)
            assertEquals(Triple("pl-1", "title", true), host.sorts.single())
            val task = registry.executeDirect("timer", scheduled("modify_playlist", sort("custom")))
            assertTrue(task.ok)
            assertEquals(1, host.sorts.size)
            f.fire(0)
            assertEquals(Triple("pl-1", "custom", true), host.sorts.last())
            host.writeFailure = true
            assertTrue(registry.executeDirect("modify_playlist", sort("year")).outcomeUnknown)
        }
    }

    @Test
    fun `diagnostics gives evidence based suggestions and preserves missing data`() {
        val registry = AuraToolRegistry(sampleLibrary(), FakeAuraHostActions())
        val unknown = registry.describePlaybackDiagnostics(HostPlaybackDiagnostics(null, null, null, null, null, null, null, null, null,
            listOf("音频引擎")))
        assertTrue(unknown.contains("未能读取：音频引擎"))
        assertFalse(unknown.contains("引擎音量为 0"))
        assertFalse(unknown.contains("可能存在降采样"))
        val reported = registry.describePlaybackDiagnostics(HostPlaybackDiagnostics("Paused", "Wasapi", 0f,
            HostOutputDevices("gone", emptyList()), 48000, 2, "Float32", "DeviceIsBusy", HostTrackFormat(96000, 24)))
        listOf("音量为 0", "设备正忙", "可能存在降采样", "非硬件测量", "当前设备不在可用输出列表").forEach {
            assertTrue(reported.contains(it), reported)
        }
        assertTrue(registry.executeDirect("diagnose_playback", JSONObject()).ok)
    }

    private fun scheduled(name: String, args: JSONObject) = JSONObject().put("action", "start").put("seconds", 60)
        .put("tool_name", name).put("arguments", args)

    private class FakeAuraHostActions : AuraHostActions {
        override fun readTrackCover(track: SavedPlaylistTrack): Result<HostTrackCover> = Result.failure(UnsupportedOperationException())
        override fun writeTrackCover(expected: HostTrackCover, asset: CoverAsset): Result<HostMetadataWriteOutcome> = Result.failure(UnsupportedOperationException())
        override fun removeLibraryTracks(tracks: List<SavedPlaylistTrack>): Result<Int> = Result.failure(UnsupportedOperationException())
        override fun relocateLibraryTrack(track: SavedPlaylistTrack, destination: String): Result<Unit> = Result.failure(UnsupportedOperationException())
        override fun readMetadataGenres() = Result.success(listOf(HostMetadataGenre("Pop", listOf("Pop"))))
        override fun readTrackMetadata(track: SavedPlaylistTrack) = Result.success(HostTrackMetadata(track, emptyMap(), 10, "0", track.id))
        override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>) = Result.success(HostMetadataWriteOutcome(true, "已写入"))
        var output = HostOutputDevices("system", listOf(HostOutputDevice("system", "系统默认", "系统默认", true, false)))
        var deviceFailure = false
        var writeFailure = false
        val selectedDevices = mutableListOf<String>()
        val sorts = mutableListOf<Triple<String, String, Boolean>>()
        override fun readOutputDevices(): Result<HostOutputDevices> =
            if (deviceFailure) Result.failure(IllegalStateException("device failure")) else Result.success(output)
        override fun selectOutputDevice(deviceId: String): Result<String> {
            selectedDevices.add(deviceId)
            return if (writeFailure) Result.failure(IllegalStateException("write failure")) else Result.success("已切换:$deviceId")
        }
        override fun readPlaybackDiagnostics() = Result.success(HostPlaybackDiagnostics("Playing", "Wasapi", 0.5f,
            output, 48000, 2, "Float32", null, HostTrackFormat(48000, 24)))
        override fun sortNativePlaylist(playlistId: String, sortBy: String, descending: Boolean): Result<String> {
            sorts.add(Triple(playlistId, sortBy, descending))
            return if (writeFailure) Result.failure(IllegalStateException("write failure")) else Result.success("已保存排序:$sortBy")
        }
        val controls = mutableListOf<String>()
        val favoriteTrackIds = mutableListOf<List<String>>()
        var jumps = 0
        var queue = HostQueueSnapshot("Circle", "列表循环", 0, emptyList())
        fun effectCount() = controls.size + favoriteUpdates.size + createdPlaylists.size + deletedPlaylistIds.size +
            addedFolders.size + removedFolders.size + clearQueueCalls + jumps + selectedDevices.size + sorts.size
        val createdPlaylists = mutableListOf<String>()
        val deletedPlaylistIds = mutableListOf<String>()
        val favoriteUpdates = mutableListOf<Pair<Int, Boolean>>()
        val addedFolders = mutableListOf<String>()
        val removedFolders = mutableListOf<String>()
        var clearQueueCalls = 0

        override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?): Result<String> {
            controls.add(action)
            return Result.success("ok:$action:mode=$mode")
        }

        override fun readPlaybackStatus(): HostPlaybackStatus =
            HostPlaybackStatus("Playing", 1.0f, "Circle", "列表循环", 0, 2)
        override fun readCurrentQueue() = queue

        override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean): Result<QueuePlayOutcome> =
            Result.success(QueuePlayOutcome(tracks.size))

        override fun appendTracksToQueue(tracks: List<SavedPlaylistTrack>): Result<Int> = Result.success(tracks.size)
        override fun playTrackNext(track: SavedPlaylistTrack): Result<Unit> = Result.success(Unit)
        override fun removeTracksFromQueue(tracks: List<SavedPlaylistTrack>): Result<Int> = Result.success(tracks.size)
        override fun moveQueueItem(fromIndex: Int, toIndex: Int): Result<Unit> = Result.success(Unit)
        override fun playQueueIndex(index: Int): Result<Unit> { jumps++; return Result.success(Unit) }
        override fun clearPlaybackQueue(): Result<Unit> {
            clearQueueCalls++
            return Result.success(Unit)
        }

        override fun listNativePlaylists(): Result<List<HostPlaylistSummary>> = Result.success(
            listOf(HostPlaylistSummary("pl-1", "夜晚歌单", "安静", 1_700_000_000_000L, 2))
        )

        override fun getNativePlaylistTracks(playlistId: String): Result<List<SavedPlaylistTrack>> = Result.success(
            listOf(SavedPlaylistTrack("1", "晴天", "周杰伦", "叶惠美", "周杰伦", "D:/Music/qingtian.flac", true))
        )

        override fun createNativePlaylist(title: String, description: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistSaveOutcome> {
            createdPlaylists.add(title)
            return Result.success(NativePlaylistSaveOutcome(title, tracks.size, 0))
        }

        override fun addTracksToNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistEditOutcome> =
            Result.success(NativePlaylistEditOutcome(playlistId, "夜晚歌单", tracks.size))

        override fun removeTracksFromNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistEditOutcome> =
            Result.success(NativePlaylistEditOutcome(playlistId, "夜晚歌单", tracks.size))

        override fun updateNativePlaylist(playlistId: String, newTitle: String?, newDescription: String?): Result<HostPlaylistSummary> =
            Result.success(HostPlaylistSummary(playlistId, newTitle ?: "夜晚歌单", newDescription ?: "", 0L, 2))

        override fun deleteNativePlaylist(playlistId: String): Result<String> {
            deletedPlaylistIds.add(playlistId)
            return Result.success("夜晚歌单")
        }

        override fun setTracksFavorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean): Result<Int> {
            favoriteTrackIds.add(tracks.map { it.id })
            favoriteUpdates.add(tracks.size to favorite)
            return Result.success(tracks.size)
        }

        override fun listHostFolders(): Result<List<HostLibraryFolder>> = Result.success(
            listOf(HostLibraryFolder("file:///D:/Music", "D:/Music", 1_700_000_000_000L, true, ""))
        )

        override fun addLibraryFolder(folderPath: String, customName: String, scanImmediately: Boolean): Result<HostLibraryFolder> {
            addedFolders.add(folderPath)
            return Result.success(HostLibraryFolder("file:///$folderPath", folderPath, 0L, true, customName))
        }

        override fun removeLibraryFolder(folderPathOrVri: String, removeTracksFromLibrary: Boolean): Result<String> {
            removedFolders.add(folderPathOrVri)
            return Result.success(folderPathOrVri)
        }

        override fun triggerLibraryScan(rebuild: Boolean): Result<String> =
            Result.success(if (rebuild) "rebuilt" else "refreshed")

        override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean): Result<ScanPathsOutcome> =
            Result.success(ScanPathsOutcome(rawPaths.size, rawPaths.size, rawPaths.size, rereadExisting))
    }
}
