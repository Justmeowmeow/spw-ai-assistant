@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.*

class CollaborativeControllerTest {
    private class Queue : AbstractExecutorService() {
        val tasks = ArrayDeque<Runnable>()
        var stopped = false
        override fun execute(command: Runnable) { if (stopped) throw RejectedExecutionException(); tasks.add(command) }
        fun next() = tasks.removeFirst().run()
        override fun shutdown() { stopped = true }
        override fun shutdownNow() = tasks.toMutableList().also { stopped = true; tasks.clear() }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && tasks.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }

    private class Fixture : AutoCloseable {
        val directory = TestWorkspace.directory("collaborative-controller")
        val store = LocalDataStore(directory)
        val library = testLibrary({ true }, { listOf(MediaItem("Song", "Artist", "Album", "Artist", "C:/fixture/1.flac", "1", 2000, "Pop", 1, 1000, true, false)) })
            .apply { ensureLoaded() }
        val writes = mutableListOf<Map<MetadataField, String>>()
        val host = object : AuraHostActions by SpwAuraHostActions {
            override fun readTrackMetadata(track: SavedPlaylistTrack) = Result.success(HostTrackMetadata(track,
                mapOf(MetadataField.YEAR to listOf("2020")), 100, "original", track.id))
            override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome> {
                writes.add(patch)
                return Result.success(HostMetadataWriteOutcome(true, "已核实"))
            }
            override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean) = Result.success(ScanPathsOutcome(rawPaths.size, rawPaths.size, rawPaths.size, true))
        }
        val tools = AuraToolRegistry(library, host, personalPreferences = store.personalPreferences)
        val catalog = OpenAiClient(library, tools) { "" }
        val queue = Queue()
        var reply = ChatReply("请核对", null)
        val ui = EmbeddedUiController(library, catalog, store, ChatGptAuthService(directory),
            hostPrefsLoader = { HostPreferences(reduceMotion = true) },
            legacySeedLoader = { AiSettings(providerId = ApiProvider.OLLAMA.id, baseUrl = "http://localhost", apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 10) },
            toastNotifier = { _, _ -> }, autoLoadOnInit = false, tools = tools, auxExecutor = queue,
            conversationEngine = object : ConversationEngine {
                override fun complete(request: ConversationRequest, events: ConversationEvents) = ConversationResult(reply, emptyList())
            })
        override fun close() { ui.dispose(); ui.awaitIoForTest() }
    }

    @Test
    fun `revision completed after switching sessions updates the original card and persisted history`() {
        Fixture().use { f ->
            val original = f.tools.executeDirect("edit_track_metadata", JSONObject().put("edits", JSONArray()
                .put(JSONObject().put("track_index", 1).put("fields", JSONObject().put("year", "2025"))))).pendingAction!!
            f.ui.savePreset(ApiPreset(id = "fixture", name = "fixture", providerId = ApiProvider.OLLAMA.id,
                baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture"))
            f.reply = ChatReply("请核对", null, pendingActions = listOf(original))
            assertTrue(f.ui.sendChatFromBridge("修改标签").isSuccess)
            val sourceMessage = f.ui.messages.single { it.pendingActions.isNotEmpty() }
            val source = f.ui.activeSessionId
            var completed = false
            f.ui.reviseMetadataAction(sourceMessage.id, original.id, listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "2024")))) {
                assertNull(it)
                completed = true
            }
            f.ui.startNewSession()
            f.queue.next()
            assertTrue(completed)
            assertTrue(f.ui.messages.none { it.pendingActions.isNotEmpty() })
            f.ui.switchSession(source)
            val message = f.ui.messages.single { it.pendingActions.isNotEmpty() }
            val replacement = message.pendingActions.single()
            assertTrue(replacement.id != original.id)
            assertEquals("2024", replacement.metadataPreview.single().changes.single().after)
            f.ui.awaitIoForTest()
            assertEquals(replacement.id, LocalDataStore(f.directory).loadChatSessions().sessions.single { it.id == source }
                .displayMessages.single { it.pendingActions.isNotEmpty() }.pendingActions.single().id)
            f.ui.confirmPendingAction(message.id, replacement.id)
            f.queue.next()
            assertEquals(listOf(mapOf(MetadataField.YEAR to "2024")), f.writes)
        }
    }

    @Test
    fun `clearing local memory leaves saved rules intact until explicitly saved`() {
        Fixture().use { f ->
            val original = listOf("工作时只听纯音乐")
            f.store.personalPreferences.replace(emptyList(), original)
            f.ui.openSettingsOverlay("memory")
            f.ui.awaitIoForTest()
            val palette = Class.forName("com.spw.ai.assistant.AiThemeKt").getDeclaredField("LightSpwPalette")
                .apply { isAccessible = true }.get(null) as SpwPalette
            P1UiProbeTest.Harness(IntSize(1100, 900)).use { h ->
                h.scene.setContent {
                    CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                        EmbeddedSettingsModal(f.ui, palette) {}
                    }
                }
                repeat(6) { h.frame() }
                h.click("清空内容")
                assertEquals(original, LocalDataStore(f.directory).personalPreferences.load())
                h.click("保存记忆")
                f.ui.awaitIoForTest()
                repeat(4) { h.frame() }
                assertEquals(emptyList(), LocalDataStore(f.directory).personalPreferences.load())
                h.click("关闭")
                assertFalse(h.nodes().any {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "保存并关闭" } == true
                })
            }
        }
    }

    @Test
    fun `settings preserve an edited preference draft across tabs and save it before closing`() {
        Fixture().use { f ->
            val original = listOf("工作时只听纯音乐")
            f.store.personalPreferences.replace(emptyList(), original)
            f.ui.openSettingsOverlay("memory")
            f.ui.awaitIoForTest()
            val palette = Class.forName("com.spw.ai.assistant.AiThemeKt").getDeclaredField("LightSpwPalette")
                .apply { isAccessible = true }.get(null) as SpwPalette
            var dismissed = false
            P1UiProbeTest.Harness(IntSize(1100, 900)).use { h ->
                h.scene.setContent {
                    CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                        EmbeddedSettingsModal(f.ui, palette) { dismissed = true }
                    }
                }
                repeat(6) { h.frame() }
                val field = h.nodes().first { it.config.getOrNull(SemanticsProperties.EditableText)?.text == original.single() }
                field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("工作时只听纯音乐\n标签保留原名"))
                repeat(4) { h.frame() }
                h.click("Agent 接入")
                h.click("本地记忆")
                assertTrue(h.nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "工作时只听纯音乐\n标签保留原名" })
                h.click("关闭")
                assertFalse(dismissed)
                h.click("保存并关闭")
                f.ui.awaitIoForTest()
                repeat(4) { h.frame() }
                assertTrue(dismissed)
                assertEquals(listOf("工作时只听纯音乐", "标签保留原名"), LocalDataStore(f.directory).personalPreferences.load())
                h.capture(f.directory.resolve("settings-preferences.png"), IntSize(1100, 900))
            }
        }
    }
}
