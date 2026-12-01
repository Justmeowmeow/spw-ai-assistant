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

class AiAssistantPlugin(
    pluginContext: PluginContext
) : SpwPlugin(pluginContext) {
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
        val chatGptAuthService = ChatGptAuthService()
        val openAiClient = OpenAiClient(libraryService, chatGptAuthService::getValidAccessToken)
        val dataStore = LocalDataStore()

        val controller = EmbeddedUiController(libraryService, openAiClient, dataStore, chatGptAuthService)
        embeddedController = controller

        val hooks = EmbeddedUiHooks(controller = controller)
        hooks.install()
        embeddedHooks = hooks

        runCatching {
            val mgr = WorkshopApi.manager.createConfigManager()
            mgr.addConfigChangeListener(configListener)
            configManager = mgr
        }

        if (hooks.isEmbeddedActive) {
            WorkshopApi.ui.toast("Aura 已启用", WorkshopApi.Ui.ToastType.Success)
        } else {
            WorkshopApi.ui.toast("请授予 Aura「修改应用行为与界面」权限以启用内嵌界面", WorkshopApi.Ui.ToastType.Warning)
        }
    }

    override fun stop() {
        runCatching { configManager?.removeConfigChangeListener(configListener) }
        configManager = null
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
                "请先授予 Aura「修改应用行为与界面」权限并重新启用插件",
                WorkshopApi.Ui.ToastType.Warning
            )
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
                    conn.setRequestProperty("User-Agent", "Aura-SPW/$CURRENT_VERSION")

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
                            "当前尚未发布 GitHub Release（当前版本 $CURRENT_VERSION）",
                            WorkshopApi.Ui.ToastType.Warning
                        )
                        return@Thread
                    }

                    val targetUrl = if (location.startsWith("http")) location else "$RELEASES_PAGE_URL/tag/$tag"
                    if (!isRemoteNewer(tag, CURRENT_VERSION)) {
                        WorkshopApi.ui.toast("已是最新版本（$CURRENT_VERSION）", WorkshopApi.Ui.ToastType.Success)
                    } else {
                        WorkshopApi.ui.toast(
                            "发现新版本 $tag（当前 $CURRENT_VERSION），正在打开发布页...",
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

        private const val CURRENT_VERSION = "1.2.2"
        private const val LATEST_RELEASE_WEB_URL = "https://github.com/Justmeowmeow/spw-ai-assistant/releases/latest"
        private const val RELEASES_PAGE_URL = "https://github.com/Justmeowmeow/spw-ai-assistant/releases"
    }
}
