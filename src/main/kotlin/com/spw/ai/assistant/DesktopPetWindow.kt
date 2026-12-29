package com.spw.ai.assistant

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.Color
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltDynamicColors
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.darkSaltColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Color as AwtColor
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Window
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * 独立于 SPW 主界面的 Aura 桌面宠物透明窗口管理器。
 * 采用「固定尺寸桌宠本体窗 + 独立悬浮气泡窗」双窗架构：
 * - 展开/收起快捷提问小窗或右键菜单时，桌宠本体窗尺寸与坐标永不变化，彻底消除扩窗重绘割裂；
 * - 悬浮气泡窗常驻复用（仅控制显隐与平滑出入场动效），失焦自动收起，插件 stop() 时统一 dispose。
 */
internal class DesktopPetWindowManager(
    private val controller: EmbeddedUiController,
    private val playbackReader: () -> DesktopPetPlaybackState,
    private val playbackActionHandler: (String) -> Unit,
    private val onHideRequested: () -> Unit = {},
    private val store: DesktopPetStore = DesktopPetStore()
) {
    private val closed = AtomicBoolean(false)
    @Volatile
    private var petWindow: Window? = null
    @Volatile
    private var popoverWindow: Window? = null

    private var configState by mutableStateOf(DesktopPetConfig())
    private var playbackState by mutableStateOf(DesktopPetPlaybackState())
    private var isDragged by mutableStateOf(false)
    private var bubbleOpen by mutableStateOf(false)
    private var menuOpen by mutableStateOf(false)
    private var popoverBelow by mutableStateOf(false)
    private var happyUntilMs by mutableLongStateOf(0L)
    private var pausedSinceMs by mutableStateOf<Long?>(null)
    private var nowTickMs by mutableLongStateOf(System.currentTimeMillis())

    private var dragStartMouseX = 0
    private var dragStartMouseY = 0
    private var dragStartAnchorX = 0
    private var dragStartAnchorY = 0
    private var lastTrackId = ""

    fun setVisible(visible: Boolean) {
        if (closed.get()) return
        if (visible) {
            show()
        } else {
            hide()
        }
    }

    private fun show() {
        SwingUtilities.invokeLater {
            if (closed.get()) return@invokeLater
            val existing = petWindow
            if (existing != null && existing.isDisplayable) {
                existing.isVisible = true
                return@invokeLater
            }
            val loadedRaw = runCatching { store.load() }.getOrDefault(DesktopPetConfig())
            val loaded = if (loadedRaw.anchorX != null && loadedRaw.anchorY != null) {
                val (petW, petH) = DesktopPetStateMachine.petWindowSize(loadedRaw.sizeDp)
                val clamped = DesktopPetStateMachine.clampAnchor(
                    loadedRaw.anchorX, loadedRaw.anchorY, petW, petH, currentWorkArea()
                )
                loadedRaw.copy(anchorX = clamped.x, anchorY = clamped.y)
            } else {
                loadedRaw
            }
            configState = loaded
            playbackState = runCatching { playbackReader() }.getOrDefault(DesktopPetPlaybackState())
            lastTrackId = playbackState.trackId
            pausedSinceMs = if (playbackState.isPlaying) null else System.currentTimeMillis()

            val created: Window = runCatching { buildPetWindow(loaded) }
                .onFailure { err ->
                    AuraLog.warn("创建 Aura 桌宠透明窗口失败（${err.javaClass.simpleName}）")
                }
                .getOrNull() ?: return@invokeLater
            petWindow = created
            applyPetWindowGeometry(created, loaded)
            created.isVisible = true
            AuraLog.info("Aura 桌宠窗口已显示（size=${loaded.sizeDp}dp）")
        }
    }

    private fun hide() {
        SwingUtilities.invokeLater {
            val existingPopover = popoverWindow
            popoverWindow = null
            val existingPet = petWindow
            petWindow = null
            bubbleOpen = false
            menuOpen = false
            isDragged = false
            if (existingPopover != null) runCatching { existingPopover.dispose() }
            if (existingPet != null) {
                runCatching { existingPet.dispose() }
                AuraLog.info("Aura 桌宠窗口已隐藏")
            }
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        hide()
    }

    private fun buildPetWindow(initialConfig: DesktopPetConfig): ComposeWindow {
        val win = ComposeWindow()
        val awtWin: Window = win
        awtWin.type = Window.Type.UTILITY
        win.isUndecorated = true
        win.isResizable = false
        awtWin.isAlwaysOnTop = initialConfig.alwaysOnTop
        awtWin.background = AwtColor(0, 0, 0, 0)
        runCatching { win.isTransparent = true }
            .onFailure { AuraLog.warn("桌宠窗口不支持逐像素透明，回退普通无边框模式（${it.javaClass.simpleName}）") }

        win.setContent {
            val isDark = true
            val reduceMotion = controller.hostPreferences.reduceMotion

            // 仅桌宠可见时每 1.5s 在 IO 线程轻量轮询当前播放态；避免阻塞 AWT EDT，窗口关闭后自动随组合取消。
            LaunchedEffect(Unit) {
                while (true) {
                    val now = System.currentTimeMillis()
                    nowTickMs = now
                    val latest = withContext(Dispatchers.IO) {
                        runCatching { playbackReader() }.getOrNull()
                    }
                    if (latest != null) {
                        if (latest.isPlaying) {
                            pausedSinceMs = null
                            if (latest.trackId.isNotBlank() && lastTrackId.isNotBlank() && latest.trackId != lastTrackId) {
                                happyUntilMs = now + 2_200L
                            }
                            lastTrackId = latest.trackId
                        } else if (pausedSinceMs == null) {
                            pausedSinceMs = now
                        }
                        playbackState = latest
                    }
                    delay(1_500L)
                }
            }

            // 仅桌宠尺寸档位变化时调整本体窗（单次原子 setBounds）。
            LaunchedEffect(configState.sizeDp) {
                SwingUtilities.invokeLater {
                    val active = petWindow ?: return@invokeLater
                    applyPetWindowGeometry(active, configState)
                    val pop = popoverWindow
                    if (pop != null && pop.isVisible) {
                        applyPopoverWindowGeometry(pop, configState, menuOnly = menuOpen && !bubbleOpen)
                    }
                }
            }

            // 独立悬浮气泡窗的显隐协同：展开立即显示并聚焦，收起先播完退场动画再隐藏。
            LaunchedEffect(bubbleOpen, menuOpen, configState.sizeDp) {
                val wantOpen = bubbleOpen || menuOpen
                if (wantOpen) {
                    val menuOnly = menuOpen && !bubbleOpen
                    SwingUtilities.invokeLater {
                        if (closed.get()) return@invokeLater
                        val pop = ensurePopoverWindow(configState) ?: return@invokeLater
                        applyPopoverWindowGeometry(pop, configState, menuOnly = menuOnly)
                        if (!pop.isVisible) {
                            pop.isVisible = true
                        }
                        pop.toFront()
                        pop.requestFocus()
                    }
                } else {
                    if (!reduceMotion) {
                        delay(175L)
                    }
                    if (!bubbleOpen && !menuOpen) {
                        SwingUtilities.invokeLater {
                            val pop = popoverWindow ?: return@invokeLater
                            if (pop.isVisible) {
                                pop.isVisible = false
                            }
                        }
                    }
                }
            }

            val mood = DesktopPetStateMachine.resolveMood(
                isDragged = isDragged,
                isAiBusy = controller.isBusy,
                aiStatusText = controller.statusText,
                happyUntilMs = happyUntilMs,
                nowMs = nowTickMs,
                playback = playbackState,
                pausedSinceMs = pausedSinceMs
            )
            val bubbleState = DesktopPetStateMachine.buildQuickBubbleState(
                playback = playbackState,
                messages = controller.messages,
                isBusy = controller.isBusy,
                statusText = controller.statusText
            )

            SaltTheme(
                configs = SaltConfigs.default(isDarkTheme = isDark),
                dynamicColors = petDynamicColors
            ) {
                CompositionLocalProvider(LocalAuraReducedMotion provides reduceMotion) {
                    val palette = rememberSpwPalette()
                    DesktopPetBaseSurface(
                        mood = mood,
                        config = configState,
                        playback = playbackState,
                        bubbleOpen = bubbleOpen,
                        menuOpen = menuOpen,
                        hasPendingAlert = bubbleState.pendingActionCount > 0,
                        reduceMotion = reduceMotion,
                        palette = palette,
                        onToggleBubble = {
                            menuOpen = false
                            bubbleOpen = !bubbleOpen
                        },
                        onClosePopovers = {
                            bubbleOpen = false
                            menuOpen = false
                        },
                        onToggleMenu = { open ->
                            if (open) bubbleOpen = false
                            menuOpen = open
                        },
                        onPlaybackAction = { action ->
                            controller.submitAux {
                                runCatching { playbackActionHandler(action) }
                            }
                        },
                        onPatPet = {
                            happyUntilMs = System.currentTimeMillis() + 2_000L
                            nowTickMs = System.currentTimeMillis()
                        },
                        onDragStart = {
                            val ptr = MouseInfo.getPointerInfo()?.location ?: return@DesktopPetBaseSurface
                            if (petWindow == null) return@DesktopPetBaseSurface
                            bubbleOpen = false
                            menuOpen = false
                            val anchor = currentAnchor(configState)
                            dragStartMouseX = ptr.x
                            dragStartMouseY = ptr.y
                            dragStartAnchorX = anchor.x
                            dragStartAnchorY = anchor.y
                            isDragged = true
                        },
                        onDragMove = {
                            val ptr = MouseInfo.getPointerInfo()?.location ?: return@DesktopPetBaseSurface
                            val active = petWindow ?: return@DesktopPetBaseSurface
                            val (petW, petH) = DesktopPetStateMachine.petWindowSize(configState.sizeDp)
                            val clamped = DesktopPetStateMachine.clampAnchor(
                                anchorX = dragStartAnchorX + (ptr.x - dragStartMouseX),
                                anchorY = dragStartAnchorY + (ptr.y - dragStartMouseY),
                                petWindowWidth = petW,
                                petWindowHeight = petH,
                                workArea = currentWorkArea()
                            )
                            val updated = configState.copy(anchorX = clamped.x, anchorY = clamped.y)
                            configState = updated
                            applyPetWindowGeometry(active, updated)
                        },
                        onDragEnd = {
                            isDragged = false
                            val snapshot = configState
                            controller.submitAux { runCatching { store.save(snapshot) } }
                        },
                        onOpenMainAura = {
                            bubbleOpen = false
                            menuOpen = false
                            bringMainSpwWindowToFront()
                            controller.open()
                        }
                    )
                }
            }
        }
        return win
    }

    private fun ensurePopoverWindow(cfg: DesktopPetConfig): Window? {
        val existing = popoverWindow
        if (existing != null && existing.isDisplayable) {
            existing.isAlwaysOnTop = cfg.alwaysOnTop
            return existing
        }
        val created = runCatching { buildPopoverWindow(cfg) }
            .onFailure { err ->
                AuraLog.warn("创建 Aura 桌宠悬浮气泡窗失败（${err.javaClass.simpleName}）")
            }
            .getOrNull() ?: return null
        popoverWindow = created
        return created
    }

    private fun buildPopoverWindow(initialConfig: DesktopPetConfig): Window {
        val win = ComposeWindow()
        val awtWin: Window = win
        awtWin.type = Window.Type.UTILITY
        win.isUndecorated = true
        win.isResizable = false
        awtWin.isAlwaysOnTop = initialConfig.alwaysOnTop
        awtWin.background = AwtColor(0, 0, 0, 0)
        // 点击桌面或其他应用失去焦点时自动平滑收起气泡与菜单；点击桌宠本体交由本体点击处理，避免重复切换。
        awtWin.addWindowFocusListener(object : WindowFocusListener {
            override fun windowGainedFocus(e: WindowEvent?) = Unit
            override fun windowLostFocus(e: WindowEvent?) {
                if (e?.oppositeWindow === petWindow) return
                if (!isDragged && (bubbleOpen || menuOpen)) {
                    bubbleOpen = false
                    menuOpen = false
                }
            }
        })
        runCatching { win.isTransparent = true }
            .onFailure { AuraLog.warn("桌宠悬浮气泡窗不支持逐像素透明（${it.javaClass.simpleName}）") }

        win.setContent {
            val isDark = true
            val reduceMotion = controller.hostPreferences.reduceMotion
            val mood = DesktopPetStateMachine.resolveMood(
                isDragged = isDragged,
                isAiBusy = controller.isBusy,
                aiStatusText = controller.statusText,
                happyUntilMs = happyUntilMs,
                nowMs = nowTickMs,
                playback = playbackState,
                pausedSinceMs = pausedSinceMs
            )
            val bubbleState = DesktopPetStateMachine.buildQuickBubbleState(
                playback = playbackState,
                messages = controller.messages,
                isBusy = controller.isBusy,
                statusText = controller.statusText
            )

            SaltTheme(
                configs = SaltConfigs.default(isDarkTheme = isDark),
                dynamicColors = petDynamicColors
            ) {
                CompositionLocalProvider(LocalAuraReducedMotion provides reduceMotion) {
                    val palette = rememberSpwPalette()
                    DesktopPetPopoverSurface(
                        config = configState,
                        bubbleState = bubbleState,
                        bubbleOpen = bubbleOpen,
                        menuOpen = menuOpen,
                        reduceMotion = reduceMotion,
                        palette = palette,
                        popoverBelow = popoverBelow,
                        mood = mood,
                        playback = playbackState,
                        onSendPrompt = { prompt ->
                            controller.sendMessage(prompt)
                        },
                        onStopGeneration = { controller.stopCurrentRequest() },
                        onNewSession = { controller.startNewSession() },
                        onOpenMainAura = {
                            bubbleOpen = false
                            menuOpen = false
                            bringMainSpwWindowToFront()
                            controller.open()
                        },
                        onOpenBubble = {
                            menuOpen = false
                            bubbleOpen = true
                        },
                        onCloseBubble = { bubbleOpen = false },
                        onCloseMenu = { menuOpen = false },
                        onChangeSize = { size ->
                            val updated = configState.copy(sizeDp = size.dp)
                            configState = updated
                            controller.submitAux { runCatching { store.save(updated) } }
                        },
                        onToggleAlwaysOnTop = {
                            val updated = configState.copy(alwaysOnTop = !configState.alwaysOnTop)
                            configState = updated
                            SwingUtilities.invokeLater {
                                petWindow?.isAlwaysOnTop = updated.alwaysOnTop
                                val pop = popoverWindow
                                if (pop != null) {
                                    pop.isAlwaysOnTop = updated.alwaysOnTop
                                    if (pop.isVisible) {
                                        pop.toFront()
                                    }
                                }
                            }
                            controller.submitAux { runCatching { store.save(updated) } }
                        },
                        onResetPosition = {
                            val updated = configState.copy(anchorX = null, anchorY = null)
                            configState = updated
                            SwingUtilities.invokeLater {
                                petWindow?.let { applyPetWindowGeometry(it, updated) }
                                val pop = popoverWindow
                                if (pop != null && pop.isVisible) {
                                    applyPopoverWindowGeometry(pop, updated, menuOnly = menuOpen && !bubbleOpen)
                                }
                            }
                            controller.submitAux { runCatching { store.save(updated) } }
                        },
                        onHidePet = {
                            hide()
                            onHideRequested()
                        }
                    )
                }
            }
        }
        return awtWin
    }

    private fun currentAnchor(cfg: DesktopPetConfig): WindowCoordinates {
        val workArea = currentWorkArea()
        val (width, height) = DesktopPetStateMachine.petWindowSize(cfg.sizeDp)
        if (cfg.anchorX != null && cfg.anchorY != null) {
            return DesktopPetStateMachine.clampAnchor(cfg.anchorX, cfg.anchorY, width, height, workArea)
        }
        return DesktopPetStateMachine.defaultAnchor(workArea, cfg.sizeDp)
    }

    private fun applyPetWindowGeometry(active: Window, cfg: DesktopPetConfig) {
        val (width, height) = DesktopPetStateMachine.petWindowSize(cfg.sizeDp)
        val workArea = currentWorkArea()
        val anchor = currentAnchor(cfg)
        val pos = DesktopPetStateMachine.windowBoundsForAnchor(
            anchorX = anchor.x,
            anchorY = anchor.y,
            windowWidth = width,
            windowHeight = height,
            workArea = workArea
        )
        if (active.x != pos.x || active.y != pos.y || active.width != width || active.height != height) {
            active.setBounds(pos.x, pos.y, width, height)
        }
    }

    private fun applyPopoverWindowGeometry(popover: Window, cfg: DesktopPetConfig, menuOnly: Boolean = false) {
        val width = POPOVER_WINDOW_WIDTH
        val height = POPOVER_WINDOW_HEIGHT
        val workArea = currentWorkArea()
        val anchor = currentAnchor(cfg)
        val placement = DesktopPetStateMachine.popoverBoundsForPet(
            anchorX = anchor.x,
            anchorY = anchor.y,
            petSizeDp = cfg.sizeDp,
            popoverWidth = width,
            popoverHeight = height,
            menuOnly = menuOnly,
            workArea = workArea
        )
        popoverBelow = placement.placeBelow
        if (popover.x != placement.x || popover.y != placement.y || popover.width != width || popover.height != height) {
            popover.setBounds(placement.x, placement.y, width, height)
        }
    }

    private fun currentWorkArea(): ScreenWorkArea {
        val bounds = runCatching {
            GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        }.getOrNull()
        return if (bounds != null && bounds.width > 0 && bounds.height > 0) {
            ScreenWorkArea(bounds.x, bounds.y, bounds.width, bounds.height)
        } else {
            ScreenWorkArea(0, 0, 1920, 1040)
        }
    }

    private fun bringMainSpwWindowToFront() {
        SwingUtilities.invokeLater {
            val petWin = petWindow
            val popWin = popoverWindow
            val hostFrame = Window.getWindows().firstOrNull { candidate ->
                candidate !== petWin && candidate !== popWin && candidate is Frame && candidate.isDisplayable
            } as? Frame ?: return@invokeLater
            if ((hostFrame.extendedState and Frame.ICONIFIED) != 0) {
                hostFrame.extendedState = hostFrame.extendedState and Frame.ICONIFIED.inv()
            }
            hostFrame.isVisible = true
            hostFrame.toFront()
            hostFrame.requestFocus()
        }
    }

    companion object {
        private const val POPOVER_WINDOW_WIDTH = 360
        private const val POPOVER_WINDOW_HEIGHT = 352
        private val petDynamicColors = SaltDynamicColors.default(
            dark = darkSaltColors(highlight = Color(0xFF4CC2FF))
        )
    }
}
