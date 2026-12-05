@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@file:Suppress("DEPRECATION")

package com.spw.ai.assistant

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.scene.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.*
import kotlinx.coroutines.Dispatchers
import java.nio.file.Files
import kotlin.test.*

class P1UiProbeTest {
    private fun palette(dark: Boolean = false): SpwPalette = Class.forName("com.spw.ai.assistant.AiThemeKt")
        .getDeclaredField(if (dark) "DarkSpwPalette" else "LightSpwPalette").apply { isAccessible = true }.get(null) as SpwPalette

    internal class Harness(size: IntSize, density: Float = 1f) : AutoCloseable {
        val owners = mutableListOf<SemanticsOwner>()
        val frames = FrameRecomposer(Dispatchers.Unconfined)
        val scene: ComposeScene
        private var time = 0L
        init {
            registerSkikoComposeImplementation()
            val platform = object : PlatformContext.Empty() {
                override val windowInfo = object : WindowInfo {
                    override val isWindowFocused = true
                    override val containerSize = size
                }
                override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                    override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners.add(semanticsOwner) }
                    override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners.remove(semanticsOwner) }
                    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}
                    override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                }
            }
            scene = CanvasLayersComposeScene(frames, density = Density(density), size = size, platformContext = platform)
        }
        fun frame() { time += 16_000_000; frames.performFrame(time); scene.measureAndLayout() }
        fun nodes(): List<SemanticsNode> {
            fun descend(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::descend)
            return owners.flatMap { descend(it.unmergedRootSemanticsNode) }
        }
        fun text(value: String): SemanticsNode = nodes().first { node ->
            node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == value } == true
        }
        fun click(value: String) { click(text(value).boundsInRoot.center) }
        fun click(position: Offset) {
            scene.sendPointerEvent(PointerEventType.Press, position, type = PointerType.Mouse,
                buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
            scene.sendPointerEvent(PointerEventType.Release, position, type = PointerType.Mouse,
                buttons = PointerButtons(), button = PointerButton.Primary)
            repeat(4) { frame() }
        }
        fun capture(path: java.nio.file.Path, size: IntSize) {
            org.jetbrains.skia.Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                scene.draw(surface.canvas.asComposeCanvas())
                surface.makeImageSnapshot().use { image ->
                    image.encodeToData()!!.use { data -> Files.write(path, data.bytes) }
                }
            }
        }
        override fun close() { scene.close(); frames.close() }
    }

    @Test
    fun `streaming tool commentary stays inside the process fold across multiple rounds`() {
        for (dark in listOf(false, true)) {
            val stream = StreamingReplyBuffer()
            stream.appendReasoning("先分析歌曲特征。")
            var message by mutableStateOf(UiChatMessage(1, "Aura", "", "assistant"))
            var streaming by mutableStateOf(true)
            Harness(IntSize(900, 700)).use { h ->
                fun publish() {
                    message = message.copy(content = stream.text(), reasoning = stream.reasoning(),
                        reasoningDurationMs = 4000, activities = stream.activities())
                    repeat(4) { h.frame() }
                }
                fun count(text: String) = h.nodes().count { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
                }
                fun belowHeader(text: String) {
                    assertEquals(1, count(text))
                    val header = if (streaming && message.content.isBlank()) "处理中 · 4.0 秒" else "用时 4.0 秒"
                    assertTrue(h.text(text).boundsInRoot.top >= h.text(header).boundsInRoot.bottom)
                }
                h.scene.setContent {
                    CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                        ChatBubble(message, palette(dark), isStreaming = streaming, onPlayPlaylist = { _, _ -> })
                    }
                }
                publish()
                val headerTop = h.text("处理中 · 4.0 秒").boundsInRoot.top
                stream.appendDraft("先找到这首歌，")
                publish()
                assertEquals("", message.content)
                assertEquals(1, count("先分析歌曲特征。"), "处理过程自动展开")
                belowHeader("先找到这首歌，")
                stream.appendDraft("再看看曲库。")
                publish()
                belowHeader("先找到这首歌，再看看曲库。")
                val commentaryTop = h.text("先找到这首歌，再看看曲库。").boundsInRoot.top

                val first = ConversationActivity("查找歌曲", id = "first", toolName = "search_tracks", status = ActivityStatus.RUNNING)
                stream.appendActivity(ConversationActivity("先找到这首歌，再看看曲库。", isRoundText = true))
                stream.appendActivity(first)
                publish()
                assertEquals(1, count("先找到这首歌，再看看曲库。"), "归类前后都留在过程里，不消失也不重复")
                assertEquals(commentaryTop, h.text("先找到这首歌，再看看曲库。").boundsInRoot.top)
                assertEquals("", message.content)
                h.click("处理中 · 4.0 秒")
                assertEquals(0, count("先找到这首歌，再看看曲库。"))
                assertEquals(headerTop, h.text("处理中 · 4.0 秒").boundsInRoot.top)
                stream.appendActivity(first.copy(status = ActivityStatus.COMPLETE))
                stream.appendReasoning("再核对相似曲目。")
                stream.appendDraft("找到原曲，继续筛选。")
                publish()
                assertEquals(0, count("找到原曲，继续筛选。"))
                assertEquals("", message.content)
                h.click("处理中 · 4.0 秒")
                belowHeader("找到原曲，继续筛选。")

                stream.appendActivity(ConversationActivity("找到原曲，继续筛选。", isRoundText = true))
                stream.appendActivity(ConversationActivity("筛选曲库", id = "second", toolName = "search_tracks"))
                stream.appendDraft("已选出")
                publish()
                belowHeader("已选出")
                stream.appendDraft(" 16 首歌曲。")
                publish()
                belowHeader("已选出 16 首歌曲。")
                assertEquals("", message.content, "轮次未结束，当前文字仍属于过程")
                assertEquals(headerTop, h.text("处理中 · 4.0 秒").boundsInRoot.top)

                val ordered = listOf("先分析歌曲特征。", "先找到这首歌，再看看曲库。", "查找歌曲 · 已完成",
                    "再核对相似曲目。", "找到原曲，继续筛选。", "筛选曲库 · 已完成", "已选出 16 首歌曲。")
                ordered.forEach { assertEquals(1, count(it), "expanded process must show each entry exactly once: $it") }
                ordered.zipWithNext().forEach { (a, b) ->
                    assertTrue(h.text(a).boundsInRoot.bottom <= h.text(b).boundsInRoot.top, "$a must precede $b")
                }
                stream.appendActivity(ConversationActivity("已选出 16 首歌曲。", isRoundText = true))
                stream.appendContent("这份歌单")
                publish()
                assertTrue(streaming)
                assertEquals(0, count("已选出 16 首歌曲。"), "正文开始时自动收起过程")
                belowHeader("这份歌单")
                val firstBodyTop = h.text("这份歌单").boundsInRoot.top
                stream.appendContent("已准备好，点击即可播放。")
                publish()
                assertTrue(streaming)
                belowHeader("这份歌单已准备好，点击即可播放。")
                assertEquals(firstBodyTop, h.text("这份歌单已准备好，点击即可播放。").boundsInRoot.top)
                publish()
                val answerTop = h.text("这份歌单已准备好，点击即可播放。").boundsInRoot.top
                streaming = false
                publish()
                assertEquals(1, count("这份歌单已准备好，点击即可播放。"), "完成时不能重复正文")
                assertEquals(0, count("已选出 16 首歌曲。"), "过程文字始终收在折叠区")
                assertEquals(0, count("先找到这首歌，再看看曲库。"))
                assertEquals(0, count("找到原曲，继续筛选。"))
                assertEquals(answerTop, h.text("这份歌单已准备好，点击即可播放。").boundsInRoot.top)
                h.text("用时 4.0 秒")
            }
        }
    }

    @Test
    fun `process collapses before the answer and keeps manual review until the message changes`() {
        val output = TestWorkspace.directory("process-display-")
        for (dark in listOf(false, true)) for (reducedMotion in listOf(false, true)) {
            var message by mutableStateOf(UiChatMessage(1, "Aura", "", "assistant",
                reasoning = "正在分析你的请求。", reasoningDurationMs = 10000))
            var streaming by mutableStateOf(true)
            Harness(IntSize(740, 450)).use { h ->
                fun shown(text: String) = h.nodes().count { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
                }
                h.scene.setContent {
                    CompositionLocalProvider(LocalAuraReducedMotion provides reducedMotion) {
                        Box(Modifier.fillMaxSize().background(palette(dark).canvasBg)) {
                            ChatBubble(message, palette(dark), isStreaming = streaming, onPlayPlaylist = { _, _ -> })
                        }
                    }
                }
                repeat(4) { h.frame() }
                assertEquals(1, shown("正在分析你的请求。"), "处理时自动展开")
                if (reducedMotion) h.capture(output.resolve("${if (dark) "dark" else "light"}-working.png"), IntSize(740, 450))

                message = message.copy(content = "已为你整理好结果。")
                h.frame()
                assertTrue(streaming, "正文提交可先于 busy 清除")
                assertEquals(0, shown("正在分析你的请求。"), "正文出现的第一帧就收起，不等待退出动画")
                assertEquals(1, shown("已为你整理好结果。"))
                h.text("用时 10 秒")
                val answerTop = h.text("已为你整理好结果。").boundsInRoot.top
                repeat(20) { h.frame() }
                assertEquals(answerTop, h.text("已为你整理好结果。").boundsInRoot.top, "正文不随旧过程退场上下移动")
                if (reducedMotion) h.capture(output.resolve("${if (dark) "dark" else "light"}-finished.png"), IntSize(740, 450))

                h.click("用时 10 秒")
                repeat(20) { h.frame() }
                assertEquals(1, shown("正在分析你的请求。"), "完成后可以重新展开")
                streaming = false
                repeat(4) { h.frame() }
                assertEquals(1, shown("正在分析你的请求。"), "清除 busy 不应再次折叠用户已展开的过程")

                message = message.copy(id = 2)
                h.frame()
                assertEquals(0, shown("正在分析你的请求。"), "切换历史消息后恢复默认收起")
                message = message.copy(id = 3, content = "")
                streaming = true
                repeat(4) { h.frame() }
                assertEquals(1, shown("正在分析你的请求。"))
                streaming = false
                h.frame()
                assertEquals(0, shown("正在分析你的请求。"), "取消或结束且无正文时也收起")
            }
        }
        println("Process display previews: $output")
    }

    @Test
    fun `playlist card starts playback only on an explicit play click`() {
        val tracks = listOf(SavedPlaylistTrack("1", "Song", "Artist", "Album", "", "C:/Synthetic/1.flac"))
        var card by mutableStateOf(PersistedPlaylistCard("First", "", tracks))
        val played = mutableListOf<Int>()
        Harness(IntSize(740, 600)).use { h ->
            h.scene.setContent {
                CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                    PlaylistActionBanner(card, palette(), onPlayAt = played::add, messageId = 1L)
                }
            }
            repeat(4) { h.frame() }
            assertTrue(played.isEmpty())
            card = card.copy(title = "Updated")
            repeat(4) { h.frame() }
            assertTrue(played.isEmpty(), "生成或更新卡片都不能自动播放")
            h.click("立即播放")
            assertEquals(listOf(0), played)
            h.click("曲目")
            h.click("Song")
            assertEquals(listOf(0, 0), played, "展开后的单曲播放仍由用户点击触发")
        }
    }

    @Test
    fun `measure expanded playlist and isolate same title cards by message identity`() {
        val output = TestWorkspace.directory("playlist-measure-")
        val csv = StringBuilder("tracks,nodes,expandMs\n")
        for (count in listOf(20, 100, 150)) {
            var messageId by mutableStateOf(1L)
            var played = -1
            val tracks = (0 until count).map { SavedPlaylistTrack("$it", "Track $it", "Artist", "Album", "", "C:/Synthetic/$it.flac") }
            Harness(IntSize(740, 680)).use { h ->
                h.scene.setContent {
                    CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                        PlaylistActionBanner(PersistedPlaylistCard("Same title", "Synthetic", tracks), palette(),
                            onPlayAt = { played = it }, messageId = messageId)
                    }
                }
                h.frame()
                val begin = System.nanoTime()
                h.click("曲目")
                csv.append("$count,${h.nodes().size},${(System.nanoTime() - begin) / 1e6}\n")
                assertTrue(h.nodes().size < 120, "Only visible playlist rows should be composed")
                if (count == 150) h.capture(output.resolve("expanded-150.png"), IntSize(740, 680))
                h.click("Track 0")
                assertEquals(0, played)
                h.scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 250f), scrollDelta = Offset(0f, 10000f), type = PointerType.Mouse)
                repeat(8) { h.frame() }
                h.click("Track ${count - 1}")
                assertEquals(count - 1, played)
                messageId = 2L
                repeat(4) { h.frame() }
                h.text("曲目") // 同名的另一条消息必须默认收起。
                assertFalse(h.nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "Track 0" } == true })
            }
        }
        Files.writeString(output.resolve("measurement.csv"), csv)
        println("Playlist measurement: $output\n$csv")
    }

    @Test
    fun `confirmation dialog buttons fit at 100 200 and 300 percent scaling`() {
        for (dark in listOf(false, true)) for (scale in listOf(1f, 2f, 3f)) {
            val size = IntSize((320 * scale).toInt(), (600 * scale).toInt())
            var discard = 0
            Harness(size, scale).use { h ->
                h.scene.setContent { UnsavedChangesConfirmDialog(palette(dark), {}, { discard++ }, {}) }
                h.frame()
                for (label in listOf("继续编辑", "放弃修改", "保存并关闭")) {
                    val bounds = h.text(label).boundsInRoot
                    assertTrue(bounds.left >= 0 && bounds.right <= size.width && bounds.top >= 0 && bounds.bottom <= size.height,
                        "$label at $scale: $bounds")
                }
                h.click("放弃修改")
                assertEquals(1, discard)
            }
        }
    }

    @Test
    fun `streaming round explanation expands automatically and supports manual folding`() {
        var message by mutableStateOf(UiChatMessage(1, "Aura", "先查询本地曲库。", "assistant"))
        Harness(IntSize(740, 450)).use { h ->
            h.scene.setContent {
                CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                    ChatBubble(message, palette(), isStreaming = true, onPlayPlaylist = { _, _ -> })
                }
            }
            h.frame()
            h.text("先查询本地曲库。")
            message = message.copy(content = "", activities = listOf(
                ConversationActivity("先查询本地曲库。", isRoundText = true),
                ConversationActivity("查询曲库", id = "query", toolName = "search_tracks", status = ActivityStatus.RUNNING)))
            repeat(4) { h.frame() }
            fun shown() = h.nodes().count { it.config.getOrNull(SemanticsProperties.Text)?.any { t -> t.text == "先查询本地曲库。" } == true }
            assertEquals(1, shown(), "处理中的过程自动展开")
            h.click("处理中…")
            assertEquals(0, shown(), "允许手动收起")
            h.click("处理中…")
            assertEquals(1, shown(), "展开后保留操作说明且不重复显示")
            assertTrue(h.text("先查询本地曲库。").boundsInRoot.top >= h.text("处理中…").boundsInRoot.bottom)
            h.text("查询曲库 · 进行中")
        }
    }

    @Test
    fun `settings modal keeps close and save buttons within narrow window constraints`() {
        val directory = TestWorkspace.directory("settings-narrow-")
        val library = testLibrary({ true }, { emptyList() })
        val tools = AuraToolRegistry(library)
        val client = OpenAiClient(library, tools) { "" }
        val controller = EmbeddedUiController(library, client, LocalDataStore(directory), ChatGptAuthService(directory),
            hostPrefsLoader = { HostPreferences() }, legacySeedLoader = { AiSettings(baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 15) }, toastNotifier = { _, _ -> },
            autoLoadOnInit = false, conversationEngine = client, tools = tools)
        try {
            for (dark in listOf(false, true)) for (scale in listOf(1f, 2f, 3f)) {
                val size = IntSize((320 * scale).toInt(), (700 * scale).toInt())
                Harness(size, scale).use { h ->
                    var dismissed = 0
                    h.scene.setContent { EmbeddedSettingsModal(controller, palette(dark), { dismissed++ }) }
                    h.frame()
                    for (label in listOf("关闭", "保存并启用")) {
                        val bounds = h.text(label).boundsInRoot
                        assertTrue(bounds.left >= 0 && bounds.right <= size.width && bounds.width > 10 * scale,
                            "$label at $scale: $bounds")
                    }
                    if (scale == 1f) h.capture(directory.resolve("settings-${if (dark) "dark" else "light"}.png"), size)
                    h.click("关闭")
                    assertEquals(1, dismissed)
                }
            }
        } finally { controller.dispose() }
    }

    @Test
    fun `user and assistant text support partial selection without sharing the card selection scope`() {
        for (role in listOf("user", "assistant")) {
            var clipboard: ClipEntry? = null
            val manager = object : Clipboard {
                override suspend fun getClipEntry() = clipboard
                override suspend fun setClipEntry(clipEntry: ClipEntry?) { clipboard = clipEntry }
            }
            Harness(IntSize(740, 450)).use { h ->
                h.scene.setContent {
                    CompositionLocalProvider(LocalClipboard provides manager) {
                        ChatBubble(UiChatMessage(1, "Aura", "Alpha Beta Gamma", role), palette(), onPlayPlaylist = { _, _ -> })
                    }
                }
                h.frame()
                val node = h.text("Alpha Beta Gamma")
                val bounds = node.boundsInRoot
                val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                val start = bounds.topLeft + layouts.single().getBoundingBox(0).center
                val end = bounds.topLeft + layouts.single().getBoundingBox(6).center
                h.scene.sendPointerEvent(PointerEventType.Move, start, type = PointerType.Mouse)
                h.frame()
                h.scene.sendPointerEvent(PointerEventType.Press, start, type = PointerType.Mouse,
                    buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                h.frame()
                h.scene.sendPointerEvent(PointerEventType.Move, end, type = PointerType.Mouse, buttons = PointerButtons(isPrimaryPressed = true))
                h.frame()
                h.scene.sendPointerEvent(PointerEventType.Release, end, type = PointerType.Mouse, buttons = PointerButtons(), button = PointerButton.Primary)
                repeat(4) { h.frame() }
                h.scene.sendKeyEvent(KeyEvent(key = Key.C, type = KeyEventType.KeyDown, isCtrlPressed = true))
                repeat(4) { h.frame() }
                val copied = (clipboard?.nativeClipEntry as? java.awt.datatransfer.Transferable)
                    ?.getTransferData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
                assertTrue(!copied.isNullOrBlank(), "$role selection should copy text")
                assertTrue(copied.length < "Alpha Beta Gamma".length, "$role should support partial text")
            }
        }
    }

    @Test
    fun `quote capsule opens an optional comment editor and cancellation leaves no attachment`() {
        for (dark in listOf(false, true)) for (role in listOf("user", "assistant")) {
            var clipboard: ClipEntry? = null
            val manager = object : Clipboard {
                override suspend fun getClipEntry() = clipboard
                override suspend fun setClipEntry(clipEntry: ClipEntry?) { clipboard = clipEntry }
            }
            val received = mutableListOf<Pair<String, String>>()
            Harness(IntSize(740, 450)).use { h ->
                h.scene.setContent {
                    CompositionLocalProvider(LocalClipboard provides manager, LocalAuraReducedMotion provides true) {
                        ChatBubble(UiChatMessage(42, "Aura", "Alpha Beta Gamma", role), palette(dark),
                            onQuote = { selected, comment -> received += selected to comment },
                            onPlayPlaylist = { _, _ -> error("Quoting must not play music") })
                    }
                }
                repeat(4) { h.frame() }
                var selectionTime = System.currentTimeMillis()
                fun select() {
                    selectionTime += 1000
                    val node = h.text("Alpha Beta Gamma")
                    val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                    val start = node.boundsInRoot.topLeft + layouts.single().getBoundingBox(0).center
                    val end = node.boundsInRoot.topLeft + layouts.single().getBoundingBox(6).center
                    h.scene.sendPointerEvent(PointerEventType.Move, start, type = PointerType.Mouse, timeMillis = selectionTime)
                    h.scene.sendPointerEvent(PointerEventType.Press, start, type = PointerType.Mouse,
                        buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary, timeMillis = selectionTime + 1)
                    h.frame()
                    h.scene.sendPointerEvent(PointerEventType.Move, end, type = PointerType.Mouse,
                        buttons = PointerButtons(isPrimaryPressed = true), timeMillis = selectionTime + 2)
                    h.frame()
                    h.scene.sendPointerEvent(PointerEventType.Release, end, type = PointerType.Mouse,
                        buttons = PointerButtons(), button = PointerButton.Primary, timeMillis = selectionTime + 3)
                    repeat(4) { h.frame() }
                }
                fun confirm() = h.click(h.nodes().single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("确认引用") == true
                }.boundsInRoot.center)
                select()
                h.text("引用")
                h.text("Ctrl+L")
                assertTrue(h.nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "注释" } == true })
                assertTrue(received.isEmpty())
                assertTrue(h.scene.sendKeyEvent(KeyEvent(Key.L, KeyEventType.KeyDown, isCtrlPressed = true)))
                repeat(4) { h.frame() }
                h.text("添加可选评论…")
                assertTrue(received.isEmpty(), "打开评论框不能提交引用或请求")
                val editor = h.nodes().single { it.config.contains(SemanticsProperties.EditableText) }
                editor.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("为什么推荐这几首？"))
                repeat(4) { h.frame() }
                h.scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown))
                repeat(4) { h.frame() }
                assertEquals(1, received.size)
                assertEquals("为什么推荐这几首？", received.single().second)
                val selected = received.single().first
                assertTrue(selected.isNotBlank() && selected.length < "Alpha Beta Gamma".length)
                assertNull(clipboard)

                select()
                h.click("引用")
                h.scene.sendKeyEvent(KeyEvent(Key.Escape, KeyEventType.KeyDown))
                repeat(4) { h.frame() }
                assertEquals(1, received.size, "Esc 取消可选评论，不保留半成品引用")
                select()
                h.click("引用")
                confirm()
                assertEquals(selected to "", received.last(), "空评论也可确认引用")
                assertEquals(2, received.size)
                assertNull(clipboard)

                select()
                val position = h.text("Alpha Beta Gamma").boundsInRoot.center
                h.scene.sendPointerEvent(PointerEventType.Press, position, type = PointerType.Mouse,
                    buttons = PointerButtons(isSecondaryPressed = true), button = PointerButton.Secondary)
                h.scene.sendPointerEvent(PointerEventType.Release, position, type = PointerType.Mouse,
                    buttons = PointerButtons(), button = PointerButton.Secondary)
                repeat(4) { h.frame() }
                assertTrue(h.nodes().none { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text in listOf("Copy", "Paste", "Cut", "Select all", "复制", "粘贴") } == true
                })
                h.scene.sendKeyEvent(KeyEvent(Key.C, KeyEventType.KeyDown, isCtrlPressed = true))
                repeat(4) { h.frame() }
                val copied = (clipboard?.nativeClipEntry as? java.awt.datatransfer.Transferable)
                    ?.getTransferData(java.awt.datatransfer.DataFlavor.stringFlavor) as? String
                assertEquals(selected, copied)
                assertEquals(2, received.size)
            }
        }
    }

    @Test
    fun `quote attachments preserve the composer draft and support review comment editing and removal`() {
        for (dark in listOf(false, true)) {
            val directory = TestWorkspace.directory("quote-attachments-")
            val library = testLibrary({ false }, { emptyList() }, currentMediaProvider = { null }, isPlayingProvider = { false })
            val tools = AuraToolRegistry(library)
            val client = OpenAiClient(library, tools) { "" }
            val controller = EmbeddedUiController(library, client, LocalDataStore(directory), ChatGptAuthService(directory),
                hostPrefsLoader = { HostPreferences(reduceMotion = true) },
                legacySeedLoader = { AiSettings(baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 15) },
                toastNotifier = { _, _ -> }, autoLoadOnInit = false, conversationEngine = client, tools = tools)
            var draft by mutableStateOf("想保留的草稿")
            var quotes by mutableStateOf(emptyList<ChatQuoteDraft>())
            var focused by mutableStateOf(false)
            val requester = androidx.compose.ui.focus.FocusRequester()
            try {
                Harness(IntSize(900, 600)).use { h ->
                    h.scene.setContent {
                        val colors = palette(dark)
                        CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(colors.canvasBg)) {
                                Box(Modifier.weight(1f)) {
                                    ChatBubble(UiChatMessage(72, "Aura", "这份歌单偏向轻快、温暖的旋律，适合午后放松。", "assistant"), colors,
                                        onQuote = { text, comment ->
                                            quotes = quotes + ChatQuoteDraft(1, 72, "Aura", text, comment)
                                            requester.requestFocus()
                                        }, quoteNumbers = quotes.indices.map { it + 1 },
                                        onPlayPlaylist = { _, _ -> error("Quoting must not play music") })
                                }
                                ChatInputArea(controller, colors, draft, focused, false, false, false, emptyList(), 0,
                                    onToggleModelPicker = {}, onToggleEffortPicker = {}, onToggleSlashPalette = {},
                                    onDismissAllPopups = {}, onSlashMoveSelection = {}, onExecuteSlashCommand = {},
                                    onInputChange = { draft = it }, onFocusChange = { focused = it }, inputFocusRequester = requester,
                                    onCompositionChange = {}, onModelBounds = {}, onEffortBounds = {}, onSlashBounds = {},
                                    quotes = quotes, onRemoveQuote = { id -> quotes = quotes.filterNot { it.id == id } },
                                    onQuoteCommentChange = { id, comment -> quotes = quotes.map { if (it.id == id) it.copy(comment = comment) else it } },
                                    onQuotesSubmitted = { quotes = emptyList() })
                            }
                        }
                    }
                    repeat(4) { h.frame() }
                    val node = h.text("这份歌单偏向轻快、温暖的旋律，适合午后放松。")
                    val layouts = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
                    node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                    val start = node.boundsInRoot.topLeft + layouts.single().getBoundingBox(0).center
                    val end = node.boundsInRoot.topLeft + layouts.single().getBoundingBox(14).center
                    h.scene.sendPointerEvent(PointerEventType.Move, start, type = PointerType.Mouse)
                    h.scene.sendPointerEvent(PointerEventType.Press, start, type = PointerType.Mouse,
                        buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
                    h.frame()
                    h.scene.sendPointerEvent(PointerEventType.Move, end, type = PointerType.Mouse,
                        buttons = PointerButtons(isPrimaryPressed = true))
                    h.scene.sendPointerEvent(PointerEventType.Release, end, type = PointerType.Mouse,
                        buttons = PointerButtons(), button = PointerButton.Primary)
                    repeat(4) { h.frame() }
                    h.capture(directory.resolve("capsule-${if (dark) "dark" else "light"}.png"), IntSize(900, 600))
                    h.click("引用")
                    h.capture(directory.resolve("comment-${if (dark) "dark" else "light"}.png"), IntSize(900, 600))
                    val popupEditor = h.nodes().single { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "" }
                    popupEditor.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("请推荐几首类似的歌曲。"))
                    repeat(4) { h.frame() }
                    h.click(h.nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("确认引用") == true }.boundsInRoot.center)
                    assertTrue(focused)
                    assertEquals("想保留的草稿", draft)
                    assertEquals(1, quotes.size)
                    h.text("1 条引用")
                    h.capture(directory.resolve("attached-${if (dark) "dark" else "light"}.png"), IntSize(900, 600))
                    h.click("1 条引用")
                    val commentEditor = h.nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("引用 1 的评论") == true }
                    commentEditor.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("换成夜晚适合的歌曲。"))
                    repeat(4) { h.frame() }
                    assertEquals("换成夜晚适合的歌曲。", quotes.single().comment)
                    assertTrue(composeQuotedPrompt(draft, quotes).contains("评论：换成夜晚适合的歌曲。"))
                    assertEquals("想保留的草稿", draft)
                    assertFalse(controller.isBusy)
                    assertTrue(controller.messages.isEmpty())
                    h.capture(directory.resolve("review-${if (dark) "dark" else "light"}.png"), IntSize(900, 600))
                    h.click(h.nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("移除引用 1") == true }.boundsInRoot.center)
                    assertTrue(quotes.isEmpty())
                    assertEquals("想保留的草稿", draft)
                    assertEquals(draft, composeQuotedPrompt(draft, quotes))
                    assertTrue(h.nodes().none { it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("已添加引用 1") == true })
                }
            } finally { controller.dispose() }
        }
    }

    @Test
    fun `shared host overlay keeps settings dismissal and navigation inset for both hook paths`() {
        for (inset in listOf(0f, 72f)) {
            val directory = TestWorkspace.directory("host-overlay-")
            val library = testLibrary({ false }, { emptyList() }, currentMediaProvider = { null }, isPlayingProvider = { false })
            val tools = AuraToolRegistry(library)
            val client = OpenAiClient(library, tools) { "" }
            val controller = EmbeddedUiController(library, client, LocalDataStore(directory), ChatGptAuthService(directory),
                hostPrefsLoader = { HostPreferences(reduceMotion = true) },
                legacySeedLoader = { AiSettings(baseUrl = "http://127.0.0.1", apiKey = "", model = "fixture", systemPrompt = "", defaultPlaylistCount = 15) },
                toastNotifier = { _, _ -> }, autoLoadOnInit = false, conversationEngine = client, tools = tools)
            try {
                controller.updateHostPreferences(HostPreferences(reduceMotion = true))
                Harness(IntSize(900, 700)).use { h ->
                    h.scene.setContent { EmbeddedHostOverlay(controller, inset) }
                    repeat(4) { h.frame() }
                    assertTrue(h.nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "关闭" } == true })
                    controller.openSettingsOverlay()
                    controller.awaitIoForTest()
                    repeat(4) { h.frame() }
                    assertEquals(1, h.nodes().count { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "关闭" } == true })
                    assertTrue(h.text("Aura · 模型管理").boundsInRoot.left >= inset)
                    h.click("关闭")
                    assertFalse(controller.showSettingsOverlay)
                    controller.open()
                    controller.awaitIoForTest()
                    repeat(4) { h.frame() }
                    assertTrue(h.text("Aura").boundsInRoot.left >= inset)
                    controller.close()
                    repeat(4) { h.frame() }
                    assertTrue(h.nodes().none { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "用户手册" } == true })
                }
            } finally { controller.dispose() }
        }
    }
}
