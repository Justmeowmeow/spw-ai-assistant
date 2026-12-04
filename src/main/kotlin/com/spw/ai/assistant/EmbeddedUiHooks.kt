@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle

/**
 * SPW 1.20 左侧栏与主内容区原生 Compose UI Hook 管理器（实验性）
 *
 * 目标 Hook 点（基于 Salt Player for Windows 1.20.0）：
 * 1. 主内容区：在 MainSurface 的 NavigationContent 之后叠加 AI 助手页面（位于所有内容页和其他插件之上，左侧栏与底部迷你播放器之下）
 * 2. 左侧边栏：在设置路由项之前插入入口，原生路由项继续由宿主渲染
 * 3. 路由联动：Hook Navigator.navigate / replace，点击其他侧边栏菜单时自动关闭 AI 助手页面
 * 4. 侧边栏单选互斥：Hook SidebarItemLayout，当 AI 助手打开时取消原生侧边栏项的选中蓝条与高亮底
 */
class EmbeddedUiHooks(
    private val controller: EmbeddedUiController
) {
    private val handles = mutableListOf<HookHandle>()
    private val hostContentHideHookAttempted = AtomicBoolean(false)

    internal enum class InstallState { INACTIVE, PERMISSION_DENIED, HOOK_FAILED, ACTIVE }

    @Volatile
    internal var installState: InstallState = InstallState.INACTIVE
        private set

    val isEmbeddedActive: Boolean get() = installState == InstallState.ACTIVE

    @Volatile
    var sidebarHookInstalled: Boolean = false
        private set

    @Volatile
    var topBarHookInstalled: Boolean = false
        private set

    fun install() {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
            installState = InstallState.PERMISSION_DENIED
            AuraLog.warn("未授予 CLASS_TRANSFORM 权限，内嵌原生 UI 未启用。")
            return
        }

        installState = InstallState.HOOK_FAILED
        val registrar = WorkshopApi.hookRegistrar

        // 1. 主内容区叠加层 Hook：
        // 注意：不在 start() 中同步 replaceComposable(AppNavigationKt)，避免在 SPW 权限弹窗（EnableModSheet）
        // 仍挂在 NavBackStack 上时热重转换 AppNavigationKt 导致权限弹窗重弹两次；
        // 透明隐藏 Hook 将在用户首次点击 Aura 入口时通过 ensureHostContentHideHookInstalled() 延迟安装。
        // 挂在 AppNavigation 之后，priority = 100（高于默认 50，因此在 Compose Box 中先绘制、位于默认优先级插件之下，
        // 不会盖住不发 Navigator 通知的第三方插件页面）
        val appNavResult = runCatching {
            registrar.afterComposable(
                className = APP_NAVIGATION_CLASS,
                methodName = APP_NAVIGATION_METHOD,
                inClass = NAV_CONTENT_SINGLETON_CLASS,
                priority = 100
            ) {
                CompositionLocalProvider(LocalAuraReducedMotion provides controller.hostPreferences.reduceMotion) {
                    HostSidebarSelectionSync(
                        isOpen = controller.isOpen,
                        openTriggerSeq = controller.openTriggerSeq
                    )
                    AnimatedVisibility(
                        visibleState = auraVisibilityState(controller.isOpen),
                        enter = fadeIn(auraTween(180)) + slideInVertically(auraTween(210)) { it / 28 },
                        exit = fadeOut(auraTween(140)) + slideOutVertically(auraTween(160)) { it / 40 }
                    ) {
                        EmbeddedAiScreen(
                            controller = controller,
                            startInsetDp = 0f
                        )
                    }
                    // 从 SPW 配置页直接打开「模型管理与 Agent 接入」时，不切入 Aura 对话页，
                    // 直接在当前配置页上方铺满遮罩并居中浮现弹窗（导航离开时由 Navigator Hook 自动关闭）
                    AnimatedVisibility(
                        visibleState = auraVisibilityState(!controller.isOpen && controller.showSettingsOverlay),
                        enter = fadeIn(auraTween(150)),
                        exit = fadeOut(auraTween(120))
                    ) {
                        val palette = rememberSpwPalette()
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                        ) {
                            HostInputShield()
                            EmbeddedSettingsModal(
                                controller = controller,
                                palette = palette,
                                onDismiss = { controller.closeSettingsOverlay() }
                            )
                        }
                    }
                }
            }
        }

        if (appNavResult.isSuccess) {
            handles.add(appNavResult.getOrThrow())
            installState = InstallState.ACTIVE
        } else {
            AuraLog.warn("AppNavigation Hook 安装失败，尝试 NavigationContent", appNavResult.exceptionOrNull())
            val surfaceContentResult = runCatching {
                registrar.afterComposable(
                    className = NAV_CONTENT_CLASS,
                    methodName = NAV_CONTENT_METHOD,
                    inClass = MAIN_SURFACE_CLASS,
                    parameterTypes = listOf(
                        "dev.chrisbanes.haze.HazeState",
                        "androidx.compose.ui.Modifier",
                        "float",
                        "float"
                    ),
                    priority = 50
                ) { call ->
                    CompositionLocalProvider(LocalAuraReducedMotion provides controller.hostPreferences.reduceMotion) {
                        HostSidebarSelectionSync(
                            isOpen = controller.isOpen,
                            openTriggerSeq = controller.openTriggerSeq
                        )
                        AnimatedVisibility(
                            visibleState = auraVisibilityState(controller.isOpen),
                            enter = fadeIn(auraTween(180)) + slideInVertically(auraTween(210)) { it / 28 },
                            exit = fadeOut(auraTween(140)) + slideOutVertically(auraTween(160)) { it / 40 }
                        ) {
                            val startInsetDp = (call.getArgument(2) as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 0f
                            EmbeddedAiScreen(
                                controller = controller,
                                startInsetDp = startInsetDp
                            )
                        }
                        AnimatedVisibility(
                            visibleState = auraVisibilityState(!controller.isOpen && controller.showSettingsOverlay),
                            enter = fadeIn(auraTween(150)),
                            exit = fadeOut(auraTween(120))
                        ) {
                            val startInsetDp = (call.getArgument(2) as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 0f
                            val palette = rememberSpwPalette()
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = startInsetDp.dp)
                            ) {
                                HostInputShield()
                                EmbeddedSettingsModal(
                                    controller = controller,
                                    palette = palette,
                                    onDismiss = { controller.closeSettingsOverlay() }
                                )
                            }
                        }
                    }
                }
            }
            surfaceContentResult.onSuccess { handle ->
                handles.add(handle)
                installState = InstallState.ACTIVE
            }.onFailure { err ->
                AuraLog.warn("主内容区 Hook 安装失败", err)
                return
            }
        }

        // 仅替换侧栏列表中的调用位置；反射调用宿主原方法不会再次进入此 Hook。
        runCatching {
            val routeItemClass = Class.forName(SpwHostSymbols.SIDEBAR_ROUTE_ITEM_CLASS)
            val routeGetter = routeItemClass.getMethod(SpwHostSymbols.SIDEBAR_ROUTE_GETTER)
            val settingsRouteClass = Class.forName(SpwHostSymbols.SETTINGS_ROUTE_CLASS)
            val renderRouteItem = Class.forName(SIDEBAR_CLASS).getMethod(
                SpwHostSymbols.SIDEBAR_ROUTE_ITEM_METHOD,
                routeItemClass, Composer::class.java, Int::class.javaPrimitiveType
            )
            registrar.replaceComposable(
                className = SIDEBAR_CLASS,
                methodName = SpwHostSymbols.SIDEBAR_ROUTE_ITEM_METHOD,
                inClass = SpwHostSymbols.SIDEBAR_ITEMS_CONTENT_CLASS,
                parameterTypes = listOf(SpwHostSymbols.SIDEBAR_ROUTE_ITEM_CLASS)
            ) { call ->
                val routeItem = call.getArgument(0)
                if (settingsRouteClass.isInstance(routeGetter.invoke(routeItem))) {
                    Column {
                        CompositionLocalProvider(LocalAuraReducedMotion provides controller.hostPreferences.reduceMotion) {
                            if (controller.showSidebarEntry) {
                                EmbeddedSidebarEntry(
                                    selected = controller.isOpen,
                                    onClick = {
                                        ensureHostContentHideHookInstalled()
                                        controller.open()
                                    },
                                    onHostRouteChanged = { controller.close() }
                                )
                            }
                        }
                        renderRouteItem.invoke(null, routeItem, currentComposer, 0)
                    }
                } else {
                    renderRouteItem.invoke(null, routeItem, currentComposer, 0)
                }
            }
        }.onSuccess { handle ->
            handles.add(handle)
            sidebarHookInstalled = true
            AuraLog.info("左侧边栏入口 Hook 安装成功，位于设置上方。")
        }.onFailure { err ->
            AuraLog.warn("左侧边栏入口 Hook 安装失败，使用顶栏入口", err)
        }

        // 2b. 关闭侧栏入口或侧栏 Hook 失败时提供顶栏入口。
        runCatching {
            registrar.afterComposable(
                className = DEBUG_CAPTION_BUTTON_CLASS,
                methodName = DEBUG_CAPTION_BUTTON_METHOD,
                inClass = CAPTION_BUTTONS_CLASS,
                parameterTypes = emptyList()
            ) {
                CompositionLocalProvider(LocalAuraReducedMotion provides controller.hostPreferences.reduceMotion) {
                    if (!controller.showSidebarEntry || !sidebarHookInstalled) {
                        EmbeddedTopBarEntry(
                            onClick = {
                                ensureHostContentHideHookInstalled()
                                controller.open()
                            }
                        )
                    }
                }
            }
        }.onSuccess { handle ->
            handles.add(handle)
            topBarHookInstalled = true
            AuraLog.info("顶部标题栏图标入口 Hook 安装成功。")
        }.onFailure { err ->
            AuraLog.warn("顶部标题栏图标入口 Hook 安装失败", err)
        }

        // 3. 监听 Navigator.navigate / replace / back / forward（优先级 200，高于第三方插件如 SPW-Listen-Stats 的 100）：
        listOf(
            "navigate" to listOf(SpwHostSymbols.SCREEN_ROUTE_CLASS),
            "replace" to listOf(SpwHostSymbols.SCREEN_ROUTE_CLASS),
            "back" to emptyList(),
            "forward" to emptyList()
        ).forEach { (navMethod, paramTypes) ->
            runCatching {
                registrar.hookMethod(
                    className = NAVIGATOR_CLASS,
                    methodName = navMethod,
                    parameterTypes = paramTypes,
                    priority = 200
                ) {
                    before {
                        if (!isSelfNavigationDispatching && (controller.isOpen || controller.showSettingsOverlay)) {
                            controller.close()
                        }
                    }
                }
            }.onSuccess { handles.add(it) }
                .onFailure { err ->
                    AuraLog.warn("Navigator.$navMethod Hook 失败", err)
                }
        }

        // 4. 侧边栏单选互斥：Hook 非 Composable 的 SidebarItemStyle (098C) 方法
        // SPW 的 hookMethod 不允许直接 Hook @Composable（如 04CC），而 04CC 内部通过 098C 计算背景/文字颜色/字重/蓝条显隐。
        // 在 098C 的 before 回调中读取 controller.isOpen 会直接让 SidebarItemLayout 的 RecomposeScope 订阅状态变化。
        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_BG_METHOD,
                parameterTypes = listOf("boolean", "boolean")
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen && !bypassSidebarStyleMask && param.args.size >= 2 && param.args[0] == true) {
                        if (param.args[1] != true) {
                            param.setResult(16L) // Color.Unspecified
                        } else {
                            param.args[0] = false
                        }
                    }
                }
            }
        }.onSuccess { handles.add(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 背景 Hook 失败", err) }

        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_TEXT_COLOR_METHOD,
                parameterTypes = listOf("boolean")
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen && param.args.isNotEmpty() && param.args[0] == true) {
                        param.args[0] = false
                    }
                }
            }
        }.onSuccess { handles.add(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 文字色 Hook 失败", err) }

        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_TEXT_STYLE_METHOD,
                parameterTypes = listOf("boolean")
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen && param.args.isNotEmpty() && param.args[0] == true) {
                        param.args[0] = false
                    }
                }
            }
        }.onSuccess { handles.add(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 字体样式 Hook 失败", err) }

        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_INDICATOR_METHOD,
                parameterTypes = emptyList()
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen) {
                        param.setResult(false)
                    }
                }
            }
        }.onSuccess { handles.add(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 蓝条指示器 Hook 失败", err) }
    }

    @OptIn(InternalComposeApi::class)
    fun ensureHostContentHideHookInstalled() {
        if (!isEmbeddedActive || !hostContentHideHookAttempted.compareAndSet(false, true)) return
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) return

        runCatching {
            val sharedLayoutMethod = Class.forName(SpwHostSymbols.SHARED_TRANSITION_SCOPE_CLASS).getMethod(
                SpwHostSymbols.SHARED_TRANSITION_LAYOUT_METHOD,
                Modifier::class.java,
                Function3::class.java,
                Composer::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            WorkshopApi.hookRegistrar.replaceComposable(
                className = SpwHostSymbols.SHARED_TRANSITION_SCOPE_CLASS,
                methodName = SpwHostSymbols.SHARED_TRANSITION_LAYOUT_METHOD,
                inClass = APP_NAVIGATION_CLASS,
                parameterTypes = listOf(
                    "androidx.compose.ui.Modifier",
                    "kotlin.jvm.functions.Function3"
                )
            ) { call ->
                val origModifier = (call.getArgument(0) as? Modifier) ?: Modifier.fillMaxSize()
                val origContent = call.getArgument(1)
                val effectiveModifier = if (controller.isOpen) origModifier.alpha(0f) else origModifier
                sharedLayoutMethod.invoke(null, effectiveModifier, origContent, currentComposer, 0, 0)
            }
        }.onSuccess { handle ->
            synchronized(handles) { handles.add(handle) }
            Snapshot.withMutableSnapshot { isHostContentHiddenHookActive = true }
            AuraLog.info("主路由透明隐藏 Hook 延迟安装成功（已启用 8 种原生窗口材质透出）。")
        }.onFailure { err ->
            Snapshot.withMutableSnapshot { isHostContentHiddenHookActive = false }
            AuraLog.warn("主路由透明隐藏 Hook 安装失败，回退至不透明画布模式", err)
        }
    }

    fun uninstall() {
        installState = InstallState.INACTIVE
        sidebarHookInstalled = false
        topBarHookInstalled = false
        hostContentHideHookAttempted.set(false)
        Snapshot.withMutableSnapshot { isHostContentHiddenHookActive = false }
        synchronized(handles) {
            handles.forEach { runCatching { it.unhook() } }
            handles.clear()
        }
    }

    companion object {
        @Volatile
        internal var isSelfNavigationDispatching: Boolean = false

        @Volatile
        internal var bypassSidebarStyleMask: Boolean = false

        internal var isHostContentHiddenHookActive: Boolean by mutableStateOf(false)

        private const val APP_NAVIGATION_CLASS = SpwHostSymbols.APP_NAVIGATION_CLASS
        private const val APP_NAVIGATION_METHOD = SpwHostSymbols.APP_NAVIGATION_METHOD
        private const val NAVIGATOR_CLASS = SpwHostSymbols.NAVIGATOR_CLASS
        private const val MAIN_SURFACE_CLASS = SpwHostSymbols.MAIN_SURFACE_CLASS
        private const val NAV_CONTENT_SINGLETON_CLASS = SpwHostSymbols.NAV_CONTENT_SINGLETON_CLASS
        private const val SIDEBAR_CLASS = SpwHostSymbols.SIDEBAR_CLASS
        private const val NAV_CONTENT_CLASS = SpwHostSymbols.NAV_CONTENT_CLASS
        private const val NAV_CONTENT_METHOD = SpwHostSymbols.NAV_CONTENT_METHOD
        private const val SIDEBAR_ITEM_STYLE_CLASS = SpwHostSymbols.SIDEBAR_ITEM_STYLE_CLASS
        private const val SIDEBAR_STYLE_BG_METHOD = SpwHostSymbols.SIDEBAR_STYLE_BG_METHOD
        private const val SIDEBAR_STYLE_TEXT_COLOR_METHOD = SpwHostSymbols.SIDEBAR_STYLE_TEXT_COLOR_METHOD
        private const val SIDEBAR_STYLE_TEXT_STYLE_METHOD = SpwHostSymbols.SIDEBAR_STYLE_TEXT_STYLE_METHOD
        private const val SIDEBAR_STYLE_INDICATOR_METHOD = SpwHostSymbols.SIDEBAR_STYLE_INDICATOR_METHOD
        private const val CAPTION_BUTTONS_CLASS = SpwHostSymbols.CAPTION_BUTTONS_CLASS
        private const val DEBUG_CAPTION_BUTTON_CLASS = SpwHostSymbols.DEBUG_CAPTION_BUTTON_CLASS
        private const val DEBUG_CAPTION_BUTTON_METHOD = SpwHostSymbols.DEBUG_CAPTION_BUTTON_METHOD
    }
}
