package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuraToolRegistryTest {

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
            byNormalizedPath = behaviors.associateBy { SpwHostDataBridge.normalizePathKey(it.path) },
            hasListenTableData = true
        )
        return LibraryService(
            permissionChecker = { true },
            tracksLoader = { tracks },
            currentMediaProvider = { tracks.first() },
            isPlayingProvider = { true },
            queueSnapshotProvider = { queueSnapshot },
            behaviorSnapshotProvider = { behaviorSnapshot }
        )
    }

    @Test
    fun `tools schema exposes all 7 built-in tools`() {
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
                "get_listening_stats",
                "search_tracks",
                "sample_tracks",
                "propose_playlist"
            ),
            names
        )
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
        assertTrue(invalidProposal.contains("未能匹配"))

        val validProposal = registry.executeTool(
            "propose_playlist",
            JSONObject()
                .put("title", "经典华语")
                .put("description", "青春回忆")
                .put("track_indices", JSONArray().put(1).put(3).put(1).put(999)),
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
}
