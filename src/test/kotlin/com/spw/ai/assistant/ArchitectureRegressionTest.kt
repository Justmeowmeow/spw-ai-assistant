package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ArchitectureRegressionTest {
    @Test
    fun `cancelling final streaming keeps visible body and rejects later increments`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                events.onDraft("已准备好回答。")
                events.onActivity(ConversationActivity("已准备好回答。", isRoundText = true))
                events.onDelta("已经显示的正文")
                entered.countDown()
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                events.onDelta("迟到增量")
                return ConversationResult(ChatReply("已经显示的正文迟到增量", null), emptyList())
            }
        }
        val ui = controller(TestWorkspace.directory("final-stream-cancel-"), engine)
        try {
            ui.sendMessage("解释一下")
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val shown = ui.messages.last { it.role == "assistant" }
            assertTrue(ui.isBusy)
            assertEquals("已经显示的正文", shown.content)
            ui.stopCurrentRequest()
            release.countDown()
            ui.awaitWorkerForTest()
            val stopped = ui.messages.single { it.id == shown.id }
            assertEquals(shown.content, stopped.content)
            assertEquals("已准备好回答。", stopped.activities.single().text)
            assertFalse(ui.messages.any { it.content.contains("迟到") })
        } finally { release.countDown(); ui.dispose() }
    }

    @Test
    fun `controller keeps unclassified tool round text out of body before classification and cancellation`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                events.onDraft("先分析曲风，再查询曲库。")
                entered.countDown()
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                events.onActivity(ConversationActivity("先分析曲风，再查询曲库。", isRoundText = true))
                events.onDelta("迟到的正文")
                return ConversationResult(ChatReply("迟到的正文", null), emptyList())
            }
        }
        val ui = controller(TestWorkspace.directory("draft-process-cancel-"), engine)
        try {
            ui.sendMessage("推荐一些歌曲")
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val pending = ui.messages.last { it.role == "assistant" }
            assertEquals("", pending.content, "收到临时文字的第一帧就不能混入正文")
            assertEquals("先分析曲风，再查询曲库。", pending.activities.single().text)
            ui.stopCurrentRequest()
            release.countDown()
            ui.awaitWorkerForTest()
            ui.awaitIoForTest()
            assertEquals("", ui.messages.last { it.role == "assistant" }.content)
            assertFalse(ui.messages.any { it.content.contains("迟到") })
        } finally { release.countDown(); ui.dispose() }
    }

    @Test
    fun `process preserves text tool order final reply and original reasoning timing`() {
        var now = 1000L
        val stream = StreamingReplyBuffer(clock = { now })
        assertTrue(stream.takeForDisplay())
        assertFalse(stream.takeForDisplay())
        stream.appendReasoning("先确认专辑。")
        now = 1400L
        stream.appendReasoning("再核对曲序。")
        now = 1600L
        stream.appendActivity(ConversationActivity("我会读取这张专辑。"))
        val tool = ConversationActivity("检索歌曲", "call", "search_tracks", ActivityStatus.RUNNING)
        stream.appendActivity(tool)
        assertEquals("", stream.text())
        assertEquals(3, stream.activities().size)
        assertTrue(stream.activities()[1].text.contains("我会读取这张专辑。"))
        stream.appendActivity(tool.copy(status = ActivityStatus.COMPLETE))
        now = 2000L
        stream.appendReasoning("已找到真实曲目。")
        stream.appendContent("已生成歌单。")
        assertEquals(listOf("", "", "search_tracks", ""), stream.activities().map { it.toolName })
        assertEquals(ActivityStatus.COMPLETE, stream.activities()[2].status)
        assertEquals("已生成歌单。", stream.text())
        assertFalse(stream.activities().any { it.text.contains("已生成歌单。") })
        stream.appendActivity(tool.copy(status = ActivityStatus.COMPLETE))
        assertEquals("已生成歌单。", stream.text(), "后续状态更新不能清空已经显示的正文")
        assertEquals("先确认专辑。再核对曲序。已找到真实曲目。", stream.reasoning())
        assertEquals(1000L, stream.duration(final = true))
        now = 8000L
        assertEquals(1000L, stream.duration(final = true))
    }

    @Test
    fun `controller persists ordered activity without mixing commentary into final reply`() {
        val dir = TestWorkspace.directory("activity-controller-")
        val tool = ConversationActivity("检索歌曲", "call", "search_tracks", ActivityStatus.RUNNING)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                events.onReasoningDelta("先确认曲目。")
                events.onActivity(ConversationActivity("正在读取专辑。"))
                events.onActivity(tool)
                events.onActivity(tool.copy(status = ActivityStatus.COMPLETE))
                events.onReasoningDelta("再整理歌单。")
                events.onDelta("已经完成。")
                return ConversationResult(ChatReply("已经完成。", null), emptyList())
            }
        }
        val ui = controller(dir, engine)
        try {
            ui.sendMessage("播放专辑")
            ui.awaitWorkerForTest()
            ui.awaitIoForTest()
            val message = ui.messages.last { it.role == "assistant" }
            assertEquals("已经完成。", message.content)
            assertEquals(listOf("", "", "search_tracks", ""), message.activities.map { it.toolName })
            assertEquals(ActivityStatus.COMPLETE, message.activities[2].status)
            val saved = LocalDataStore(dir).loadChatSessions().activeSession()!!.displayMessages.last()
            assertEquals(message.activities, saved.activities)
            assertEquals(message.content, saved.content)
        } finally { ui.dispose() }
    }

    @Test
    fun `cancelled activity cannot remain running or accept late tool success`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val tool = ConversationActivity("播放控制", "call", "control_playback", ActivityStatus.RUNNING)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                events.onActivity(tool)
                entered.countDown()
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                events.onActivity(tool.copy(status = ActivityStatus.COMPLETE))
                return ConversationResult(ChatReply("late", null), emptyList())
            }
        }
        val ui = controller(TestWorkspace.directory("activity-cancel-"), engine)
        try {
            ui.sendMessage("播放")
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertEquals(ActivityStatus.RUNNING, ui.messages.last().activities.single().status)
            ui.stopCurrentRequest()
            release.countDown()
            ui.awaitWorkerForTest()
            assertEquals(ActivityStatus.UNKNOWN, ui.messages.last { it.activities.isNotEmpty() }.activities.single().status)
            assertFalse(ui.messages.any { it.content == "late" })
        } finally { release.countDown(); ui.dispose() }
    }

    @Test
    fun `host hook failure must not be reported as missing permission`() {
        val failed = embeddedUiStatusMessage(EmbeddedUiHooks.InstallState.HOOK_FAILED)
        assertTrue(failed.contains("已获授权"))
        assertTrue(failed.contains("版本是否兼容"))
        assertFalse(failed.contains("请授予"))
        assertTrue(embeddedUiStatusMessage(EmbeddedUiHooks.InstallState.PERMISSION_DENIED).contains("请授予"))
        assertTrue(embeddedUiStatusMessage(null).contains("先启用"))
        assertTrue(embeddedUiStatusMessage(EmbeddedUiHooks.InstallState.INACTIVE).contains("先启用"))
        assertEquals("Aura 已启用", embeddedUiStatusMessage(EmbeddedUiHooks.InstallState.ACTIVE))
    }

    @Test
    fun `host Result failure after effect remains unknown and cannot execute twice`() {
        val library = testLibrary({ true }, { emptyList() })
        var calls = 0
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun deleteNativePlaylist(playlistId: String): Result<String> {
                calls++ // 模拟宿主接受变更后，返回路径中断。
                return Result.failure(IllegalStateException("fixture"))
            }
        }
        val registry = AuraToolRegistry(library, host)
        val id = registry.executeDirect("delete_playlist", JSONObject().put("playlist_id", "fixture")).pendingAction!!.id
        repeat(2) {
            val result = registry.confirmAction(id)
            assertEquals(PendingHostActionStatus.UNKNOWN, result.pendingAction!!.status)
            assertTrue(result.outcomeUnknown)
            assertTrue(result.message.contains("勿重复执行"))
        }
        assertEquals(1, calls)
        assertFalse(registry.executeDirect("delete_playlist", JSONObject()).outcomeUnknown)
    }

    @Test
    fun `scan and folder results distinguish host failure from stale cache after success`() {
        var cacheFails = false
        var scanFails = false
        val library = testLibrary({ true }, { if (cacheFails) error("fixture") else listOf(track("A")) })
            .apply { ensureLoaded() }
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun triggerLibraryScan(rebuild: Boolean) = if (scanFails) Result.failure(IllegalStateException("fixture")) else Result.success("已触发扫描")
            override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean) = Result.success(ScanPathsOutcome(1, 1, 1, rereadExisting))
            override fun addLibraryFolder(folderPath: String, customName: String, scanImmediately: Boolean) =
                Result.success(HostLibraryFolder(folderPath, folderPath, 0, true, customName))
            override fun removeLibraryFolder(folderPathOrVri: String, removeTracksFromLibrary: Boolean) = Result.success(folderPathOrVri)
        }
        val registry = AuraToolRegistry(library, host)
        cacheFails = true
        val results = listOf(
            registry.executeDirect("scan_library", JSONObject()),
            registry.executeDirect("scan_library", JSONObject().put("mode", "paths").put("paths", JSONArray().put("C:/fixture"))),
            registry.executeDirect("add_library_folder", JSONObject().put("folder_path", "C:/fixture")),
            registry.confirmAction(registry.executeDirect("remove_library_folder", JSONObject().put("folder_path", "C:/fixture")).pendingAction!!.id))
        for (result in results) {
            assertTrue(result.ok)
            assertTrue(result.message.contains("缓存刷新失败"))
            assertTrue(result.message.contains("1 首，可能已过期"))
        }
        assertEquals(1, library.getCachedCount())
        scanFails = true
        for (mode in listOf("refresh", "rebuild")) {
            val failed = registry.executeDirect("scan_library", JSONObject().put("mode", mode))
            assertFalse(failed.ok)
            assertTrue(failed.outcomeUnknown)
            assertFalse(failed.message.contains("缓存已刷新"))
        }
    }

    @Test
    fun `folder query failure is not zero folders and missing playlist read cannot bypass duplicate checks`() {
        val library = testLibrary({ true }, { listOf(track("sub/A")) }).apply { ensureLoaded() }
        var created = 0
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun listHostFolders(): Result<List<HostLibraryFolder>> = Result.failure(IllegalStateException("fixture"))
            override fun listNativePlaylists(): Result<List<HostPlaylistSummary>> = Result.failure(IllegalStateException("fixture"))
            override fun createNativePlaylist(title: String, description: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistSaveOutcome> {
                created++
                return Result.success(NativePlaylistSaveOutcome(title, tracks.size, 0))
            }
        }
        val registry = AuraToolRegistry(library, host)
        val folders = registry.executeDirect("list_library_folders", JSONObject())
        assertTrue(folders.message.contains("数量未知"))
        assertFalse(folders.message.contains("0 个"))
        val batch = registry.executeDirect("create_playlists_by_subfolders", JSONObject().put("parent_folder", "C:/fixtures"))
        assertFalse(batch.ok)
        assertFalse(batch.outcomeUnknown)
        assertEquals(0, created)
    }

    @Test
    fun `preset initialization returns the created or competing document without recursive reads`() {
        val dir = TestWorkspace.directory("preset-init-reads-")
        var reads = 0
        var writes = 0
        var contents: String? = null
        val access = object : JsonFileAccess {
            override fun read(path: Path): String? { reads++; return contents }
            override fun writeAtomic(path: Path, content: String) { writes++; contents = content }
        }
        val store = LocalDataStore(dir, access)
        val state = store.loadPresets(settings())
        assertEquals(2, reads)
        assertEquals(1, writes)
        val competing = VersionedJsonDocument(dir.resolve("presets.json"), 1, access)
        val result = competing.initializeIfMissing(JSONObject().put("unexpected", true)) as JsonLoadResult.Loaded
        assertEquals(state.activePresetId, result.value.getString("activePresetId"))
        assertEquals(3, reads)
        assertEquals(1, writes)
        contents = "{broken"
        assertEquals(JsonLoadResult.Corrupt, competing.initializeIfMissing(JSONObject()))
        assertTrue(competing.warning()!!.contains("损坏"))
        assertEquals(1, writes)
    }

    @Test
    fun `coordinator callbacks do not hold its private state lock`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val coordinator = ConversationCoordinator(object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents) =
                ConversationResult(ChatReply("done", null), emptyList())
        })
        try {
            val handle = coordinator.submit("fixture", "test", settings(), 2000, { ConversationEvents() },
                { CompletableFuture.supplyAsync { coordinator.exportHistory() }.get(1, TimeUnit.SECONDS) },
                { _, _ -> entered.countDown(); check(release.await(3, TimeUnit.SECONDS)) }, { _, _ -> })!!
            assertTrue(entered.await(2, TimeUnit.SECONDS))
            CompletableFuture.runAsync {
                coordinator.restoreHistory(listOf(JSONObject().put("role", "user").put("content", "new session")))
            }.get(1, TimeUnit.SECONDS)
            assertFalse(coordinator.isBusy)
            release.countDown()
            assertEquals("done", handle.completion.get(2, TimeUnit.SECONDS).text)
            assertEquals("new session", coordinator.exportHistory().single().getString("content"))
        } finally { release.countDown(); coordinator.close() }
    }

    @Test
    fun `session save failures are visible across branches and a later successful save clears warning`() {
        val dir = TestWorkspace.directory("session-save-failure-")
        var fail = false
        val access = object : JsonFileAccess {
            override fun read(path: Path) = NioJsonFileAccess.read(path)
            override fun writeAtomic(path: Path, content: String) {
                if (fail && path.fileName.toString() == "chat_history.json") throw java.io.IOException("private fixture")
                NioJsonFileAccess.writeAtomic(path, content)
            }
        }
        val controller = controller(dir, object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents) = ConversationResult(ChatReply("done", null), emptyList())
        }, access)
        try {
            assertTrue(controller.sendChatFromBridge("fixture").isSuccess)
            controller.awaitIoForTest()
            val original = Files.readString(dir.resolve("chat_history.json"))
            val id = controller.activeSessionId
            fail = true
            for (change in listOf<() -> Unit>(
                { controller.renameSession(id, "changed") },
                { controller.startNewSession(); controller.switchSession(id) },
                { controller.clearConversation() })) {
                change()
                controller.awaitIoForTest()
                assertTrue(controller.storageWarnings.any { it.contains("会话未能保存") })
                assertEquals(StatusTone.ERROR, controller.statusTone)
                assertEquals(original, Files.readString(dir.resolve("chat_history.json")))
            }
            fail = false
            controller.clearConversation()
            controller.awaitIoForTest()
            assertFalse(controller.storageWarnings.any { it.contains("会话未能保存") })
            assertTrue(LocalDataStore(dir).loadChatSessions().sessions.isEmpty())
        } finally { controller.dispose() }
    }

    @Test
    fun `coordinator owns history rollback copies and retention across requests`() {
        val seen = mutableListOf<List<String>>()
        val coordinator = ConversationCoordinator(object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                seen.add(request.history.map { it.getString("content") })
                return ConversationResult(ChatReply("reply", null), request.history + listOf(
                    JSONObject().put("role", "user").put("content", request.prompt),
                    JSONObject().put("role", "assistant").put("content", "reply")))
            }
        }, ConversationPolicy(historyLimit = 4))
        val original = listOf(
            JSONObject().put("role", "user").put("content", "question1"),
            JSONObject().put("role", "assistant").put("content", "answer1"),
            JSONObject().put("role", "user").put("content", "question2"),
            JSONObject().put("role", "assistant").put("content", "answer2"))
        try {
            coordinator.restoreHistory(original)
            original.first().put("content", "changed outside coordinator")
            coordinator.rollbackLastTurn("question2")
            val exported = coordinator.exportHistory()
            assertEquals(listOf("question1", "answer1"), exported.map { it.getString("content") })
            exported.first().put("content", "changed exported copy")
            for (prompt in listOf("question2", "question3")) {
                coordinator.submit("session", prompt, settings(), 2000, { ConversationEvents() }, {}, { _, _ -> }, { _, _ -> })!!
                    .completion.get(3, TimeUnit.SECONDS)
            }
            assertEquals(listOf("question1", "answer1"), seen.first())
            assertEquals(listOf("question2", "reply", "question3", "reply"),
                coordinator.exportHistory().map { it.getString("content") })
        } finally { coordinator.close() }
    }

    @Test
    fun `shared host boundary serializes writes without blocking reads`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val calls = AtomicInteger()
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun clearPlaybackQueue(): Result<Unit> {
                calls.incrementAndGet()
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                return Result.success(Unit)
            }
            override fun readCurrentQueue(): HostQueueSnapshot? = null
        }
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { emptyList() })
        val registry = AuraToolRegistry(library, host)
        val scoped = registry.forSnapshot(library.snapshot())
        val first = CompletableFuture.supplyAsync { registry.hostActions.clearPlaybackQueue() }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val second = CompletableFuture.supplyAsync { secondStarted.countDown(); scoped.hostActions.clearPlaybackQueue() }
            assertTrue(secondStarted.await(3, TimeUnit.SECONDS))
            assertFailsWith<java.util.concurrent.TimeoutException> { second.get(100, TimeUnit.MILLISECONDS) }
            assertEquals(1, calls.get())
            assertEquals(null, CompletableFuture.supplyAsync { scoped.hostActions.readCurrentQueue() }.get(1, TimeUnit.SECONDS))
            release.countDown()
            assertTrue(first.get(3, TimeUnit.SECONDS).isSuccess)
            assertTrue(second.get(3, TimeUnit.SECONDS).isSuccess)
            assertEquals(2, calls.get())
        } finally { release.countDown() }
    }

    @Test
    fun `validation exceptions fail before execution and one broken subscriber cannot block others`() {
        val service = HostActionService()
        val states = mutableListOf<PendingHostActionStatus>()
        var calls = 0
        service.observe { error("subscriber fixture") }.use {
            service.observe { states.add(it.status) }.use {
                val action = service.register(pending(), validate = { error("validation fixture") }) {
                    calls++
                    DirectToolResult(true, "done")
                }
                val result = service.confirm(action.id)
                assertEquals(PendingHostActionStatus.FAILED, result.pendingAction!!.status)
                assertEquals(listOf(PendingHostActionStatus.EXECUTING, PendingHostActionStatus.FAILED), states)
                assertEquals(0, calls)
                assertFalse(service.confirm(action.id).ok)
                assertEquals(0, calls)
            }
        }
    }

    @Test
    fun `file failures retain their cause and programming errors are not reported as unreadable files`() {
        val dir = TestWorkspace.directory("document-diagnostics-")
        val failure = java.nio.file.AccessDeniedException("private fixture path")
        val access = object : JsonFileAccess {
            override fun read(path: Path): String? = throw failure
            override fun writeAtomic(path: Path, content: String) = error("must not write")
        }
        val document = VersionedJsonDocument(dir.resolve("fixture.json"), 1, access)
        assertSame(failure, (document.load() as JsonLoadResult.IoFailure).cause)
        assertTrue(document.warning()!!.contains("无法读取"))
        assertFalse(document.warning()!!.contains("private fixture path"))
        val bug = object : JsonFileAccess {
            override fun read(path: Path): String? = error("reader bug")
            override fun writeAtomic(path: Path, content: String) = error("must not write")
        }
        assertFailsWith<IllegalStateException> { VersionedJsonDocument(dir.resolve("bug.json"), 1, bug).load() }
    }

    @Test
    fun `blocking resource cleanup cannot block logical cancellation or the waiting caller`() {
        val started = CountDownLatch(1)
        val cleanupStarted = CountDownLatch(1)
        val releaseCleanup = CountDownLatch(1)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                request.cancellation.onCancel { cleanupStarted.countDown(); releaseCleanup.await(3, TimeUnit.SECONDS) }
                started.countDown()
                CountDownLatch(1).await()
                error("unreachable")
            }
        }
        val coordinator = ConversationCoordinator(engine)
        try {
            val handle = coordinator.submit("fixture", "test", settings(), 2000, { ConversationEvents() }, {}, { _, _ -> }, { _, _ -> })!!
            assertTrue(started.await(3, TimeUnit.SECONDS))
            CompletableFuture.runAsync { coordinator.cancel(handle) }.get(1, TimeUnit.SECONDS)
            assertFailsWith<java.util.concurrent.ExecutionException> { handle.completion.get(1, TimeUnit.SECONDS) }
            assertTrue(cleanupStarted.await(3, TimeUnit.SECONDS))
            assertFalse(coordinator.isBusy)
        } finally { releaseCleanup.countDown(); coordinator.close() }
    }

    @Test
    fun `request queries and selections retain one snapshot across refresh`() {
        var tracks = listOf(track("A"), track("B"))
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { tracks }).apply { ensureLoaded() }
        val rootRegistry = AuraToolRegistry(library)
        val registry = rootRegistry.forSnapshot(library.snapshot())
        assertSame(rootRegistry.hostActions, registry.hostActions)
        assertSame(rootRegistry.actionService, registry.actionService)
        tracks = tracks.reversed()
        library.ensureLoaded(forceRefresh = true)
        assertTrue(registry.executeDirect("search_tracks", JSONObject().put("query", "A")).message.contains("#1 A"))
        val proposal = registry.executeDirect("propose_playlist", JSONObject().put("track_indices", JSONArray().put(1)))
        assertEquals("A", proposal.proposal!!.tracks.single().item.id)
        val partial = registry.executeDirect("propose_playlist", JSONObject().put("track_indices", JSONArray().put(1).put(99)))
        assertFalse(partial.ok)
        assertEquals(null, partial.proposal)
    }

    @Test
    fun `ambiguous current identity expires prepared mutation`() {
        var tracks = listOf(track("A"))
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { tracks }).apply { ensureLoaded() }
        val registry = AuraToolRegistry(library)
        val action = registry.executeDirect("modify_playlist", JSONObject().put("playlist_id", "fixture")
            .put("action", "remove_tracks").put("track_indices", JSONArray().put(1))).pendingAction!!
        tracks = listOf(track("A"), track("A"))
        library.ensureLoaded(forceRefresh = true)
        assertEquals(PendingHostActionStatus.EXPIRED, registry.confirmAction(action.id).pendingAction!!.status)
    }

    @Test
    fun `action waiting for mutation serialization rechecks expiry before execution`() {
        val now = java.util.concurrent.atomic.AtomicLong(0)
        val service = HostActionService(HostActionPolicy(validityMs = 10), clock = now::get)
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val calls = AtomicInteger()
        val blocker = CompletableFuture.runAsync { service.mutate { held.countDown(); release.await(3, TimeUnit.SECONDS) } }
        assertTrue(held.await(3, TimeUnit.SECONDS))
        val action = service.register(pending()) { calls.incrementAndGet(); DirectToolResult(true, "done") }
        val subscription = service.observe { if (it.id == action.id && it.status == PendingHostActionStatus.EXECUTING) entered.countDown() }
        val confirmation = CompletableFuture.supplyAsync { service.confirm(action.id) }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            now.set(11)
        } finally { release.countDown(); subscription.close() }
        blocker.get(3, TimeUnit.SECONDS)
        assertEquals(PendingHostActionStatus.EXPIRED, confirmation.get(3, TimeUnit.SECONDS).pendingAction!!.status)
        assertEquals(0, calls.get())
    }

    @Test
    fun `failure observer cannot strand waiting conversation caller`() {
        val coordinator = ConversationCoordinator(object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult = error("fixture")
        })
        try {
            val handle = coordinator.submit("fixture", "test", settings(), 2000, { ConversationEvents() }, {}, { _, _ -> },
                { _, _ -> error("observer fixture") })!!
            assertFailsWith<java.util.concurrent.ExecutionException> { handle.completion.get(3, TimeUnit.SECONDS) }
            assertFalse(coordinator.isBusy)
        } finally { coordinator.close() }
    }

    private fun track(id: String) = MediaItem(id, "fixture", "", "", "C:/fixtures/$id.flac", id,
        2020, "", 1, 1000L, true, true)

    private fun settings() = AiSettings(providerId = ApiProvider.OLLAMA.id,
        baseUrl = ApiProvider.OLLAMA.defaultBaseUrl, apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 10)

    private fun pending() = PendingHostAction(toolName = "fixture", title = "fixture", summary = "fixture", argsJson = "{}")

    @Test
    fun `confirmation freezes tracks and arguments across refresh and ignores forged display arguments`() {
        var tracks = listOf(track("A"), track("B"))
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { tracks }).apply { ensureLoaded() }
        var actual = emptyList<String>()
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun removeTracksFromNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>): Result<NativePlaylistEditOutcome> {
                actual = tracks.map { it.id }
                return Result.success(NativePlaylistEditOutcome(playlistId, "fixture", tracks.size))
            }
        }
        val registry = AuraToolRegistry(library, host)
        val args = JSONObject().put("playlist_id", "fixture").put("action", "remove_tracks")
            .put("track_indices", JSONArray().put(1))
        val action = registry.executeDirect("modify_playlist", args).pendingAction!!
        assertTrue(action.summary.contains("A"))
        args.put("track_indices", JSONArray().put(2))
        tracks = tracks.reversed()
        library.ensureLoaded(forceRefresh = true)
        assertTrue(registry.executeConfirmedAction(action.copy(argsJson = args.toString())).ok)
        assertEquals(listOf("A"), actual)
    }

    @Test
    fun `missing or ambiguous frozen targets expire without a host mutation`() {
        var tracks = listOf(track("A"))
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { tracks }).apply { ensureLoaded() }
        val registry = AuraToolRegistry(library)
        val action = registry.executeDirect("modify_playlist", JSONObject().put("playlist_id", "fixture")
            .put("action", "remove_tracks").put("track_indices", JSONArray().put(1))).pendingAction!!
        tracks = listOf(track("B"))
        library.ensureLoaded(forceRefresh = true)
        val result = registry.executeConfirmedAction(action)
        assertEquals(PendingHostActionStatus.EXPIRED, result.pendingAction!!.status)
        assertFalse(result.ok)
    }

    @Test
    fun `one action admits exactly one execution under concurrent confirmation`() {
        val service = HostActionService()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val action = service.register(pending()) {
            calls.incrementAndGet()
            entered.countDown()
            assertTrue(release.await(3, TimeUnit.SECONDS))
            DirectToolResult(true, "done")
        }
        val first = CompletableFuture.supplyAsync { service.confirm(action.id) }
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            val second = CompletableFuture.supplyAsync { service.confirm(action.id) }.get(2, TimeUnit.SECONDS)
            assertEquals(PendingHostActionStatus.EXECUTING, second.pendingAction!!.status)
            assertEquals(PendingHostActionStatus.EXECUTING, service.cancel(action.id)!!.status)
            assertEquals(1, calls.get())
        } finally { release.countDown() }
        assertTrue(first.get(3, TimeUnit.SECONDS).ok)
        assertTrue(service.confirm(action.id).ok)
        assertEquals(1, calls.get())
    }

    @Test
    fun `expired cancelled unknown and fabricated actions cannot be executed again`() {
        var now = 0L
        val service = HostActionService(HostActionPolicy(validityMs = 10), clock = { now })
        var calls = 0
        val expired = service.register(pending()) { calls++; DirectToolResult(true, "done") }
        now = 10
        assertEquals(PendingHostActionStatus.EXPIRED, service.confirm(expired.id).pendingAction!!.status)
        val cancelled = service.register(pending()) { calls++; DirectToolResult(true, "done") }
        service.cancel(cancelled.id)
        assertFalse(service.confirm(cancelled.id).ok)
        val unknown = service.register(pending()) { calls++; error("host disconnected after mutation") }
        assertEquals(PendingHostActionStatus.UNKNOWN, service.confirm(unknown.id).pendingAction!!.status)
        assertFalse(service.confirm(unknown.id).ok)
        assertFalse(service.confirm("fabricated").ok)
        assertEquals(1, calls)
    }

    @Test
    fun `changed queue invalidates a clear preview and boolean confirmation cannot bypass it`() {
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { emptyList() })
        var queue = listOf(SavedPlaylistTrack.fromMediaItem(track("A")))
        var calls = 0
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun readCurrentQueue() = HostQueueSnapshot("Circle", "列表循环", 0, queue)
            override fun clearPlaybackQueue(): Result<Unit> { calls++; return Result.success(Unit) }
        }
        val registry = AuraToolRegistry(library, host)
        val staged = registry.executeDirect("edit_playback_queue", JSONObject().put("action", "clear"))
        assertTrue(staged.requiresConfirmation)
        assertEquals(0, calls)
        queue = listOf(SavedPlaylistTrack.fromMediaItem(track("B")))
        val result = registry.confirmAction(staged.pendingAction!!.id)
        assertEquals(PendingHostActionStatus.EXPIRED, result.pendingAction!!.status)
        assertEquals(0, calls)
    }

    @Test
    fun `corrupt and newer preset documents survive reads and background writes`() {
        for (original in listOf("{truncated", "", "{}", "{\"presets\":[42]}", "{\"schemaVersion\":99,\"presets\":[]}")) {
            val dir = TestWorkspace.directory("protected-presets-")
            val path = dir.resolve("presets.json")
            Files.writeString(path, original)
            val store = LocalDataStore(dir)
            val fallback = store.loadPresets(settings())
            assertEquals(original, Files.readString(path))
            assertTrue(store.storageWarnings().isNotEmpty())
            assertFailsWith<IllegalStateException> { store.savePresets(fallback) }
            assertEquals(original, Files.readString(path))
        }
    }

    @Test
    fun `read failures never initialize and write failures are observable`() {
        var writes = 0
        val broken = object : JsonFileAccess {
            override fun read(path: Path): String? = throw java.io.IOException("fixture access denied")
            override fun writeAtomic(path: Path, content: String) { writes++ }
        }
        val store = LocalDataStore(TestWorkspace.directory("read-failure-"), broken)
        val fallback = store.loadPresets(settings())
        assertTrue(store.storageWarnings().isNotEmpty())
        assertFailsWith<IllegalStateException> { store.savePresets(fallback) }
        assertEquals(0, writes)
        val failWrite = object : JsonFileAccess {
            override fun read(path: Path): String? = null
            override fun writeAtomic(path: Path, content: String): Unit = throw java.io.IOException("fixture disk full")
        }
        assertFailsWith<java.io.IOException> {
            LocalDataStore(TestWorkspace.directory("write-failure-"), failWrite).loadPresets(settings())
        }
    }

    @Test
    fun `corrupt auth and history are preserved and historical executing actions restore as unknown`() {
        val dir = TestWorkspace.directory("protected-documents-")
        val authPath = dir.resolve("chatgpt_auth.json")
        val historyPath = dir.resolve("chat_history.json")
        Files.writeString(authPath, "{broken")
        Files.writeString(historyPath, "{broken")
        val auth = ChatGptAuthService(dir)
        assertFalse(auth.loadState().isSignedIn())
        assertEquals("{broken", Files.readString(authPath))
        val store = LocalDataStore(dir)
        assertTrue(store.loadChatSessions().sessions.isEmpty())
        assertFailsWith<IllegalStateException> { store.clearChatState() }
        assertEquals("{broken", Files.readString(historyPath))

        val fresh = LocalDataStore(TestWorkspace.directory("action-history-"))
        fresh.saveChatState(emptyList(), listOf(ChatDisplayMessage("Aura", "", "assistant", pendingActions = listOf(
            pending(), pending().copy(status = PendingHostActionStatus.EXECUTING)))))
        assertEquals(listOf(PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN),
            fresh.loadChatState().displayMessages.single().pendingActions.map { it.status })
    }

    @Test
    fun `invalid nested history and auth shape cannot be silently replaced`() {
        for (original in listOf("{\"sessions\":[42]}", "{\"sessions\":[{}]}", "{\"llmHistory\":[42]}")) {
            val dir = TestWorkspace.directory("invalid-history-shape-")
            val path = dir.resolve("chat_history.json")
            Files.writeString(path, original)
            val store = LocalDataStore(dir)
            assertTrue(store.loadChatSessions().sessions.isEmpty())
            assertFailsWith<IllegalStateException> { store.clearChatState() }
            assertEquals(original, Files.readString(path))
        }
        val dir = TestWorkspace.directory("invalid-auth-shape-")
        val path = dir.resolve("chatgpt_auth.json")
        Files.writeString(path, "{}")
        val auth = ChatGptAuthService(dir)
        assertFalse(auth.loadState().isSignedIn())
        assertTrue(auth.storageWarning() != null)
        assertFailsWith<IllegalStateException> { auth.signOut() }
        assertEquals("{}", Files.readString(path))
    }

    @Test
    fun `external confirmation projects the shared action terminal state into visible UI`() {
        var actions = emptyList<PendingHostAction>()
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents) = ConversationResult(
                ChatReply("fixture", null, pendingActions = actions), emptyList())
        }
        val controller = controller(TestWorkspace.directory("external-action-projection-"), engine)
        try {
            val registry = controller.toolRegistry()
            actions = listOf(registry.actionService.register(pending()) { DirectToolResult(true, "done") })
            assertTrue(controller.sendChatFromBridge("fixture").isSuccess)
            assertTrue(registry.confirmAction(actions.single().id).ok)
            val displayed = controller.messages.flatMap { it.pendingActions }.single()
            assertEquals(PendingHostActionStatus.EXECUTED, displayed.status)
            controller.awaitIoForTest()
        } finally { controller.dispose() }
    }

    @Test
    fun `timer completion follows original session and survives session switching`() {
        lateinit var ui: EmbeddedUiController
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                val registry = ui.toolRegistry().forSnapshot(LibrarySnapshot(emptyList()), request.sessionId)
                val result = registry.executeDirect("timer", JSONObject().put("action", "start").put("seconds", 1)
                    .put("tool_name", "get_library_summary").put("arguments", JSONObject()))
                check(result.ok)
                return ConversationResult(ChatReply(result.message, null), emptyList())
            }
        }
        val dir = TestWorkspace.directory("timer-session-projection-")
        ui = controller(dir, engine)
        val completed = CountDownLatch(1)
        val subscription = ui.toolRegistry().observeTimer { completed.countDown() }
        try {
            assertTrue(ui.sendChatFromBridge("稍后查询曲库").isSuccess)
            val originalId = ui.activeSessionId
            ui.startNewSession()
            val otherId = ui.activeSessionId
            assertFalse(originalId == otherId)
            assertTrue(completed.await(3, TimeUnit.SECONDS))
            assertFalse(ui.messages.any { it.content.startsWith("定时任务 ") })
            assertTrue(ui.chatSessionsState.sessions.first { it.id == originalId }.displayMessages.any { it.content.startsWith("定时任务 ") })
            ui.switchSession(originalId)
            assertTrue(ui.messages.any { it.content.startsWith("定时任务 ") })
            ui.awaitIoForTest()
            assertTrue(LocalDataStore(dir).loadChatSessions().sessions.first { it.id == originalId }.displayMessages.any { it.content.startsWith("定时任务 ") })
        } finally { subscription.close(); ui.dispose() }
    }

    private fun controller(dir: Path, engine: ConversationEngine, fileAccess: JsonFileAccess = NioJsonFileAccess): EmbeddedUiController {
        val library = testLibrary(permissionChecker = { true }, tracksLoader = { emptyList() })
        val tools = AuraToolRegistry(library)
        val client = OpenAiClient(library, tools) { error("unused") }
        return EmbeddedUiController(library, client, LocalDataStore(dir, fileAccess), ChatGptAuthService(dir),
            toastNotifier = { _, _ -> }, autoLoadOnInit = false, conversationEngine = engine, tools = tools).also {
            it.savePreset(ApiPreset("fixture", "fixture", ApiProvider.OLLAMA.id, ApiProvider.OLLAMA.defaultBaseUrl, "", "fixture"))
        }
    }

    @Test
    fun `cancelled bridge work completes its caller and cannot overwrite a new session`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                entered.countDown()
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                events.onDelta("late content")
                error("late failure")
            }
        }
        val controller = controller(TestWorkspace.directory("bridge-cancel-"), engine)
        try {
            val pending = CompletableFuture.supplyAsync { controller.sendChatFromBridge("old request") }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            controller.startNewSession()
            assertTrue(pending.get(1, TimeUnit.SECONDS).isFailure)
            release.countDown()
            controller.awaitWorkerForTest()
            assertEquals("已开启新对话", controller.statusText)
            assertFalse(controller.isBusy)
            assertFalse(controller.messages.any { it.content.contains("late") || it.content == "old request" })
        } finally { release.countDown(); controller.dispose() }
    }

    @Test
    fun `UI and bridge share admission while UI prompts retain queue semantics`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                entered.countDown()
                release.await(3, TimeUnit.SECONDS)
                return ConversationResult(ChatReply("done", null), emptyList())
            }
        }
        val controller = controller(TestWorkspace.directory("shared-admission-"), engine)
        try {
            controller.sendMessage("UI request")
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            assertTrue(controller.sendChatFromBridge("external request").isFailure)
            controller.sendMessage("queued request")
            assertEquals(listOf("queued request"), controller.queuedPrompts.map { it.text })
            controller.stopCurrentRequest()
        } finally { release.countDown(); controller.dispose() }
    }

    @Test
    fun `timeout completes a request even if it never starts running`() {
        val executor = Executors.newSingleThreadExecutor()
        val release = CountDownLatch(1)
        executor.submit { release.await() }
        val calls = AtomicInteger()
        val coordinator = ConversationCoordinator(object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                calls.incrementAndGet()
                return ConversationResult(ChatReply("unexpected", null), emptyList())
            }
        }, executor = executor)
        try {
            val handle = coordinator.submit("session", "prompt", settings(), 200,
                events = { ConversationEvents() }, onStarted = {}, onSuccess = { _, _ -> }, onFailure = { _, _ -> })!!
            assertFailsWith<java.util.concurrent.ExecutionException> { handle.completion.get(3, TimeUnit.SECONDS) }
            assertTrue(handle.request.cancellation.isCancelled)
            assertEquals(0, calls.get())
        } finally { release.countDown(); coordinator.close() }
    }

    @Test
    fun `dispose drains accepted preset writes without interrupting the writer`() {
        val dir = TestWorkspace.directory("storage-drain-")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val access = object : JsonFileAccess {
            override fun read(path: Path): String? = NioJsonFileAccess.read(path)
            override fun writeAtomic(path: Path, content: String) {
                entered.countDown()
                check(release.await(3, TimeUnit.SECONDS))
                NioJsonFileAccess.writeAtomic(path, content)
            }
        }
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult = error("not used")
        }
        val controller = controller(dir, engine, access)
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            controller.dispose()
            release.countDown()
            controller.awaitIoForTest()
            assertEquals("fixture", LocalDataStore(dir).loadPresets(settings()).activePresetId)
        } finally { release.countDown(); controller.dispose() }
    }
}
