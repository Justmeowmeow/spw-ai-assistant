@file:Suppress("unused")
@file:OptIn(UnstableSpwWorkshopApi::class)

package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.ActionShortcut
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.SpwPlugin
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import java.awt.event.KeyEvent
import java.util.function.Consumer

class AiAssistantPlugin(
    pluginContext: PluginContext
) : SpwPlugin(pluginContext) {
    private val keyBindings = WorkshopApi.manager.keyBindingManager
    private var configManager: ConfigManager? = null
    private val configListener = Consumer<ConfigHelper> { config ->
        runCatching {
            val showSidebar = config.get(PluginConfig.KEY_SHOW_SIDEBAR_ENTRY, true)
            embeddedController?.updateShowSidebarEntry(showSidebar)
            embeddedController?.syncFromHostConfig()
        }
    }

    override fun start() {
        val libraryService = LibraryService()
        val openAiClient = OpenAiClient(libraryService)
        val dataStore = LocalDataStore()

        val controller = EmbeddedUiController(libraryService, openAiClient, dataStore)
        embeddedController = controller

        val hooks = EmbeddedUiHooks(controller = controller)
        hooks.install()
        embeddedHooks = hooks

        runCatching {
            val mgr = WorkshopApi.manager.createConfigManager()
            mgr.addConfigChangeListener(configListener)
            configManager = mgr
        }

        if (WorkshopApi.manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)) {
            try {
                keyBindings.register(
                    actionId = ACTION_OPEN_ASSISTANT,
                    title = "打开 AI 音乐助手",
                    defaultShortcut = ActionShortcut(
                        KeyEvent.VK_A,
                        ActionShortcut.CONTROL or ActionShortcut.ALT
                    ),
                    hasGlobal = false,
                    handler = { openChatWindow() }
                )
            } catch (_: PluginPermissionDeniedException) {
                // 保留插件其他功能，跳过快捷键注册
            }
        }

        val modeHint = when {
            hooks.isEmbeddedActive && (hooks.sidebarHookInstalled || hooks.topBarHookInstalled) -> "内嵌原生模式已启用"
            hooks.isEmbeddedActive -> "内嵌页面已启用（按 Ctrl+Alt+A 呼出）"
            else -> "请授予「修改应用行为与界面」权限以启用内嵌界面"
        }
        WorkshopApi.ui.toast("AI 音乐助手已启用：$modeHint", WorkshopApi.Ui.ToastType.Success)
    }

    override fun stop() {
        runCatching { configManager?.removeConfigChangeListener(configListener) }
        configManager = null
        runCatching { keyBindings.unregister(actionId = ACTION_OPEN_ASSISTANT) }
        runCatching { embeddedHooks?.uninstall() }
        embeddedHooks = null
        runCatching { embeddedController?.dispose() }
        embeddedController = null
        PluginConfig.clearCache()
    }

    companion object {
        private const val ACTION_OPEN_ASSISTANT = "open-ai-assistant"

        @Volatile
        private var embeddedController: EmbeddedUiController? = null

        @Volatile
        private var embeddedHooks: EmbeddedUiHooks? = null

        @JvmStatic
        @JvmName("openChatWindow")
        fun openChatWindow() {
            val hooks = embeddedHooks
            val controller = embeddedController
            if (hooks?.isEmbeddedActive == true && controller != null) {
                controller.toggle()
                return
            }
            WorkshopApi.ui.toast(
                "请先授予 AI 音乐助手「修改应用行为与界面」权限并重新启用插件",
                WorkshopApi.Ui.ToastType.Warning
            )
        }

        @JvmStatic
        @JvmName("openPresetAndModelSettings")
        fun openPresetAndModelSettings() {
            val hooks = embeddedHooks
            val controller = embeddedController
            if (hooks?.isEmbeddedActive == true && controller != null) {
                controller.openSettingsOverlay()
                return
            }
            WorkshopApi.ui.toast(
                "请先授予 AI 音乐助手「修改应用行为与界面」权限并重新启用插件",
                WorkshopApi.Ui.ToastType.Warning
            )
        }

        @JvmStatic
        @JvmName("testApiConnection")
        fun testApiConnection() {
            val controller = embeddedController
            if (controller == null) {
                WorkshopApi.ui.toast("AI 音乐助手尚未启动，请确认插件已启用", WorkshopApi.Ui.ToastType.Warning)
                return
            }
            controller.testConnectionFromHostSettings()
        }

        @JvmStatic
        @JvmName("checkForUpdates")
        fun checkForUpdates() {
            WorkshopApi.ui.toast("正在检查更新...", WorkshopApi.Ui.ToastType.Success)
            Thread({
                try {
                    val conn = java.net.URI.create(LATEST_RELEASE_API).toURL().openConnection() as java.net.HttpURLConnection
                    conn.requestMethod = "GET"
                    conn.connectTimeout = 10_000
                    conn.readTimeout = 10_000
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.setRequestProperty("User-Agent", "spw-ai-assistant/$CURRENT_VERSION")

                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val msg = if (code == 404) {
                            "当前尚未发布 GitHub Release（当前版本 $CURRENT_VERSION）"
                        } else {
                            "检查更新失败（HTTP $code）"
                        }
                        WorkshopApi.ui.toast(msg, WorkshopApi.Ui.ToastType.Warning)
                        return@Thread
                    }

                    val body = conn.inputStream.bufferedReader(java.nio.charset.StandardCharsets.UTF_8).use { it.readText() }
                    val obj = org.json.JSONObject(body)
                    val tag = obj.optString("tag_name", "").trim()
                    val htmlUrl = obj.optString("html_url", RELEASES_PAGE_URL).ifBlank { RELEASES_PAGE_URL }
                    val latest = tag.removePrefix("v").removePrefix("V")

                    if (latest.isEmpty() || latest.equals(CURRENT_VERSION, ignoreCase = true)) {
                        WorkshopApi.ui.toast("已是最新版本（$CURRENT_VERSION）", WorkshopApi.Ui.ToastType.Success)
                    } else {
                        WorkshopApi.ui.toast(
                            "发现新版本 $tag（当前 $CURRENT_VERSION），正在打开发布页...",
                            WorkshopApi.Ui.ToastType.Success
                        )
                        runCatching {
                            if (java.awt.Desktop.isDesktopSupported()) {
                                java.awt.Desktop.getDesktop().browse(java.net.URI(htmlUrl))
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

        private const val CURRENT_VERSION = "1.2.0-beta.1"
        private const val LATEST_RELEASE_API = "https://api.github.com/repos/Justmeowmeow/spw-ai-assistant/releases/latest"
        private const val RELEASES_PAGE_URL = "https://github.com/Justmeowmeow/spw-ai-assistant/releases"
    }
}
