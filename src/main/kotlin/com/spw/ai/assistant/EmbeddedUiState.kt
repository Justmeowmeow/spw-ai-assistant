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
    val playlistCard: PersistedPlaylistCard? = null,
    val reasoning: String = "",
    val timestampMs: Long = 0L,
    val reasoningDurationMs: Long = 0L
)

data class QueuedPrompt(
    val id: Long,
    val text: String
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
                    val loadedSessions = dataStore.loadChatSessions()
                    val activeSession = loadedSessions.activeSession()
                    val effectiveSessionsState = if (activeSession != null) {
                        loadedSessions
                    } else {
                        ChatSessionsState(activeSessionId = LocalDataStore.newId(), sessions = emptyList())
                    }
                    if (activeSession != null && activeSession.llmHistory.isNotEmpty()) {
                        openAiClient.restoreHistory(activeSession.llmHistory)
                    }
                    updateUiState {
                        hostPreferences = prefs
                        presetsState = loadedPresets
                        chatGptAuthState = loadedAuth
                        chatSessionsState = effectiveSessionsState
                        applyRestoredMessages(activeSession?.displayMessages.orEmpty())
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

    fun activeReasoningEffort(): ReasoningEffort = ReasoningEffort.fromId(activePreset().reasoningEffort)

    fun setReasoningEffort(effort: ReasoningEffort) {
        val current = activePreset()
        if (ReasoningEffort.fromId(current.reasoningEffort) == effort) return
        val updatedPreset = current.copy(reasoningEffort = effort.id)
        val updatedState = dataStore.withUpsertedPreset(presetsState, updatedPreset, setActive = true)
        updateUiState {
            presetsState = updatedState
            statusText = "已调整思考强度：${effort.displayName}"
            statusTone = StatusTone.NORMAL
        }
        ioExecutor.submit {
            runCatching { dataStore.savePresets(updatedState) }
                .onFailure { err -> AuraLog.warn("保存思考强度写盘失败", err) }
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
            autoSwitchToListLoop = prefs.autoSwitchToListLoop,
            reasoningEffort = preset.reasoningEffort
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
        if (text.isEmpty()) return

        if (isBusy) {
            enqueuePrompt(text)
            return
        }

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
        val sentAtMs = System.currentTimeMillis()
        updateUiState {
            messages.add(UiChatMessage(idGen.getAndIncrement(), "你", text, "user", timestampMs = sentAtMs))
            isBusy = true
            statusText = "正在准备请求..."
            statusTone = StatusTone.NORMAL
        }

        var streamingMsgIndex = -1
        val streamBuffer = StringBuilder()
        val reasoningBuffer = StringBuilder()
        var thinkingStartMs = 0L
        var lastReasoningAtMs = 0L
        var reasoningEndMs = 0L
        var lastUiFlushMs = 0L

        fun isStale(): Boolean = cancelledFlag.get() || requestSeq.get() != mySeq

        fun currentReasoningDurationMs(finalizing: Boolean = false): Long {
            if (lastReasoningAtMs <= 0L) return 0L
            val start = if (thinkingStartMs > 0L) thinkingStartMs else lastReasoningAtMs
            val end = when {
                reasoningEndMs > 0L -> maxOf(reasoningEndMs, lastReasoningAtMs)
                finalizing -> lastReasoningAtMs
                else -> System.currentTimeMillis()
            }
            return (end - start).coerceAtLeast(0L)
        }

        fun flushStreamingBubble(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && streamingMsgIndex >= 0 && now - lastUiFlushMs < STREAM_FLUSH_INTERVAL_MS) {
                return
            }
            lastUiFlushMs = now
            val contentSnapshot = streamBuffer.toString()
            val reasoningSnapshot = reasoningBuffer.toString()
            val durationSnapshot = currentReasoningDurationMs(finalizing = false)
            updateUiState {
                if (!isStale()) {
                    if (streamingMsgIndex < 0) {
                        messages.add(
                            UiChatMessage(
                                id = idGen.getAndIncrement(),
                                sender = "Aura",
                                content = contentSnapshot,
                                role = "assistant",
                                reasoning = reasoningSnapshot,
                                timestampMs = now,
                                reasoningDurationMs = durationSnapshot
                            )
                        )
                        streamingMsgIndex = messages.lastIndex
                    } else if (streamingMsgIndex < messages.size) {
                        messages[streamingMsgIndex] = messages[streamingMsgIndex].copy(
                            content = contentSnapshot,
                            reasoning = reasoningSnapshot,
                            reasoningDurationMs = durationSnapshot
                        )
                    }
                }
            }
        }

        currentTask = executor.submit {
            try {
                val reply = openAiClient.sendMessage(
                    userMessage = text,
                    settings = settings,
                    onStatus = { s ->
                        if (!isStale()) {
                            if (thinkingStartMs == 0L && (s.contains("思考") || s.contains("整理"))) {
                                thinkingStartMs = System.currentTimeMillis()
                            }
                            setStatus(s, StatusTone.NORMAL)
                        }
                    },
                    onDelta = { delta ->
                        if (!isStale()) {
                            if (delta.isNotEmpty() && lastReasoningAtMs > 0L && reasoningEndMs == 0L) {
                                reasoningEndMs = System.currentTimeMillis()
                            }
                            streamBuffer.append(delta)
                            flushStreamingBubble()
                        }
                    },
                    onReasoningDelta = { piece ->
                        if (!isStale()) {
                            val now = System.currentTimeMillis()
                            if (thinkingStartMs == 0L) {
                                thinkingStartMs = now
                            }
                            lastReasoningAtMs = now
                            // 多轮工具调用期间每当有新思考增量，解除旧结束点继续计时直到最终正文输出
                            reasoningEndMs = 0L
                            reasoningBuffer.append(piece)
                            flushStreamingBubble()
                        }
                    },
                    isCancelled = { isStale() || Thread.currentThread().isInterrupted }
                )

                if (isStale()) return@submit

                val playlistCard = reply.proposal?.let { buildPlaylistCard(it) }
                val finalReasoning = reply.reasoning.ifBlank { reasoningBuffer.toString().trim() }
                val finalReasoningDurationMs = if (finalReasoning.isNotBlank()) {
                    currentReasoningDurationMs(finalizing = true).coerceAtLeast(100L)
                } else {
                    0L
                }
                val finishedAtMs = System.currentTimeMillis()
                val count = libraryService.getCachedCount()
                val hasPerm = libraryService.hasLibraryReadPermission()

                var nextQueuedPrompt: QueuedPrompt? = null
                val snapshotForPersist = Snapshot.withMutableSnapshot {
                    if (isStale()) return@withMutableSnapshot null
                    if (streamingMsgIndex >= 0 && streamingMsgIndex < messages.size) {
                        messages[streamingMsgIndex] = messages[streamingMsgIndex].copy(
                            content = reply.text,
                            playlistCard = playlistCard,
                            reasoning = finalReasoning,
                            reasoningDurationMs = finalReasoningDurationMs
                        )
                    } else {
                        messages.add(
                            UiChatMessage(
                                id = idGen.getAndIncrement(),
                                sender = "Aura",
                                content = reply.text,
                                role = "assistant",
                                playlistCard = playlistCard,
                                reasoning = finalReasoning,
                                timestampMs = finishedAtMs,
                                reasoningDurationMs = finalReasoningDurationMs
                            )
                        )
                    }
                    cachedTrackCount = count
                    hasLibraryPermission = hasPerm
                    isBusy = false
                    if (queuedPrompts.isNotEmpty()) {
                        nextQueuedPrompt = queuedPrompts.removeAt(0)
                    }
                    if (playlistCard == null) {
                        statusText = if (nextQueuedPrompt != null) "正在发送队列中的下一条提示词..." else "完成"
                        statusTone = StatusTone.SUCCESS
                    } else {
                        statusText = "已生成推荐歌单《${playlistCard.title}》（${playlistCard.tracks.size} 首），可直接播放、追加队列或存为歌单"
                        statusTone = StatusTone.SUCCESS
                    }
                    snapshotDisplayMessagesLocked()
                }
                if (snapshotForPersist != null) {
                    persistActiveSessionAsync(openAiClient.exportHistory(), snapshotForPersist)
                }
                nextQueuedPrompt?.let { queued ->
                    if (!isStale()) {
                        sendMessage(queued.text)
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
                        snapshotDisplayMessagesLocked()
                    }
                    if (snapshotForPersist != null) {
                        persistActiveSessionAsync(openAiClient.exportHistory(), snapshotForPersist)
                    }
                }
            }
        }
    }

    /**
     * 重新生成最后一轮回复：回滚末尾助手/错误消息与对应 LLM 历史轮次，用同一用户提问重新请求。
     */
    fun regenerateLastReply() {
        if (isBusy) return
        val lastUserIndex = messages.indexOfLast { it.role == "user" }
        if (lastUserIndex < 0) return
        val lastUserText = messages[lastUserIndex].content.trim()
        if (lastUserText.isEmpty()) return

        openAiClient.rollbackLastTurn(lastUserText)
        updateUiState {
            while (messages.size > lastUserIndex) {
                messages.removeAt(messages.lastIndex)
            }
        }
        sendMessage(lastUserText)
    }

    /**
     * 编辑任意一条历史用户消息并重新发送：
     * 截断该消息及其之后的所有轮次，依据前置消息重建 LLM 上下文，再用修改后的提问重新发起请求。
     */
    fun editAndResendMessage(messageId: Long, newRawText: String) {
        if (isBusy) return
        val newText = newRawText.trim()
        if (newText.isEmpty()) return

        val targetIndex = messages.indexOfFirst { it.id == messageId && it.role == "user" }
        if (targetIndex < 0) return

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
        openAiClient.restoreHistory(priorLlmHistory)
        updateUiState {
            while (messages.size > targetIndex) {
                messages.removeAt(messages.lastIndex)
            }
        }
        sendMessage(newText)
    }

    /**
     * 删除单条对话消息（助手回复 / 错误提示 / 系统提示等），同步重建 LLM 上下文并异步持久化。
     */
    fun deleteMessage(messageId: Long) {
        if (isBusy) return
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
        } ?: return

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
        openAiClient.restoreHistory(rebuiltLlm)

        val hasRealContent = snapshotForPersist.any { it.role == "user" || it.playlistCard != null || it.role == "error" }
        if (hasRealContent) {
            persistActiveSessionAsync(rebuiltLlm, snapshotForPersist)
        } else {
            val currentId = chatSessionsState.activeSessionId
            val remaining = chatSessionsState.sessions.filterNot { it.id == currentId }
            val updatedState = chatSessionsState.copy(sessions = remaining)
            updateUiState { chatSessionsState = updatedState }
            ioExecutor.submit {
                runCatching {
                    if (remaining.isEmpty()) dataStore.clearChatState()
                    else dataStore.saveChatSessions(updatedState)
                }.onFailure { err -> AuraLog.warn("删除消息后保存会话失败", err) }
            }
        }
    }

    fun renameSession(sessionId: String, newRawTitle: String) {
        val cleanTitle = newRawTitle.replace('\n', ' ').trim().take(40)
        if (cleanTitle.isEmpty()) return
        val exists = chatSessionsState.sessions.any { it.id == sessionId }
        if (!exists) return
        val updatedSessions = chatSessionsState.sessions.map { s ->
            if (s.id == sessionId) s.copy(title = cleanTitle) else s
        }
        val updatedState = chatSessionsState.copy(sessions = updatedSessions)
        updateUiState {
            chatSessionsState = updatedState
            statusText = "已重命名会话：$cleanTitle"
            statusTone = StatusTone.NORMAL
        }
        ioExecutor.submit {
            runCatching { dataStore.saveChatSessions(updatedState) }
                .onFailure { err -> AuraLog.warn("重命名会话写盘失败", err) }
        }
    }

    fun enqueuePrompt(rawText: String) {
        val text = rawText.trim()
        if (text.isEmpty()) return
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
        updateUiState {
            queuedPrompts.clear()
        }
    }

    fun flushNextQueuedPromptIfIdle() {
        if (isBusy) return
        var next: QueuedPrompt? = null
        updateUiState {
            if (queuedPrompts.isNotEmpty()) {
                next = queuedPrompts.removeAt(0)
            }
        }
        next?.let { sendMessage(it.text) }
    }

    fun startNewSession() {
        cancelRunningRequestLocked()
        openAiClient.clearHistory()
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

    fun switchSession(sessionId: String) {
        val target = chatSessionsState.sessions.firstOrNull { it.id == sessionId } ?: return
        if (sessionId == chatSessionsState.activeSessionId && messages.any { it.role == "user" }) return
        cancelRunningRequestLocked()
        openAiClient.restoreHistory(target.llmHistory)
        val updatedState = chatSessionsState.copy(activeSessionId = target.id)
        updateUiState {
            isBusy = false
            queuedPrompts.clear()
            chatSessionsState = updatedState
            applyRestoredMessages(target.displayMessages)
            statusText = "已切换会话：${target.title}"
            statusTone = StatusTone.NORMAL
        }
        ioExecutor.submit {
            runCatching { dataStore.saveChatSessions(updatedState) }
                .onFailure { err -> AuraLog.warn("保存会话切换状态失败", err) }
        }
    }

    fun deleteSession(sessionId: String) {
        val remaining = chatSessionsState.sessions.filterNot { it.id == sessionId }
        val deletingActive = chatSessionsState.activeSessionId == sessionId
        if (deletingActive) {
            cancelRunningRequestLocked()
            val fallback = remaining.firstOrNull()
            val nextId = fallback?.id ?: LocalDataStore.newId()
            val updatedState = ChatSessionsState(activeSessionId = nextId, sessions = remaining)
            if (fallback != null) {
                openAiClient.restoreHistory(fallback.llmHistory)
            } else {
                openAiClient.clearHistory()
            }
            updateUiState {
                isBusy = false
                queuedPrompts.clear()
                chatSessionsState = updatedState
                applyRestoredMessages(fallback?.displayMessages.orEmpty())
                statusText = "已删除历史会话"
                statusTone = StatusTone.NORMAL
            }
            ioExecutor.submit {
                runCatching { dataStore.saveChatSessions(updatedState) }
                    .onFailure { err -> AuraLog.warn("删除会话写盘失败", err) }
            }
        } else {
            val updatedState = chatSessionsState.copy(sessions = remaining)
            updateUiState {
                chatSessionsState = updatedState
                statusText = "已删除历史会话"
                statusTone = StatusTone.NORMAL
            }
            ioExecutor.submit {
                runCatching { dataStore.saveChatSessions(updatedState) }
                    .onFailure { err -> AuraLog.warn("删除会话写盘失败", err) }
            }
        }
    }

    fun stopCurrentRequest() {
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

    fun clearConversation() {
        cancelRunningRequestLocked()
        openAiClient.clearHistory()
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
        ioExecutor.submit {
            runCatching {
                if (remaining.isEmpty()) {
                    dataStore.clearChatState()
                } else {
                    dataStore.saveChatSessions(updatedState)
                }
            }.onFailure { err -> AuraLog.warn("清空本地对话历史失败", err) }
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

    fun appendPlaylistCardToQueue(card: PersistedPlaylistCard) {
        auxExecutor.submit {
            SpwPlaybackQueueBridge.appendTracksToQueue(card.tracks).onSuccess { count ->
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
        auxExecutor.submit {
            SpwPlaybackQueueBridge.playTrackNext(track).onSuccess {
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
        auxExecutor.submit {
            SpwHostDataBridge.saveNativePlaylist(card.title, card.description, card.tracks).onSuccess { outcome ->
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

    fun removeTrackFromPlaylistCard(messageId: Long, trackIndex: Int) {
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
            persistActiveSessionAsync(openAiClient.exportHistory(), snapshotForPersist)
        }
    }

    private fun cancelRunningRequestLocked() {
        requestSeq.incrementAndGet()
        cancelledFlag.set(true)
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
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
                it.reasoningDurationMs
            )
        }

    private fun persistActiveSessionAsync(
        llmSnapshot: List<org.json.JSONObject>,
        displaySnapshot: List<ChatDisplayMessage>
    ) {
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
        ioExecutor.submit {
            runCatching { dataStore.saveChatSessions(nextSessionsState) }
                .onFailure { err -> AuraLog.warn("保存多会话历史失败", err) }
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
                messages.add(
                    UiChatMessage(
                        id = idGen.getAndIncrement(),
                        sender = m.sender,
                        content = m.content,
                        role = m.role,
                        playlistCard = m.playlistCard,
                        reasoning = m.reasoning,
                        timestampMs = m.timestampMs,
                        reasoningDurationMs = m.reasoningDurationMs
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
        private const val MAX_QUEUED_PROMPTS = 10
    }
}
