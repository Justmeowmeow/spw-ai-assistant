@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class RemainingReviewUiTest {
    private fun frames(h: P1UiProbeTest.Harness) = repeat(4) { h.frame() }
    private fun setMemory(h: P1UiProbeTest.Harness, text: String) {
        h.nodes().single { it.config.contains(SemanticsProperties.EditableText) }
            .config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(text))
        frames(h)
    }

    @Test
    fun `memory validation and storage failures reveal editor preserve draft and do not block model selection`() {
        for (storageFailure in listOf(false, true)) {
            val directory = TestWorkspace.directory("settings-independent-")
            val documents = mutableMapOf<Path, String>()
            var failMemory = storageFailure
            val access = object : JsonFileAccess {
                override fun read(path: Path) = documents[path]
                override fun writeAtomic(path: Path, content: String) {
                    if (failMemory && path.fileName.toString() == "personal_preferences.json") throw IOException("fixture")
                    documents[path] = content
                }
            }
            val store = LocalDataStore(directory, access)
            val library = testLibrary({ true }, { emptyList() })
            val tools = AuraToolRegistry(library, personalPreferences = store.personalPreferences)
            val catalog = object : ModelCatalog {
                override fun fetchModels(settings: AiSettings) = listOf("fixture-a", "fixture-b")
                override fun testConnection(settings: AiSettings) = "合成连接"
            }
            val engine = object : ConversationEngine {
                override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult =
                    error("设置操作不能发起模型对话")
            }
            val controller = EmbeddedUiController(library, catalog, store, ChatGptAuthService(directory, access),
                hostPrefsLoader = { HostPreferences() }, toastNotifier = { _, _ -> }, autoLoadOnInit = false,
                conversationEngine = engine, tools = tools)
            try {
                controller.savePreset(ApiPreset(id = "fixture", name = "合成预设", providerId = ApiProvider.CUSTOM.id,
                    baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture-a", systemPrompt = ""))
                controller.awaitIoForTest()
                controller.fetchModelsAsync(AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1", "", "fixture-a", "", 10))
                val deadline = System.nanoTime() + 3_000_000_000L
                while (controller.settingsBusy && System.nanoTime() < deadline) Thread.sleep(5)
                assertFalse(controller.settingsBusy)
                P1UiProbeTest.Harness(IntSize(1100, 1000)).use { h ->
                    var dismissed = false
                    h.scene.setContent {
                        TestSaltTheme { palette ->
                            EmbeddedSettingsModal(controller, palette) { dismissed = true }
                        }
                    }
                    frames(h)
                    h.click("本地记忆")
                    val draft = if (storageFailure) "只推荐纯音乐" else "字".repeat(501)
                    setMemory(h, draft)
                    val field = h.nodes().single { it.config.contains(SemanticsProperties.EditableText) }
                    assertTrue(field.boundsInRoot.height > 60, "空记忆编辑区应保留多行高度")
                    h.click("模型管理")
                    h.click("fixture-a")
                    h.click("fixture-b")
                    controller.awaitIoForTest()
                    assertEquals("fixture-b", controller.activePreset().model)
                    assertTrue(store.personalPreferences.snapshot().isEmpty(), "切换模型不能保存记忆草稿")
                    h.click("关闭")
                    h.text("保存并关闭")
                    h.click("保存并关闭")
                    controller.awaitIoForTest()
                    frames(h)
                    assertFalse(dismissed)
                    assertTrue(h.nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "保存并关闭" } == true })
                    assertTrue(controller.personalPreferencesFeedback.isNotEmpty())
                    h.text(controller.personalPreferencesFeedback)
                    assertEquals(draft, h.nodes().single { it.config.contains(SemanticsProperties.EditableText) }
                        .config[SemanticsProperties.EditableText].text)
                    failMemory = false
                    setMemory(h, "保留艺术家原名")
                    h.click("保存记忆")
                    controller.awaitIoForTest()
                    frames(h)
                    assertEquals(listOf("保留艺术家原名"), store.personalPreferences.snapshot())
                    assertEquals("fixture-b", controller.activePreset().model)
                    h.click("关闭")
                    assertTrue(dismissed)
                }
            } finally { controller.dispose(); controller.awaitIoForTest() }
        }
    }

    @Test
    fun `late memory save does not overwrite a model selected while saving or close newer edits`() {
        for (selectNewModel in listOf(false, true)) {
        val directory = TestWorkspace.directory("settings-memory-race-")
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val documents = java.util.concurrent.ConcurrentHashMap<Path, String>()
        val access = object : JsonFileAccess {
            override fun read(path: Path) = documents[path]
            override fun writeAtomic(path: Path, content: String) {
                if (path.fileName.toString() == "personal_preferences.json") {
                    entered.countDown()
                    check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
                documents[path] = content
            }
        }
        val store = LocalDataStore(directory, access)
        val library = testLibrary({ true }, { emptyList() })
        val tools = AuraToolRegistry(library, personalPreferences = store.personalPreferences)
        val catalog = object : ModelCatalog {
            override fun fetchModels(settings: AiSettings) = listOf("fixture-a", "fixture-b")
            override fun testConnection(settings: AiSettings) = "合成连接"
        }
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult = error("unused")
        }
        val controller = EmbeddedUiController(library, catalog, store, ChatGptAuthService(directory, access),
            hostPrefsLoader = { HostPreferences() }, toastNotifier = { _, _ -> }, autoLoadOnInit = false,
            conversationEngine = engine, tools = tools)
        try {
            controller.savePreset(ApiPreset(id = "fixture", name = "合成预设", providerId = ApiProvider.CUSTOM.id,
                baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture-a", systemPrompt = ""))
            controller.awaitIoForTest()
            controller.fetchModelsAsync(AiSettings(ApiProvider.CUSTOM.id, "http://127.0.0.1", "", "fixture-a", "", 10))
            val deadline = System.nanoTime() + 3_000_000_000L
            while (controller.settingsBusy && System.nanoTime() < deadline) Thread.sleep(5)
            assertFalse(controller.settingsBusy)
            P1UiProbeTest.Harness(IntSize(1100, 1000)).use { h ->
                var dismissed = false
                h.scene.setContent {
                    TestSaltTheme { palette ->
                        EmbeddedSettingsModal(controller, palette) { dismissed = true }
                    }
                }
                frames(h)
                h.click("本地记忆")
                setMemory(h, "保留艺术家原名")
                h.click("模型管理")
                h.click("关闭")
                h.click("保存并关闭")
                assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
                h.click("继续编辑")
                if (selectNewModel) {
                    h.click("fixture-a")
                    h.click("fixture-b")
                }
                val expectedModel = if (selectNewModel) "fixture-b" else "fixture-a"
                assertEquals(expectedModel, controller.activePreset().model)
                release.countDown()
                controller.awaitIoForTest()
                frames(h)
                assertEquals(expectedModel, controller.activePreset().model)
                assertFalse(dismissed, "旧保存回调不能关闭用户继续编辑的设置")
                assertEquals(listOf("保留艺术家原名"), store.personalPreferences.snapshot())
            }
        } finally { release.countDown(); controller.dispose(); controller.awaitIoForTest() }
        }
    }

    @Test
    fun `historical preview is loaded only on expansion and released on collapse`() {
        val calls = AtomicInteger()
        P1UiProbeTest.Harness(IntSize(700, 600)).use { h ->
            val action = PendingHostAction(id = "fixture", toolName = "track_cover", title = "封面审阅",
                summary = "合成预览", argsJson = "", status = PendingHostActionStatus.EXECUTED,
                coverPreviewReference = "a".repeat(64))
            h.scene.setContent {
                TestSaltTheme { palette ->
                    PendingHostActionCard(action, palette, {}, {}, coverPreviewLoader = { calls.incrementAndGet(); "" })
                }
            }
            frames(h)
            assertEquals(0, calls.get(), "收起时不能读取历史图片")
            h.click("封面审阅")
            val deadline = System.nanoTime() + 3_000_000_000L
            while (calls.get() == 0 && System.nanoTime() < deadline) { h.frame(); Thread.sleep(5) }
            assertEquals(1, calls.get())
            frames(h)
            h.click("封面审阅")
            frames(h)
            assertEquals(1, calls.get(), "收起不能触发新的读取")
        }
    }

    @Test
    fun `keyboard and pointer quote positions stay inside viewport after scroll and at window edges`() {
        val window = IntSize(800, 600)
        val popup = IntSize(350, 180)
        for (anchor in listOf(IntRect(100, -800, 700, 400), IntRect(500, 450, 950, 900))) {
            val keyboard = QuotePopupPositionProvider(null, 8).calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
            val mouse = QuotePopupPositionProvider(IntOffset(700, 1000), 8)
                .calculatePosition(anchor, window, LayoutDirection.Ltr, popup)
            for (position in listOf(keyboard, mouse)) {
                assertTrue(position.x >= 0 && position.x + popup.width <= window.width)
                assertTrue(position.y >= 0 && position.y + popup.height <= window.height)
            }
            assertNotEquals(IntOffset.Zero, keyboard)
        }
    }
}
