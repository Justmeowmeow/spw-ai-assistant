package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class ArchitectureHardeningTest {
    private fun pending() = PendingHostAction(toolName = "fixture", title = "fixture", summary = "fixture", argsJson = "{}")

    private fun capturedAction(service: HostActionService): Pair<String, WeakReference<ByteArray>> {
        val payload = ByteArray(2 * 1024 * 1024)
        val reference = WeakReference(payload)
        val action = service.register(pending(), validate = { check(payload[0] == 0.toByte()); null }) {
            check(payload.last() == 0.toByte())
            DirectToolResult(true, "done")
        }
        return action.id to reference
    }

    private fun assertCollected(reference: WeakReference<*>) {
        repeat(100) {
            System.gc()
            if (reference.refersTo(null)) return
            Thread.sleep(20)
        }
        assertTrue(reference.refersTo(null), "终态记录不应继续持有执行闭包中的图片或快照")
    }

    @Test
    fun `terminal action records release frozen payload while retaining idempotent results`() {
        for (terminal in listOf("executed", "cancelled", "closed")) {
            HostActionService().use { service ->
                val (id, reference) = capturedAction(service)
                when (terminal) {
                    "executed" -> assertTrue(service.confirm(id).ok)
                    "cancelled" -> service.cancel(id)
                    "closed" -> service.close()
                }
                assertCollected(reference)
                assertEquals(terminal == "executed", service.confirm(id).ok)
            }
        }
    }

    @Test
    fun `capacity eviction revokes pending capability releases payload and updates its card`() {
        HostActionService(HostActionPolicy(retainedActions = 1)).use { service ->
            val (id, reference) = capturedAction(service)
            val notifications = mutableListOf<PendingHostAction>()
            service.observe(notifications::add).use {
                service.register(pending()) { DirectToolResult(true, "new action") }
                assertEquals(id, notifications.single().id)
                assertEquals(PendingHostActionStatus.EXPIRED, notifications.single().status)
                assertFalse(service.confirm(id).ok)
                assertCollected(reference)
            }
        }
    }

    @Test
    fun `expiry releases payload and notifies observers without another request`() {
        HostActionService(HostActionPolicy(validityMs = 100)).use { service ->
            val expired = CountDownLatch(1)
            service.observe { if (it.status == PendingHostActionStatus.EXPIRED) expired.countDown() }.use {
                val (id, reference) = capturedAction(service)
                assertTrue(expired.await(3, TimeUnit.SECONDS))
                assertCollected(reference)
                assertEquals(PendingHostActionStatus.EXPIRED, service.confirm(id).pendingAction!!.status)
            }
        }
    }

    @Test
    fun `closing service prevents confirmed work waiting for mutation lock from starting`() {
        HostActionService().use { service ->
            val locked = CountDownLatch(1)
            val release = CountDownLatch(1)
            val claimed = CountDownLatch(1)
            val writes = AtomicInteger()
            val holder = CompletableFuture.runAsync { service.mutate { locked.countDown(); release.await(3, TimeUnit.SECONDS) } }
            try {
                assertTrue(locked.await(3, TimeUnit.SECONDS))
                val action = service.register(pending()) { writes.incrementAndGet(); DirectToolResult(true, "unexpected") }
                service.observe { if (it.status == PendingHostActionStatus.EXECUTING) claimed.countDown() }.use {
                    val result = CompletableFuture.supplyAsync { service.confirm(action.id) }
                    assertTrue(claimed.await(3, TimeUnit.SECONDS))
                    service.close()
                    release.countDown()
                    assertEquals(PendingHostActionStatus.CANCELLED, result.get(3, TimeUnit.SECONDS).pendingAction!!.status)
                    assertEquals(0, writes.get())
                }
            } finally { release.countDown(); holder.get(3, TimeUnit.SECONDS) }
        }
    }

    @Test
    fun `fatal errors propagate but leave an honest nonrepeatable action result`() {
        HostActionService().use { service ->
            val validate = service.register(pending(), validate = { throw AssertionError("fixture") }) { error("unreachable") }
            assertFailsWith<AssertionError> { service.confirm(validate.id) }
            assertEquals(PendingHostActionStatus.FAILED, service.confirm(validate.id).pendingAction!!.status)
            val execute = service.register(pending()) { throw AssertionError("fixture") }
            assertFailsWith<AssertionError> { service.confirm(execute.id) }
            assertEquals(PendingHostActionStatus.UNKNOWN, service.confirm(execute.id).pendingAction!!.status)
            assertTrue(service.confirm(execute.id).outcomeUnknown)
        }
    }

    private val unusedCatalog = object : ModelCatalog {
        override fun fetchModels(settings: AiSettings): List<String> = error("unexpected catalog request")
        override fun testConnection(settings: AiSettings): String = error("unexpected catalog request")
    }

    private fun controller(dir: Path, tools: AuraToolRegistry, engine: ConversationEngine,
                           executor: ExecutorService = boundedExecutor("fixture-aux", 1, 1)): EmbeddedUiController {
        val library = LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() })
        return EmbeddedUiController(library, unusedCatalog, LocalDataStore(dir), ChatGptAuthService(dir),
            toastNotifier = { _, _ -> }, autoLoadOnInit = false, conversationEngine = engine, tools = tools,
            auxExecutor = executor).also {
            it.savePreset(ApiPreset("fixture", "fixture", ApiProvider.OLLAMA.id, ApiProvider.OLLAMA.defaultBaseUrl, "", "fixture"))
        }
    }

    @Test
    fun `complete metadata results follow visible and inactive sessions into persisted history`() {
        for (switchSession in listOf(false, true)) {
            val dir = TestWorkspace.directory("metadata-projection-")
            val tools = AuraToolRegistry(LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() }))
            val result = MetadataBatchResult(listOf(MetadataTrackResult(1, MetadataWriteStatus.VERIFIED, "verified")), "refresh fixture")
            val action = tools.actionService.register(pending().copy(toolName = "edit_track_metadata", reviewDetails = "reviewed fixture")) {
                DirectToolResult(true, "done", metadataResult = result)
            }
            val engine = object : ConversationEngine {
                override fun complete(request: ConversationRequest, events: ConversationEvents) = ConversationResult(
                    ChatReply("fixture", null, pendingActions = listOf(action)), emptyList())
            }
            val ui = controller(dir, tools, engine)
            try {
                assertTrue(ui.sendChatFromBridge("fixture").isSuccess)
                val originalId = ui.activeSessionId
                if (switchSession) ui.startNewSession()
                assertTrue(tools.confirmAction(action.id).ok)
                if (switchSession) {
                    assertTrue(ui.messages.flatMap { it.pendingActions }.isEmpty())
                    ui.switchSession(originalId)
                }
                assertEquals(result, ui.messages.flatMap { it.pendingActions }.single().metadataResult)
                ui.awaitIoForTest()
                val saved = LocalDataStore(dir).loadChatSessions().sessions.first { it.id == originalId }
                    .displayMessages.flatMap { it.pendingActions }.single()
                assertEquals(result, saved.metadataResult)
                assertEquals("reviewed fixture", saved.reviewDetails)
                assertEquals(PendingHostActionStatus.EXECUTED, saved.status)
            } finally { ui.dispose() }
        }
    }

    @Test
    fun `saturated auxiliary executor rejects promptly and resets settings busy state`() {
        val executor = boundedExecutor("fixture-saturated", 1, 1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        executor.execute { entered.countDown(); release.await(3, TimeUnit.SECONDS) }
        assertTrue(entered.await(3, TimeUnit.SECONDS))
        executor.execute { }
        val tools = AuraToolRegistry(LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() }))
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult = error("unused")
        }
        val ui = controller(TestWorkspace.directory("aux-rejection-"), tools, engine, executor)
        try {
            ui.testConnectionAsync(ui.currentEffectiveSettings())
            assertFalse(ui.settingsBusy)
            assertTrue(ui.statusText.contains("任务已满"))
            ui.fetchModelsAsync(ui.currentEffectiveSettings())
            assertFalse(ui.settingsBusy)
            assertTrue(ui.statusText.contains("任务已满"))
        } finally { release.countDown(); ui.dispose() }
    }

    @Test
    fun `snapshot registry cannot close services owned by the plugin root`() {
        val library = LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() })
        val root = AuraToolRegistry(library)
        try {
            val action = root.actionService.register(pending()) { DirectToolResult(true, "done") }
            root.forSnapshot(library.snapshot()).close()
            assertTrue(root.confirmAction(action.id).ok)
        } finally { root.close() }
        assertFailsWith<IllegalStateException> { root.actionService.register(pending()) { error("unused") } }
    }

    @Test
    fun `tool catalog distinguishes dynamic reads writes and library requirements and isolates schema mutations`() {
        val list = JSONObject().put("action", "list")
        val write = JSONObject().put("action", "write")
        assertFalse(AuraToolSchemas.writesHost("track_cover", list))
        assertTrue(AuraToolSchemas.writesHost("track_cover", write))
        assertFalse(AuraToolSchemas.writesHost("output_device", list))
        assertTrue(AuraToolSchemas.writesHost("output_device", JSONObject().put("action", "select")))
        assertFalse(AuraToolSchemas.requiresLibrary("modify_playlist", JSONObject().put("action", "rename")))
        assertTrue(AuraToolSchemas.requiresLibrary("modify_playlist", JSONObject().put("action", "remove_tracks")))
        assertFalse(AuraToolSchemas.requiresLibrary("timer", JSONObject().put("action", "list")))
        val schema = AuraToolSchemas.buildChatCompletionToolsSchema()
        val original = schema.toString()
        schema.getJSONObject(0).getJSONObject("function").put("name", "corrupt")
        assertEquals(original, AuraToolSchemas.buildChatCompletionToolsSchema().toString())
    }

    @Test
    fun `playback read failures stay distinct from empty paused and fatal conditions`() {
        val track = MediaItem("fixture", "fixture", "", "", "C:/fixture.flac", "fixture", 2020, "", 1, 1000L, false, true)
        fun library(current: () -> MediaItem?, playing: () -> Boolean = { false }, lyricsFail: Boolean = false) =
            LibraryService(permissionChecker = { true }, tracksLoader = { emptyList() }, currentMediaProvider = current,
                isPlayingProvider = playing, lyricsProvider = { if (lyricsFail) throw java.io.IOException("sensitive fixture"); emptyList() })
        assertTrue(library({ null }).getCurrentPlayingSummary().contains("当前没有"))
        assertTrue(library({ track }).getCurrentPlayingSummary().contains("暂停"))
        val unavailable = library({ throw NoSuchMethodError("fixture") }).getCurrentPlayingSummary()
        assertTrue(unavailable.contains("不可用"))
        assertFalse(unavailable.contains("当前没有"))
        val unknown = library({ track }, { throw IllegalStateException("sensitive fixture") }).getCurrentPlayingSummary()
        assertTrue(unknown.contains("无法确认播停状态"))
        assertFalse(unknown.contains("暂停"))
        assertFalse(unknown.contains("sensitive fixture"))
        assertTrue(library({ track }, lyricsFail = true).getCurrentPlayingSummary().contains("歌词读取不可用"))
        assertFailsWith<AssertionError> { library({ throw AssertionError("fixture") }).getCurrentPlayingSummary() }
    }
}
