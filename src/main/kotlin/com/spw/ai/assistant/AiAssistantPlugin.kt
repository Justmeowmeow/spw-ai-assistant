@file:Suppress("unused")
@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.SpwPlugin
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import java.util.function.Consumer

internal fun embeddedUiStatusMessage(state: EmbeddedUiHooks.InstallState?): String = when (state) {
    null, EmbeddedUiHooks.InstallState.INACTIVE -> "Aura 尚未启动，请先启用插件"
    EmbeddedUiHooks.InstallState.PERMISSION_DENIED -> "请授予 Aura「修改应用行为与界面」权限并重新启用插件"
    EmbeddedUiHooks.InstallState.HOOK_FAILED -> "Aura 已获授权，但内嵌界面安装失败，请检查插件与 SPW 版本是否兼容；详情见 Aura 日志"
    EmbeddedUiHooks.InstallState.ACTIVE -> "Aura 已启用"
}

class AiAssistantPlugin(
    pluginContext: PluginContext
) : SpwPlugin(pluginContext) {
    private var configManager: ConfigManager? = null
    private val configListener = Consumer<ConfigHelper> { config ->
        runCatching {
            val prefs = PluginConfig.readHostPreferences(config)
            embeddedController?.updateHostPreferences(prefs)
        }
    }

    override fun start() {
        val libraryService = LibraryService()
        val chatGptAuthService = ChatGptAuthService()
        val tools = AuraToolRegistry(libraryService)
        val openAiClient = OpenAiClient(libraryService, tools, chatGptAuthService::getValidAccessToken)
        val dataStore = LocalDataStore()

        val controller = EmbeddedUiController(libraryService, openAiClient, dataStore, chatGptAuthService,
            conversationEngine = openAiClient, tools = tools)
        embeddedController = controller

        val bridge = LocalBridgeServer(
            toolRegistryProvider = { tools.forSnapshot(libraryService.snapshot(),
                autoListLoop = controller.currentEffectiveSettings().autoSwitchToListLoop) },
            libraryService = libraryService,
            stateProvider = {
                val status = tools.hostActions.readPlaybackStatus()
                val settings = controller.activeSettingsForBridge()
                org.json.JSONObject()
                    .put("version", BuildInfo.VERSION)
                    .put("trackCount", libraryService.getCachedCount())
                    .put("hasLibraryPermission", libraryService.hasLibraryReadPermission())
                    .put("isBusy", controller.isBusy)
                    .put("activeProvider", settings.providerId)
                    .put("activeModel", settings.model)
                    .put("currentPlaying", libraryService.getCurrentPlayingSummary())
                    .apply {
                        if (status != null) {
                            put(
                                "playback",
                                org.json.JSONObject()
                                    .put("state", status.playerState)
                                    .put("speed", status.playbackSpeed.toDouble())
                                    .put("mode", status.modeName)
                                    .put("modeLabel", status.modeLabel)
                                    .put("currentIndex", status.currentIndex)
                                    .put("queueSize", status.queueSize)
                            )
                        }
                    }
            },
            chatHandler = { prompt -> controller.sendChatFromBridge(prompt) }
        )
        localBridgeServer = bridge
        controller.onBridgeToggleRequest = { enabled ->
            Thread({
                runCatching { LocalBridgeServer.saveBridgeEnabled(enabled) }
                syncBridgeState(enabled, notifyToast = true)
            }, "spw-ai-bridge-toggle").apply { isDaemon = true }.start()
        }

        val hooks = EmbeddedUiHooks(controller = controller)
        hooks.install()
        embeddedHooks = hooks

        runCatching {
            val mgr = WorkshopApi.manager.createConfigManager()
            mgr.addConfigChangeListener(configListener)
            configManager = mgr
        }

        // 在后台读取 ~/.spw-ai-assistant/bridge_settings.json（默认关闭，仅用户开启过才自启）
        Thread({
            runCatching {
                if (LocalBridgeServer.loadBridgeEnabled()) {
                    syncBridgeState(true, notifyToast = false)
                }
            }
        }, "spw-ai-bridge-init").apply { isDaemon = true }.start()

        runCatching {
            WorkshopApi.ui.toast(
                embeddedUiStatusMessage(hooks.installState),
                if (hooks.isEmbeddedActive) WorkshopApi.Ui.ToastType.Success else WorkshopApi.Ui.ToastType.Warning
            )
        }
    }

    override fun stop() {
        runCatching { configManager?.removeConfigChangeListener(configListener) }
        configManager = null
        runCatching { localBridgeServer?.stop() }
        localBridgeServer = null
        runCatching { embeddedHooks?.uninstall() }
        embeddedHooks = null
        runCatching { embeddedController?.dispose() }
        embeddedController = null
        PluginConfig.clearCache()
    }

    companion object {
        @Volatile
        private var embeddedController: EmbeddedUiController? = null

        @Volatile
        private var embeddedHooks: EmbeddedUiHooks? = null

        @Volatile
        private var localBridgeServer: LocalBridgeServer? = null

        private fun syncBridgeState(enabled: Boolean, notifyToast: Boolean) {
            val bridge = localBridgeServer ?: return
            if (enabled) {
                if (bridge.isRunning) {
                    embeddedController?.updateBridgeRuntimeState(true, bridge.activePort)
                    return
                }
                bridge.start().fold(
                    onSuccess = { port ->
                        embeddedController?.updateBridgeRuntimeState(true, port)
                        AuraLog.info("LocalBridgeServer 已启动：127.0.0.1:$port")
                        if (notifyToast) {
                            WorkshopApi.ui.toast(
                                "Aura 外部 CLI 接口已开启（127.0.0.1:$port）",
                                WorkshopApi.Ui.ToastType.Success
                            )
                        }
                    },
                    onFailure = { err ->
                        embeddedController?.updateBridgeRuntimeState(false, 0)
                        AuraLog.warn("LocalBridgeServer 启动失败", err)
                        if (notifyToast) {
                            WorkshopApi.ui.toast(
                                "外部 CLI 接口启动失败：${err.message ?: err.javaClass.simpleName}",
                                WorkshopApi.Ui.ToastType.Error
                            )
                        }
                    }
                )
            } else {
                if (!bridge.isRunning) {
                    embeddedController?.updateBridgeRuntimeState(false, 0)
                    return
                }
                bridge.stop()
                embeddedController?.updateBridgeRuntimeState(false, 0)
                AuraLog.info("LocalBridgeServer 已关闭")
                if (notifyToast) {
                    WorkshopApi.ui.toast("Aura 外部 CLI 接口已关闭", WorkshopApi.Ui.ToastType.Success)
                }
            }
        }

        @JvmStatic
        @JvmName("openPresetAndModelSettings")
        fun openPresetAndModelSettings() {
            val hooks = embeddedHooks
            val controller = embeddedController
            if (hooks?.isEmbeddedActive == true && controller != null) {
                // 从 SPW 插件配置页进入时，仅在当前配置页上方弹出遮罩与弹窗，不切换到 Aura 对话页
                controller.openSettingsOverlay(tab = "models")
                return
            }
            runCatching {
                WorkshopApi.ui.toast(embeddedUiStatusMessage(hooks?.installState), WorkshopApi.Ui.ToastType.Warning)
            }
        }

        @JvmStatic
        @JvmName("testApiConnection")
        fun testApiConnection() {
            val controller = embeddedController
            if (controller == null) {
                WorkshopApi.ui.toast("Aura 尚未启动，请确认插件已启用", WorkshopApi.Ui.ToastType.Warning)
                return
            }
            controller.testConnectionFromHostSettings()
        }

        @JvmStatic
        @JvmName("openFeedback")
        fun openFeedback() {
            try {
                java.awt.Desktop.getDesktop().browse(java.net.URI(FEEDBACK_PAGE_URL))
            } catch (error: java.io.IOException) {
                reportFeedbackOpenFailure(error)
            } catch (error: UnsupportedOperationException) {
                reportFeedbackOpenFailure(error)
            } catch (error: SecurityException) {
                reportFeedbackOpenFailure(error)
            }
        }

        private fun reportFeedbackOpenFailure(error: Exception) {
            AuraLog.warn("打开意见反馈失败（${error.javaClass.simpleName}）")
            WorkshopApi.ui.toast(
                "无法打开浏览器，请手动访问 $FEEDBACK_PAGE_URL",
                WorkshopApi.Ui.ToastType.Warning
            )
        }

        @JvmStatic
        @JvmName("checkForUpdates")
        fun checkForUpdates() {
            WorkshopApi.ui.toast("正在检查更新...", WorkshopApi.Ui.ToastType.Success)
            Thread({
                try {
                    // 使用 GitHub Web /releases/latest 302 重定向获取最新版本号，避免未认证 api.github.com 60次/小时 403 限流
                    val conn = java.net.URI.create(LATEST_RELEASE_WEB_URL).toURL().openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "GET"
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.setRequestProperty("User-Agent", BuildInfo.USER_AGENT)

                    val code = conn.responseCode
                    val location = conn.getHeaderField("Location").orEmpty().trim()
                    conn.disconnect()

                    val tag = extractTagFromReleaseLocation(location)
                    if (code !in 300..399 && code !in 200..299) {
                        WorkshopApi.ui.toast("检查更新失败（HTTP $code）", WorkshopApi.Ui.ToastType.Warning)
                        return@Thread
                    }
                    if (tag.isBlank()) {
                        WorkshopApi.ui.toast(
                            "当前尚未发布 GitHub Release（当前版本 ${BuildInfo.VERSION}）",
                            WorkshopApi.Ui.ToastType.Warning
                        )
                        return@Thread
                    }

                    val targetUrl = if (location.startsWith("http")) location else "$RELEASES_PAGE_URL/tag/$tag"
                    if (!isRemoteNewer(tag, BuildInfo.VERSION)) {
                        WorkshopApi.ui.toast("已是最新版本（${BuildInfo.VERSION}）", WorkshopApi.Ui.ToastType.Success)
                    } else {
                        WorkshopApi.ui.toast(
                            "发现新版本 $tag（当前 ${BuildInfo.VERSION}），正在打开发布页...",
                            WorkshopApi.Ui.ToastType.Success
                        )
                        runCatching {
                            if (java.awt.Desktop.isDesktopSupported()) {
                                java.awt.Desktop.getDesktop().browse(java.net.URI(targetUrl))
                            }
                        }
                    }
                } catch (e: Exception) {
                    WorkshopApi.ui.toast(
                        "检查更新失败：${e.message ?: e.javaClass.simpleName}",
                        WorkshopApi.Ui.ToastType.Error
                    )
                }
            }, "spw-ai-update-check").apply { isDaemon = true }.start()
        }

        internal fun extractTagFromReleaseLocation(location: String): String {
            val marker = "/releases/tag/"
            val idx = location.indexOf(marker)
            if (idx < 0) return ""
            return location.substring(idx + marker.length)
                .substringBefore('?')
                .substringBefore('#')
                .trim()
        }

        internal fun isRemoteNewer(remoteTag: String, currentVersion: String): Boolean {
            val r = parseSemVer(remoteTag)
            val c = parseSemVer(currentVersion)
            if (r == null || c == null) {
                val rn = remoteTag.removePrefix("v").removePrefix("V").trim()
                val cn = currentVersion.removePrefix("v").removePrefix("V").trim()
                return rn.isNotEmpty() && !rn.equals(cn, ignoreCase = true)
            }
            for (i in 0 until 3) {
                if (r.core[i] != c.core[i]) return r.core[i] > c.core[i]
            }
            // 同主次修订号时，正式版（无 pre-release）高于测试版（带 -beta 等）
            return r.preRelease.isEmpty() && c.preRelease.isNotEmpty()
        }

        private data class SemVer(val core: IntArray, val preRelease: String)

        private fun parseSemVer(raw: String): SemVer? {
            val clean = raw.trim().removePrefix("v").removePrefix("V")
            if (clean.isEmpty()) return null
            val parts = clean.split('-', limit = 2)
            val nums = parts[0].split('.').mapNotNull { it.toIntOrNull() }
            if (nums.isEmpty()) return null
            val core = intArrayOf(
                nums.getOrElse(0) { 0 },
                nums.getOrElse(1) { 0 },
                nums.getOrElse(2) { 0 }
            )
            return SemVer(core, parts.getOrElse(1) { "" })
        }

        private const val LATEST_RELEASE_WEB_URL = "https://github.com/Justmeowmeow/spw-ai-assistant/releases/latest"
        private const val RELEASES_PAGE_URL = "https://github.com/Justmeowmeow/spw-ai-assistant/releases"
        private const val FEEDBACK_PAGE_URL = "https://github.com/Justmeowmeow/spw-ai-assistant/issues"
    }
}
