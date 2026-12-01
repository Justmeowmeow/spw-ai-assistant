package com.spw.ai.assistant

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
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
    private val chatGptAuthService: ChatGptAuthService = ChatGptAuthService(),
    private val hostPrefsLoader: () -> HostPreferences = PluginConfig::loadHostPreferences,
    private val legacySeedLoader: () -> AiSettings = PluginConfig::loadLegacySeed,
    private val toastNotifier: (String, WorkshopApi.Ui.ToastType) -> Unit = { msg, type ->
        runCatching { WorkshopApi.ui.toast(msg, type) }
    },
    autoLoadOnInit: Boolean = true
) {
    private val idGen = AtomicLong(1L)
    private val requestSeq = AtomicLong(0L)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-embedded-worker").apply { isDaemon = true }
    }
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-embedded-io").apply { isDaemon = true }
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

    var hostPreferences by mutableStateOf(HostPreferences())
        private set

    val showSidebarEntry: Boolean
        get() = hostPreferences.showSidebarEntry

    var isBusy by mutableStateOf(false)
        private set

    var statusText by mutableStateOf("就绪")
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
                    name = ApiProvider.DEEPSEEK.shortPresetName,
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
        if (autoLoadOnInit) {
            // 遵循 SPW 插件性能指南：start() 运行在 UI 线程，避免在构造函数中同步读盘阻塞启动
            auxExecutor.submit {
                runCatching {
                    val prefs = hostPrefsLoader()
                    val loadedPresets = dataStore.loadPresets(legacySeedLoader)
                    val loadedAuth = chatGptAuthService.loadState()
                    val chatState = dataStore.loadChatState()
                    if (chatState.llmHistory.isNotEmpty()) {
                        openAiClient.restoreHistory(chatState.llmHistory)
                    }
                    updateUiState {
                        hostPreferences = prefs
                        presetsState = loadedPresets
                        chatGptAuthState = loadedAuth
                        applyRestoredMessages(chatState.displayMessages)
                    }
                }.onFailure { err ->
                    AuraLog.warn("初始化加载本地配置或历史失败", err)
                }
            }
        }
    }

    private inline fun updateUiState(crossinline block: () -> Unit) {
        Snapshot.withMutableSnapshot { block() }
    }

    fun updateHostPreferences(prefs: HostPreferences) {
        updateUiState { hostPreferences = prefs }
    }

    fun open() {
        isOpen = true
        openTriggerSeq++
        auxExecutor.submit {
            runCatching { reloadPresetsAndLibraryMeta() }
                .onFailure { err -> AuraLog.warnOnce("open-reload-meta", "打开页面刷新配置失败", err) }
        }
        preloadLibraryAsync(forceRefresh = false)
    }

    fun openWithSettings() {
        open()
        openSettingsOverlay()
    }

    fun close() {
        isOpen = false
        showSettingsOverlay = false
    }

    fun openSettingsOverlay() {
        clearSettingsFeedback()
        showSettingsOverlay = true
        auxExecutor.submit {
            runCatching {
                val prefs = hostPrefsLoader()
                val auth = chatGptAuthService.loadState()
                val presets = dataStore.loadPresets(legacySeedLoader)
                val count = libraryService.getCachedCount()
                val hasPerm = libraryService.hasLibraryReadPermission()
                updateUiState {
                    hostPreferences = prefs
                    chatGptAuthState = auth
                    presetsState = presets
                    cachedTrackCount = count
                    hasLibraryPermission = hasPerm
                }
            }.onFailure { err ->
                AuraLog.warnOnce("open-settings-reload", "打开设置面板加载配置失败", err)
            }
        }
    }

    fun closeSettingsOverlay() {
        showSettingsOverlay = false
    }

    fun dispose() {
        requestSeq.incrementAndGet()
        cancelledFlag.set(true)
        chatGptAuthService.cancelPendingSignIn()
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        executor.shutdownNow()
        ioExecutor.shutdownNow()
        auxExecutor.shutdownNow()
    }

    fun activePreset(): ApiPreset = presetsState.activePreset()

    fun isPresetConfigured(preset: ApiPreset): Boolean {
        val provider = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        return when {
            provider == ApiProvider.CHATGPT_SUBSCRIPTION -> chatGptAuthState.isSignedIn()
            !provider.requiresApiKey -> true
            PluginConfig.isLocalEndpoint(preset.baseUrl) -> true
            else -> preset.apiKey.isNotBlank()
        }
    }

    fun configuredPresets(): List<ApiPreset> =
        presetsState.presets.filter { isPresetConfigured(it) }

    fun selectPreset(presetId: String) {
        val target = presetsState.presets.firstOrNull { it.id == presetId } ?: return
        if (presetsState.activePresetId == presetId) return
        val updated = presetsState.copy(activePresetId = presetId)
        updateUiState {
            presetsState = updated
            statusText = "已切换模型：${target.name} · ${target.model}"
            statusTone = StatusTone.NORMAL
        }
        ioExecutor.submit {
            runCatching { dataStore.savePresets(updated) }
                .onFailure { err -> AuraLog.warn("切换预设写盘失败", err) }
        }
    }

    fun currentEffectiveSettings(): AiSettings {
        val prefs = hostPreferences
        val preset = presetsState.activePreset()
        val p = ApiProvider.fromId(preset.providerId) ?: ApiProvider.inferFromBaseUrl(preset.baseUrl)
        return AiSettings(
            providerId = p.id,
            baseUrl = if (p != ApiProvider.CUSTOM) p.defaultBaseUrl else preset.baseUrl,
            apiKey = preset.apiKey,
            model = preset.model,
            systemPrompt = preset.systemPrompt,
            defaultPlaylistCount = prefs.defaultPlaylistCount,
            showSidebarEntry = prefs.showSidebarEntry,
            autoSwitchToListLoop = prefs.autoSwitchToListLoop
        )
    }

    fun savePreset(preset: ApiPreset) {
        val updatedPresets = dataStore.withUpsertedPreset(presetsState, preset, setActive = true)
        updateUiState {
            presetsState = updatedPresets
            settingsFeedback = "已保存预设「${preset.name}」"
            settingsFeedbackTone = StatusTone.SUCCESS
            statusText = "配置已保存（${preset.name} / ${preset.model}）"
            statusTone = StatusTone.SUCCESS
        }
        ioExecutor.submit {
            runCatching { dataStore.savePresets(updatedPresets) }
                .onFailure { err -> AuraLog.warn("保存预设到磁盘失败", err) }
        }
    }

    fun deletePreset(presetId: String) {
        if (presetsState.presets.size <= 1) {
            setSettingsFeedback("至少保留一个预设", StatusTone.WARN)
            return
        }
        val updatedPresets = dataStore.withDeletedPreset(presetsState, presetId)
        updateUiState {
            presetsState = updatedPresets
            settingsFeedback = "已删除预设"
            settingsFeedbackTone = StatusTone.NORMAL
        }
        ioExecutor.submit {
            runCatching { dataStore.savePresets(updatedPresets) }
                .onFailure { err -> AuraLog.warn("删除预设写盘失败", err) }
        }
    }

    fun fetchModelsAsync(tempSettings: AiSettings) {
        if (settingsBusy) return
        updateUiState {
            settingsBusy = true
            settingsFeedback = "正在获取可用模型列表..."
            settingsFeedbackTone = StatusTone.NORMAL
        }
        auxExecutor.submit {
            try {
                val list = openAiClient.fetchModels(tempSettings)
                updateUiState {
                    availableModels = list
                    settingsFeedback = "已拉取 ${list.size} 个可用模型"
                    settingsFeedbackTone = StatusTone.SUCCESS
                }
            } catch (e: Exception) {
                setSettingsFeedback(e.message ?: "获取模型失败", StatusTone.ERROR)
            } finally {
                updateUiState { settingsBusy = false }
            }
        }
    }

    fun testConnectionAsync(tempSettings: AiSettings) {
        if (settingsBusy) return
        updateUiState {
            settingsBusy = true
            settingsFeedback = "正在测试 API 连接..."
            settingsFeedbackTone = StatusTone.NORMAL
        }
        auxExecutor.submit {
            try {
                val msg = openAiClient.testConnection(tempSettings)
                setSettingsFeedback(msg, StatusTone.SUCCESS)
            } catch (e: Exception) {
                setSettingsFeedback(e.message ?: "连接失败", StatusTone.ERROR)
            } finally {
                updateUiState { settingsBusy = false }
            }
        }
    }

    fun testConnectionFromHostSettings() {
        toastNotifier("正在测试 API 连接...", WorkshopApi.Ui.ToastType.Success)
        auxExecutor.submit {
            try {
                val msg = openAiClient.testConnection(currentEffectiveSettings())
                toastNotifier(msg, WorkshopApi.Ui.ToastType.Success)
            } catch (e: Exception) {
                toastNotifier("连接失败：${e.message ?: e.javaClass.simpleName}", WorkshopApi.Ui.ToastType.Error)
            }
        }
    }

    fun clearSettingsFeedback() {
        updateUiState {
            settingsFeedback = ""
            settingsFeedbackTone = StatusTone.NORMAL
        }
    }

    fun signInWithChatGptAsync(onModelsLoaded: (List<String>) -> Unit = {}) {
        if (chatGptAuthBusy) return
        updateUiState {
            chatGptAuthBusy = true
            settingsFeedback = "正在打开浏览器进行 ChatGPT 授权..."
            settingsFeedbackTone = StatusTone.NORMAL
        }
        auxExecutor.submit {
            try {
                val newState = chatGptAuthService.signInInteractive(
                    onStatus = { msg -> setSettingsFeedback(msg, StatusTone.NORMAL) }
                )
                updateUiState {
                    chatGptAuthState = newState
                    settingsFeedback = "已登录 ChatGPT（${newState.displayAccount()}），正在拉取可用模型..."
                    settingsFeedbackTone = StatusTone.SUCCESS
                }
                val models = runCatching {
                    openAiClient.fetchModels(
                        AiSettings(
                            providerId = ApiProvider.CHATGPT_SUBSCRIPTION.id,
                            baseUrl = ApiProvider.CHATGPT_SUBSCRIPTION.defaultBaseUrl,
                            apiKey = "",
                            model = ApiProvider.CHATGPT_SUBSCRIPTION.defaultModel,
                            systemPrompt = "",
                            defaultPlaylistCount = hostPreferences.defaultPlaylistCount
                        )
                    )
                }.getOrDefault(emptyList())
                if (models.isNotEmpty()) {
                    updateUiState {
                        availableModels = models
                        settingsFeedback = "已登录 ChatGPT（${newState.displayAccount()}），拉取到 ${models.size} 个可用模型"
                        settingsFeedbackTone = StatusTone.SUCCESS
                    }
                    onModelsLoaded(models)
                } else {
                    setSettingsFeedback("已登录 ChatGPT（${newState.displayAccount()}）", StatusTone.SUCCESS)
                }
            } catch (t: Throwable) {
                setSettingsFeedback(t.message ?: t.javaClass.simpleName, StatusTone.ERROR)
            } finally {
                updateUiState { chatGptAuthBusy = false }
            }
        }
    }

    fun cancelChatGptSignIn() {
        chatGptAuthService.cancelPendingSignIn()
        updateUiState {
            chatGptAuthBusy = false
            settingsFeedback = "已取消 ChatGPT 登录"
            settingsFeedbackTone = StatusTone.WARN
        }
    }

    fun signOutChatGpt() {
        auxExecutor.submit {
            val cleared = chatGptAuthService.signOut(resetClientRegistration = false)
            updateUiState {
                chatGptAuthState = cleared
                availableModels = emptyList()
                settingsFeedback = "已退出 ChatGPT 订阅账号登录"
                settingsFeedbackTone = StatusTone.NORMAL
            }
        }
    }

    fun sendMessage(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty() || isBusy) return

        val settings = currentEffectiveSettings()
        if (settings.isChatGptSubscription()) {
            if (!chatGptAuthState.isSignedIn()) {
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

        val mySeq = requestSeq.incrementAndGet()
        cancelledFlag.set(false)
        updateUiState {
            messages.add(UiChatMessage(idGen.getAndIncrement(), "你", text, "user"))
            isBusy = true
            statusText = "正在准备请求..."
            statusTone = StatusTone.NORMAL
        }

        var streamingMsgIndex = -1
        val streamBuffer = StringBuilder()
        var lastUiFlushMs = 0L

        fun isStale(): Boolean = cancelledFlag.get() || requestSeq.get() != mySeq

        currentTask = executor.submit {
            try {
                val reply = openAiClient.sendMessage(
                    userMessage = text,
                    settings = settings,
                    onStatus = { s ->
                        if (!isStale()) setStatus(s, StatusTone.NORMAL)
                    },
                    onDelta = { delta ->
                        if (!isStale()) {
                            streamBuffer.append(delta)
                            val now = System.currentTimeMillis()
                            // 首帧立即显示，其后每 45ms 合并刷新一次 UI，大幅降低长回复流式解析 Markdown 的 CPU 开销
                            if (streamingMsgIndex < 0 || now - lastUiFlushMs >= STREAM_FLUSH_INTERVAL_MS) {
                                lastUiFlushMs = now
                                val snapshot = streamBuffer.toString()
                                updateUiState {
                                    if (!isStale()) {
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
                                }
                            }
                        }
                    },
                    isCancelled = { isStale() || Thread.currentThread().isInterrupted }
                )

                if (isStale()) return@submit

                val playlistCard = reply.proposal?.let { buildPlaylistCard(it) }
                val count = libraryService.getCachedCount()
                val hasPerm = libraryService.hasLibraryReadPermission()

                val snapshotForPersist = Snapshot.withMutableSnapshot {
                    if (isStale()) return@withMutableSnapshot null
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
                    cachedTrackCount = count
                    hasLibraryPermission = hasPerm
                    isBusy = false
                    if (playlistCard == null) {
                        statusText = "完成"
                        statusTone = StatusTone.SUCCESS
                    } else {
                        statusText = "已生成推荐歌单《${playlistCard.title}》（${playlistCard.tracks.size} 首），点击「立即播放」载入队列"
                        statusTone = StatusTone.SUCCESS
                    }
                    messages.map { ChatDisplayMessage(it.sender, it.content, it.role, it.playlistCard) }
                }
                if (snapshotForPersist != null) {
                    val llmSnapshot = openAiClient.exportHistory()
                    ioExecutor.submit {
                        runCatching { dataStore.saveChatState(llmSnapshot, snapshotForPersist) }
                            .onFailure { err -> AuraLog.warn("保存对话历史失败", err) }
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                if (requestSeq.get() == mySeq) {
                    updateUiState {
                        isBusy = false
                        statusText = "已中止本次请求"
                        statusTone = StatusTone.WARN
                    }
                }
            } catch (e: Exception) {
                if (isStale()) {
                    if (requestSeq.get() == mySeq) {
                        updateUiState {
                            isBusy = false
                            statusText = "已中止本次请求"
                            statusTone = StatusTone.WARN
                        }
                    }
                } else {
                    val msg = e.message ?: e.javaClass.simpleName
                    val snapshotForPersist = Snapshot.withMutableSnapshot {
                        if (requestSeq.get() != mySeq) return@withMutableSnapshot null
                        messages.add(UiChatMessage(idGen.getAndIncrement(), "错误", msg, "error"))
                        isBusy = false
                        statusText = "请求失败：$msg"
                        statusTone = StatusTone.ERROR
                        messages.map { ChatDisplayMessage(it.sender, it.content, it.role, it.playlistCard) }
                    }
                    if (snapshotForPersist != null) {
                        val llmSnapshot = openAiClient.exportHistory()
                        ioExecutor.submit {
                            runCatching { dataStore.saveChatState(llmSnapshot, snapshotForPersist) }
                                .onFailure { err -> AuraLog.warn("保存失败消息历史失败", err) }
                        }
                    }
                }
            }
        }
    }

    fun stopCurrentRequest() {
        requestSeq.incrementAndGet()
        cancelledFlag.set(true)
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        updateUiState {
            isBusy = false
            statusText = "已中止本次请求"
            statusTone = StatusTone.WARN
        }
    }

    fun clearConversation() {
        requestSeq.incrementAndGet()
        cancelledFlag.set(true)
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        openAiClient.clearHistory()
        updateUiState {
            isBusy = false
            messages.clear()
            messages.add(createWelcomeMessage())
            statusText = "对话已清空"
            statusTone = StatusTone.NORMAL
        }
        ioExecutor.submit {
            runCatching { dataStore.clearChatState() }
                .onFailure { err -> AuraLog.warn("清空本地对话历史失败", err) }
        }
    }

    fun preloadLibraryAsync(forceRefresh: Boolean) {
        auxExecutor.submit {
            try {
                setStatus(if (forceRefresh) "正在刷新曲库..." else "正在加载曲库索引...", StatusTone.NORMAL)
                val tracks = libraryService.ensureLoaded(forceRefresh = forceRefresh)
                val hasPerm = libraryService.hasLibraryReadPermission()
                updateUiState {
                    cachedTrackCount = tracks.size
                    hasLibraryPermission = hasPerm
                    statusText = "曲库就绪（共 ${tracks.size} 首）"
                    statusTone = StatusTone.NORMAL
                }
            } catch (e: Exception) {
                val count = libraryService.getCachedCount()
                val hasPerm = libraryService.hasLibraryReadPermission()
                updateUiState {
                    cachedTrackCount = count
                    hasLibraryPermission = hasPerm
                    statusText = e.message ?: "读取曲库失败"
                    statusTone = StatusTone.WARN
                }
            }
        }
    }

    fun playPlaylistCard(card: PersistedPlaylistCard, startIndex: Int = 0) {
        val autoLoop = hostPreferences.autoSwitchToListLoop
        val result = SpwPlaybackQueueBridge.playTracks(card.tracks, startIndex, ensureListLoop = autoLoop)
        result.onSuccess { outcome ->
            val modeNotice = outcome.switchedFromModeLabel?.let { "（已从${it}切换为列表循环）" }.orEmpty()
            val msg = if (startIndex > 0 && startIndex < card.tracks.size) {
                "已载入《${card.title}》（${outcome.trackCount} 首），正在播放：${card.tracks[startIndex].title}$modeNotice"
            } else {
                "已载入临时队列《${card.title}》（${outcome.trackCount} 首）并开始播放$modeNotice"
            }
            setStatus(msg, StatusTone.SUCCESS)
            toastNotifier(msg, WorkshopApi.Ui.ToastType.Success)
        }.onFailure { err ->
            val reason = err.message ?: err.javaClass.simpleName
            setStatus("写入播放队列失败：$reason", StatusTone.ERROR)
            toastNotifier("写入播放队列失败：$reason", WorkshopApi.Ui.ToastType.Error)
        }
    }

    internal fun awaitIoForTest(timeoutMs: Long = 3_000L) {
        ioExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    internal fun awaitWorkerForTest(timeoutMs: Long = 5_000L) {
        executor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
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

    private fun reloadPresetsAndLibraryMeta() {
        val prefs = hostPrefsLoader()
        val loaded = dataStore.loadPresets(legacySeedLoader)
        val count = libraryService.getCachedCount()
        val hasPerm = libraryService.hasLibraryReadPermission()
        updateUiState {
            hostPreferences = prefs
            presetsState = loaded
            cachedTrackCount = count
            hasLibraryPermission = hasPerm
        }
    }

    private fun applyRestoredMessages(displayMessages: List<ChatDisplayMessage>) {
        messages.clear()
        if (displayMessages.isNotEmpty()) {
            displayMessages.forEach { m ->
                messages.add(UiChatMessage(idGen.getAndIncrement(), m.sender, m.content, m.role, m.playlistCard))
            }
        } else {
            messages.add(createWelcomeMessage())
        }
    }

    private fun appendMessage(sender: String, content: String, role: String) {
        updateUiState {
            messages.add(UiChatMessage(idGen.getAndIncrement(), sender, content, role))
        }
    }

    private fun createWelcomeMessage(): UiChatMessage = UiChatMessage(
        id = idGen.getAndIncrement(),
        sender = "Aura",
        content = "你好！我是 Aura，已内嵌在 Salt Player 中，可直接读取你的本地曲库与当前播放歌曲。\n" +
            "你可以问我：\n" +
            "• 分析一下我的听歌品味\n" +
            "• 聊聊我现在正在听的这首歌\n" +
            "• 挑 15 首适合雨天 / 深夜 / 运动的歌（推荐完成后可直接一键加入播放队列并切换为列表循环播放）\n\n" +
            "点击入口可随时切换，点击左侧任意其他菜单将自动回到对应页面。",
        role = "assistant"
    )

    private fun setStatus(text: String, tone: StatusTone) {
        updateUiState {
            statusText = text
            statusTone = tone
        }
    }

    private fun setSettingsFeedback(text: String, tone: StatusTone) {
        updateUiState {
            settingsFeedback = text
            settingsFeedbackTone = tone
        }
    }

    companion object {
        private const val STREAM_FLUSH_INTERVAL_MS = 45L
    }
}
