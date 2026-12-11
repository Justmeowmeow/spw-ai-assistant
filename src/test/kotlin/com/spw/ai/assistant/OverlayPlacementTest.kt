@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OverlayPlacementTest {
    @Test
    fun `mixed language markdown follows host typography and updates colors within one theme`() {
        val directory = TestWorkspace.directory("markdown-typography-")
        for (dark in listOf(false, true)) {
            var accentOverride by mutableStateOf<androidx.compose.ui.graphics.Color?>(null)
            var activePalette by mutableStateOf<SpwPalette?>(null)
            val text = "存的是 `西班牙语流行音乐`，倾向 `Latin / MandarinPop`。\n\n" +
                "- 中文正文与 **强调文字**；`POP流行` 保留标记含义。\n\n" +
                "| 曲目 | 流派 |\n| --- | --- |\n| 起风了 | `MandarinPop` |\n\n```json\n{\"genre\": \"Latin\"}\n```"
            val size = IntSize(720, 410)
            withPointerScene({
                TestSaltTheme(dark = dark) { basePalette ->
                    val palette = accentOverride?.let { basePalette.copy(accentText = it) } ?: basePalette
                    activePalette = palette
                    Box(Modifier.padding(18.dp)) { MarkdownContent(text, palette) }
                }
            }, size) { scene, frame ->
                fun capture(name: String): Int {
                    val palette = activePalette!!
                    org.jetbrains.skia.Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                        surface.canvas.clear(palette.canvasBg.toArgb())
                        scene.draw(surface.canvas.asComposeCanvas())
                        surface.makeImageSnapshot().use { image ->
                            image.encodeToData()!!.use { data ->
                                java.nio.file.Files.write(directory.resolve("$name-${if (dark) "dark" else "light"}.png"), data.bytes)
                            }
                            val bitmap = org.jetbrains.skia.Bitmap.makeFromImage(image)
                            return (0 until size.height).sumOf { y ->
                                (0 until size.width).count { x -> bitmap.getColor(x, y) == palette.accentText.toArgb() }
                            }.also { bitmap.close() }
                        }
                    }
                }
                assertTrue(capture("original") > 0)
                accentOverride = androidx.compose.ui.graphics.Color(0xFFE000A0)
                repeat(4) { frame() }
                assertTrue(capture("changed-accent") > 0, "同模式换强调色后正文和表格不能保留旧色")
            }
        }
    }

    @Test
    fun `maintenance cards collapse long results and fit short details within the height limit`() {
        var height = 0f
        var confirms = 0
        var action by mutableStateOf(PendingHostAction(toolName = "organize_track_files", title = "整理 100 首歌曲",
            summary = "100 首，同盘整理，保留曲目关联。", argsJson = "",
            reviewDetails = (1..100).joinToString("\n\n") { "歌曲 $it\nC:/Music/$it.flac → C:/Sorted/$it.flac" }))
        withPointerScene({
            TestSaltTheme { palette ->
                Box(Modifier.onGloballyPositioned { height = it.size.height.toFloat() }) {
                    PendingHostActionCard(action, palette, onConfirm = { confirms++ }, onCancel = {})
                }
            }
        }, IntSize(600,650)) { scene, frame ->
            assertTrue(height < 180, "待确认不能默认展开 100 首：$height")
            scene.mouseClick(Offset(35f,height-25f),Offset(36f,height-25f))
            repeat(4) { frame() }
            assertEquals(1,confirms)
            action = action.copy(status = PendingHostActionStatus.UNKNOWN,
                resultMessage = (1..100).joinToString("\n") { "#$it：文件与索引待核实。" })
            repeat(4) { frame() }
            assertTrue(height < 160, "执行后日志仍须收起：$height")
            scene.mouseClick(Offset(24f,20f),Offset(25f,20f))
            repeat(4) { frame() }
            val expanded = height
            assertTrue(expanded in 370f..520f, "详情使用有界容器：$expanded")
            scene.sendPointerEvent(PointerEventType.Scroll,Offset(200f,200f),scrollDelta = Offset(0f,1000f),type = PointerType.Mouse)
            repeat(4) { frame() }
            action = action.copy(reviewDetails = "一首歌曲，保留原路径与目标路径。",resultMessage = "已核实。")
            repeat(4) { frame() }
            assertTrue(height < expanded - 150, "缩短详情后边界应自适应，不能保留固定空白：$height")
        }
    }

    @Test
    fun `metadata card is collapsed scrolls details and confirms with one click without toggling header`() {
        val previewDir = TestWorkspace.directory("metadata-card-preview-")
        for (dark in listOf(false, true)) {
            var activePalette by mutableStateOf<SpwPalette?>(null)
            var height = 0f
            var confirms = 0
            val preview = (1..20).map { MetadataTrackPreview(it, "示例歌曲 $it", "示例歌手", "C:/Demo/Album/$it.flac",
                listOf(MetadataFieldChange(MetadataField.GENRE, listOf("Blues"), "Pop"),
                    MetadataFieldChange(MetadataField.ALBUM, emptyList(), "示例专辑"))) }
            var action by mutableStateOf(PendingHostAction(id = "preview", toolName = "edit_track_metadata",
                title = "编辑 20 首歌曲的文件标签", summary = "应使用结构化预览", argsJson = "", metadataPreview = preview))
            val size = IntSize(600, 650)
            withPointerScene({
                TestSaltTheme(dark = dark) { palette ->
                    activePalette = palette
                    Box(Modifier.onGloballyPositioned { height = it.size.height.toFloat() }) {
                        PendingHostActionCard(action, palette, onConfirm = { confirms++ }, onCancel = {})
                    }
                }
            }, size) { scene, frame ->
                fun capture(name: String) {
                    org.jetbrains.skia.Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                        surface.canvas.clear(activePalette!!.canvasBg.toArgb())
                        scene.draw(surface.canvas.asComposeCanvas())
                        surface.makeImageSnapshot().use { image ->
                            image.encodeToData()!!.use { data ->
                                java.nio.file.Files.write(previewDir.resolve("$name-${if (dark) "dark" else "light"}.png"), data.bytes)
                            }
                        }
                    }
                }
                val collapsed = height
                assertTrue(collapsed in 90f..190f, "20 首批量卡片不能默认铺满页面：$collapsed")
                capture("collapsed")
                scene.mouseClick(Offset(24f, 20f), Offset(25f, 20f))
                repeat(4) { frame() }
                assertTrue(height > collapsed + 200 && height < 560, "展开列表应有高度上限：$height")
                capture("expanded")
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 200f), scrollDelta = Offset(0f, 30f), type = PointerType.Mouse)
                repeat(4) { frame() }
                capture("scrolled")
                action = action.copy(resultMessage = "仍待确认，核对后执行。")
                repeat(4) { frame() }
                assertTrue(height > collapsed + 200, "状态更新不能重置展开状态")
                scene.mouseClick(Offset(24f, 20f), Offset(25f, 20f))
                repeat(4) { frame() }
                assertTrue(height < collapsed + 40)
                scene.mouseClick(Offset(40f, height - 25f), Offset(41f, height - 25f))
                repeat(4) { frame() }
                assertEquals(1, confirms)
                assertTrue(height < collapsed + 40, "确认按钮与折叠入口应各自响应")
                for (status in listOf(PendingHostActionStatus.EXECUTED, PendingHostActionStatus.FAILED, PendingHostActionStatus.UNKNOWN)) {
                    val results = preview.mapIndexed { i, track -> MetadataTrackResult(track.index, when {
                        status == PendingHostActionStatus.EXECUTED || i == 0 -> MetadataWriteStatus.VERIFIED
                        i > 1 -> MetadataWriteStatus.NOT_EXECUTED
                        status == PendingHostActionStatus.UNKNOWN -> MetadataWriteStatus.UNKNOWN
                        else -> MetadataWriteStatus.FAILED
                    }, if (i == 0 || status == PendingHostActionStatus.EXECUTED) "已写入并核实" else "请核对歌曲与修改内容") }
                    action = action.copy(status = status,
                        resultMessage = preview.joinToString("\n") { "#${it.index} 文件标签已写入并重新读取核实。" },
                        metadataResult = MetadataBatchResult(results))
                    repeat(4) { frame() }
                    assertTrue(height < 110, "执行结果在收起状态不能铺开日志：$status $height")
                    capture("${status.name.lowercase()}-collapsed")
                    scene.mouseClick(Offset(24f, 20f), Offset(25f, 20f))
                    repeat(4) { frame() }
                    assertTrue(height in 350f..470f, "详情继续显示同一份修改对照：$status $height")
                    capture("${status.name.lowercase()}-expanded")
                    scene.mouseClick(Offset(24f, 20f), Offset(25f, 20f))
                    repeat(4) { frame() }
                }
                action = action.copy(status = PendingHostActionStatus.EXECUTED, metadataResult = null)
                repeat(4) { frame() }
                assertTrue(height < 110, "旧记录同样默认折叠")
                scene.mouseClick(Offset(24f, 20f), Offset(25f, 20f))
                repeat(4) { frame() }
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(200f, 200f), scrollDelta = Offset(0f, 1000f), type = PointerType.Mouse)
                repeat(20) { frame() }
                capture("legacy-success-bottom")
                val fullBatchHeight = height
                action = action.copy(metadataPreview = preview.take(1))
                repeat(4) { frame() }
                val singleHeight = height
                assertTrue(singleHeight < fullBatchHeight - 150, "单首详情应按内容收缩，不能留下整块空白：$singleHeight")
                capture("single-adaptive")
                action = action.copy(metadataPreview = preview.take(3))
                repeat(4) { frame() }
                assertTrue(height > singleHeight && height < fullBatchHeight, "少量详情应随内容增高，未到上限时不固定边界：$height")
                action = action.copy(metadataPreview = listOf(preview.first().copy(changes =
                    List(20) { MetadataFieldChange(MetadataField.ALBUM, listOf("原专辑"), "修改后的专辑") })))
                repeat(4) { frame() }
                assertEquals(fullBatchHeight, height, "单首字段足够多时同样限高，不能只按歌曲数量估算")
                action = action.copy(metadataPreview = preview)
                repeat(4) { frame() }
                assertEquals(fullBatchHeight, height, "恢复批量详情仍保持原有高度上限")
            }
        }
    }

    @Test
    fun `playlist tracks fit content below the height limit and scroll above it while controls stay in place`() {
        val previewDir = TestWorkspace.directory("playlist-scroll-preview-")
        for (dark in listOf(false, true)) {
            var activePalette by mutableStateOf<SpwPalette?>(null)
            var count by mutableStateOf(15)
            var height = 0f
            var played = -1
            val size = IntSize(600, 650)
            withPointerScene({
                TestSaltTheme(dark = dark) { palette ->
                    activePalette = palette
                    Box(Modifier.onGloballyPositioned { height = it.size.height.toFloat() }) {
                        PlaylistActionBanner(PersistedPlaylistCard("示例歌单", "曲目在列表内滚动查看", (1..count).map {
                            SavedPlaylistTrack("$it", "示例歌曲 $it", "示例歌手", "示例专辑", "示例歌手", "C:/Demo/$it.flac")
                        }), palette, onPlayAt = { played = it })
                    }
                }
            }, size) { scene, frame ->
                val collapsed = height
                scene.mouseClick(Offset(40f, 110f), Offset(41f, 110f))
                repeat(4) { frame() }
                val expanded = height
                assertTrue(expanded - collapsed in 349f..351f, "足量曲目仍使用原列表高度上限及间距：$collapsed → $expanded")
                count = 60
                repeat(4) { frame() }
                assertEquals(expanded, height, "增加歌曲不能撑高卡片")
                scene.sendPointerEvent(PointerEventType.Scroll, Offset(220f, 300f), scrollDelta = Offset(0f, 1000f), type = PointerType.Mouse)
                repeat(20) { frame() }
                assertEquals(-1, played, "滚动不能触发播放")
                org.jetbrains.skia.Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                    surface.canvas.clear(activePalette!!.canvasBg.toArgb())
                    scene.draw(surface.canvas.asComposeCanvas())
                    surface.makeImageSnapshot().use { image ->
                        image.encodeToData()!!.use { data ->
                            java.nio.file.Files.write(previewDir.resolve("bottom-${if (dark) "dark" else "light"}.png"), data.bytes)
                        }
                    }
                }
                scene.mouseClick(Offset(180f, height - 34f), Offset(181f, height - 34f))
                repeat(4) { frame() }
                assertEquals(59, played, "滚动后播放对应的末首，不能错用可见行序号")
                scene.mouseClick(Offset(150f, 110f), Offset(151f, 110f))
                repeat(4) { frame() }
                assertEquals(0, played, "顶部立即播放不随列表滚动")
                count = 1
                repeat(4) { frame() }
                val singleHeight = height
                assertTrue(singleHeight > collapsed && singleHeight < expanded - 200, "单首列表按内容收缩：$singleHeight")
                org.jetbrains.skia.Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                    surface.canvas.clear(activePalette!!.canvasBg.toArgb())
                    scene.draw(surface.canvas.asComposeCanvas())
                    surface.makeImageSnapshot().use { image ->
                        image.encodeToData()!!.use { data ->
                            java.nio.file.Files.write(previewDir.resolve("single-adaptive-${if (dark) "dark" else "light"}.png"), data.bytes)
                        }
                    }
                }
                count = 3
                repeat(4) { frame() }
                assertTrue(height > singleHeight && height < expanded, "少量曲目随内容增高：$height")
                count = 60
                repeat(4) { frame() }
                assertEquals(expanded, height, "增加至大量曲目恢复原高度上限")
                scene.mouseClick(Offset(40f, 110f), Offset(41f, 110f))
                repeat(4) { frame() }
                assertEquals(collapsed, height)
            }
        }
    }

    @Test
    fun `motion preference changes retain the visible editor focus and local draft`() {
        var reduced by mutableStateOf(false)
        val requester = FocusRequester()
        var creations = 0
        var focused = false
        withPointerScene({
            CompositionLocalProvider(LocalAuraReducedMotion provides reduced) {
                AnimatedVisibility(visibleState = auraVisibilityState(true),
                    enter = fadeIn(auraTween(120)), exit = fadeOut(auraTween(90))) {
                    val draft = remember { creations++; "未发送的草稿" }
                    BasicTextField(draft, {}, modifier = Modifier.focusRequester(requester)
                        .onFocusChanged { focused = it.isFocused })
                }
                LaunchedEffect(Unit) { requester.requestFocus() }
            }
        }) { _, frame ->
            repeat(3) { frame() }
            assertTrue(focused)
            for (value in listOf(true, false, true)) {
                reduced = value
                repeat(4) { frame() }
                assertEquals(1, creations, "切换动效偏好不能重建草稿或其他可见内容状态")
                assertTrue(focused, "切换动效偏好不能丢失输入焦点")
            }
        }
    }

    @Test
    fun `composer uses current action during rapid send stop transitions and keeps queue stop available`() {
        for (reduced in listOf(false, true)) {
            var busy by mutableStateOf(false)
            var hasInput by mutableStateOf(true)
            var bounds = Rect.Zero
            var sends = 0
            var stops = 0
            withPointerScene({
                TestSaltTheme(reducedMotion = reduced) { palette ->
                    Box(Modifier.onGloballyPositioned { bounds = it.boundsInRoot() }) {
                        ComposerActionButtons(busy, hasInput, palette,
                            onSend = { sends++; hasInput = false; busy = true },
                            onStop = { stops++; busy = false })
                    }
                }
            }) { scene, frame ->
                fun primaryClick() {
                    val point = Offset(bounds.right - 15f, 15f)
                    scene.mouseClick(point, point + Offset(1f, 0f))
                    frame()
                }
                primaryClick()
                assertEquals(1, sends)
                primaryClick()
                assertEquals(1, stops, "图标仍在过渡时，主按钮应立即使用停止行为")
                primaryClick()
                assertEquals(1, sends, "空输入不能再次发送")
                busy = true
                hasInput = true
                frame()
                assertEquals(66f, bounds.width, "回复中有草稿时仍保留停止和排队两个操作")
                primaryClick()
                assertEquals(2, sends)
                hasInput = true
                frame()
                scene.mouseClick(Offset(15f, 15f), Offset(16f, 15f))
                frame()
                assertEquals(2, stops)
            }
        }
    }

    @Test
    fun `reducing motion settles an active expansion and closes without waiting for exit animation`() {
        var reduced by mutableStateOf(false)
        var height = 0
        withPointerScene({
            TestSaltTheme(reducedMotion = reduced) { palette ->
                Box(Modifier.onGloballyPositioned { height = it.size.height }) {
                    ReasoningCollapsibleBlock(1, "示例过程。".repeat(30), 2000, false, palette)
                }
            }
        }) { scene, frame ->
            scene.mouseClick(Offset(20f, 12f), Offset(21f, 12f))
            repeat(2) { frame() }
            reduced = true
            repeat(4) { frame() }
            assertTrue(height > 60)
            val settled = height
            repeat(2) { frame() }
            assertEquals(settled, height, "正在展开时启用减少动效也应终止旧动画")
            scene.mouseClick(Offset(20f, 12f), Offset(21f, 12f))
            repeat(4) { frame() }
            assertTrue(height <= 30, "减少动效后应即时收起，不能继续等待原 130ms 退场；实际高度=$height")
        }
    }

    @Test
    fun `process starts expanded supports one click toggles and collapses on completion`() {
        var height = 0f
        var id by mutableStateOf(1L)
        var live by mutableStateOf(true)
        var text by mutableStateOf("先确认专辑。".repeat(40))
        withPointerScene({
            TestSaltTheme(reducedMotion = false) { palette ->
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.onGloballyPositioned { height = it.size.height.toFloat() }) {
                        ReasoningCollapsibleBlock(id, text, 7800, live, palette,
                            listOf(ConversationActivity(text), ConversationActivity("检索歌曲", "call", "search_tracks")))
                    }
                }
            }
        }) { scene, frame ->
            assertTrue(height > 60f, "处理中默认展开")
            scene.mouseClick(Offset(20f, 12f), Offset(21f, 12f))
            repeat(20) { frame() }
            assertTrue(height <= 30f, "单击应收起")
            text += "继续查找。"
            repeat(20) { frame() }
            assertTrue(height <= 30f, "同一处理阶段更新不重置手动收起")
            scene.mouseClick(Offset(20f, 12f), Offset(21f, 12f))
            repeat(20) { frame() }
            assertTrue(height > 60f, "单击应展开真实内容")
            live = false
            text += "处理完成。"
            repeat(20) { frame() }
            assertTrue(height <= 30f, "处理结束自动收起")
            scene.mouseClick(Offset(20f, 12f), Offset(21f, 12f))
            repeat(20) { frame() }
            assertTrue(height > 60f, "完成后可手动展开")
            scene.mouseClick(Offset(20f, 12f), Offset(20f, 12f))
            repeat(20) { frame() }
            assertTrue(height <= 30f, "单击应收起")
            scene.mouseClick(Offset(20f, 12f), Offset(20f, 12f))
            repeat(20) { frame() }
            id = 2L
            repeat(20) { frame() }
            assertTrue(height <= 30f, "新的消息仍默认收起")
        }
    }

    @Test
    fun `measured menus follow text and scale changes and allow one click switching dismissal and escape`() {
        var active by mutableStateOf(0)
        var label by mutableStateOf("模型")
        var fontScale by mutableStateOf(1f)
        var viewport by mutableStateOf(Rect.Zero)
        var model by mutableStateOf<Rect?>(null)
        var effort by mutableStateOf<Rect?>(null)
        var menu by mutableStateOf<Rect?>(null)
        var underlyingClicks = 0
        var selections = 0
        var menuFocused = false
        val menuFocus = FocusRequester()
        val inputFocus = FocusRequester()
        var inputFocused = false
        fun dismiss() { active = 0; inputFocus.requestFocus() }
        withPointerScene({
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                Box(Modifier.offset(20.dp, 20.dp).size(260.dp)
                    .onGloballyPositioned { viewport = it.boundsInRoot() }
                    .dismissOnOutsideMenuPress(active != 0, { menu }, { listOf(model, effort) }, ::dismiss)
                    .onPreviewKeyEvent {
                        if (active != 0 && it.type == KeyEventType.KeyDown && it.key == Key.Escape) { dismiss(); true } else false
                    }) {
                    Box(Modifier.size(60.dp).clickable { underlyingClicks++ })
                    BasicTextField("", {}, modifier = Modifier.offset(y = 180.dp).size(200.dp, 30.dp)
                        .focusRequester(inputFocus).onFocusChanged { inputFocused = it.isFocused })
                    Row(Modifier.align(Alignment.BottomStart), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        BasicText(label, style = TextStyle(fontSize = 11.sp), modifier = Modifier
                            .onGloballyPositioned { model = it.boundsInRoot() }.clickable { active = if (active == 1) 0 else 1 }
                            .padding(6.dp))
                        BasicText("思考", style = TextStyle(fontSize = 11.sp), modifier = Modifier
                            .onGloballyPositioned { effort = it.boundsInRoot() }.clickable { active = if (active == 2) 0 else 2 }
                            .padding(6.dp))
                    }
                    if (active != 0) {
                        AnchoredOverlay(if (active == 1) model else effort, viewport, { menu = it }) {
                            Box(Modifier.size(100.dp, 90.dp).focusRequester(menuFocus)
                                .onFocusChanged { menuFocused = it.isFocused }.focusable()
                                .clickable { selections++; dismiss() })
                        }
                        LaunchedEffect(active) { menuFocus.requestFocus() }
                    }
                }
            }
        }) { scene, frame ->
            fun click(bounds: Rect) { scene.mouseClick(bounds.center, bounds.center + Offset(1f, 0f)); frame() }
            click(model!!)
            assertEquals(1, active)
            assertEquals(viewport.left + 6f, menu!!.left)
            assertEquals(model!!.top - 6f, menu!!.bottom)
            click(effort!!)
            assertEquals(2, active, "Switching to the other trigger takes one click")
            val previousLeft = effort!!.left
            label = "更长的模型名称"
            fontScale = 1.25f
            repeat(3) { frame() }
            assertTrue(effort!!.left > previousLeft)
            assertTrue(menu!!.left >= viewport.left + 6 && menu!!.right <= viewport.right - 6)
            assertEquals(effort!!.top - 6f, menu!!.bottom)
            click(menu!!)
            assertEquals(1, selections)
            assertEquals(0, active)
            assertTrue(inputFocused, "Selecting a menu item restores editor focus")
            click(model!!)
            click(Rect(22f, 22f, 40f, 40f))
            assertEquals(0, active)
            assertEquals(0, underlyingClicks, "Outside dismissal must not activate the covered control")
            click(Rect(22f, 22f, 40f, 40f))
            assertEquals(1, underlyingClicks)
            click(effort!!)
            assertTrue(menuFocused)
            scene.sendKeyEvent(KeyEvent(key = Key.Escape, type = KeyEventType.KeyDown))
            frame()
            assertEquals(0, active)
            assertTrue(inputFocused)
            click(model!!)
            click(model!!)
            assertEquals(0, active, "Clicking the open trigger closes its menu")
            click(effort!!)
            click(Rect(30f, 205f, 50f, 215f))
            assertEquals(0, active, "The editor area is outside the menu too")
            assertTrue(inputFocused)
        }
    }

    @Test
    fun `tall popup scroll area stays on one side of its trigger and within viewport`() {
        var bounds by mutableStateOf(Rect.Zero)
        var density by mutableStateOf(1f)
        withPointerScene({
            CompositionLocalProvider(LocalDensity provides Density(density)) {
                Box(Modifier.fillMaxSize()) {
                    AnchoredOverlay(Rect(230f, 160f, 280f, 190f), Rect(0f, 0f, 300f, 300f), { bounds = it }) {
                        Box(Modifier.size(240.dp, 1000.dp).verticalScroll(rememberScrollState()))
                    }
                }
            }
        }) { _, frame ->
            for (scale in listOf(1f, 1.5f, 2f)) {
                density = scale
                repeat(3) { frame() }
                assertEquals(160f - 6f * scale, bounds.bottom)
                assertEquals(6f * scale, bounds.top)
                assertEquals(300f - 6f * scale, bounds.right)
            }
        }
    }

    @Test
    fun `first click survives slight mouse movement with a focused field and nested modal`() {
        var clicks = 0
        var backdropClicks = 0
        var panelClicks = 0
        var fieldFocused = false
        val focus = FocusRequester()
        withPointerScene({
            Box(Modifier.fillMaxSize()) {
                HostInputShield()
                Box(Modifier.fillMaxSize().clickable { backdropClicks++ }) {
                    Box(Modifier.size(180.dp).clickable { panelClicks++ }) {
                        Box(Modifier.size(60.dp, 30.dp).clickable { clicks++ })
                        BasicTextField("fixture", {}, modifier = Modifier.offset(y = 70.dp)
                            .focusRequester(focus).onFocusChanged { fieldFocused = it.isFocused })
                    }
                }
            }
        }) { scene, frame ->
            focus.requestFocus()
            frame()
            assertTrue(fieldFocused)
            repeat(10) { index ->
                scene.mouseClick(Offset(20f, 20f), Offset(21f, 20f))
                assertEquals(index + 1, clicks, "Each click must trigger exactly once")
            }
            assertEquals(0, backdropClicks)
            assertEquals(0, panelClicks)
        }
    }

    @Test
    fun `blank overlay blocks host input and closing does not click through`() {
        var visible by mutableStateOf(true)
        var closes = 0
        var hostClicks = 0
        var hostEvents = 0
        withPointerScene({
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.type != PointerEventType.Enter && event.type != PointerEventType.Exit) hostEvents++
                        }
                    }
                }.clickable { hostClicks++ })
                if (visible) {
                    Box(Modifier.size(200.dp)) {
                        HostInputShield()
                        Box(Modifier.size(60.dp, 30.dp).clickable { closes++; visible = false })
                    }
                }
            }
        }) { scene, frame ->
            scene.mouseClick(Offset(150f, 150f), Offset(151f, 150f))
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(150f, 150f), scrollDelta = Offset(0f, 3f))
            scene.mouseClick(Offset(150f, 150f), Offset(180f, 180f))
            assertEquals(0, hostEvents, "Blank-area clicks, drags and wheel events must stay above the host")
            scene.mouseClick(Offset(20f, 20f), Offset(21f, 20f))
            frame()
            assertEquals(1, closes)
            assertEquals(0, hostClicks)
            scene.mouseClick(Offset(20f, 20f), Offset(21f, 20f))
            assertEquals(1, hostClicks, "The host becomes interactive after the overlay closes")
        }
    }

    @Test
    fun `hidden host focus isolation and overlay focus trap block keyboard focus traversal to underlying host`() {
        var hidden by mutableStateOf(true)
        var hostFocused by mutableStateOf(false)
        var overlayFirstFocused by mutableStateOf(false)
        var overlaySecondFocused by mutableStateOf(false)
        val overlayFirstRequester = FocusRequester()
        lateinit var focusManager: FocusManager

        withPointerScene({
            focusManager = LocalFocusManager.current
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().isolateHiddenHostFocus(hidden)) {
                    Box(
                        Modifier
                            .size(60.dp)
                            .onFocusChanged { hostFocused = it.isFocused }
                            .focusable()
                    )
                }
                if (hidden) {
                    Box(Modifier.fillMaxSize().trapOverlayFocus()) {
                        Row {
                            Box(
                                Modifier
                                    .size(60.dp)
                                    .focusRequester(overlayFirstRequester)
                                    .onFocusChanged { overlayFirstFocused = it.isFocused }
                                    .focusable()
                            )
                            Box(
                                Modifier
                                    .size(60.dp)
                                    .onFocusChanged { overlaySecondFocused = it.isFocused }
                                    .focusable()
                            )
                        }
                    }
                }
            }
        }) { _, frame ->
            overlayFirstRequester.requestFocus()
            frame()
            assertTrue(overlayFirstFocused, "浮层首个控件应正常获焦")
            assertEquals(false, hostFocused, "底层隐藏宿主不应获焦")

            focusManager.moveFocus(FocusDirection.Next)
            frame()
            assertTrue(overlaySecondFocused, "浮层内部 Tab 切换应保持可用")
            assertEquals(false, hostFocused, "浮层内部切换不应泄漏到底层宿主")

            repeat(4) {
                focusManager.moveFocus(FocusDirection.Next)
                frame()
                assertEquals(false, hostFocused, "连续向后遍历焦点不得穿透到底层隐藏宿主")
            }
            repeat(4) {
                focusManager.moveFocus(FocusDirection.Previous)
                frame()
                assertEquals(false, hostFocused, "连续向前遍历焦点不得穿透到底层隐藏宿主")
            }

            hidden = false
            repeat(2) { frame() }
            focusManager.moveFocus(FocusDirection.Next)
            frame()
            assertTrue(hostFocused, "关闭浮层后底层宿主应恢复正常键盘焦点")
        }
    }

    @Test
    fun `shield preserves child dragging and scrolling`() {
        var dragged = 0f
        var scrolled = 0
        withPointerScene({
            val scroll = rememberScrollState()
            scrolled = scroll.value
            Box(Modifier.fillMaxSize()) {
                HostInputShield()
                Box(Modifier.size(80.dp).verticalScroll(scroll)) {
                    Box(Modifier.height(500.dp))
                }
                Box(Modifier.offset(x = 100.dp).size(80.dp).draggable(
                    rememberDraggableState { dragged += it }, Orientation.Horizontal))
            }
        }) { scene, frame ->
            scene.mouseClick(Offset(110f, 20f), Offset(160f, 20f))
            frame()
            assertTrue(dragged > 0f)
            scene.sendPointerEvent(PointerEventType.Scroll, Offset(20f, 20f), scrollDelta = Offset(0f, 3f))
            repeat(20) { frame() }
            assertTrue(scrolled > 0)
        }
    }

    @Test
    fun `anchor follows measured trigger and flips below when top space runs out`() {
        assertEquals(OverlayPosition(160, 244), placeAnchoredOverlay(
            OverlayAnchor(160, 400, 260, 430), 800, 600, 300, 150, 6, 6))
        assertEquals(OverlayPosition(160, 46), placeAnchoredOverlay(
            OverlayAnchor(160, 10, 260, 40), 800, 600, 300, 150, 6, 6))
    }

    @Test
    fun `right edge and resized viewport keep entire popup inside bounds`() {
        for (scale in listOf(1, 2, 3)) {
            val position = placeAnchoredOverlay(OverlayAnchor(700 * scale, 400 * scale, 780 * scale, 430 * scale),
                800 * scale, 600 * scale, 300 * scale, 150 * scale, 6 * scale, 6 * scale)
            assertEquals(494 * scale, position.x)
            assertEquals(244 * scale, position.y)
        }
    }

    @Test
    fun `tiny viewport and oversized content never generate negative placement`() {
        for (size in listOf(0, 1, 5, 20, 100)) {
            val position = placeAnchoredOverlay(OverlayAnchor(-10, -20, 1000, 2000), size, size, 300, 200, 6, 6)
            assertTrue(position.x >= 0 && position.y >= 0)
            assertEquals(OverlayPosition(0, 0), position)
        }
    }

    private fun withPointerScene(content: @Composable () -> Unit, size: IntSize = IntSize(300, 300), check: (ComposeScene, () -> Unit) -> Unit) {
        registerSkikoComposeImplementation()
        FrameRecomposer(Dispatchers.Unconfined).use { frames ->
            CanvasLayersComposeScene(frames, size = size).use { scene ->
                var time = 0L
                val frame = {
                    time += 16_000_000L
                    frames.performFrame(time)
                    scene.measureAndLayout()
                }
                scene.setContent(content = content)
                frame()
                check(scene, frame)
            }
        }
    }

    private fun ComposeScene.mouseClick(start: Offset, end: Offset) {
        sendPointerEvent(PointerEventType.Move, start, type = PointerType.Mouse)
        sendPointerEvent(PointerEventType.Press, start, type = PointerType.Mouse,
            buttons = PointerButtons(isPrimaryPressed = true), button = PointerButton.Primary)
        sendPointerEvent(PointerEventType.Move, end, type = PointerType.Mouse,
            buttons = PointerButtons(isPrimaryPressed = true))
        sendPointerEvent(PointerEventType.Release, end, type = PointerType.Mouse,
            buttons = PointerButtons(), button = PointerButton.Primary)
    }
}
