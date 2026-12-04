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
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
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
    val playlistCard: PersistedPlaylistCard? = null,
    val reasoning: String = "",
    val timestampMs: Long = 0L,
    val reasoningDurationMs: Long = 0L,
    val pendingActions: List<PendingHostAction> = emptyList(),
    val activities: List<ConversationActivity> = emptyList()
)

data class QueuedPrompt(
    val id: Long,
    val text: String
)

class EmbeddedUiController internal constructor(
    private val libraryService: LibraryService,
    private val modelCatalog: ModelCatalog,
    private val dataStore: LocalDataStore,
    private val chatGptAuthService: ChatGptAuthService = ChatGptAuthService(),
    private val hostPrefsLoader: () -> HostPreferences = PluginConfig::loadHostPreferences,
    private val legacySeedLoader: () -> AiSettings = PluginConfig::loadLegacySeed,
    private val toastNotifier: (String, WorkshopApi.Ui.ToastType) -> Unit = { msg, type ->
        runCatching { WorkshopApi.ui.toast(msg, type) }
    },
    autoLoadOnInit: Boolean = true,
    conversationEngine: ConversationEngine,
    private val tools: AuraToolRegistry,
    private val conversationPolicy: ConversationPolicy = ConversationPolicy(),
    private val auxExecutor: ExecutorService = boundedExecutor("spw-ai-embedded-aux", 4, 16)
) {
    private val stateLock = Any()
    private var disposed = false
    private var displayedRequest: ConversationRequest? = null
    private var sessionSaveWarning: String? = null
    private val idGen = AtomicLong(1L)
    private val conversations = ConversationCoordinator(conversationEngine, conversationPolicy)
    private val configurationRevision = AtomicLong(0L)
    private val sessionRevision = AtomicLong(0L)
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-embedded-io").apply { isDaemon = true }
    }
    private val hostActions: AuraHostActions get() = tools.hostActions

    var isOpen by mutableStateOf(false)
        private set

    var openTriggerSeq by mutableIntStateOf(0)
        private set

    var artworkRevision by mutableIntStateOf(0)
        private set

    var showSettingsOverlay by mutableStateOf(false)
        private set

    var settingsInitialTab by mutableStateOf("models")
        private set

    var bridgeRunning by mutableStateOf(false)
        private set

    var bridgePort by mutableIntStateOf(0)
        private set

    @Volatile
    var onBridgeToggleRequest: ((Boolean) -> Unit)? = null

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

    val queuedPrompts = mutableStateListOf<QueuedPrompt>()

    var chatSessionsState by mutableStateOf(ChatSessionsState(activeSessionId = LocalDataStore.newId(), sessions = emptyList()))
        private set

    val activeSessionId: String
        get() = chatSessionsState.activeSessionId

    val sessions: List<ChatSession>
        get() = chatSessionsState.sessions

    // API 设置面板辅助状态
    var availableModels by mutableStateOf<List<String>>(emptyList())
        private set
    var settingsFeedback by mutableStateOf("")
        private set
    var settingsFeedbackTone by mutableStateOf(StatusTone.NORMAL)
        private set
    var settingsBusy by mutableStateOf(false)
        private set
    var storageWarnings by mutableStateOf<List<String>>(emptyList())
        private set
    var chatGptAuthState by mutableStateOf(ChatGptAuthState(extAgentHostId = ""))
        private set
    var chatGptAuthBusy by mutableStateOf(false)
        private set

    private val actionSubscription = tools.actionService.observe(::projectActionState)
    private val timerSubscription = tools.observeTimer(::projectTimerCompletion)

    init {
        if (autoLoadOnInit) {
            // 遵循 SPW 插件性能指南：start() 运行在 UI 线程，避免在构造函数中同步读盘阻塞启动
            val initialConfigurationRevision = configurationRevision.get()
            val initialSessionRevision = sessionRevision.get()
            ioExecutor.submit {
                runCatching {
                    val prefs = hostPrefsLoader()
                    val loadedPresets = dataStore.loadPresets(legacySeedLoader)
                    val loadedAuth = chatGptAuthService.loadState()
                    val loadedSessions = dataStore.loadChatSessions()
                    val activeSession = loadedSessions.activeSession()
                    val effectiveSessionsState = if (activeSession != null) {
                        loadedSessions
                    } else {
                        ChatSessionsState(activeSessionId = LocalDataStore.newId(), sessions = emptyList())
                    }
                    withState {
                        if (sessionRevision.get() == initialSessionRevision) {
                            conversations.restoreHistory(activeSession?.llmHistory.orEmpty())
                        }
                        updateUiState {
                            if (configurationRevision.get() == initialConfigurationRevision) {
                                hostPreferences = prefs
                                presetsState = loadedPresets
                            }
                            chatGptAuthState = loadedAuth
                            storageWarnings = currentStorageWarnings()
                            if (sessionRevision.get() == initialSessionRevision) {
                                chatSessionsState = effectiveSessionsState
                                applyRestoredMessages(activeSession?.displayMessages.orEmpty())
                            }
                        }
                    }
                }.onFailure { err ->
                    AuraLog.warn("初始化加载本地配置或历史失败", err)
                }
            }
        }
    }

    private inline fun <T> withState(block: () -> T): T = synchronized(stateLock) { block() }

    private inline fun projectRequest(request: ConversationRequest, block: () -> Unit) = withState {
        if (!disposed && displayedRequest === request && !request.cancellation.isCancelled) block()
    }

    private inline fun finishRequest(request: ConversationRequest, block: () -> Unit) = withState {
        if (!disposed && displayedRequest === request) {
            displayedRequest = null
            block()
        }
    }

    private inline fun updateUiState(crossinline block: () -> Unit) {
        withState {
            if (!disposed) Snapshot.withMutableSnapshot { block() }
        }
    }

    private fun submitAux(onRejected: () -> Unit = {}, operation: () -> Unit) {
        try {
            auxExecutor.execute {
                try {
                    operation()
                } catch (error: Exception) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    AuraLog.warn("后台操作失败（${error.javaClass.simpleName}）")
                    setStatus("后台操作未完成，请检查播放器状态或设置。", StatusTone.ERROR)
                }
            }
        } catch (_: RejectedExecutionException) {
            updateUiState {
                onRejected()
                statusText = "后台任务已满或插件已停止，请稍后再试。"
                statusTone = StatusTone.WARN
            }
        }
    }

    fun updateHostPreferences(prefs: HostPreferences) {
        updateUiState { configurationRevision.incrementAndGet(); hostPreferences = prefs }
    }

    fun open() {
        withState {
            isOpen = true
            openTriggerSeq++
            val expectedRevision = configurationRevision.get()
            ioExecutor.submit {
                runCatching { reloadPresetsAndLibraryMeta(expectedRevision) }
                    .onFailure { err -> AuraLog.warnOnce("open-reload-meta", "打开页面刷新配置失败", err) }
            }
            preloadLibraryAsync(forceRefresh = false)
        }
    }

    fun openWithSettings(tab: String = "models") {
        open()
        openSettingsOverlay(tab)
    }

    fun close() {
        withState {
            isOpen = false
            showSettingsOverlay = false
        }
    }

    fun openSettingsOverlay(tab: String = "models") {
        withState {
            clearSettingsFeedback()
            settingsInitialTab = tab
            showSettingsOverlay = true
            val expectedRevision = configurationRevision.get()
            ioExecutor.submit {
                runCatching {
                    val prefs = hostPrefsLoader()
                    val auth = chatGptAuthService.loadState()
                    val presets = dataStore.loadPresets(legacySeedLoader)
                    val count = libraryService.getCachedCount()
                    val hasPerm = libraryService.hasLibraryReadPermission()
                    updateUiState {
                        if (configurationRevision.get() == expectedRevision) hostPreferences = prefs
                        chatGptAuthState = auth
                        if (configurationRevision.get() == expectedRevision) presetsState = presets
                        storageWarnings = currentStorageWarnings()
                        cachedTrackCount = count
                        hasLibraryPermission = hasPerm
                    }
                }.onFailure { err ->
                    AuraLog.warnOnce("open-settings-reload", "打开设置面板加载配置失败", err)
                }
            }
        }
    }

    fun closeSettingsOverlay() {
        withState {
            showSettingsOverlay = false
        }
    }

    fun dispose() {
        withState {
            if (disposed) return
            disposed = true
            displayedRequest = null
            conversations.close()
            ioExecutor.shutdown()
        }
        tools.close()
        actionSubscription.close()
        timerSubscription.close()
        chatGptAuthService.cancelPendingSignIn()
        auxExecutor.shutdownNow()
        // 已接受的写入继续按 FIFO 排空，关闭不阻塞 Compose 线程。
        Thread({
            if (!ioExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                AuraLog.warn("插件关闭后仍有本地写入未完成，已保留队列继续保存")
            }
        }, "spw-ai-storage-drain").apply { isDaemon = true; start() }
    }

    fun activePreset(): ApiPreset = presetsState.activePreset()

    internal fun currentTrackForDisplay(): SavedPlaylistTrack? = libraryService.currentTrackForDisplay()

    fun activeReasoningEffort(): ReasoningEffort = ReasoningEffort.fromId(activePreset().reasoningEffort)

    fun setReasoningEffort(effort: ReasoningEffort) {
        withState {
            val current = activePreset()
            if (ReasoningEffort.fromId(current.reasoningEffort) == effort) return@withState
            val updatedPreset = current.copy(reasoningEffort = effort.id)
            val updatedState = dataStore.withUpsertedPreset(presetsState, updatedPreset, setActive = true)
            updateUiState {
                configurationRevision.incrementAndGet()
                presetsState = updatedState
                statusText = "已调整思考强度：${effort.displayName}"
                statusTone = StatusTone.NORMAL
            }
            ioExecutor.submit {
                persistPresets(updatedState)
            }
        }
    }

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
        withState {
            val target = presetsState.presets.firstOrNull { it.id == presetId } ?: return@withState
            if (presetsState.activePresetId == presetId) return@withState
            val updated = presetsState.copy(activePresetId = presetId)
            updateUiState {
                configurationRevision.incrementAndGet()
                presetsState = updated
                statusText = "已切换模型：${target.name} · ${target.model}"
                statusTone = StatusTone.NORMAL
            }
            ioExecutor.submit {
                persistPresets(updated)
            }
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
            autoSwitchToListLoop = prefs.autoSwitchToListLoop,
            reasoningEffort = preset.reasoningEffort
        )
    }

    fun savePreset(preset: ApiPreset) {
        withState {
            val updatedPresets = dataStore.withUpsertedPreset(presetsState, preset, setActive = true)
            updateUiState {
                configurationRevision.incrementAndGet()
                presetsState = updatedPresets
                settingsFeedback = "预设已更新，正在保存…"
                settingsFeedbackTone = StatusTone.NORMAL
                statusText = "正在保存配置…"
                statusTone = StatusTone.NORMAL
            }
            ioExecutor.submit {
                persistPresets(updatedPresets)
            }
        }
    }

    fun deletePreset(presetId: String) {
        withState {
            if (presetsState.presets.size <= 1) {
                setSettingsFeedback("至少保留一个预设", StatusTone.WARN)
                return@withState
            }
            val updatedPresets = dataStore.withDeletedPreset(presetsState, presetId)
            updateUiState {
                configurationRevision.incrementAndGet()
                presetsState = updatedPresets
                settingsFeedback = "已删除预设"
                settingsFeedbackTone = StatusTone.NORMAL
            }
            ioExecutor.submit {
                persistPresets(updatedPresets)
            }
        }
    }

    fun openUserManual() {
        ioExecutor.submit {
            try {
                EmbeddedUserManual.open()
            } catch (error: java.io.IOException) {
                AuraLog.warn("打开用户手册失败（${error.javaClass.simpleName}）")
                setStatus("无法打开用户手册，请检查默认浏览器和本地文件访问权限。", StatusTone.ERROR)
            } catch (error: UnsupportedOperationException) {
                AuraLog.warn("打开用户手册失败（${error.javaClass.simpleName}）")
                setStatus("当前环境无法启动浏览器，可手动打开用户数据目录 manual/index.html。", StatusTone.ERROR)
            } catch (error: SecurityException) {
                AuraLog.warn("打开用户手册失败（${error.javaClass.simpleName}）")
                setStatus("浏览器或手册文件访问被阻止，请检查访问权限。", StatusTone.ERROR)
            }
        }
    }

    fun fetchModelsAsync(tempSettings: AiSettings) {
        if (settingsBusy) return
        updateUiState {
            settingsBusy = true
            settingsFeedback = "正在获取可用模型列表..."
            settingsFeedbackTone = StatusTone.NORMAL
        }
        submitAux(onRejected = {
            settingsBusy = false
            settingsFeedback = "后台任务已满，请稍后重试。"
            settingsFeedbackTone = StatusTone.WARN
        }) {
            try {
                val list = modelCatalog.fetchModels(tempSettings)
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
        submitAux(onRejected = {
            settingsBusy = false
            settingsFeedback = "后台任务已满，请稍后重试。"
            settingsFeedbackTone = StatusTone.WARN
        }) {
            try {
                val msg = modelCatalog.testConnection(tempSettings)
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
        submitAux {
            try {
                val msg = modelCatalog.testConnection(currentEffectiveSettings())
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
        submitAux(onRejected = { chatGptAuthBusy = false }) {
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
                    modelCatalog.fetchModels(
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
            } catch (t: Exception) {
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
        submitAux {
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
        startConversation(rawText, external = false)
    }

    private fun startConversation(rawText: String, external: Boolean): ConversationHandle? = withState {
        val text = rawText.trim()
        if (text.isEmpty() || disposed) return@withState null
        if (isBusy || conversations.isBusy) {
            if (!external) enqueuePrompt(text)
            return@withState null
        }
        val settings = currentEffectiveSettings()
        val validationMessage = when {
            settings.isChatGptSubscription() && !chatGptAuthState.isSignedIn() ->
                "尚未登录 ChatGPT 订阅账号，请在 Aura 设置中完成登录。"
            !settings.isChatGptSubscription() && settings.requiresApiKey() && settings.apiKey.isBlank() ->
                "尚未配置 API Key，请在 Aura 设置中填写接口信息（本地 Ollama 可免 Key）。"
            else -> null
        }
        if (validationMessage != null) {
            appendMessage("系统", validationMessage, "system")
            setStatus(validationMessage, StatusTone.WARN)
            return@withState null
        }

        val stream = StreamingReplyBuffer()
        var streamingMessageId: Long? = null

        fun flushStreamingBubble(force: Boolean = false) {
            if (!stream.takeForDisplay() && !force) return
            val now = System.currentTimeMillis()
            updateUiState {
                val index = messages.indexOfFirst { it.id == streamingMessageId }
                if (index < 0) {
                    val id = idGen.getAndIncrement()
                    streamingMessageId = id
                    messages.add(UiChatMessage(id, "Aura", stream.text(), "assistant",
                        reasoning = stream.reasoning(), timestampMs = now, reasoningDurationMs = stream.duration(), activities = stream.activities()))
                } else {
                    messages[index] = messages[index].copy(content = stream.text(), reasoning = stream.reasoning(),
                        reasoningDurationMs = stream.duration(), activities = stream.activities())
                }
            }
        }

        conversations.submit(
            sessionId = activeSessionId,
            prompt = text,
            settings = settings,
            timeoutMs = if (external) conversationPolicy.bridgeTimeoutMs else conversationPolicy.uiTimeoutMs,
            events = { request ->
                ConversationEvents(
                    onStatus = { status -> projectRequest(request) { setStatus(status, StatusTone.NORMAL) } },
                    onDelta = { delta -> projectRequest(request) { stream.appendContent(delta); flushStreamingBubble() } },
                    onReasoningDelta = { delta -> projectRequest(request) { stream.appendReasoning(delta); flushStreamingBubble() } },
                    onActivity = { activity -> projectRequest(request) { stream.appendActivity(activity); flushStreamingBubble(force = true) } }
                )
            },
            onStarted = { request ->
                displayedRequest = request
                sessionRevision.incrementAndGet()
                updateUiState {
                    messages.add(UiChatMessage(idGen.getAndIncrement(), "你", text, "user", timestampMs = System.currentTimeMillis()))
                    isBusy = true
                    statusText = if (external) "正在响应外部 CLI 对话请求…" else "正在准备请求…"
                    statusTone = StatusTone.NORMAL
                }
            },
            onSuccess = { request, reply -> finishRequest(request) {
                val card = reply.proposal?.let(::buildPlaylistCard)
                val reasoning = reply.reasoning.ifBlank { stream.reasoning().trim() }
                val pending = reply.pendingActions.map { action ->
                    tools.actionService.find(action.id) ?: action.copy(
                        status = PendingHostActionStatus.EXPIRED, resultMessage = "操作已失效，请重新生成。")
                }
                var next: QueuedPrompt? = null
                val display = Snapshot.withMutableSnapshot {
                    val index = messages.indexOfFirst { it.id == streamingMessageId }
                    val final = UiChatMessage(streamingMessageId ?: idGen.getAndIncrement(), "Aura", reply.text, "assistant",
                        playlistCard = card, reasoning = reasoning, timestampMs = System.currentTimeMillis(),
                        reasoningDurationMs = if (reasoning.isNotBlank()) stream.duration(final = true).coerceAtLeast(100) else 0,
                        pendingActions = pending, activities = stream.activities())
                    if (index < 0) messages.add(final) else messages[index] = final.copy(timestampMs = messages[index].timestampMs)
                    cachedTrackCount = libraryService.getCachedCount()
                    hasLibraryPermission = libraryService.hasLibraryReadPermission()
                    isBusy = false
                    if (queuedPrompts.isNotEmpty()) next = queuedPrompts.removeAt(0)
                    statusText = when {
                        next != null -> "正在发送队列中的下一条提示词…"
                        card != null -> "已生成推荐歌单《${card.title}》（${card.tracks.size} 首）"
                        else -> "完成"
                    }
                    statusTone = StatusTone.SUCCESS
                    snapshotDisplayMessagesLocked()
                }
                persistActiveSessionAsync(conversations.exportHistory(), display)
                next?.let { sendMessage(it.text) }
            } },
            onFailure = { request, error -> finishRequest(request) {
                val reason = error.message ?: error.javaClass.simpleName
                val display = Snapshot.withMutableSnapshot {
                    isBusy = false
                    settleRunningActivities()
                    messages.add(UiChatMessage(idGen.getAndIncrement(), "错误", reason, "error", timestampMs = System.currentTimeMillis()))
                    statusText = "请求失败：$reason"
                    statusTone = StatusTone.ERROR
                    snapshotDisplayMessagesLocked()
                }
                persistActiveSessionAsync(conversations.exportHistory(), display)
            } }
        )
    }


    /**
     * 重新生成最后一轮回复：回滚末尾助手/错误消息与对应 LLM 历史轮次，用同一用户提问重新请求。
     */
    fun regenerateLastReply() {
        withState {
            if (isBusy) return@withState
            val lastUserIndex = messages.indexOfLast { it.role == "user" }
            if (lastUserIndex < 0) return@withState
            val lastUserText = messages[lastUserIndex].content.trim()
            if (lastUserText.isEmpty()) return@withState
    
            conversations.rollbackLastTurn(lastUserText)
            updateUiState {
                while (messages.size > lastUserIndex) {
                    messages.removeAt(messages.lastIndex)
                }
            }
            sendMessage(lastUserText)
        }
    }

    /**
     * 编辑任意一条历史用户消息并重新发送：
     * 截断该消息及其之后的所有轮次，依据前置消息重建 LLM 上下文，再用修改后的提问重新发起请求。
     */
    fun editAndResendMessage(messageId: Long, newRawText: String) {
        withState {
            if (isBusy) return@withState
            val newText = newRawText.trim()
            if (newText.isEmpty()) return@withState
    
            val targetIndex = messages.indexOfFirst { it.id == messageId && it.role == "user" }
            if (targetIndex < 0) return@withState
    
            val priorLlmHistory = buildList {
                for (i in 0 until targetIndex) {
                    val m = messages[i]
                    if (m.role != "user" && m.role != "assistant") continue
                    if (m.content.isBlank()) continue
                    if (m.role == "assistant" && m.playlistCard == null &&
                        (m.content.startsWith("你好！我已内嵌") || m.content.startsWith("你好！我是 Aura"))
                    ) {
                        continue
                    }
                    add(org.json.JSONObject().put("role", m.role).put("content", m.content))
                }
            }
            conversations.restoreHistory(priorLlmHistory)
            updateUiState {
                while (messages.size > targetIndex) {
                    messages.removeAt(messages.lastIndex)
                }
            }
            sendMessage(newText)
        }
    }

    /**
     * 删除单条对话消息（助手回复 / 错误提示 / 系统提示等），同步重建 LLM 上下文并异步持久化。
     */
    fun deleteMessage(messageId: Long) {
        withState {
            if (isBusy) return@withState
            val snapshotForPersist = Snapshot.withMutableSnapshot {
                val idx = messages.indexOfFirst { it.id == messageId }
                if (idx < 0) return@withMutableSnapshot null
                messages.removeAt(idx)
                val hasMeaningful = messages.any { it.role == "user" || it.playlistCard != null || it.role == "error" }
                if (!hasMeaningful) {
                    messages.clear()
                    messages.add(createWelcomeMessage())
                }
                statusText = "已删除该条消息"
                statusTone = StatusTone.NORMAL
                snapshotDisplayMessagesLocked()
            } ?: return@withState
    
            val rebuiltLlm = buildList {
                for (m in snapshotForPersist) {
                    if (m.role != "user" && m.role != "assistant") continue
                    if (m.content.isBlank()) continue
                    if (m.role == "assistant" && m.playlistCard == null &&
                        (m.content.startsWith("你好！我已内嵌") || m.content.startsWith("你好！我是 Aura"))
                    ) {
                        continue
                    }
                    add(org.json.JSONObject().put("role", m.role).put("content", m.content))
                }
            }
            conversations.restoreHistory(rebuiltLlm)
    
            val hasRealContent = snapshotForPersist.any { it.role == "user" || it.playlistCard != null || it.role == "error" }
            if (hasRealContent) {
                persistActiveSessionAsync(rebuiltLlm, snapshotForPersist)
            } else {
                val currentId = chatSessionsState.activeSessionId
                val remaining = chatSessionsState.sessions.filterNot { it.id == currentId }
                val updatedState = chatSessionsState.copy(sessions = remaining)
                updateUiState { chatSessionsState = updatedState }
                saveSessionsAsync(updatedState)
            }
        }
    }

    fun renameSession(sessionId: String, newRawTitle: String) {
        withState {
            val cleanTitle = newRawTitle.replace('\n', ' ').trim().take(40)
            if (cleanTitle.isEmpty()) return@withState
            val exists = chatSessionsState.sessions.any { it.id == sessionId }
            if (!exists) return@withState
            val updatedSessions = chatSessionsState.sessions.map { s ->
                if (s.id == sessionId) s.copy(title = cleanTitle) else s
            }
            val updatedState = chatSessionsState.copy(sessions = updatedSessions)
            updateUiState {
                chatSessionsState = updatedState
                statusText = "已重命名会话：$cleanTitle"
                statusTone = StatusTone.NORMAL
            }
            saveSessionsAsync(updatedState)
        }
    }

    fun enqueuePrompt(rawText: String) {
        withState {
            val text = rawText.trim()
            if (text.isEmpty()) return@withState
            updateUiState {
                if (queuedPrompts.size >= MAX_QUEUED_PROMPTS) {
                    statusText = "排队提示词已达上限（$MAX_QUEUED_PROMPTS 条），请等待或移除部分条目"
                    statusTone = StatusTone.WARN
                    return@updateUiState
                }
                queuedPrompts.add(QueuedPrompt(id = idGen.getAndIncrement(), text = text))
                statusText = "已加入待发送队列（当前排队 ${queuedPrompts.size} 条）"
                statusTone = StatusTone.NORMAL
            }
        }
    }

    fun removeQueuedPrompt(promptId: Long): QueuedPrompt? {
        var removed: QueuedPrompt? = null
        updateUiState {
            val idx = queuedPrompts.indexOfFirst { it.id == promptId }
            if (idx >= 0) {
                removed = queuedPrompts.removeAt(idx)
            }
        }
        return removed
    }

    fun clearQueuedPrompts() {
        withState {
            updateUiState {
                queuedPrompts.clear()
            }
        }
    }

    fun flushNextQueuedPromptIfIdle() {
        withState {
            if (isBusy) return@withState
            var next: QueuedPrompt? = null
            updateUiState {
                if (queuedPrompts.isNotEmpty()) {
                    next = queuedPrompts.removeAt(0)
                }
            }
            next?.let { sendMessage(it.text) }
        }
    }

    fun startNewSession() {
        withState {
            cancelRunningRequestLocked()
            conversations.clearHistory()
            val hasRealUserTurn = messages.any { it.role == "user" }
            val nextId = if (hasRealUserTurn) LocalDataStore.newId() else chatSessionsState.activeSessionId.ifBlank { LocalDataStore.newId() }
            updateUiState {
                isBusy = false
                queuedPrompts.clear()
                chatSessionsState = chatSessionsState.copy(activeSessionId = nextId)
                messages.clear()
                messages.add(createWelcomeMessage())
                statusText = "已开启新对话"
                statusTone = StatusTone.NORMAL
            }
        }
    }

    fun switchSession(sessionId: String) {
        withState {
            val target = chatSessionsState.sessions.firstOrNull { it.id == sessionId } ?: return@withState
            if (sessionId == chatSessionsState.activeSessionId && messages.any { it.role == "user" }) return@withState
            cancelRunningRequestLocked()
            conversations.restoreHistory(target.llmHistory)
            val updatedState = chatSessionsState.copy(activeSessionId = target.id)
            updateUiState {
                isBusy = false
                queuedPrompts.clear()
                chatSessionsState = updatedState
                applyRestoredMessages(target.displayMessages)
                statusText = "已切换会话：${target.title}"
                statusTone = StatusTone.NORMAL
            }
            saveSessionsAsync(updatedState)
        }
    }

    fun deleteSession(sessionId: String) {
        withState {
            val remaining = chatSessionsState.sessions.filterNot { it.id == sessionId }
            val deletingActive = chatSessionsState.activeSessionId == sessionId
            if (deletingActive) {
                cancelRunningRequestLocked()
                val fallback = remaining.firstOrNull()
                val nextId = fallback?.id ?: LocalDataStore.newId()
                val updatedState = ChatSessionsState(activeSessionId = nextId, sessions = remaining)
                if (fallback != null) {
                    conversations.restoreHistory(fallback.llmHistory)
                } else {
                    conversations.clearHistory()
                }
                updateUiState {
                    isBusy = false
                    queuedPrompts.clear()
                    chatSessionsState = updatedState
                    applyRestoredMessages(fallback?.displayMessages.orEmpty())
                    statusText = "已删除历史会话"
                    statusTone = StatusTone.NORMAL
                }
                saveSessionsAsync(updatedState)
            } else {
                val updatedState = chatSessionsState.copy(sessions = remaining)
                updateUiState {
                    chatSessionsState = updatedState
                    statusText = "已删除历史会话"
                    statusTone = StatusTone.NORMAL
                }
                saveSessionsAsync(updatedState)
            }
        }
    }

    fun stopCurrentRequest() {
        withState {
            cancelRunningRequestLocked()
            updateUiState {
                isBusy = false
                statusText = if (queuedPrompts.isNotEmpty()) {
                    "已中止本次请求（队列中仍有 ${queuedPrompts.size} 条待发提示词）"
                } else {
                    "已中止本次请求"
                }
                statusTone = StatusTone.WARN
            }
        }
    }

    fun clearConversation() {
        withState {
            cancelRunningRequestLocked()
            conversations.clearHistory()
            val currentId = chatSessionsState.activeSessionId
            val remaining = chatSessionsState.sessions.filterNot { it.id == currentId }
            val nextId = LocalDataStore.newId()
            val updatedState = ChatSessionsState(activeSessionId = nextId, sessions = remaining)
            updateUiState {
                isBusy = false
                queuedPrompts.clear()
                chatSessionsState = updatedState
                messages.clear()
                messages.add(createWelcomeMessage())
                statusText = "当前对话已清空"
                statusTone = StatusTone.NORMAL
            }
            saveSessionsAsync(updatedState)
        }
    }

    fun preloadLibraryAsync(forceRefresh: Boolean) {
        submitAux {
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
                if (forceRefresh) {
                    toastNotifier("曲库刷新完成，共 ${tracks.size} 首歌曲", WorkshopApi.Ui.ToastType.Success)
                }
            } catch (e: Exception) {
                val count = libraryService.getCachedCount()
                val hasPerm = libraryService.hasLibraryReadPermission()
                val reason = e.message ?: "读取曲库失败"
                updateUiState {
                    cachedTrackCount = count
                    hasLibraryPermission = hasPerm
                    statusText = reason
                    statusTone = StatusTone.WARN
                }
                if (forceRefresh) {
                    toastNotifier("刷新曲库失败：$reason", WorkshopApi.Ui.ToastType.Error)
                }
            }
        }
    }

    fun playPlaylistCard(card: PersistedPlaylistCard, startIndex: Int = 0) {
        val autoLoop = hostPreferences.autoSwitchToListLoop
        submitAux {
            val result = hostActions.playTracks(card.tracks, startIndex, ensureListLoop = autoLoop)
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
    }

    fun appendPlaylistCardToQueue(card: PersistedPlaylistCard) {
        submitAux {
            hostActions.appendTracksToQueue(card.tracks).onSuccess { count ->
                val msg = "已将《${card.title}》（$count 首）追加到当前播放队列末尾"
                setStatus(msg, StatusTone.SUCCESS)
                toastNotifier(msg, WorkshopApi.Ui.ToastType.Success)
            }.onFailure { err ->
                val reason = err.message ?: err.javaClass.simpleName
                setStatus("追加到播放队列失败：$reason", StatusTone.ERROR)
                toastNotifier("追加到播放队列失败：$reason", WorkshopApi.Ui.ToastType.Error)
            }
        }
    }

    fun playTrackNext(track: SavedPlaylistTrack) {
        submitAux {
            hostActions.playTrackNext(track).onSuccess {
                val msg = "已将《${track.title.ifBlank { "未知标题" }}》设为下一首播放"
                setStatus(msg, StatusTone.SUCCESS)
                toastNotifier(msg, WorkshopApi.Ui.ToastType.Success)
            }.onFailure { err ->
                val reason = err.message ?: err.javaClass.simpleName
                setStatus("设为下一首失败：$reason", StatusTone.ERROR)
                toastNotifier("设为下一首失败：$reason", WorkshopApi.Ui.ToastType.Error)
            }
        }
    }

    fun savePlaylistCardToSpw(card: PersistedPlaylistCard) {
        setStatus("正在保存为 SPW 原生歌单《${card.title}》...", StatusTone.NORMAL)
        submitAux {
            hostActions.createNativePlaylist(card.title, card.description, card.tracks).onSuccess { outcome ->
                val skipNote = if (outcome.skippedTrackCount > 0) "（跳过 ${outcome.skippedTrackCount} 首未匹配曲目）" else ""
                val msg = "已存为 SPW 原生歌单《${outcome.title}》（${outcome.savedTrackCount} 首）$skipNote"
                setStatus(msg, StatusTone.SUCCESS)
                toastNotifier(msg, WorkshopApi.Ui.ToastType.Success)
            }.onFailure { err ->
                val reason = err.message ?: err.javaClass.simpleName
                setStatus("保存为 SPW 歌单失败：$reason", StatusTone.ERROR)
                toastNotifier("保存为 SPW 歌单失败：$reason", WorkshopApi.Ui.ToastType.Error)
            }
        }
    }

    fun removeTrackFromPlaylistCard(messageId: Long, trackIndex: Int) = withState {
        if (disposed) return@withState
        var removedTitle = ""
        var cardTitle = ""
        val snapshotForPersist = Snapshot.withMutableSnapshot {
            val msgIdx = messages.indexOfFirst { it.id == messageId }
            if (msgIdx < 0) return@withMutableSnapshot null
            val targetMsg = messages[msgIdx]
            val card = targetMsg.playlistCard ?: return@withMutableSnapshot null
            if (trackIndex !in card.tracks.indices) return@withMutableSnapshot null

            removedTitle = card.tracks[trackIndex].title.ifBlank { "该曲目" }
            cardTitle = card.title
            val remaining = card.tracks.filterIndexed { idx, _ -> idx != trackIndex }
            val nextCard = if (remaining.isEmpty()) null else card.copy(tracks = remaining)
            messages[msgIdx] = targetMsg.copy(playlistCard = nextCard)
            statusText = if (nextCard == null) {
                "已移除《$cardTitle》中的最后一首曲目"
            } else {
                "已从《$cardTitle》移除《$removedTitle》（剩余 ${remaining.size} 首）"
            }
            statusTone = StatusTone.NORMAL
            snapshotDisplayMessagesLocked()
        }
        if (snapshotForPersist != null) {
            persistActiveSessionAsync(conversations.exportHistory(), snapshotForPersist)
        }
    }

    private fun cancelRunningRequestLocked() {
        sessionRevision.incrementAndGet()
        displayedRequest = null
        conversations.cancel()
        updateUiState { settleRunningActivities() }
    }

    private fun settleRunningActivities() {
        messages.indices.forEach { index ->
            val message = messages[index]
            if (message.activities.any { it.status == ActivityStatus.RUNNING }) {
                messages[index] = message.copy(activities = message.activities.map {
                    if (it.status == ActivityStatus.RUNNING) it.copy(status = ActivityStatus.UNKNOWN) else it
                })
            }
        }
    }

    private fun snapshotDisplayMessagesLocked(): List<ChatDisplayMessage> =
        messages.map {
            ChatDisplayMessage(
                it.sender,
                it.content,
                it.role,
                it.playlistCard,
                it.reasoning,
                it.timestampMs,
                it.reasoningDurationMs,
                it.pendingActions,
                it.activities
            )
        }

    private fun persistActiveSessionAsync(
        llmSnapshot: List<org.json.JSONObject>,
        displaySnapshot: List<ChatDisplayMessage>
    ) = withState {
        if (disposed) return@withState
        val currentState = chatSessionsState
        val targetId = currentState.activeSessionId.ifBlank { LocalDataStore.newId() }
        val existing = currentState.sessions.firstOrNull { it.id == targetId }
        val title = existing?.title?.takeIf { it.isNotBlank() && it != LocalDataStore.DEFAULT_SESSION_TITLE }
            ?: LocalDataStore.deriveSessionTitle(displaySnapshot)
        val updatedSession = ChatSession(
            id = targetId,
            title = title,
            updatedAtMs = System.currentTimeMillis(),
            llmHistory = llmSnapshot,
            displayMessages = displaySnapshot
        )
        val merged = buildList {
            add(updatedSession)
            currentState.sessions.filterNot { it.id == targetId }.forEach(::add)
        }
        val nextSessionsState = ChatSessionsState(activeSessionId = targetId, sessions = merged)
        updateUiState {
            chatSessionsState = nextSessionsState
        }
        saveSessionsAsync(nextSessionsState)
    }

    private fun saveSessionsAsync(state: ChatSessionsState) {
        if (disposed) return
        ioExecutor.submit {
            try {
                dataStore.saveChatSessions(state)
                updateUiState {
                    sessionSaveWarning = null
                    storageWarnings = currentStorageWarnings()
                }
            } catch (error: Exception) {
                AuraLog.warn("保存会话失败（${error.javaClass.simpleName}）")
                updateUiState {
                    sessionSaveWarning = "会话未能保存；本次修改仅在当前运行有效，请检查磁盘与文件权限。"
                    storageWarnings = currentStorageWarnings()
                    statusText = "会话未能保存，请打开设置查看恢复提示"
                    statusTone = StatusTone.ERROR
                }
            }
        }
    }

    internal fun awaitIoForTest(timeoutMs: Long = 3_000L) {
        if (ioExecutor.isShutdown) check(ioExecutor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS))
        else ioExecutor.submit {}.get(timeoutMs, TimeUnit.MILLISECONDS)
    }

    internal fun awaitWorkerForTest(timeoutMs: Long = 5_000L) {
        conversations.awaitIdle(timeoutMs)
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

    private fun reloadPresetsAndLibraryMeta(expectedRevision: Long) {
        val prefs = hostPrefsLoader()
        val loaded = dataStore.loadPresets(legacySeedLoader)
        val count = libraryService.getCachedCount()
        val hasPerm = libraryService.hasLibraryReadPermission()
        updateUiState {
            if (configurationRevision.get() == expectedRevision) {
                hostPreferences = prefs
                presetsState = loaded
            }
            storageWarnings = currentStorageWarnings()
            cachedTrackCount = count
            hasLibraryPermission = hasPerm
        }
    }

    private fun currentStorageWarnings(): List<String> =
        dataStore.storageWarnings() + listOfNotNull(chatGptAuthService.storageWarning(), sessionSaveWarning)

    private fun persistPresets(state: PresetsState) {
        runCatching { dataStore.savePresets(state) }.onSuccess {
            updateUiState {
                storageWarnings = currentStorageWarnings()
                if (presetsState == state) {
                    settingsFeedback = "预设已保存"
                    settingsFeedbackTone = StatusTone.SUCCESS
                }
            }
        }.onFailure { error ->
            AuraLog.warn("保存预设失败，保留当前内存设置与原文件", error)
            updateUiState {
                storageWarnings = (currentStorageWarnings() + "预设未能保存；当前设置仅在本次运行有效。${error.message.orEmpty()}").distinct()
                settingsFeedback = storageWarnings.joinToString("\n")
                settingsFeedbackTone = StatusTone.ERROR
                if (!isBusy) { statusText = "配置未能保存，请打开设置查看恢复提示"; statusTone = StatusTone.ERROR }
            }
        }
    }

    private fun applyRestoredMessages(displayMessages: List<ChatDisplayMessage>) {
        messages.clear()
        if (displayMessages.isNotEmpty()) {
            displayMessages.forEach { m ->
                messages.add(
                    UiChatMessage(
                        id = idGen.getAndIncrement(),
                        sender = m.sender,
                        content = m.content,
                        role = m.role,
                        playlistCard = m.playlistCard,
                        reasoning = m.reasoning,
                        timestampMs = m.timestampMs,
                        reasoningDurationMs = m.reasoningDurationMs,
                        activities = m.activities,
                        pendingActions = m.pendingActions.map { action ->
                            tools.actionService.find(action.id) ?: action
                        }
                    )
                )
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

    /** 用户批准 AI 生成的高风险宿主变更卡片，在后台执行并更新卡片状态。 */
    fun confirmPendingAction(messageId: Long, actionId: String) {
        val target = withState {
            val action = messages.firstOrNull { it.id == messageId }?.pendingActions?.firstOrNull { it.id == actionId }
                ?: return@withState null
            activeSessionId to action
        } ?: return
        submitAux {
            val outcome = tools.executeConfirmedAction(target.second)
            if (outcome.pendingAction == null) {
                withState {
                    if (activeSessionId == target.first) projectActionState(target.second.copy(
                        status = PendingHostActionStatus.EXPIRED, resultMessage = outcome.message))
                }
            }
        }
    }

    fun cancelPendingAction(messageId: Long, actionId: String) {
        withState {
            if (messages.none { it.id == messageId && it.pendingActions.any { action -> action.id == actionId } }) return@withState
            tools.cancelAction(actionId)
        }
    }

    private fun projectTimerCompletion(completion: TimerCompletion) = withState {
        if (disposed) return@withState
        // 延迟写入也可能替换封面；到期后让页面重新向宿主读取缩略图。
        updateUiState { artworkRevision++ }
        val sessionId = completion.sessionId ?: return@withState
        val result = completion.result
        val actions = listOfNotNull(result.pendingAction)
        val content = "定时任务 ${completion.task.id} · ${completion.task.title}" + if (actions.isEmpty()) "\n${result.message}" else ""
        val card = result.proposal?.let(::buildPlaylistCard)
        if (activeSessionId == sessionId) {
            updateUiState { messages.add(UiChatMessage(idGen.getAndIncrement(), "Aura", content,
                if (result.ok) "assistant" else "error", playlistCard = card, timestampMs = System.currentTimeMillis(), pendingActions = actions)) }
            persistActiveSessionAsync(conversations.exportHistory(), snapshotDisplayMessagesLocked())
        } else {
            // 切换会话后只更新原会话，不能把迟到结果追加到用户正在看的另一会话。
            val original = chatSessionsState.sessions.firstOrNull { it.id == sessionId } ?: return@withState
            val updated = original.copy(updatedAtMs = System.currentTimeMillis(), displayMessages = original.displayMessages +
                ChatDisplayMessage("Aura", content, if (result.ok) "assistant" else "error", card, timestampMs = System.currentTimeMillis(), pendingActions = actions))
            val next = chatSessionsState.copy(sessions = chatSessionsState.sessions.map { if (it.id == sessionId) updated else it })
            updateUiState { chatSessionsState = next }
            saveSessionsAsync(next)
        }
    }

    private fun projectActionState(action: PendingHostAction) = withState {
        if (conversations.isClosed) return@withState
        val current = tools.actionService.find(action.id) ?: action
        if (current.toolName == "track_cover" && current.status in setOf(PendingHostActionStatus.EXECUTED,
                PendingHostActionStatus.FAILED, PendingHostActionStatus.UNKNOWN)) updateUiState { artworkRevision++ }
        val visible = messages.any { it.pendingActions.any { pending -> pending.id == action.id } }
        val stored = chatSessionsState.sessions.any { session ->
            session.displayMessages.any { it.pendingActions.any { pending -> pending.id == action.id } }
        }
        if (!visible && !stored) return@withState
        // 完整投影服务快照，避免新增逐曲结果、审阅信息后在字段复制中丢失。
        updateUiState {
            messages.indices.forEach { index ->
                val message = messages[index]
                if (message.pendingActions.any { it.id == current.id }) messages[index] = message.copy(
                    pendingActions = message.pendingActions.map { if (it.id == current.id) current else it })
            }
            chatSessionsState = chatSessionsState.copy(sessions = chatSessionsState.sessions.map { session ->
                session.copy(displayMessages = session.displayMessages.map { message ->
                    if (message.pendingActions.none { it.id == current.id }) message else message.copy(
                        pendingActions = message.pendingActions.map { if (it.id == current.id) current else it })
                })
            })
        }
        val tone = when (current.status) {
            PendingHostActionStatus.EXECUTED -> StatusTone.SUCCESS
            PendingHostActionStatus.FAILED -> StatusTone.ERROR
            PendingHostActionStatus.EXECUTING -> StatusTone.NORMAL
            else -> StatusTone.WARN
        }
        if (visible) {
            setStatus(current.resultMessage, tone)
            persistActiveSessionAsync(conversations.exportHistory(), snapshotDisplayMessagesLocked())
        } else saveSessionsAsync(chatSessionsState)
    }

    fun updateBridgeRuntimeState(running: Boolean, port: Int) {
        updateUiState {
            bridgeRunning = running
            bridgePort = if (running) port else 0
        }
    }

    fun requestToggleBridge(enabled: Boolean) {
        onBridgeToggleRequest?.invoke(enabled)
    }

    /** 供 LocalBridgeServer 直接调用工具、查询状态或复用当前预设执行对话。 */
    internal fun toolRegistry(): AuraToolRegistry = withState {
        tools.forSnapshot(libraryService.snapshot(), autoListLoop = hostPreferences.autoSwitchToListLoop)
    }

    internal fun activeSettingsForBridge(): AiSettings = currentEffectiveSettings()

    internal fun sendChatFromBridge(userPrompt: String): Result<ChatReply> = runCatching {
        require(userPrompt.isNotBlank()) { "prompt 不能为空。" }
        val handle = startConversation(userPrompt, external = true)
            ?: error("Aura 当前忙碌、已关闭或尚未完成配置，请检查插件状态。")
        try {
            handle.completion.get()
        } catch (error: InterruptedException) {
            withState {
                conversations.cancel(handle)
                if (displayedRequest === handle.request) {
                    displayedRequest = null
                    updateUiState { isBusy = false; statusText = "请求已取消"; statusTone = StatusTone.WARN }
                }
            }
            Thread.currentThread().interrupt()
            throw error
        } catch (error: java.util.concurrent.ExecutionException) {
            throw (error.cause ?: error)
        }
    }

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
        private const val MAX_QUEUED_PROMPTS = 10
    }
}
