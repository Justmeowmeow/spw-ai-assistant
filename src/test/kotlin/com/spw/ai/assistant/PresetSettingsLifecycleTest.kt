package com.spw.ai.assistant

import java.io.IOException
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PresetSettingsLifecycleTest {
    private class Catalog : ModelCatalog {
        var fetch: (AiSettings) -> List<String> = { listOf(it.model) }
        var test: (AiSettings) -> String = { "已连接 ${it.model}" }
        override fun fetchModels(settings: AiSettings) = fetch(settings)
        override fun testConnection(settings: AiSettings) = test(settings)
    }

    /** 测试显式推进后台回调，不依赖 sleep 或真实网络。 */
    private class QueuedAux : AbstractExecutorService() {
        private var stopped = false
        private val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) {
            if (stopped) throw RejectedExecutionException()
            tasks.addLast(command)
        }
        fun next() = tasks.removeFirst().run()
        override fun shutdown() { stopped = true }
        override fun shutdownNow(): MutableList<Runnable> {
            stopped = true
            return tasks.toMutableList().also { tasks.clear() }
        }
        override fun isShutdown() = stopped
        override fun isTerminated() = stopped && tasks.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = isTerminated
    }

    private class Fixture(engine: ConversationEngine? = null, fileAccess: JsonFileAccess = NioJsonFileAccess) : AutoCloseable {
        val dir = TestWorkspace.directory("preset-lifecycle-")
        val catalog = Catalog()
        val aux = QueuedAux()
        val toasts = mutableListOf<String>()
        val auth = ChatGptAuthService(dir, fileAccess)
        var signIn: ((String) -> Unit, () -> Boolean) -> ChatGptAuthState = { _, _ ->
            auth.saveState(ChatGptAuthState("fixture", accessToken = "fixture-token"))
        }
        private val library = testLibrary({ true }, { emptyList() })
        private val tools = AuraToolRegistry(library)
        val ui = EmbeddedUiController(library, catalog, LocalDataStore(dir, fileAccess), auth,
            hostPrefsLoader = { HostPreferences() }, toastNotifier = { message, _ -> toasts += message },
            autoLoadOnInit = false,
            conversationEngine = engine ?: object : ConversationEngine {
                override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult = error("unused")
            }, tools = tools, auxExecutor = aux,
            signInOperation = { status, cancelled -> signIn(status, cancelled) })
        init {
            ui.savePreset(preset("a"))
            ui.awaitIoForTest()
        }
        override fun close() {
            ui.dispose()
            ui.awaitIoForTest()
        }
    }

    @Test
    fun `a delayed preset save does not overwrite a newer connection test result`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var blockWrites = false
        val access = object : JsonFileAccess {
            override fun read(path: java.nio.file.Path) = NioJsonFileAccess.read(path)
            override fun writeAtomic(path: java.nio.file.Path, content: String) {
                if (blockWrites) {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                }
                NioJsonFileAccess.writeAtomic(path, content)
            }
        }
        try {
            Fixture(fileAccess = access).use { f ->
                blockWrites = true
                f.ui.savePreset(preset("b"))
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                f.ui.testConnectionAsync(f.ui.currentEffectiveSettings())
                f.aux.next()
                assertEquals("已连接 b", f.ui.settingsFeedback)
                release.countDown()
                f.ui.awaitIoForTest()
                assertEquals("已连接 b", f.ui.settingsFeedback)
                assertEquals("b", LocalDataStore(f.dir).loadPresets { error("not missing") }.activePresetId)
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `an old model callback cannot clear a replacement request busy state or overwrite feedback`() {
        Fixture().use { f ->
            f.catalog.fetch = {
                f.ui.resetModelSettings()
                f.ui.testConnectionAsync(f.ui.currentEffectiveSettings().copy(model = "new"))
                listOf("old")
            }
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            assertTrue(f.ui.settingsBusy)
            f.aux.next()
            assertTrue(f.ui.settingsBusy)
            assertEquals("正在测试 API 连接...", f.ui.settingsFeedback)
            assertTrue(f.ui.availableModels.isEmpty())
            f.aux.next()
            assertFalse(f.ui.settingsBusy)
            assertEquals("已连接 new", f.ui.settingsFeedback)
            assertEquals(StatusTone.SUCCESS, f.ui.settingsFeedbackTone)
        }
    }

    @Test
    fun `a model query invalidated before execution never calls the provider`() {
        Fixture().use { f ->
            var calls = 0
            f.catalog.fetch = { calls++; listOf("old") }
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            f.ui.resetModelSettings()
            f.ui.testConnectionAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertEquals(0, calls)
            assertTrue(f.ui.settingsBusy)
            f.aux.next()
            assertFalse(f.ui.settingsBusy)
            assertEquals("已连接 a", f.ui.settingsFeedback)
        }
    }

    @Test
    fun `switching preset revokes an already running model query`() {
        Fixture().use { f ->
            f.catalog.fetch = {
                f.ui.savePreset(preset("b"))
                f.ui.awaitIoForTest()
                listOf("old-a-model")
            }
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertEquals("b", f.ui.presetsState.activePresetId)
            assertEquals("b", f.ui.currentEffectiveSettings().model)
            assertFalse(f.ui.settingsBusy)
            assertTrue(f.ui.availableModels.isEmpty())
            assertEquals("预设已保存", f.ui.settingsFeedback)
            assertEquals("b", LocalDataStore(f.dir).loadPresets { error("not missing") }.activePresetId)
        }
    }

    @Test
    fun `closing settings and disposing reject late model results`() {
        Fixture().use { f ->
            f.catalog.fetch = {
                f.ui.closeSettingsOverlay()
                listOf("late-closed")
            }
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertFalse(f.ui.settingsBusy)
            assertTrue(f.ui.availableModels.isEmpty())
            assertFalse(f.ui.settingsFeedback.contains("已拉取"))
        }
        Fixture().use { f ->
            f.catalog.fetch = {
                f.ui.dispose()
                listOf("late-disposed")
            }
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertTrue(f.ui.availableModels.isEmpty())
            assertFalse(f.ui.settingsFeedback.contains("已拉取"))
        }
    }

    @Test
    fun `failed refresh retains the last successful model list and allows the next request`() {
        Fixture().use { f ->
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertEquals(listOf("a"), f.ui.availableModels)
            f.catalog.fetch = { throw IOException("fixture unavailable") }
            f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertFalse(f.ui.settingsBusy)
            assertEquals(listOf("a"), f.ui.availableModels)
            assertEquals(StatusTone.ERROR, f.ui.settingsFeedbackTone)
            f.ui.testConnectionAsync(f.ui.currentEffectiveSettings())
            f.aux.next()
            assertEquals("已连接 a", f.ui.settingsFeedback)
            assertFalse(f.ui.settingsBusy)
        }
    }

    @Test
    fun `host settings tests use captured configuration and do not report stale results`() {
        Fixture().use { f ->
            val tested = mutableListOf<String>()
            f.catalog.test = { tested += it.model; "已连接 ${it.model}" }
            f.ui.testConnectionFromHostSettings()
            f.ui.savePreset(preset("b"))
            f.ui.awaitIoForTest()
            f.aux.next()
            assertEquals(listOf("a"), tested)
            assertEquals(listOf("正在测试 API 连接..."), f.toasts)
            f.ui.testConnectionFromHostSettings()
            f.aux.next()
            assertEquals(listOf("a", "b"), tested)
            assertEquals("已连接 b", f.toasts.last())
        }
    }

    @Test
    fun `changing presets and cancelling chat do not cancel model testing or change the active chat configuration`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        var running: ConversationRequest? = null
        val engine = object : ConversationEngine {
            override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                running = request
                events.onDelta("已显示正文")
                entered.countDown()
                while (release.count > 0) try { release.await() } catch (_: InterruptedException) { }
                finished.countDown()
                return ConversationResult(ChatReply("迟到正文", null), emptyList())
            }
        }
        try {
            Fixture(engine).use { f ->
                f.ui.sendMessage("fixture prompt")
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                f.ui.savePreset(preset("b"))
                f.ui.awaitIoForTest()
                f.ui.fetchModelsAsync(f.ui.currentEffectiveSettings())
                val request = checkNotNull(running)
                assertEquals("a", request.settings.model)
                assertFalse(request.cancellation.isCancelled)
                f.ui.stopCurrentRequest()
                assertTrue(request.cancellation.isCancelled)
                f.aux.next()
                assertEquals(listOf("b"), f.ui.availableModels)
                assertEquals(StatusTone.SUCCESS, f.ui.settingsFeedbackTone)
                release.countDown()
                assertTrue(finished.await(3, TimeUnit.SECONDS))
                f.ui.awaitWorkerForTest()
                assertTrue(f.ui.messages.any { it.content == "已显示正文" })
                assertFalse(f.ui.messages.any { it.content == "迟到正文" })
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `cancelled queued authorization never opens a browser or fetches models`() {
        Fixture().use { f ->
            var calls = 0
            f.signIn = { _, _ -> calls++; error("must not run") }
            f.ui.signInWithChatGptAsync()
            f.ui.cancelChatGptSignIn()
            f.aux.next()
            assertEquals(0, calls)
            assertFalse(f.ui.chatGptAuthBusy)
            assertFalse(f.ui.chatGptAuthState.isSignedIn())
            assertEquals(StatusTone.WARN, f.ui.settingsFeedbackTone)
        }
    }

    @Test
    fun `authorization status and completion cannot overwrite a replacement model test`() {
        Fixture().use { f ->
            var modelCalls = 0
            var callbacks = 0
            f.catalog.fetch = { modelCalls++; listOf("old") }
            f.signIn = { status, _ ->
                f.ui.resetModelSettings()
                f.ui.testConnectionAsync(f.ui.currentEffectiveSettings().copy(model = "new"))
                status("old authorization status")
                ChatGptAuthState("fixture", accessToken = "fixture-token")
            }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertTrue(f.ui.chatGptAuthState.isSignedIn())
            assertFalse(f.ui.chatGptAuthBusy)
            assertTrue(f.ui.settingsBusy)
            assertEquals("正在测试 API 连接...", f.ui.settingsFeedback)
            assertEquals(0, modelCalls)
            assertEquals(0, callbacks)
            f.aux.next()
            assertEquals("已连接 new", f.ui.settingsFeedback)
        }
    }

    @Test
    fun `late authorized model list cannot change a new preset or invoke its form callback`() {
        Fixture().use { f ->
            var callbacks = 0
            f.catalog.fetch = {
                f.ui.savePreset(preset("b"))
                f.ui.awaitIoForTest()
                f.ui.testConnectionAsync(f.ui.currentEffectiveSettings())
                listOf("old-account-model")
            }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertEquals("b", f.ui.activePreset().id)
            assertTrue(f.ui.availableModels.isEmpty())
            assertTrue(f.ui.settingsBusy)
            assertEquals(0, callbacks)
            f.aux.next()
            assertEquals("已连接 b", f.ui.settingsFeedback)
        }
    }

    @Test
    fun `an old login cannot publish state or clear busy after cancellation and immediate reauthorization`() {
        Fixture().use { f ->
            var calls = 0
            var callbacks = 0
            f.signIn = { status, cancelled ->
                calls++
                if (calls == 1) {
                    f.ui.cancelChatGptSignIn()
                    assertTrue(cancelled())
                    f.ui.signInWithChatGptAsync { callbacks++ }
                    status("late old status")
                    ChatGptAuthState("old", accessToken = "old-fixture-token")
                } else {
                    assertFalse(cancelled())
                    ChatGptAuthState("new", accessToken = "new-fixture-token")
                }
            }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertTrue(f.ui.chatGptAuthBusy)
            assertFalse(f.ui.chatGptAuthState.isSignedIn())
            assertFalse(f.ui.settingsFeedback.contains("late old"))
            f.aux.next()
            assertFalse(f.ui.chatGptAuthBusy)
            assertEquals("new", f.ui.chatGptAuthState.extAgentHostId)
            assertEquals(1, callbacks)
        }
    }

    @Test
    fun `closing settings preserves successful account state without publishing models into the closed form`() {
        Fixture().use { f ->
            var fetches = 0
            var callbacks = 0
            f.catalog.fetch = { fetches++; listOf("old") }
            f.signIn = { _, _ ->
                f.ui.closeSettingsOverlay()
                ChatGptAuthState("fixture", accessToken = "fixture-token")
            }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertTrue(f.ui.chatGptAuthState.isSignedIn())
            assertEquals(0, fetches)
            assertEquals(0, callbacks)
            assertTrue(f.ui.availableModels.isEmpty())
        }
    }

    @Test
    fun `disposing rejects authorization callbacks and model queries`() {
        Fixture().use { f ->
            var callbacks = 0
            f.signIn = { status, cancelled ->
                f.ui.dispose()
                assertTrue(cancelled())
                status("late shutdown status")
                ChatGptAuthState("fixture", accessToken = "fixture-token")
            }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertFalse(f.ui.chatGptAuthState.isSignedIn())
            assertFalse(f.ui.settingsFeedback.contains("late shutdown"))
            assertEquals(0, callbacks)
        }
    }

    @Test
    fun `successful login distinguishes model network failure from an empty model list`() {
        Fixture().use { f ->
            var callbacks = 0
            f.catalog.fetch = { throw IOException("fixture network unavailable") }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertTrue(f.ui.chatGptAuthState.isSignedIn())
            assertFalse(f.ui.chatGptAuthBusy)
            assertEquals(StatusTone.WARN, f.ui.settingsFeedbackTone)
            assertTrue(f.ui.settingsFeedback.contains("模型列表读取失败"))
            assertTrue(f.ui.settingsFeedback.contains("fixture network unavailable"))
            f.catalog.fetch = { emptyList() }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertTrue(f.ui.settingsFeedback.contains("未返回可用模型"))
            assertFalse(f.ui.settingsFeedback.contains("读取失败"))
            assertEquals(StatusTone.WARN, f.ui.settingsFeedbackTone)
            assertEquals(0, callbacks)
        }
    }

    @Test
    fun `signout revokes an earlier authorized model result and finishes its own busy state`() {
        Fixture().use { f ->
            var callbacks = 0
            f.catalog.fetch = {
                f.ui.signOutChatGpt()
                listOf("old-account-model")
            }
            f.ui.signInWithChatGptAsync { callbacks++ }
            f.aux.next()
            assertTrue(f.ui.chatGptAuthBusy)
            assertTrue(f.ui.availableModels.isEmpty())
            assertEquals(0, callbacks)
            f.aux.next()
            assertFalse(f.ui.chatGptAuthBusy)
            assertFalse(f.ui.chatGptAuthState.isSignedIn())
            assertFalse(f.auth.loadState().isSignedIn())
            assertEquals("已退出 ChatGPT 订阅账号登录", f.ui.settingsFeedback)
        }
    }

    @Test
    fun `authorization executor rejection restores busy and an Error still propagates`() {
        Fixture().use { f ->
            f.signIn = { _, _ -> throw AssertionError("fixture programming error") }
            f.ui.signInWithChatGptAsync()
            kotlin.test.assertFailsWith<AssertionError> { f.aux.next() }
            assertFalse(f.ui.chatGptAuthBusy)
            f.aux.shutdown()
            f.ui.signInWithChatGptAsync()
            assertFalse(f.ui.chatGptAuthBusy)
            assertEquals(StatusTone.WARN, f.ui.settingsFeedbackTone)
            assertTrue(f.ui.settingsFeedback.contains("后台任务已满"))
        }
    }

    @Test
    fun `a settings reload that read the old account cannot overwrite a completed login`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        var blockPresetReads = false
        val access = object : JsonFileAccess {
            override fun read(path: java.nio.file.Path): String? {
                if (blockPresetReads && path.fileName.toString() == "presets.json") {
                    entered.countDown()
                    check(release.await(3, TimeUnit.SECONDS))
                }
                return NioJsonFileAccess.read(path)
            }
            override fun writeAtomic(path: java.nio.file.Path, content: String) = NioJsonFileAccess.writeAtomic(path, content)
        }
        try {
            Fixture(fileAccess = access).use { f ->
                f.auth.loadState()
                blockPresetReads = true
                f.ui.openSettingsOverlay()
                assertTrue(entered.await(3, TimeUnit.SECONDS))
                f.ui.signInWithChatGptAsync()
                f.aux.next()
                assertTrue(f.ui.chatGptAuthState.isSignedIn())
                release.countDown()
                f.ui.awaitIoForTest()
                assertTrue(f.ui.chatGptAuthState.isSignedIn())
                assertEquals("fixture", f.ui.chatGptAuthState.extAgentHostId)
            }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun `signout storage failure is visible and keeps the actual in-memory account state`() {
        var failAuthWrites = false
        val access = object : JsonFileAccess {
            override fun read(path: java.nio.file.Path) = NioJsonFileAccess.read(path)
            override fun writeAtomic(path: java.nio.file.Path, content: String) {
                if (failAuthWrites && path.fileName.toString() == "chatgpt_auth.json") throw IOException("fixture disk unavailable")
                NioJsonFileAccess.writeAtomic(path, content)
            }
        }
        Fixture(fileAccess = access).use { f ->
            f.ui.signInWithChatGptAsync()
            f.aux.next()
            failAuthWrites = true
            f.ui.signOutChatGpt()
            f.aux.next()
            assertFalse(f.ui.chatGptAuthBusy)
            assertFalse(f.ui.chatGptAuthState.isSignedIn())
            assertEquals(StatusTone.ERROR, f.ui.settingsFeedbackTone)
            assertTrue(f.ui.settingsFeedback.contains("未能保存"))
            assertTrue(ChatGptAuthService(f.dir).loadState().isSignedIn())
            failAuthWrites = false
            f.ui.signOutChatGpt()
            f.aux.next()
            assertFalse(ChatGptAuthService(f.dir).loadState().isSignedIn())
            assertEquals("已退出 ChatGPT 订阅账号登录", f.ui.settingsFeedback)
        }
    }

    @Test
    fun `subscription queries wait for the account operation while other providers remain usable`() {
        Fixture().use { f ->
            var fetches = 0
            f.catalog.fetch = { fetches++; listOf(it.model) }
            val subscription = f.ui.currentEffectiveSettings().copy(providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id)
            f.ui.signInWithChatGptAsync()
            f.ui.fetchModelsAsync(subscription)
            f.ui.testConnectionAsync(subscription)
            assertFalse(f.ui.settingsBusy)
            assertEquals(0, fetches)
            f.ui.resetModelSettings()
            f.ui.testConnectionAsync(f.ui.currentEffectiveSettings().copy(model = "other-provider"))
            f.aux.next()
            assertTrue(f.ui.settingsBusy)
            f.aux.next()
            assertEquals("已连接 other-provider", f.ui.settingsFeedback)
            assertEquals(0, fetches)
        }
    }

    @Test
    fun `host subscription test cannot toast success after the account has changed`() {
        Fixture().use { f ->
            f.ui.savePreset(preset("sub").copy(providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id))
            f.ui.awaitIoForTest()
            f.ui.testConnectionFromHostSettings()
            f.ui.signInWithChatGptAsync()
            f.aux.next()
            assertEquals(listOf("正在测试 API 连接..."), f.toasts)
            f.ui.testConnectionFromHostSettings()
            assertTrue(f.toasts.last().contains("正在处理 ChatGPT 账号"))
            f.aux.next()
            f.ui.testConnectionFromHostSettings()
            f.aux.next()
            assertEquals("已连接 sub", f.toasts.last())
        }
    }

    companion object {
        private fun preset(id: String) = ApiPreset(id, id, ApiProvider.OLLAMA.id, ApiProvider.OLLAMA.defaultBaseUrl, "", id)
    }
}
