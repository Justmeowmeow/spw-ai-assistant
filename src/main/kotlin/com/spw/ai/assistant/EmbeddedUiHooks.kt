@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle

/**
 * SPW 1.19.x 左侧栏与主内容区原生 Compose UI Hook 管理器（实验性）
 *
 * 目标 Hook 点（基于 Salt Player for Windows 1.19.3.0）：
 * 1. 主内容区：在 MainSurface 的 NavigationContent 之后叠加 AI 助手页面（位于所有内容页和其他插件之上，左侧栏与底部迷你播放器之下）
 * 2. 左侧边栏：优先向 Sidebar.kt 的 LazyColumn 追加入口；若参数名不可用则回退到 NavigationSidebarOverlay 的 Sidebar 之后
 * 3. 路由联动：Hook Navigator.navigate / replace，点击其他侧边栏菜单时自动关闭 AI 助手页面
 * 4. 侧边栏单选互斥：Hook SidebarItemLayout，当 AI 助手打开时取消原生侧边栏项的选中蓝条与高亮底
 */
class EmbeddedUiHooks(
    private val controller: EmbeddedUiController
) {
    private val handles = mutableListOf<HookHandle>()

    @Volatile
    var isEmbeddedActive: Boolean = false
        private set

    @Volatile
    var sidebarHookInstalled: Boolean = false
        private set

    @Volatile
    var topBarHookInstalled: Boolean = false
        private set

    fun install() {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
            println("[SPW-AI] 未授予 CLASS_TRANSFORM 权限，内嵌原生 UI 未启用。")
            return
        }

        val registrar = WorkshopApi.hookRegistrar

        // 1. 主内容区叠加层 Hook：
        // 挂在 AppNavigation 之后，priority = 100（高于默认 50，因此在 Compose Box 中先绘制、位于默认优先级插件之下，
        // 不会盖住不发 Navigator 通知的第三方插件页面）
        val appNavResult = runCatching {
            registrar.afterComposable(
                className = APP_NAVIGATION_CLASS,
                methodName = APP_NAVIGATION_METHOD,
                inClass = NAV_CONTENT_SINGLETON_CLASS,
                priority = 100
            ) {
                HostSidebarSelectionSync(
                    isOpen = controller.isOpen,
                    openTriggerSeq = controller.openTriggerSeq
                )
                AnimatedVisibility(
                    visible = controller.isOpen,
                    enter = fadeIn(tween(180)) + slideInVertically(tween(210)) { it / 28 },
                    exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it / 40 }
                ) {
                    EmbeddedAiScreen(
                        controller = controller,
                        startInsetDp = 0f
                    )
                }
                AnimatedVisibility(
                    visible = controller.showSettingsOverlay && !controller.isOpen,
                    enter = fadeIn(tween(160)),
                    exit = fadeOut(tween(130))
                ) {
                    EmbeddedStandaloneSettingsOverlay(controller = controller)
                }
            }
        }

        if (appNavResult.isSuccess) {
            handles.add(appNavResult.getOrThrow())
            isEmbeddedActive = true
        } else {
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
                    HostSidebarSelectionSync(
                        isOpen = controller.isOpen,
                        openTriggerSeq = controller.openTriggerSeq
                    )
                    AnimatedVisibility(
                        visible = controller.isOpen,
                        enter = fadeIn(tween(180)) + slideInVertically(tween(210)) { it / 28 },
                        exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { it / 40 }
                    ) {
                        val startInsetDp = (call.getArgument(2) as? Number)?.toFloat()?.coerceAtLeast(0f) ?: 0f
                        EmbeddedAiScreen(
                            controller = controller,
                            startInsetDp = startInsetDp
                        )
                    }
                    AnimatedVisibility(
                        visible = controller.showSettingsOverlay && !controller.isOpen,
                        enter = fadeIn(tween(160)),
                        exit = fadeOut(tween(130))
                    ) {
                        EmbeddedStandaloneSettingsOverlay(controller = controller)
                    }
                }
            }
            surfaceContentResult.onSuccess { handle ->
                handles.add(handle)
                isEmbeddedActive = true
            }.onFailure { err ->
                println("[SPW-AI] 主内容区 Hook 安装失败：${err.message}")
                return
            }
        }

        // 2. 左侧边栏入口 Hook（优先 appendContent 融入 LazyColumn，失败回退 afterComposable）
        val sidebarLazyResult = runCatching {
            registrar.appendContent<LazyListScope>(
                className = LAZY_DSL_CLASS,
                methodName = "LazyColumn",
                inClass = SIDEBAR_CLASS,
                parameter = "content"
            ) { _ ->
                item(key = "spw-ai-assistant-sidebar-entry") {
                    if (controller.showSidebarEntry) {
                        EmbeddedSidebarEntry(
                            selected = controller.isOpen,
                            onClick = { controller.open() },
                            onHostRouteChanged = { controller.close() }
                        )
                    }
                }
            }
        }

        if (sidebarLazyResult.isSuccess) {
            handles.add(sidebarLazyResult.getOrThrow())
            sidebarHookInstalled = true
            println("[SPW-AI] 左侧边栏 LazyColumn 入口 Hook 安装成功。")
        } else {
            println("[SPW-AI] 侧边栏 LazyColumn appendContent 不可用（${sidebarLazyResult.exceptionOrNull()?.message}），尝试回退到 Sidebar afterComposable...")
            val sidebarFallbackResult = runCatching {
                registrar.afterComposable(
                    className = SIDEBAR_CLASS,
                    methodName = SIDEBAR_METHOD,
                    inClass = NAV_CONTENT_CLASS
                ) {
                    if (controller.showSidebarEntry) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(bottom = 86.dp),
                            contentAlignment = Alignment.BottomCenter
                        ) {
                            EmbeddedSidebarEntry(
                                selected = controller.isOpen,
                                onClick = { controller.open() },
                                onHostRouteChanged = { controller.close() }
                            )
                        }
                    }
                }
            }
            sidebarFallbackResult.onSuccess { handle ->
                handles.add(handle)
                sidebarHookInstalled = true
                println("[SPW-AI] 左侧边栏回退入口 Hook 安装成功。")
            }.onFailure { err ->
                println("[SPW-AI] 左侧边栏入口 Hook 安装失败，仍可通过 Ctrl+Alt+A 呼出内嵌页面：${err.message}")
            }
        }

        // 2b. 顶部标题栏图标入口 Hook（当「在左侧栏显示 Aura 入口」关闭时显示）
        runCatching {
            registrar.afterComposable(
                className = DEBUG_CAPTION_BUTTON_CLASS,
                methodName = DEBUG_CAPTION_BUTTON_METHOD,
                inClass = CAPTION_BUTTONS_CLASS,
                parameterTypes = emptyList()
            ) {
                if (!controller.showSidebarEntry) {
                    EmbeddedTopBarEntry(
                        selected = controller.isOpen,
                        onClick = { controller.open() }
                    )
                }
            }
        }.onSuccess { handle ->
            handles.add(handle)
            topBarHookInstalled = true
            println("[SPW-AI] 顶部标题栏图标入口 Hook 安装成功。")
        }.onFailure { err ->
            println("[SPW-AI] 顶部标题栏图标入口 Hook 安装失败：${err.message}")
        }

        // 3. 监听 Navigator.navigate / replace / back / forward（优先级 200，高于第三方插件如 SPW-Listen-Stats 的 100）：
        // 这样无论在左侧栏模式还是顶部图标模式，点击「统计」等通过同路由 navigate 发起退出协商的第三方插件、
        // 或点击返回/前进/任意原生菜单时，我们都会在对方提前返回前先收到通知并关闭 AI 页面；
        // 同时跳过我们自己打开时发出的同路由协商调用（isSelfNavigationDispatching）。
        listOf(
            "navigate" to listOf("com.xuncorp.voxzen.ui.navigation.ScreenRoute"),
            "replace" to listOf("com.xuncorp.voxzen.ui.navigation.ScreenRoute"),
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
                        if (!isSelfNavigationDispatching && controller.isOpen) {
                            controller.close()
                        }
                    }
                }
            }.onSuccess { handles.add(it) }
                .onFailure { err ->
                    println("[SPW-AI] Navigator.$navMethod Hook 失败：${err.message}")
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
    }

    fun uninstall() {
        isEmbeddedActive = false
        sidebarHookInstalled = false
        topBarHookInstalled = false
        handles.forEach { runCatching { it.unhook() } }
        handles.clear()
    }

    companion object {
        @Volatile
        internal var isSelfNavigationDispatching: Boolean = false

        @Volatile
        internal var bypassSidebarStyleMask: Boolean = false

        // SPW 1.19.3.0 Hook 目标签名
        private const val APP_NAVIGATION_CLASS = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
        private const val APP_NAVIGATION_METHOD = "AppNavigation"
        private const val NAVIGATOR_CLASS = "com.xuncorp.voxzen.ui.navigation.Navigator"
        private const val LAZY_DSL_CLASS = "androidx.compose.foundation.lazy.LazyDslKt"

        // 混淆后的宿主类（SPW 1.19.3.0）
        private const val MAIN_SURFACE_CLASS = "androidx.compose.ui.\u0525"
        private const val NAV_CONTENT_SINGLETON_CLASS = "androidx.compose.ui.\u024E"
        private const val SIDEBAR_CLASS = "androidx.compose.ui.\u0B1A"
        private const val SIDEBAR_METHOD = "\u037F"
        private const val NAV_CONTENT_CLASS = "androidx.compose.ui.\u092C"
        private const val NAV_CONTENT_METHOD = "\u037F"
        private const val SIDEBAR_ITEM_STYLE_CLASS = "androidx.compose.ui.\u098C"
        private const val SIDEBAR_STYLE_BG_METHOD = "\u037F"
        private const val SIDEBAR_STYLE_TEXT_COLOR_METHOD = "\u037F"
        private const val SIDEBAR_STYLE_TEXT_STYLE_METHOD = "\u0528"
        private const val SIDEBAR_STYLE_INDICATOR_METHOD = "\u052A"
        private const val CAPTION_BUTTONS_CLASS = "androidx.compose.ui.\u0A88"
        private const val DEBUG_CAPTION_BUTTON_CLASS = "androidx.compose.ui.\u0755"
        private const val DEBUG_CAPTION_BUTTON_METHOD = "\u037F"
    }
}
