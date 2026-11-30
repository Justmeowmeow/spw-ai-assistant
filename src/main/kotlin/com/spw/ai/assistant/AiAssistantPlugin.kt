@file:Suppress("unused")

package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.ActionShortcut
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.SpwPlugin
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.event.KeyEvent

class AiAssistantPlugin(
    pluginContext: PluginContext
) : SpwPlugin(pluginContext) {
    private val keyBindings = WorkshopApi.manager.keyBindingManager

    override fun start() {
        val libraryService = LibraryService()
        val openAiClient = OpenAiClient(libraryService)
        val dataStore = LocalDataStore()
        chatWindow = AiChatWindow(libraryService, openAiClient, dataStore)

        if (WorkshopApi.manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)) {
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
        }

        WorkshopApi.ui.toast("AI 音乐助手已启用（快捷键 Ctrl+Alt+A）", WorkshopApi.Ui.ToastType.Success)
    }

    override fun stop() {
        runCatching { keyBindings.unregister(actionId = ACTION_OPEN_ASSISTANT) }
        chatWindow?.disposeWindow()
        chatWindow = null
    }

    companion object {
        private const val ACTION_OPEN_ASSISTANT = "open-ai-assistant"

        @Volatile
        private var chatWindow: AiChatWindow? = null

        @JvmStatic
        @JvmName("openChatWindow")
        fun openChatWindow() {
            val window = chatWindow
            if (window == null) {
                WorkshopApi.ui.toast("AI 音乐助手尚未启动，请确认插件已启用", WorkshopApi.Ui.ToastType.Warning)
                return
            }
            window.showWindow()
        }

        @JvmStatic
        @JvmName("fetchAndPickModel")
        fun fetchAndPickModel() {
            val window = chatWindow
            if (window == null) {
                WorkshopApi.ui.toast("AI 音乐助手尚未启动，请确认插件已启用", WorkshopApi.Ui.ToastType.Warning)
                return
            }
            window.fetchAndPickModelFromSettings()
        }

        @JvmStatic
        @JvmName("testApiConnection")
        fun testApiConnection() {
            val window = chatWindow
            if (window == null) {
                WorkshopApi.ui.toast("AI 音乐助手尚未启动，请确认插件已启用", WorkshopApi.Ui.ToastType.Warning)
                return
            }
            window.testConnectionFromSettings()
        }
    }
}
