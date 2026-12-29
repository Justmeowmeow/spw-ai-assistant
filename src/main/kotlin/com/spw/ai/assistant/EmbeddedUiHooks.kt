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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.jvm.functions.Function3
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle

/**
 * SPW 1.21 左侧栏与主内容区原生 Compose UI Hook 管理器（实验性）
 *
 * 目标 Hook 点（基于 Salt Player for Windows 1.21.0）：
 * 1. 主内容区：在 MainSurface 的 NavigationContent 之后叠加 AI 助手页面（位于所有内容页和其他插件之上，左侧栏与底部迷你播放器之下）
 * 2. 左侧边栏：在设置路由项之前插入入口，原生路由项继续由宿主渲染
 * 3. 路由联动：Hook Navigator.navigate / replace，点击其他侧边栏菜单时自动关闭 AI 助手页面
 * 4. 侧边栏单选互斥：Hook SidebarItemLayout，当 AI 助手打开时取消原生侧边栏项的选中蓝条与高亮底
 */
class EmbeddedUiHooks(
    private val controller: EmbeddedUiController
) {
    private val hookLifetime = HookLifetime()
    private fun own(handle: HookHandle, update: () -> Unit = {}): Boolean =
        hookLifetime.add({ handle.unhook() }, update)
    private val hostContentHideHookAttempted = AtomicBoolean(false)

    internal enum class InstallState { INACTIVE, PERMISSION_DENIED, HOOK_FAILED, ACTIVE }

    @Volatile
    internal var installState: InstallState = InstallState.INACTIVE
        private set

    val isEmbeddedActive: Boolean get() = installState == InstallState.ACTIVE

    @Volatile
    private var layerHookInstalled: Boolean = false

    @Volatile
    private var appNavHookInstalled: Boolean = false

    @Volatile
    var sidebarHookInstalled: Boolean = false
        private set

    @Volatile
    var topBarHookInstalled: Boolean = false
        private set

    fun install() {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
            hookLifetime.commit { installState = InstallState.PERMISSION_DENIED }
            AuraLog.warn("未授予 CLASS_TRANSFORM 权限，内嵌原生 UI 未启用。")
            return
        }

        if (!hookLifetime.commit { installState = InstallState.HOOK_FAILED }) return
        val registrar = WorkshopApi.hookRegistrar

        // 1. 主内容区叠加层 Hook：
        // 注意：不在 start() 中同步安装 replaceComposable，避免在 SPW 权限弹窗（EnableModSheet）
        // 仍挂在 NavBackStack 上时热重转换宿主导航导致权限弹窗重弹两次；
        // 严禁对 AppNavigationKt.Content 下方（如 NavDisplay）使用延迟 replaceComposable，否则会复用父级
        // SaveableStateHolder 并触发 Key <Route> was used multiple times 崩溃。
        // 首选挂在 NAV_CONTENT_SINGLETON_CLASS -> LayerKt.Layer 唯一调用点（位于 AppNavigation 与 SaveableStateHolder 之上，
        // 且与 Salt FM 所挂的内层 AppNavigationKt.AppNavigation 完全解耦，避开 REPLACE 单槽位 .take(1) 冲突）。
        val layerResult = runCatching {
            registrar.afterComposable(
                className = LAYER_CLASS,
                methodName = LAYER_METHOD,
                inClass = NAV_CONTENT_SINGLETON_CLASS,
                parameterTypes = LAYER_PARAM_TYPES,
                priority = 100
            ) { call ->
                val layerModifier = (call.getArgument(0) as? Modifier) ?: Modifier.fillMaxSize()
                Box(modifier = layerModifier) {
                    EmbeddedHostOverlay(
                        controller = controller,
                        startInsetDp = 0f,
                        onEnsureHostHideHook = ::ensureHostContentHideHookInstalled
                    )
                }
            }
        }

        if (layerResult.isSuccess) {
            if (!own(layerResult.getOrThrow()) {
                    layerHookInstalled = true
                    installState = InstallState.ACTIVE
                }) return
        } else {
            AuraLog.warn("Layer Hook 安装失败，尝试 AppNavigation", layerResult.exceptionOrNull())
            val appNavResult = runCatching {
                registrar.afterComposable(
                    className = APP_NAVIGATION_CLASS,
                    methodName = APP_NAVIGATION_METHOD,
                    inClass = NAV_CONTENT_SINGLETON_CLASS,
                    priority = 100
                ) {
                    EmbeddedHostOverlay(
                        controller = controller,
                        startInsetDp = 0f,
                        onEnsureHostHideHook = ::ensureHostContentHideHookInstalled
                    )
                }
            }

            if (appNavResult.isSuccess) {
                if (!own(appNavResult.getOrThrow()) {
                        appNavHookInstalled = true
                        installState = InstallState.ACTIVE
                    }) return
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
                        val startInsetDp = (call.getArgument(2) as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 0f
                        EmbeddedHostOverlay(
                            controller = controller,
                            startInsetDp = startInsetDp,
                            onEnsureHostHideHook = ::ensureHostContentHideHookInstalled
                        )
                    }
                }
                surfaceContentResult.onSuccess { handle ->
                    if (!own(handle) { installState = InstallState.ACTIVE }) return
                }.onFailure { err ->
                    AuraLog.warn("主内容区 Hook 安装失败", err)
                    return
                }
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
            own(handle) { sidebarHookInstalled = true }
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
            own(handle) { topBarHookInstalled = true }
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
            }.onSuccess { own(it) }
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
        }.onSuccess { own(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 背景 Hook 失败", err) }

        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_TEXT_COLOR_METHOD,
                parameterTypes = listOf("boolean")
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen && !bypassSidebarStyleMask && param.args.isNotEmpty() && param.args[0] == true) {
                        param.args[0] = false
                    }
                }
            }
        }.onSuccess { own(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 文字色 Hook 失败", err) }

        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_TEXT_STYLE_METHOD,
                parameterTypes = listOf("boolean")
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen && !bypassSidebarStyleMask && param.args.isNotEmpty() && param.args[0] == true) {
                        param.args[0] = false
                    }
                }
            }
        }.onSuccess { own(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 字体样式 Hook 失败", err) }

        runCatching {
            registrar.hookMethod(
                className = SIDEBAR_ITEM_STYLE_CLASS,
                methodName = SIDEBAR_STYLE_INDICATOR_METHOD,
                parameterTypes = emptyList()
            ) {
                before { param ->
                    val aiOpen = controller.isOpen
                    if (aiOpen && !bypassSidebarStyleMask) {
                        param.setResult(false)
                    }
                }
            }
        }.onSuccess { own(it) }
            .onFailure { err -> AuraLog.warn("SidebarItemStyle 蓝条指示器 Hook 失败", err) }
    }

    @OptIn(InternalComposeApi::class)
    fun ensureHostContentHideHookInstalled() {
        if (!isEmbeddedActive || (!layerHookInstalled && !appNavHookInstalled) ||
            !hostContentHideHookAttempted.compareAndSet(false, true)
        ) return
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) return

        val installResult = if (layerHookInstalled) {
            runCatching {
                val layerMethod = Class.forName(LAYER_CLASS).getMethod(
                    LAYER_METHOD,
                    Modifier::class.java,
                    Boolean::class.javaPrimitiveType,
                    Function3::class.java,
                    Composer::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                WorkshopApi.hookRegistrar.replaceComposable(
                    className = LAYER_CLASS,
                    methodName = LAYER_METHOD,
                    inClass = NAV_CONTENT_SINGLETON_CLASS,
                    parameterTypes = LAYER_PARAM_TYPES,
                    priority = 100
                ) { call ->
                    val activeOwner = hostContentHideOwner
                    SideEffect {
                        if (activeOwner === this@EmbeddedUiHooks && hostContentHideRenderedOwner !== this@EmbeddedUiHooks) {
                            hostContentHideRenderedOwner = this@EmbeddedUiHooks
                        }
                    }
                    val modifier = (call.getArgument(0) as? Modifier) ?: Modifier.fillMaxSize()
                    val hasBackground = (call.getArgument(1) as? Boolean) ?: false
                    val content = call.getArgument(2)
                    layerMethod.invoke(
                        null,
                        modifier.isolateHiddenHostFocus(controller.isOpen),
                        hasBackground,
                        content,
                        currentComposer,
                        0,
                        0
                    )
                }
            }
        } else {
            runCatching {
                val appNavigationMethod = Class.forName(APP_NAVIGATION_CLASS).getMethod(
                    APP_NAVIGATION_METHOD,
                    Composer::class.java,
                    Int::class.javaPrimitiveType
                )
                WorkshopApi.hookRegistrar.replaceComposable(
                    className = APP_NAVIGATION_CLASS,
                    methodName = APP_NAVIGATION_METHOD,
                    inClass = NAV_CONTENT_SINGLETON_CLASS,
                    parameterTypes = emptyList(),
                    priority = 100
                ) {
                    val activeOwner = hostContentHideOwner
                    SideEffect {
                        if (activeOwner === this@EmbeddedUiHooks && hostContentHideRenderedOwner !== this@EmbeddedUiHooks) {
                            hostContentHideRenderedOwner = this@EmbeddedUiHooks
                        }
                    }
                    Box(Modifier.fillMaxSize().isolateHiddenHostFocus(controller.isOpen)) {
                        appNavigationMethod.invoke(null, currentComposer, 0)
                    }
                }
            }
        }

        installResult.onSuccess { handle ->
            own(handle) { Snapshot.withMutableSnapshot { hostContentHideOwner = this@EmbeddedUiHooks } }
            val targetDesc = if (layerHookInstalled) "NAV_CONTENT_SINGLETON -> LayerKt.Layer" else "NAV_CONTENT_SINGLETON -> AppNavigationKt.AppNavigation"
            AuraLog.info("主路由透明隐藏 Hook 延迟安装成功（已包装 $targetDesc 并启用原生窗口材质透出）。")
        }.onFailure { err ->
            hookLifetime.commit {
                Snapshot.withMutableSnapshot {
                    if (hostContentHideOwner === this@EmbeddedUiHooks) hostContentHideOwner = null
                    if (hostContentHideRenderedOwner === this@EmbeddedUiHooks) hostContentHideRenderedOwner = null
                }
            }
            AuraLog.warn("主路由透明隐藏 Hook 安装失败，回退至不透明画布模式", err)
        }
    }

    fun uninstall() {
        hookLifetime.close {
            installState = InstallState.INACTIVE
            layerHookInstalled = false
            appNavHookInstalled = false
            sidebarHookInstalled = false
            topBarHookInstalled = false
            Snapshot.withMutableSnapshot {
                if (hostContentHideOwner === this@EmbeddedUiHooks) hostContentHideOwner = null
                if (hostContentHideRenderedOwner === this@EmbeddedUiHooks) hostContentHideRenderedOwner = null
            }
        }
    }

    companion object {
        @Volatile
        internal var isSelfNavigationDispatching: Boolean = false

        @Volatile
        internal var bypassSidebarStyleMask: Boolean = false

        private var hostContentHideOwner: EmbeddedUiHooks? by mutableStateOf(null)
        private var hostContentHideRenderedOwner: EmbeddedUiHooks? by mutableStateOf(null)
        internal val isHostContentHiddenHookActive: Boolean
            get() = hostContentHideOwner != null && hostContentHideRenderedOwner === hostContentHideOwner

        private const val APP_NAVIGATION_CLASS = SpwHostSymbols.APP_NAVIGATION_CLASS
        private const val APP_NAVIGATION_METHOD = SpwHostSymbols.APP_NAVIGATION_METHOD
        private const val NAVIGATOR_CLASS = SpwHostSymbols.NAVIGATOR_CLASS
        private const val MAIN_SURFACE_CLASS = SpwHostSymbols.MAIN_SURFACE_CLASS
        private const val NAV_CONTENT_SINGLETON_CLASS = SpwHostSymbols.NAV_CONTENT_SINGLETON_CLASS
        private const val LAYER_CLASS = SpwHostSymbols.LAYER_CLASS
        private const val LAYER_METHOD = SpwHostSymbols.LAYER_METHOD
        private val LAYER_PARAM_TYPES = listOf(
            "androidx.compose.ui.Modifier",
            "boolean",
            "kotlin.jvm.functions.Function3"
        )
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


/** 两个宿主 Hook 共用浮层；安装位置、优先级和起始边距仍由各自注册点决定。 */
@Composable
internal fun EmbeddedHostOverlay(
    controller: EmbeddedUiController,
    startInsetDp: Float,
    onEnsureHostHideHook: () -> Unit = {}
) {
    val focusManager = LocalFocusManager.current
    LaunchedEffect(controller.isOpen) {
        if (controller.isOpen) onEnsureHostHideHook()
    }
    LaunchedEffect(controller.isOpen, controller.openTriggerSeq, controller.showSettingsOverlay) {
        if (controller.isOpen || controller.showSettingsOverlay) {
            focusManager.clearFocus(force = true)
        }
    }
    CompositionLocalProvider(LocalAuraReducedMotion provides controller.hostPreferences.reduceMotion) {
        HostSidebarSelectionSync(isOpen = controller.isOpen, openTriggerSeq = controller.openTriggerSeq)
        AnimatedVisibility(
            visibleState = auraVisibilityState(controller.isOpen),
            enter = fadeIn(auraTween(180)) + slideInVertically(auraTween(210)) { it / 28 },
            exit = fadeOut(auraTween(140)) + slideOutVertically(auraTween(160)) { it / 40 }
        ) {
            EmbeddedAiScreen(controller = controller, startInsetDp = startInsetDp)
        }
        AnimatedVisibility(
            visibleState = auraVisibilityState(!controller.isOpen && controller.showSettingsOverlay),
            enter = fadeIn(auraTween(150)),
            exit = fadeOut(auraTween(120))
        ) {
            val palette = rememberSpwPalette()
            Box(Modifier.fillMaxSize().padding(start = startInsetDp.dp).trapOverlayFocus()) {
                HostInputShield()
                EmbeddedSettingsModal(controller = controller, palette = palette, onDismiss = controller::closeSettingsOverlay)
            }
        }
    }
}
