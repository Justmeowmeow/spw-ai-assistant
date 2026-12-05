@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.*

class QuotedComposerSendTest {
    @Test
    fun `enter button quote only and queued submission capture the same complete quoted prompt once`() {
        for (mode in listOf("enter", "button", "quote-only", "queue")) {
            val directory = TestWorkspace.directory("quoted-send-")
            val library = testLibrary({ false }, { emptyList() })
            val tools = AuraToolRegistry(library)
            val catalog = OpenAiClient(library, tools) { "" }
            val prompts = LinkedBlockingQueue<String>()
            val busy = CountDownLatch(1)
            val release = CountDownLatch(1)
            val engine = object : ConversationEngine {
                override fun complete(request: ConversationRequest, events: ConversationEvents): ConversationResult {
                    if (request.prompt == "上一条请求") {
                        busy.countDown()
                        check(release.await(5, TimeUnit.SECONDS))
                    } else prompts.put(request.prompt)
                    return ConversationResult(ChatReply("已收到", null), emptyList())
                }
            }
            val controller = EmbeddedUiController(library, catalog, LocalDataStore(directory), ChatGptAuthService(directory),
                hostPrefsLoader = { HostPreferences(reduceMotion = true) }, toastNotifier = { _, _ -> },
                autoLoadOnInit = false, conversationEngine = engine, tools = tools)
            var input by mutableStateOf(if (mode == "quote-only") "" else "继续介绍")
            var quotes by mutableStateOf(listOf(ChatQuoteDraft(1, 72, "Aura", "第一段\n第二段", "请举个例子")))
            val expected = composeQuotedPrompt(input, quotes)
            var focused by mutableStateOf(false)
            val requester = FocusRequester()
            val palette = Class.forName("com.spw.ai.assistant.AiThemeKt").getDeclaredField("LightSpwPalette")
                .apply { isAccessible = true }.get(null) as SpwPalette
            try {
                controller.savePreset(ApiPreset(id = "fixture", name = "fixture", providerId = ApiProvider.OLLAMA.id,
                    baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture"))
                controller.awaitIoForTest()
                if (mode == "queue") {
                    controller.sendMessage("上一条请求")
                    assertTrue(busy.await(3, TimeUnit.SECONDS))
                }
                P1UiProbeTest.Harness(IntSize(900, 400)).use { h ->
                    h.scene.setContent {
                        CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                            ChatInputArea(controller, palette, input, focused, false, false, false, emptyList(), 0,
                                onToggleModelPicker = {}, onToggleEffortPicker = {}, onToggleSlashPalette = {},
                                onDismissAllPopups = {}, onSlashMoveSelection = {}, onExecuteSlashCommand = { error("unexpected command") },
                                onInputChange = { input = it }, onFocusChange = { focused = it }, inputFocusRequester = requester,
                                onCompositionChange = {}, onModelBounds = {}, onEffortBounds = {}, onSlashBounds = {},
                                quotes = quotes, onQuotesSubmitted = { quotes = emptyList() })
                        }
                    }
                    repeat(4) { h.frame() }
                    requester.requestFocus()
                    h.frame()
                    if (mode == "enter") {
                        h.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
                        repeat(4) { h.frame() }
                    } else {
                        val caption = if (mode == "queue") "加入排队" else "发送消息"
                        h.click(h.nodes().single {
                            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(caption) == true
                        }.boundsInRoot.center)
                    }
                    assertEquals("", input)
                    assertTrue(quotes.isEmpty())
                    if (mode == "queue") {
                        assertEquals(expected, controller.queuedPrompts.single().text)
                        assertTrue(prompts.isEmpty())
                        release.countDown()
                    }
                    assertEquals(expected, prompts.poll(3, TimeUnit.SECONDS), mode)
                    assertTrue(prompts.isEmpty(), "一次发送只提交一份引用上下文")
                }
            } finally {
                release.countDown()
                controller.dispose()
                controller.awaitIoForTest()
            }
        }
    }
}
