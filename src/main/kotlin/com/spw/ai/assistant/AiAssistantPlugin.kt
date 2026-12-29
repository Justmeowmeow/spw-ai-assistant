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

/** 可选宿主入口尚未就绪或不兼容时提供诊断；意外程序错误继续传播。 */
internal fun optionalHostCall(label: String, call: () -> Unit) {
    try {
        call()
    } catch (error: Exception) {
        if (error !is IllegalStateException && error !is UnsupportedOperationException && error !is SecurityException) throw error
        AuraLog.warn("$label（${error.javaClass.simpleName}）")
    } catch (error: LinkageError) {
        AuraLog.warn("$label：宿主接口不兼容（${error.javaClass.simpleName}）")
    }
}

/** 释放失败不妨碍其他资源收尾；全部尝试后将错误交回插件生命周期。 */
internal fun releasePluginResources(vararg releases: Pair<String, () -> Unit>) {
    val failures = mutableListOf<Throwable>()
    for ((label, release) in releases) {
        try {
            release()
        } catch (error: Throwable) {
            if (error is InterruptedException) Thread.currentThread().interrupt()
            AuraLog.warn("$label（${error.javaClass.simpleName}）")
            failures += error
        }
    }
    val failure = failures.firstOrNull { it is Error } ?: failures.firstOrNull() ?: return
    failures.filter { it !== failure }.forEach(failure::addSuppressed)
    throw failure
}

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
    private var configListener: Consumer<ConfigHelper>? = null
    private var desktopPetManager: DesktopPetWindowManager? = null

    @Synchronized
    override fun start() {
        if (embeddedController != null) return
        AuraLog.info("Aura ${BuildInfo.VERSION} 正在启动")
        val libraryService = createSpwLibraryService()
        val chatGptAuthService = ChatGptAuthService()
        val dataStore = LocalDataStore()
        val tools = AuraToolRegistry(libraryService, personalPreferences = dataStore.personalPreferences)
        val openAiClient = OpenAiClient(libraryService, tools, chatGptAuthService::getValidAccessToken)

        val controller = EmbeddedUiController(libraryService, openAiClient, dataStore, chatGptAuthService,
            conversationEngine = openAiClient, tools = tools)
        embeddedController = controller

        val bridge = LocalBridgeServer(
            toolRegistryProvider = { tools.forSnapshot(libraryService.snapshot()) },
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
                    .put("playbackUnavailable", status == null)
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
            controller.submitAux { syncBridgeState(bridge, controller, enabled, persist = true, notifyToast = true) }
        }

        val hooks = EmbeddedUiHooks(controller = controller)
        hooks.install()
        embeddedHooks = hooks

        val petManager = DesktopPetWindowManager(
            controller = controller,
            playbackReader = {
                val item = runCatching { WorkshopApi.playback.getCurrentMediaItem() }.getOrNull()
                val playing = runCatching { WorkshopApi.playback.isPlaying() }.getOrDefault(false)
                val speed = runCatching { SpwPlaybackQueueBridge.readPlaybackSpeed() }.getOrNull() ?: 1.0f
                DesktopPetPlaybackState(
                    isPlaying = playing,
                    trackTitle = item?.title.orEmpty(),
                    trackArtist = item?.artist.orEmpty(),
                    trackGenre = item?.genre.orEmpty(),
                    playbackSpeed = speed,
                    trackId = item?.id.orEmpty()
                )
            },
            playbackActionHandler = { action ->
                tools.hostActions.controlPlayback(action, null, null, null, null)
            },
            onHideRequested = {
                optionalHostCall("显示桌宠隐藏提示失败") {
                    WorkshopApi.ui.toast("已暂时隐藏 Aura 桌宠，可在插件设置中重新开启", WorkshopApi.Ui.ToastType.Success)
                }
            }
        )
        desktopPetManager = petManager

        optionalHostCall("注册宿主设置监听失败，设置变更可能需要重新打开页面") {
            val mgr = WorkshopApi.manager.createConfigManager()
            val initialPrefs = PluginConfig.readHostPreferences(mgr.getConfig())
            controller.updateHostPreferences(initialPrefs)
            petManager.setVisible(initialPrefs.showDesktopPet)
            val listener = Consumer<ConfigHelper> { config ->
                val updated = PluginConfig.readHostPreferences(config)
                controller.updateHostPreferences(updated)
                petManager.setVisible(updated.showDesktopPet)
            }
            configListener = listener
            configManager = mgr
            mgr.addConfigChangeListener(listener)
        }

        // 在后台读取 ~/.spw-ai-assistant/bridge_settings.json（默认关闭，仅用户开启过才自启）
        controller.submitAux {
            if (LocalBridgeServer.loadBridgeEnabled()) {
                syncBridgeState(bridge, controller, true, persist = false, notifyToast = false)
            }
        }

        optionalHostCall("显示插件启动通知失败") {
            WorkshopApi.ui.toast(
                embeddedUiStatusMessage(hooks.installState),
                if (hooks.isEmbeddedActive) WorkshopApi.Ui.ToastType.Success else WorkshopApi.Ui.ToastType.Warning
            )
        }
        AuraLog.info("Aura 启动结果：${hooks.installState}")
    }

    @Synchronized
    override fun stop() {
        AuraLog.info("Aura 正在停止")
        val listener = configListener
        val manager = configManager
        val pet = desktopPetManager
        val bridge = localBridgeServer
        val hooks = embeddedHooks
        val controller = embeddedController
        configListener = null
        configManager = null
        desktopPetManager = null
        localBridgeServer = null
        embeddedHooks = null
        embeddedController = null
        releasePluginResources(
            "解除宿主设置监听失败" to { listener?.let { manager?.removeConfigChangeListener(it) } },
            "关闭桌宠窗口失败" to { pet?.close() },
            "关闭本地接口失败" to { bridge?.close() },
            "解除界面 Hook 失败" to { hooks?.uninstall() },
            "释放控制器失败" to { controller?.dispose() },
            "清空宿主偏好缓存失败" to { PluginConfig.clearCache() }
        )
        AuraLog.info("Aura 已停止")
    }

    companion object {
        @Volatile
        private var embeddedController: EmbeddedUiController? = null

        @Volatile
        private var embeddedHooks: EmbeddedUiHooks? = null

        @Volatile
        private var localBridgeServer: LocalBridgeServer? = null

        private val exportingLogs = java.util.concurrent.atomic.AtomicBoolean(false)

        private fun syncBridgeState(
            bridge: LocalBridgeServer, controller: EmbeddedUiController,
            enabled: Boolean, persist: Boolean, notifyToast: Boolean
        ) {
            bridge.configure(enabled, persist).fold(
                onSuccess = { port ->
                    if (localBridgeServer !== bridge) return@fold
                    controller.updateBridgeRuntimeState(enabled, port)
                    if (notifyToast) WorkshopApi.ui.toast(
                        if (enabled) "Aura 外部 CLI 接口已开启（127.0.0.1:$port）" else "Aura 外部 CLI 接口已关闭",
                        WorkshopApi.Ui.ToastType.Success)
                },
                onFailure = { error ->
                    if (localBridgeServer !== bridge) return@fold
                    controller.updateBridgeRuntimeState(bridge.isRunning, bridge.activePort)
                    AuraLog.warn("外部接口操作失败（${error.javaClass.simpleName}）")
                    if (notifyToast) WorkshopApi.ui.toast("外部 CLI 接口操作失败，请检查插件状态。", WorkshopApi.Ui.ToastType.Error)
                }
            )
        }

        @JvmStatic
        @JvmName("openPresetAndModelSettings")
        fun openPresetAndModelSettings() {
            openSettingsFromHost("models")
        }

        @JvmStatic
        @JvmName("openLocalMemorySettings")
        fun openLocalMemorySettings() {
            openSettingsFromHost("memory")
        }

        private fun openSettingsFromHost(tab: String) {
            val hooks = embeddedHooks
            val controller = embeddedController
            if (hooks?.isEmbeddedActive == true && controller != null) {
                // 从 SPW 插件配置页进入时，仅在当前配置页上方弹出遮罩与弹窗，不切换到 Aura 对话页
                controller.openSettingsOverlay(tab = tab)
                return
            }
            optionalHostCall("显示插件状态通知失败") {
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
            openBrowserPage(FEEDBACK_PAGE_URL, "无法打开浏览器，请手动访问 $FEEDBACK_PAGE_URL")
        }

        @JvmStatic
        @JvmName("exportLogs")
        fun exportLogs() {
            if (!exportingLogs.compareAndSet(false, true)) {
                optionalHostCall("显示日志导出状态失败") {
                    WorkshopApi.ui.toast("正在导出日志，请稍候。", WorkshopApi.Ui.ToastType.Warning)
                }
                return
            }
            // 不依赖界面 Hook 或控制器，启动失败时仍能导出诊断；每次最多一个短时任务。
            val worker = Thread({
                try {
                    AuraLog.info("用户请求导出诊断日志")
                    val result = AuraLogExport.export()
                    if (result.revealFailure != null) {
                        AuraLog.warn("日志已导出，但文件管理器打开失败", result.revealFailure)
                    }
                    optionalHostCall("显示日志导出结果失败") {
                        WorkshopApi.ui.toast(
                            if (result.revealFailure == null) "日志已导出，已在文件管理器中选中。"
                            else "日志已导出，但无法打开文件管理器。文件位置：${result.file}",
                            if (result.revealFailure == null) WorkshopApi.Ui.ToastType.Success else WorkshopApi.Ui.ToastType.Warning
                        )
                    }
                } catch (error: java.io.IOException) {
                    reportLogExportFailure(error)
                } catch (error: SecurityException) {
                    reportLogExportFailure(error)
                } finally {
                    exportingLogs.set(false)
                }
            }, "spw-ai-log-export").apply { isDaemon = true }
            try {
                worker.start()
            } catch (error: SecurityException) {
                exportingLogs.set(false)
                reportLogExportFailure(error)
            }
        }

        private fun reportLogExportFailure(error: Exception) {
            AuraLog.warn("导出诊断日志失败", error)
            optionalHostCall("显示日志导出失败通知失败") {
                WorkshopApi.ui.toast("日志导出失败，请检查用户数据目录的写入权限与磁盘空间。", WorkshopApi.Ui.ToastType.Error)
            }
        }

        private fun openBrowserPage(url: String, failureMessage: String) {
            try {
                java.awt.Desktop.getDesktop().browse(java.net.URI(url))
            } catch (error: java.io.IOException) {
                reportBrowserOpenFailure(error, failureMessage)
            } catch (error: UnsupportedOperationException) {
                reportBrowserOpenFailure(error, failureMessage)
            } catch (error: SecurityException) {
                reportBrowserOpenFailure(error, failureMessage)
            }
        }

        private fun reportBrowserOpenFailure(error: Exception, message: String) {
            AuraLog.warn("打开浏览器失败（${error.javaClass.simpleName}）")
            optionalHostCall("显示浏览器打开失败通知失败") {
                WorkshopApi.ui.toast(message, WorkshopApi.Ui.ToastType.Warning)
            }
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
                        openBrowserPage(targetUrl, "无法打开发布页，请手动访问 $RELEASES_PAGE_URL")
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
