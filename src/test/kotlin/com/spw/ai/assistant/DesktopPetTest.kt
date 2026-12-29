@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.FrameRecomposer
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopPetTest {

    @Test
    fun `all eight pet sprites exist and decode as 256x256 bitmaps`() {
        for (mood in DesktopPetMood.entries) {
            val bitmap = DesktopPetSprites.load(mood)
            assertNotNull(bitmap, "Missing or undecodable sprite for $mood (${mood.resourcePath})")
            assertEquals(256, bitmap.width, "Unexpected width for $mood")
            assertEquals(256, bitmap.height, "Unexpected height for $mood")
        }
    }

    @Test
    fun `state machine resolves mood priority and energetic playback`() {
        val now = 200_000L
        val quietPlayback = DesktopPetPlaybackState(isPlaying = false, trackTitle = "", trackArtist = "")
        val playingBallad = DesktopPetPlaybackState(
            isPlaying = true,
            trackTitle = "夜曲",
            trackArtist = "周杰伦",
            trackGenre = "Pop",
            playbackSpeed = 1.0f
        )
        val playingElectronic = DesktopPetPlaybackState(
            isPlaying = true,
            trackTitle = "Midnight Pulse",
            trackArtist = "DJ",
            trackGenre = "Electronic Dance",
            playbackSpeed = 1.0f
        )
        val playingFast = DesktopPetPlaybackState(
            isPlaying = true,
            trackTitle = "Speed Run",
            trackArtist = "Band",
            trackGenre = "Pop",
            playbackSpeed = 1.25f
        )

        // 1. DRAGGED overrides everything
        assertEquals(
            DesktopPetMood.DRAGGED,
            DesktopPetStateMachine.resolveMood(
                isDragged = true,
                isAiBusy = true,
                aiStatusText = "正在联网搜索...",
                happyUntilMs = now + 5_000L,
                nowMs = now,
                playback = playingElectronic,
                pausedSinceMs = now - 300_000L
            )
        )

        // 2. SEARCHING vs THINKING while busy
        assertEquals(
            DesktopPetMood.SEARCHING,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = true,
                aiStatusText = "正在联网搜索《夜曲》创作背景...",
                happyUntilMs = now + 5_000L,
                nowMs = now,
                playback = playingBallad,
                pausedSinceMs = null
            )
        )
        assertEquals(
            DesktopPetMood.THINKING,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = true,
                aiStatusText = "正在思考中...",
                happyUntilMs = now + 5_000L,
                nowMs = now,
                playback = playingBallad,
                pausedSinceMs = null
            )
        )

        // 3. HAPPY overrides playback
        assertEquals(
            DesktopPetMood.HAPPY,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = false,
                aiStatusText = "",
                happyUntilMs = now + 2_000L,
                nowMs = now,
                playback = playingBallad,
                pausedSinceMs = now - 500_000L
            )
        )

        // 4. VIBING vs LISTENING
        assertEquals(
            DesktopPetMood.VIBING,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = false,
                aiStatusText = "",
                happyUntilMs = 0L,
                nowMs = now,
                playback = playingElectronic,
                pausedSinceMs = null
            )
        )
        assertEquals(
            DesktopPetMood.VIBING,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = false,
                aiStatusText = "",
                happyUntilMs = 0L,
                nowMs = now,
                playback = playingFast,
                pausedSinceMs = null
            )
        )
        assertEquals(
            DesktopPetMood.LISTENING,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = false,
                aiStatusText = "",
                happyUntilMs = 0L,
                nowMs = now,
                playback = playingBallad,
                pausedSinceMs = null
            )
        )

        // 5. SLEEPY after 120s quiet idle, IDLE before 120s
        assertEquals(
            DesktopPetMood.IDLE,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = false,
                aiStatusText = "",
                happyUntilMs = 0L,
                nowMs = now,
                playback = quietPlayback,
                pausedSinceMs = now - 60_000L
            )
        )
        assertEquals(
            DesktopPetMood.SLEEPY,
            DesktopPetStateMachine.resolveMood(
                isDragged = false,
                isAiBusy = false,
                aiStatusText = "",
                happyUntilMs = 0L,
                nowMs = now,
                playback = quietPlayback,
                pausedSinceMs = now - 125_000L
            )
        )
    }

    @Test
    fun `anchor clamping handles normal, negative multi-monitor, and small work areas`() {
        val workArea = ScreenWorkArea(0, 0, 1920, 1040)
        val anchor = DesktopPetStateMachine.defaultAnchor(workArea, petSizePx = 116)
        val collapsed = DesktopPetStateMachine.windowBoundsForAnchor(
            anchorX = anchor.x,
            anchorY = anchor.y,
            windowWidth = 224,
            windowHeight = 180,
            workArea = workArea
        )
        val expanded = DesktopPetStateMachine.windowBoundsForAnchor(
            anchorX = anchor.x,
            anchorY = anchor.y,
            windowWidth = DesktopPetStateMachine.EXPANDED_WINDOW_WIDTH,
            windowHeight = 504,
            workArea = workArea
        )
        assertTrue(collapsed.x >= workArea.x)
        assertTrue(collapsed.x + 224 <= workArea.x + workArea.width)
        assertTrue(collapsed.y >= workArea.y)
        assertTrue(collapsed.y + 180 <= workArea.y + workArea.height)
        // 默认锚点不贴边，展开 352px 聊天小窗时窗口中心与桌宠完全对齐（零偏移）
        assertEquals(0, DesktopPetStateMachine.petHorizontalOffsetInWindow(anchor.x, collapsed.x, 224, 116))
        assertEquals(0, DesktopPetStateMachine.petHorizontalOffsetInWindow(anchor.x, expanded.x, DesktopPetStateMachine.EXPANDED_WINDOW_WIDTH, 116))

        // 手动拖近右边缘时，展开后通过窗口内水平补偿保证桌宠绝对屏幕坐标原地不动
        val nearRightAnchorX = 1830
        val nearCollapsed = DesktopPetStateMachine.windowBoundsForAnchor(nearRightAnchorX, anchor.y, 224, 180, workArea)
        val nearExpanded = DesktopPetStateMachine.windowBoundsForAnchor(nearRightAnchorX, anchor.y, DesktopPetStateMachine.EXPANDED_WINDOW_WIDTH, 504, workArea)
        val collapsedPetScreenX = nearCollapsed.x + 224 / 2 +
            DesktopPetStateMachine.petHorizontalOffsetInWindow(nearRightAnchorX, nearCollapsed.x, 224, 116)
        val expandedPetScreenX = nearExpanded.x + DesktopPetStateMachine.EXPANDED_WINDOW_WIDTH / 2 +
            DesktopPetStateMachine.petHorizontalOffsetInWindow(nearRightAnchorX, nearExpanded.x, DesktopPetStateMachine.EXPANDED_WINDOW_WIDTH, 116)
        assertEquals(nearRightAnchorX, collapsedPetScreenX)
        assertEquals(nearRightAnchorX, expandedPetScreenX)

        // Negative-offset left monitor
        val leftMonitor = ScreenWorkArea(-1920, 0, 1920, 1080)
        val clampedLeft = DesktopPetStateMachine.clampWindowPosition(-2500, -50, 300, 260, leftMonitor)
        assertEquals(-1920, clampedLeft.x)
        assertEquals(0, clampedLeft.y)

        // Oversized window on tiny screen does not crash and pins to origin
        val tiny = ScreenWorkArea(10, 20, 200, 150)
        val clampedTiny = DesktopPetStateMachine.clampWindowPosition(500, 500, 340, 400, tiny)
        assertEquals(10, clampedTiny.x)
        assertEquals(20, clampedTiny.y)

        // Drag anchor clamping keeps anchor inside valid screen bounds (normal & negative monitor)
        val (petW, petH) = DesktopPetStateMachine.petWindowSize(DesktopPetSize.MEDIUM.dp)
        val clampedHigh = DesktopPetStateMachine.clampAnchor(5000, 5000, petW, petH, workArea)
        assertEquals(workArea.x + workArea.width - petW / 2, clampedHigh.x)
        assertEquals(workArea.y + workArea.height, clampedHigh.y)
        val clampedLow = DesktopPetStateMachine.clampAnchor(-500, -500, petW, petH, workArea)
        assertEquals(workArea.x + petW / 2, clampedLow.x)
        assertEquals(workArea.y + petH, clampedLow.y)
        val clampedNegMon = DesktopPetStateMachine.clampAnchor(-2500, -50, petW, petH, leftMonitor)
        assertEquals(leftMonitor.x + petW / 2, clampedNegMon.x)
        assertEquals(leftMonitor.y + petH, clampedNegMon.y)
    }

    @Test
    fun `popover placement stays above normally, flips below near top edge, and tightens for menu only`() {
        val workArea = ScreenWorkArea(0, 0, 1920, 1040)
        val sizeDp = DesktopPetSize.MEDIUM.dp
        val (_, petH) = DesktopPetStateMachine.petWindowSize(sizeDp)

        // Near bottom: popover sits above pet
        val bottomBubble = DesktopPetStateMachine.popoverBoundsForPet(
            anchorX = 1400, anchorY = 1000, petSizeDp = sizeDp,
            popoverWidth = 360, popoverHeight = 352, menuOnly = false, workArea = workArea
        )
        assertFalse(bottomBubble.placeBelow)
        assertEquals(1000 - petH + 6 - 352, bottomBubble.y)

        // Menu-only anchors tighter to the pet sprite than bubble (hover bar hidden)
        val bottomMenu = DesktopPetStateMachine.popoverBoundsForPet(
            anchorX = 1400, anchorY = 1000, petSizeDp = sizeDp,
            popoverWidth = 360, popoverHeight = 352, menuOnly = true, workArea = workArea
        )
        assertFalse(bottomMenu.placeBelow)
        assertTrue(bottomMenu.y > bottomBubble.y, "Menu-only popover should sit closer to the pet sprite")

        // Near top edge: flips below pet instead of overlapping sprite
        val topBubble = DesktopPetStateMachine.popoverBoundsForPet(
            anchorX = 1400, anchorY = petH + 10, petSizeDp = sizeDp,
            popoverWidth = 360, popoverHeight = 352, menuOnly = false, workArea = workArea
        )
        assertTrue(topBubble.placeBelow)
        assertTrue(topBubble.y >= petH, "Flipped popover must sit below the pet window")
    }

    @Test
    fun `quick bubble state projects busy, truncated reply, playlist CTA, and pending action CTA`() {
        val playback = DesktopPetPlaybackState(isPlaying = true, trackTitle = "夜曲", trackArtist = "周杰伦")
        val idle = DesktopPetStateMachine.buildQuickBubbleState(
            playback = playback,
            messages = emptyList(),
            isBusy = false,
            statusText = ""
        )
        assertFalse(idle.isBusy)
        assertFalse(idle.hasPlaylistCard)
        assertEquals(0, idle.pendingActionCount)
        assertFalse(idle.showOpenInSpwCta)
        assertFalse(idle.hasReply)
        assertEquals("", idle.fullReplyText)

        // Initial welcome message should be filtered out of quick bubble replies
        val welcomeMsg = UiChatMessage(
            id = 0L,
            sender = "Aura",
            content = "你好！我是 Aura，你的本地曲库助手。",
            role = "assistant"
        )
        val welcomeState = DesktopPetStateMachine.buildQuickBubbleState(
            playback = playback,
            messages = listOf(welcomeMsg),
            isBusy = false,
            statusText = ""
        )
        assertFalse(welcomeState.hasReply)
        assertEquals("", welcomeState.fullReplyText)

        val longText = "这是一段很长的回复内容。".repeat(120)
        val msg = UiChatMessage(
            id = 1L,
            sender = "Aura",
            content = longText,
            role = "assistant",
            playlistCard = PersistedPlaylistCard(
                title = "深夜微醺",
                description = "适合安静听",
                tracks = listOf(
                    SavedPlaylistTrack(
                        id = "1",
                        title = "夜曲",
                        artist = "周杰伦",
                        album = "十一月的萧邦",
                        albumArtist = "周杰伦",
                        path = "C:/Music/yeqiu.flac"
                    )
                )
            ),
            pendingActions = listOf(
                PendingHostAction(
                    id = "act-1",
                    toolName = "clear_queue",
                    title = "清空播放队列",
                    summary = "待确认",
                    argsJson = "{}",
                    status = PendingHostActionStatus.PENDING
                )
            )
        )
        val projected = DesktopPetStateMachine.buildQuickBubbleState(
            playback = playback,
            messages = listOf(msg),
            isBusy = false,
            statusText = ""
        )
        assertTrue(projected.replyPreview.endsWith("…"))
        assertTrue(projected.replyPreview.length <= DesktopPetStateMachine.QUICK_BUBBLE_PREVIEW_LIMIT + 1)
        assertTrue(projected.hasPlaylistCard)
        assertEquals(1, projected.pendingActionCount)
        assertTrue(projected.showOpenInSpwCta)
        assertTrue(projected.hasReply)
        assertEquals(longText.trim(), projected.fullReplyText)
    }

    @Test
    fun `desktop pet store persists config and falls back safely on corrupt json`() {
        val dir = TestWorkspace.directory("desktop-pet-store-")
        val store = DesktopPetStore(baseDir = dir)

        val initial = store.load()
        assertEquals(DesktopPetConfig(), initial)

        val saved = DesktopPetConfig(
            sizeDp = DesktopPetSize.LARGE.dp,
            alwaysOnTop = false,
            anchorX = 1480,
            anchorY = 960
        )
        store.save(saved)
        assertEquals(saved, store.load())

        java.nio.file.Files.writeString(dir.resolve("desktop_pet.json"), "{not-valid-json")
        assertEquals(DesktopPetConfig(), store.load())
    }

    @Test
    fun `desktop pet surface renders collapsed, quick bubble, and context menu cleanly`() {
        val configs = listOf(
            Triple(false, false, DesktopPetMood.IDLE),
            Triple(true, false, DesktopPetMood.THINKING),
            Triple(false, true, DesktopPetMood.LISTENING)
        )
        registerSkikoComposeImplementation()
        for ((bubbleOpen, menuOpen, mood) in configs) {
            FrameRecomposer(Dispatchers.Unconfined).use { frames ->
                CanvasLayersComposeScene(frames, size = IntSize(360, 440)).use { scene ->
                    scene.setContent {
                        TestSaltTheme(dark = true, reducedMotion = true) { palette ->
                            DesktopPetSurface(
                                mood = mood,
                                config = DesktopPetConfig(sizeDp = DesktopPetSize.MEDIUM.dp),
                                playback = DesktopPetPlaybackState(
                                    isPlaying = mood == DesktopPetMood.LISTENING,
                                    trackTitle = "夜曲",
                                    trackArtist = "周杰伦"
                                ),
                                bubbleState = DesktopPetQuickBubbleState(
                                    headerText = "周杰伦 - 夜曲",
                                    replyPreview = "你正在听的是 **周杰伦《夜曲》**。\n\n- 收录于 `十一月的萧邦`\n- 适合深夜安静聆听",
                                    isBusy = mood == DesktopPetMood.THINKING,
                                    hasPlaylistCard = false,
                                    pendingActionCount = 0,
                                    showOpenInSpwCta = false
                                ),
                                bubbleOpen = bubbleOpen,
                                menuOpen = menuOpen,
                                reduceMotion = true,
                                palette = palette,
                                onToggleBubble = {},
                                onCloseBubble = {},
                                onToggleMenu = {},
                                onSendPrompt = {},
                                onStopGeneration = {},
                                onPlaybackAction = {},
                                onPatPet = {},
                                onDragStart = {},
                                onDragMove = {},
                                onDragEnd = {},
                                onChangeSize = {},
                                onToggleAlwaysOnTop = {},
                                onOpenMainAura = {},
                                onHidePet = {}
                            )
                        }
                    }
                    frames.performFrame(16_000_000L)
                    scene.measureAndLayout()
                    val surface = Surface.makeRasterN32Premul(360, 440)
                    try {
                        scene.draw(surface.canvas.asComposeCanvas())
                    } finally {
                        surface.close()
                    }
                }
            }
        }
    }

    @Test
    fun `desktop pet popover renders context menu and quick bubble across pin and placement states`() {
        val cases = listOf(
            // bubbleOpen, menuOpen, alwaysOnTop, popoverBelow
            listOf(false, true, true, false),
            listOf(false, true, false, true),
            listOf(true, false, true, false),
            listOf(true, false, false, true)
        )
        registerSkikoComposeImplementation()
        for (flags in cases) {
            val bubbleOpen = flags[0]
            val menuOpen = flags[1]
            val alwaysOnTop = flags[2]
            val popoverBelow = flags[3]
            FrameRecomposer(Dispatchers.Unconfined).use { frames ->
                CanvasLayersComposeScene(frames, size = IntSize(360, 352)).use { scene ->
                    scene.setContent {
                        TestSaltTheme(dark = true, reducedMotion = true) { palette ->
                            DesktopPetPopoverSurface(
                                config = DesktopPetConfig(
                                    sizeDp = DesktopPetSize.MEDIUM.dp,
                                    alwaysOnTop = alwaysOnTop
                                ),
                                bubbleState = DesktopPetQuickBubbleState(
                                    headerText = "夜曲 - 周杰伦",
                                    replyPreview = "这是一段可复制的快捷回复。",
                                    isBusy = false,
                                    hasPlaylistCard = false,
                                    pendingActionCount = 0,
                                    showOpenInSpwCta = false,
                                    hasReply = true,
                                    fullReplyText = "这是一段可复制的快捷回复。"
                                ),
                                bubbleOpen = bubbleOpen,
                                menuOpen = menuOpen,
                                reduceMotion = true,
                                palette = palette,
                                popoverBelow = popoverBelow,
                                mood = if (alwaysOnTop) DesktopPetMood.LISTENING else DesktopPetMood.IDLE,
                                playback = DesktopPetPlaybackState(
                                    isPlaying = alwaysOnTop,
                                    trackTitle = "夜曲",
                                    trackArtist = "周杰伦"
                                ),
                                onSendPrompt = {},
                                onStopGeneration = {},
                                onNewSession = {},
                                onOpenMainAura = {},
                                onOpenBubble = {},
                                onCloseBubble = {},
                                onCloseMenu = {},
                                onChangeSize = {},
                                onToggleAlwaysOnTop = {},
                                onResetPosition = {},
                                onHidePet = {}
                            )
                        }
                    }
                    frames.performFrame(16_000_000L)
                    scene.measureAndLayout()
                    val surface = Surface.makeRasterN32Premul(360, 352)
                    try {
                        scene.draw(surface.canvas.asComposeCanvas())
                    } finally {
                        surface.close()
                    }
                }
            }
        }
    }
}
