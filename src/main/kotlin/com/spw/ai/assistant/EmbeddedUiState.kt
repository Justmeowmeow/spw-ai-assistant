package com.spw.ai.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class StatusTone {
    NORMAL,
    SUCCESS,
    WARN,
    ERROR
}

data class UiChatMessage(
    val id: Long,
    val sender: String,
    val content: String,
    val role: String, // "user" | "assistant" | "system" | "error"
    val playlistCard: PersistedPlaylistCard? = null
)

class EmbeddedUiController(
    private val libraryService: LibraryService,
    private val openAiClient: OpenAiClient,
    private val dataStore: LocalDataStore,
    private val chatGptAuthService: ChatGptAuthService = ChatGptAuthService()
) {
    private val idGen = AtomicLong(1L)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-embedded-worker").apply { isDaemon = true }
    }
    private val auxExecutor: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "spw-ai-embedded-aux").apply { isDaemon = true }
    }

    @Volatile
    private var currentTask: Future<*>? = null
    private val cancelledFlag = AtomicBoolean(false)

    var isOpen by mutableStateOf(false)
        private set

    var openTriggerSeq by mutableIntStateOf(0)
        private set

    var showSettingsOverlay by mutableStateOf(false)
        private set

    var showSidebarEntry by mutableStateOf(true)
        private set

    var isBusy by mutableStateOf(false)
        private set

    var statusText by mutableStateOf("就绪 · Enter 发送，Shift+Enter 换行")
        private set

    var statusTone by mutableStateOf(StatusTone.NORMAL)
        private set

    var cachedTrackCount by mutableIntStateOf(0)
        private set

    var hasLibraryPermission by mutableStateOf(false)
        private set

    var presetsState by mutableStateOf(
        PresetsState(
            activePresetId = "default",
            presets = listOf(
                ApiPreset(
                    id = "default",
                    name = "DeepSeek",
                    providerId = ApiProvider.DEEPSEEK.id,
                    baseUrl = PluginConfig.DEFAULT_BASE_URL,
                    apiKey = "",
                    model = PluginConfig.DEFAULT_MODEL,
                    systemPrompt = ""
                )
            )
        )
    )
        private set

    val messages = mutableStateListOf<UiChatMessage>()

    // API 设置面板辅助状态
    var availableModels by mutableStateOf<List<String>>(emptyList())
        private set
    var settingsFeedback by mutableStateOf("")
        private set
    var settingsFeedbackTone by mutableStateOf(StatusTone.NORMAL)
        private set
    var settingsBusy by mutableStateOf(false)
        private set
    var chatGptAuthState by mutableStateOf(ChatGptAuthState(extAgentHostId = ""))
        private set
    var chatGptAuthBusy by mutableStateOf(false)
        private set

    init {
        // 遵循 SPW 插件性能指南：start() 运行在 UI 线程，避免在构造函数中同步读盘阻塞启动
        auxExecutor.submit {
            runCatching {
                val cfg = PluginConfig.load()
                showSidebarEntry = cfg.showSidebarEntry
                presetsState = dataStore.loadPresets(cfg)
                chatGptAuthState = chatGptAuthService.loadState()
                restorePersistedState()
            }
        }
    }

    fun updateShowSidebarEntry(enabled: Boolean) {
        showSidebarEntry = enabled
    }

    fun open() {
        isOpen = true
        openTriggerSeq++
        auxExecutor.submit {
            runCatching {
                reloadPresetsAndHistory()
                syncFromHostConfig()
            }
        }
        preloadLibraryAsync(forceRefresh = false)
    }

    fun close() {
        isOpen = false
    }

    fun openSettingsOverlay() {
        clearSettingsFeedback()
        showSettingsOverlay = true
        auxExecutor.submit {
            runCatching {
                chatGptAuthState = chatGptAuthService.loadState()
                reloadPresetsAndHistory()
                syncFromHostConfig()
            }
        }
    }

    fun closeSettingsOverlay() {
        showSettingsOverlay = false
    }

    fun toggle() {
        if (isOpen) close() else open()
    }

    fun dispose() {
        cancelledFlag.set(true)
        chatGptAuthService.cancelPendingSignIn()
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        executor.shutdownNow()
        auxExecutor.shutdownNow()
    }

    fun activePreset(): ApiPreset = presetsState.activePreset()

    fun currentEffectiveSettings(): AiSettings {
        val base = PluginConfig.load()
        val preset = presetsState.activePreset()
        val p = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        return base.copy(
            providerId = p.id,
            baseUrl = if (p != ApiProvider.CUSTOM) p.defaultBaseUrl else preset.baseUrl,
            apiKey = preset.apiKey,
            model = preset.model,
            systemPrompt = preset.systemPrompt
        )
    }

    fun switchPreset(presetId: String) {
        presetsState = dataStore.setActivePreset(presetsState, presetId)
        PluginConfig.applyPreset(presetsState.activePreset())
        setStatus("已切换预设：${presetsState.activePreset().name}", StatusTone.SUCCESS)
    }

    fun selectModelImmediately(modelId: String) {
        val cleaned = modelId.trim()
        if (cleaned.isEmpty()) return
        val active = presetsState.activePreset()
        val updatedPreset = active.copy(model = cleaned)
        presetsState = dataStore.upsertPreset(presetsState, updatedPreset, setActive = true)
        PluginConfig.applyPreset(updatedPreset)
        setSettingsFeedback("已启用模型：$cleaned", StatusTone.SUCCESS)
        setStatus("已切换并启用模型：$cleaned", StatusTone.SUCCESS)
        runCatching {
            WorkshopApi.ui.toast("已启用模型：$cleaned", WorkshopApi.Ui.ToastType.Success)
        }
    }

    fun syncFromHostConfig() {
        val cfg = PluginConfig.load()
        val active = presetsState.activePreset()
        val updated = active.copy(
            providerId = cfg.provider.id,
            baseUrl = cfg.effectiveBaseUrl(),
            apiKey = cfg.apiKey,
            model = cfg.model,
            systemPrompt = cfg.systemPrompt
        )
        if (updated != active) {
            presetsState = dataStore.upsertPreset(presetsState, updated, setActive = true)
        }
    }

    fun savePreset(
        preset: ApiPreset,
        defaultCount: Int
    ) {
        presetsState = dataStore.upsertPreset(presetsState, preset, setActive = true)
        val base = PluginConfig.load()
        val p = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        PluginConfig.save(
            base.copy(
                providerId = p.id,
                baseUrl = if (p != ApiProvider.CUSTOM) p.defaultBaseUrl else preset.baseUrl,
                apiKey = preset.apiKey,
                model = preset.model,
                systemPrompt = preset.systemPrompt,
                defaultPlaylistCount = defaultCount.coerceIn(5, 50)
            )
        )
        setSettingsFeedback("已保存预设「${preset.name}」", StatusTone.SUCCESS)
        setStatus("配置已保存（${preset.name} / ${preset.model}）", StatusTone.SUCCESS)
    }

    fun deletePreset(presetId: String) {
        if (presetsState.presets.size <= 1) {
            setSettingsFeedback("至少保留一个预设", StatusTone.WARN)
            return
        }
        presetsState = dataStore.deletePreset(presetsState, presetId)
        PluginConfig.applyPreset(presetsState.activePreset())
        setSettingsFeedback("已删除预设", StatusTone.NORMAL)
    }

    fun fetchModelsAsync(tempSettings: AiSettings) {
        if (settingsBusy) return
        settingsBusy = true
        setSettingsFeedback("正在获取可用模型列表...", StatusTone.NORMAL)
        auxExecutor.submit {
            try {
                val list = openAiClient.fetchModels(tempSettings)
                availableModels = list
                setSettingsFeedback("已拉取 ${list.size} 个可用模型", StatusTone.SUCCESS)
            } catch (e: Exception) {
                setSettingsFeedback(e.message ?: "获取模型失败", StatusTone.ERROR)
            } finally {
                settingsBusy = false
            }
        }
    }

    fun testConnectionAsync(tempSettings: AiSettings) {
        if (settingsBusy) return
        settingsBusy = true
        setSettingsFeedback("正在测试 API 连接...", StatusTone.NORMAL)
        auxExecutor.submit {
            try {
                val msg = openAiClient.testConnection(tempSettings)
                setSettingsFeedback(msg, StatusTone.SUCCESS)
            } catch (e: Exception) {
                setSettingsFeedback(e.message ?: "连接失败", StatusTone.ERROR)
            } finally {
                settingsBusy = false
            }
        }
    }

    fun testConnectionFromHostSettings() {
        WorkshopApi.ui.toast("正在测试 API 连接...", WorkshopApi.Ui.ToastType.Success)
        auxExecutor.submit {
            try {
                val msg = openAiClient.testConnection(currentEffectiveSettings())
                WorkshopApi.ui.toast(msg, WorkshopApi.Ui.ToastType.Success)
            } catch (e: Exception) {
                WorkshopApi.ui.toast("连接失败：${e.message ?: e.javaClass.simpleName}", WorkshopApi.Ui.ToastType.Error)
            }
        }
    }

    fun clearSettingsFeedback() {
        settingsFeedback = ""
        settingsFeedbackTone = StatusTone.NORMAL
    }

    fun signInWithChatGptAsync(onModelsLoaded: (List<String>) -> Unit = {}) {
        if (chatGptAuthBusy) return
        chatGptAuthBusy = true
        setSettingsFeedback("正在打开浏览器进行 ChatGPT 授权...", StatusTone.NORMAL)
        auxExecutor.submit {
            try {
                val newState = chatGptAuthService.signInInteractive(
                    onStatus = { msg -> setSettingsFeedback(msg, StatusTone.NORMAL) }
                )
                chatGptAuthState = newState
                setSettingsFeedback("已登录 ChatGPT（${newState.displayAccount()}），正在拉取可用模型...", StatusTone.SUCCESS)
                val models = runCatching {
                    openAiClient.fetchModels(
                        AiSettings(
                            providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id,
                            baseUrl = ApiProvider.CHATGPT_SUBSCRIPTION.defaultBaseUrl,
                            apiKey = "",
                            model = ApiProvider.CHATGPT_SUBSCRIPTION.defaultModel,
                            systemPrompt = "",
                            defaultPlaylistCount = PluginConfig.DEFAULT_COUNT
                        )
                    )
                }.getOrDefault(emptyList())
                if (models.isNotEmpty()) {
                    availableModels = models
                    onModelsLoaded(models)
                    setSettingsFeedback(
                        "已登录 ChatGPT（${newState.displayAccount()}），拉取到 ${models.size} 个可用模型",
                        StatusTone.SUCCESS
                    )
                } else {
                    setSettingsFeedback("已登录 ChatGPT（${newState.displayAccount()}）", StatusTone.SUCCESS)
                }
            } catch (t: Throwable) {
                setSettingsFeedback(t.message ?: t.javaClass.simpleName, StatusTone.ERROR)
            } finally {
                chatGptAuthBusy = false
            }
        }
    }

    fun cancelChatGptSignIn() {
        chatGptAuthService.cancelPendingSignIn()
        chatGptAuthBusy = false
        setSettingsFeedback("已取消 ChatGPT 登录", StatusTone.WARN)
    }

    fun signOutChatGpt() {
        auxExecutor.submit {
            chatGptAuthState = chatGptAuthService.signOut(resetClientRegistration = false)
            availableModels = emptyList()
            setSettingsFeedback("已退出 ChatGPT 订阅账号登录", StatusTone.NORMAL)
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || isBusy) return

        val settings = currentEffectiveSettings()
        if (settings.isChatGptSubscription()) {
            val auth = chatGptAuthService.loadState()
            chatGptAuthState = auth
            if (!auth.isSignedIn()) {
                appendMessage(
                    "系统",
                    "尚未登录 ChatGPT 订阅账号，请在「设置 → 模组管理 → Aura → 模型与预设管理」中选择「ChatGPT 订阅（OAuth）」并点击「使用 ChatGPT 登录」。",
                    "system"
                )
                setStatus("请先登录 ChatGPT 订阅账号", StatusTone.WARN)
                return
            }
        } else if (settings.requiresApiKey() && settings.apiKey.isBlank()) {
            appendMessage(
                "系统",
                "尚未配置 API Key，请在「设置 → 模组管理 → Aura → 模型与预设管理」中填写你的接口信息（本地 Ollama 可免 Key）。",
                "system"
            )
            setStatus("请先配置 API Key", StatusTone.WARN)
            return
        }

        appendMessage("你", text, "user")
        isBusy = true
        cancelledFlag.set(false)
        setStatus("正在准备请求...", StatusTone.NORMAL)

        var streamingMsgIndex = -1
        val streamBuffer = StringBuilder()

        currentTask = executor.submit {
            try {
                val reply = openAiClient.sendMessage(
                    userMessage = text,
                    settings = settings,
                    onStatus = { s ->
                        if (!cancelledFlag.get()) {
                            setStatus(s, StatusTone.NORMAL)
                        }
                    },
                    onDelta = { delta ->
                        if (!cancelledFlag.get()) {
                            streamBuffer.append(delta)
                            val snapshot = streamBuffer.toString()
                            if (streamingMsgIndex < 0) {
                                messages.add(
                                    UiChatMessage(
                                        id = idGen.getAndIncrement(),
                                        sender = "Aura",
                                        content = snapshot,
                                        role = "assistant"
                                    )
                                )
                                streamingMsgIndex = messages.lastIndex
                            } else if (streamingMsgIndex < messages.size) {
                                messages[streamingMsgIndex] = messages[streamingMsgIndex].copy(content = snapshot)
                            }
                        }
                    },
                    isCancelled = { cancelledFlag.get() || Thread.currentThread().isInterrupted }
                )

                if (cancelledFlag.get()) return@submit

                val playlistCard = reply.proposal?.let { buildPlaylistCard(it) }

                if (streamingMsgIndex >= 0 && streamingMsgIndex < messages.size) {
                    messages[streamingMsgIndex] = messages[streamingMsgIndex].copy(
                        content = reply.text,
                        playlistCard = playlistCard
                    )
                } else {
                    messages.add(
                        UiChatMessage(
                            id = idGen.getAndIncrement(),
                            sender = "Aura",
                            content = reply.text,
                            role = "assistant",
                            playlistCard = playlistCard
                        )
                    )
                }

                refreshLibraryMeta()
                persistChat()
                isBusy = false
                if (playlistCard == null) {
                    setStatus("完成", StatusTone.SUCCESS)
                } else {
                    setStatus("已生成推荐歌单《${playlistCard.title}》（${playlistCard.tracks.size} 首），点击「立即播放」载入队列", StatusTone.SUCCESS)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                isBusy = false
                setStatus("已中止本次请求", StatusTone.WARN)
            } catch (e: Exception) {
                if (cancelledFlag.get()) {
                    isBusy = false
                    setStatus("已中止本次请求", StatusTone.WARN)
                } else {
                    val msg = e.message ?: e.javaClass.simpleName
                    appendMessage("错误", msg, "error")
                    persistChat()
                    isBusy = false
                    setStatus("请求失败：$msg", StatusTone.ERROR)
                }
            }
        }
    }

    fun stopCurrentRequest() {
        cancelledFlag.set(true)
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        isBusy = false
        setStatus("已中止本次请求", StatusTone.WARN)
    }

    fun clearConversation() {
        openAiClient.clearHistory()
        dataStore.clearChatState()
        messages.clear()
        appendWelcomeMessage()
        setStatus("对话已清空", StatusTone.NORMAL)
    }

    fun preloadLibraryAsync(forceRefresh: Boolean) {
        auxExecutor.submit {
            try {
                setStatus(if (forceRefresh) "正在刷新曲库..." else "正在加载曲库索引...", StatusTone.NORMAL)
                val tracks = libraryService.ensureLoaded(forceRefresh = forceRefresh)
                refreshLibraryMeta()
                setStatus("曲库就绪（共 ${tracks.size} 首）", StatusTone.NORMAL)
            } catch (e: Exception) {
                refreshLibraryMeta()
                setStatus(e.message ?: "读取曲库失败", StatusTone.WARN)
            }
        }
    }

    fun playPlaylistCard(card: PersistedPlaylistCard, startIndex: Int = 0) {
        val autoLoop = PluginConfig.load().autoSwitchToListLoop
        val result = SpwPlaybackQueueBridge.playTracks(card.tracks, startIndex, ensureListLoop = autoLoop)
        result.onSuccess { outcome ->
            val modeNotice = outcome.switchedFromModeLabel?.let { "（已从${it}切换为列表循环）" }.orEmpty()
            val msg = if (startIndex > 0 && startIndex < card.tracks.size) {
                "已载入《${card.title}》（${outcome.trackCount} 首），正在播放：${card.tracks[startIndex].title}$modeNotice"
            } else {
                "已载入临时队列《${card.title}》（${outcome.trackCount} 首）并开始播放$modeNotice"
            }
            setStatus(msg, StatusTone.SUCCESS)
            runCatching {
                WorkshopApi.ui.toast(msg, WorkshopApi.Ui.ToastType.Success)
            }
        }.onFailure { err ->
            val reason = err.message ?: err.javaClass.simpleName
            setStatus("写入播放队列失败：$reason", StatusTone.ERROR)
            runCatching {
                WorkshopApi.ui.toast("写入播放队列失败：$reason", WorkshopApi.Ui.ToastType.Error)
            }
        }
    }

    private fun buildPlaylistCard(proposal: PlaylistProposal): PersistedPlaylistCard? {
        if (proposal.tracks.isEmpty()) return null
        val title = proposal.title.trim().ifEmpty { "Aura 推荐歌单" }
        val savedTracks = proposal.tracks.map { SavedPlaylistTrack.fromMediaItem(it.item) }
        return PersistedPlaylistCard(
            title = title,
            description = proposal.description,
            tracks = savedTracks
        )
    }

    private fun reloadPresetsAndHistory() {
        presetsState = dataStore.loadPresets(PluginConfig.load())
        refreshLibraryMeta()
    }

    private fun refreshLibraryMeta() {
        cachedTrackCount = libraryService.getCachedCount()
        hasLibraryPermission = libraryService.hasLibraryReadPermission()
    }

    private fun restorePersistedState() {
        val state = dataStore.loadChatState()
        if (state.llmHistory.isNotEmpty()) {
            openAiClient.restoreHistory(state.llmHistory)
        }
        messages.clear()
        if (state.displayMessages.isNotEmpty()) {
            state.displayMessages.forEach { m ->
                messages.add(UiChatMessage(idGen.getAndIncrement(), m.sender, m.content, m.role, m.playlistCard))
            }
        } else {
            appendWelcomeMessage()
        }
    }

    private fun persistChat() {
        val disp = messages.map { ChatDisplayMessage(it.sender, it.content, it.role, it.playlistCard) }
        dataStore.saveChatState(openAiClient.exportHistory(), disp)
    }

    private fun appendMessage(sender: String, content: String, role: String) {
        messages.add(UiChatMessage(idGen.getAndIncrement(), sender, content, role))
    }

    private fun appendWelcomeMessage() {
        appendMessage(
            "Aura",
            "你好！我是 Aura，已内嵌在 Salt Player 中，可直接读取你的本地曲库与当前播放歌曲。\n" +
                "你可以问我：\n" +
                "• 分析一下我的听歌品味\n" +
                "• 聊聊我现在正在听的这首歌\n" +
                "• 挑 15 首适合雨天 / 深夜 / 运动的歌（推荐完成后可直接一键加入播放队列并切换为列表循环播放）\n\n" +
                "点击入口可随时切换，点击左侧任意其他菜单将自动回到对应页面。",
            "assistant"
        )
    }

    private fun setStatus(text: String, tone: StatusTone) {
        statusText = text
        statusTone = tone
    }

    private fun setSettingsFeedback(text: String, tone: StatusTone) {
        settingsFeedback = text
        settingsFeedbackTone = tone
    }
}
