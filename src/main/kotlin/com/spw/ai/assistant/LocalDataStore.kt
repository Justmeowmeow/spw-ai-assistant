package com.spw.ai.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.UUID

data class ApiPreset(
    val id: String,
    val name: String,
    val providerId: String = ApiProvider.CUSTOM.id,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val systemPrompt: String = "",
    val reasoningEffort: String = ReasoningEffort.DEFAULT.id
) {
    override fun toString(): String = "$name ($model)"
}

data class PresetsState(
    val activePresetId: String,
    val presets: List<ApiPreset>
) {
    fun activePreset(): ApiPreset =
        presets.firstOrNull { it.id == activePresetId } ?: presets.first()
}

data class PersistedPlaylistCard(
    val title: String,
    val description: String,
    val tracks: List<SavedPlaylistTrack>
)

data class ChatDisplayMessage(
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

data class PersistedChatState(
    val llmHistory: List<JSONObject>,
    val displayMessages: List<ChatDisplayMessage>
)

data class ChatSession(
    val id: String,
    val title: String,
    val updatedAtMs: Long,
    val llmHistory: List<JSONObject>,
    val displayMessages: List<ChatDisplayMessage>
)

data class ChatSessionsState(
    val activeSessionId: String,
    val sessions: List<ChatSession>
) {
    fun activeSession(): ChatSession? =
        sessions.firstOrNull { it.id == activeSessionId } ?: sessions.firstOrNull()
}

class LocalDataStore(
    private val baseDir: Path = defaultDataDir(),
    fileAccess: JsonFileAccess = NioJsonFileAccess
) {
    internal val personalPreferences = PersonalPreferences.file(baseDir.resolve("personal_preferences.json"), fileAccess)
    private val coverPreviews = CoverPreviewStore(baseDir.resolve("cover-previews"))
    private val presetsFile: Path get() = baseDir.resolve("presets.json")
    private val chatHistoryFile: Path get() = baseDir.resolve("chat_history.json")
    private val presetsDocument = VersionedJsonDocument(presetsFile, SCHEMA_VERSION, fileAccess) {
        val presets = it.optJSONArray("presets")
        presets != null && presets.length() > 0 && isObjectArray(presets)
    }
    private val chatDocument = VersionedJsonDocument(chatHistoryFile, CHAT_SCHEMA_VERSION, fileAccess, prettyPrint = false) {
        val sessions = it.optJSONArray("sessions")
        if (it.has("sessions")) sessions != null && isObjectArray(sessions) &&
            (0 until sessions.length()).all { index -> isHistoryObject(sessions.getJSONObject(index)) }
        else isHistoryObject(it)
    }

    private fun isObjectArray(array: JSONArray): Boolean = (0 until array.length()).all { array.optJSONObject(it) != null }

    private fun isHistoryObject(value: JSONObject): Boolean {
        val fields = listOf("llmHistory", "displayMessages")
        return fields.any(value::has) && fields.all { name ->
            !value.has(name) || value.optJSONArray(name)?.let(::isObjectArray) == true
        }
    }

    fun storageWarnings(): List<String> = listOfNotNull(presetsDocument.warning(), chatDocument.warning())

    // -------------------- API Presets --------------------

    fun loadPresets(fallbackSettings: AiSettings): PresetsState =
        loadPresets { fallbackSettings }

    fun loadPresets(seedProvider: () -> AiSettings): PresetsState {
        val loaded = presetsDocument.load()
        if (loaded is JsonLoadResult.Loaded) return parsePresets(loaded.value)

        val fallbackSettings = seedProvider()
        val seeded = ApiPreset(
            id = newId(),
            name = fallbackSettings.provider.shortPresetName,
            providerId = fallbackSettings.provider.id,
            baseUrl = fallbackSettings.effectiveBaseUrl(),
            apiKey = fallbackSettings.apiKey,
            model = fallbackSettings.model,
            systemPrompt = fallbackSettings.systemPrompt
        )
        val initial = PresetsState(seeded.id, listOf(seeded))
        if (loaded == JsonLoadResult.Missing) {
            // 只有真正首次使用才初始化；损坏、权限错误和新版本均只做内存降级。
            val initialized = presetsDocument.initializeIfMissing(presetsJson(initial))
            if (initialized is JsonLoadResult.Loaded) return parsePresets(initialized.value)
        }
        return initial
    }

    private fun parsePresets(obj: JSONObject): PresetsState {
        // 文档入口已验证非空对象数组，这里仅兼容旧字段默认值。
        val arr = obj.getJSONArray("presets")
        val list = (0 until arr.length()).map { index ->
            val item = arr.getJSONObject(index)
            val id = item.optString("id", "").ifBlank { newId() }
            val name = item.optString("name", "").ifBlank { "未命名预设" }
            val baseUrl = item.optString("baseUrl", PluginConfig.DEFAULT_BASE_URL).ifBlank { PluginConfig.DEFAULT_BASE_URL }
            val provider = ApiProvider.fromId(item.optString("providerId", "")) ?: ApiProvider.inferFromBaseUrl(baseUrl)
            val apiKey = item.optString("apiKey", "")
            val model = item.optString("model", provider.defaultModel).ifBlank { provider.defaultModel }
            val systemPrompt = item.optString("systemPrompt", "")
            val reasoningEffort = ReasoningEffort.fromId(item.optString("reasoningEffort", "")).id
            ApiPreset(id, name, provider.id, baseUrl, apiKey, model, systemPrompt, reasoningEffort)
        }
        val activeId = obj.optString("activePresetId", list.first().id)
            .takeIf { id -> list.any { it.id == id } } ?: list.first().id
        return PresetsState(activeId, list)
    }

    fun savePresets(state: PresetsState) {
        presetsDocument.write(presetsJson(state))
    }

    private fun presetsJson(state: PresetsState): JSONObject {
        val arr = JSONArray()
        for (p in state.presets) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("providerId", p.providerId)
                    .put("baseUrl", p.baseUrl)
                    .put("apiKey", p.apiKey)
                    .put("model", p.model)
                    .put("systemPrompt", p.systemPrompt)
                    .put("reasoningEffort", ReasoningEffort.fromId(p.reasoningEffort).id)
            )
        }
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("activePresetId", state.activePresetId)
            .put("presets", arr)
        return root
    }

    fun withUpsertedPreset(
        currentState: PresetsState,
        preset: ApiPreset,
        setActive: Boolean = true
    ): PresetsState {
        val mutable = currentState.presets.toMutableList()
        val idx = mutable.indexOfFirst { it.id == preset.id }
        if (idx >= 0) {
            mutable[idx] = preset
        } else {
            mutable.add(preset)
        }
        val nextActive = if (setActive) preset.id else currentState.activePresetId
        return PresetsState(nextActive, mutable)
    }

    fun upsertPreset(
        currentState: PresetsState,
        preset: ApiPreset,
        setActive: Boolean = true
    ): PresetsState {
        val updated = withUpsertedPreset(currentState, preset, setActive)
        savePresets(updated)
        return updated
    }

    fun withDeletedPreset(currentState: PresetsState, presetId: String): PresetsState {
        if (currentState.presets.size <= 1) {
            return currentState
        }
        val remaining = currentState.presets.filterNot { it.id == presetId }
        if (remaining.isEmpty()) return currentState
        val nextActive = if (currentState.activePresetId == presetId) {
            remaining.first().id
        } else {
            currentState.activePresetId
        }
        return PresetsState(nextActive, remaining)
    }

    fun deletePreset(currentState: PresetsState, presetId: String): PresetsState {
        val updated = withDeletedPreset(currentState, presetId)
        if (updated !== currentState) {
            savePresets(updated)
        }
        return updated
    }

    fun setActivePreset(currentState: PresetsState, presetId: String): PresetsState {
        if (currentState.presets.none { it.id == presetId }) return currentState
        val updated = currentState.copy(activePresetId = presetId)
        savePresets(updated)
        return updated
    }

    // -------------------- Chat History & Multi-Session --------------------

    internal fun loadCoverPreview(action: PendingHostAction): String =
        action.coverPreview.ifEmpty { coverPreviews.load(action.coverPreviewReference) }

    fun loadChatSessions(): ChatSessionsState {
        val obj = (chatDocument.load() as? JsonLoadResult.Loaded)?.value
            ?: return ChatSessionsState(activeSessionId = "", sessions = emptyList())

        val sessionsArr = obj.optJSONArray("sessions")
        if (sessionsArr != null) {
            val loaded = buildList {
                for (i in 0 until sessionsArr.length()) {
                    val s = sessionsArr.optJSONObject(i) ?: continue
                    val llm = parseLlmHistory(s.optJSONArray("llmHistory"))
                    val disp = parseDisplayMessages(s.optJSONArray("displayMessages"))
                    if (llm.isEmpty() && disp.isEmpty()) continue
                    val id = s.optString("id", "").ifBlank { newId() }
                    val title = s.optString("title", "").ifBlank { deriveSessionTitle(disp) }
                    val updatedAt = s.optLong("updatedAtMs", System.currentTimeMillis())
                    val hydratedDisp = disp.map { m ->
                        if (m.timestampMs > 0L) m else m.copy(timestampMs = updatedAt)
                    }
                    add(ChatSession(id, title, updatedAt, llm, hydratedDisp))
                }
            }.sortedByDescending { it.updatedAtMs }.take(MAX_SESSIONS)

            if (loaded.isEmpty()) {
                return ChatSessionsState(activeSessionId = "", sessions = emptyList())
            }
            val requestedActive = obj.optString("activeSessionId", "")
            val activeId = if (loaded.any { it.id == requestedActive }) requestedActive else loaded.first().id
            return ChatSessionsState(activeSessionId = activeId, sessions = loaded)
        }

        // 向后兼容 v1 单会话 chat_history.json，自动平滑升级为首个历史会话
        val legacyLlm = parseLlmHistory(obj.optJSONArray("llmHistory"))
        val legacyDisp = parseDisplayMessages(obj.optJSONArray("displayMessages"))
        if (legacyLlm.isEmpty() && legacyDisp.isEmpty()) {
            return ChatSessionsState(activeSessionId = "", sessions = emptyList())
        }
        val migratedId = newId()
        val migrated = ChatSession(
            id = migratedId,
            title = deriveSessionTitle(legacyDisp),
            updatedAtMs = System.currentTimeMillis(),
            llmHistory = legacyLlm,
            displayMessages = legacyDisp
        )
        return ChatSessionsState(activeSessionId = migratedId, sessions = listOf(migrated))
    }

    fun saveChatSessions(state: ChatSessionsState) {
        val trimmedSessions = state.sessions
            .filter { it.llmHistory.isNotEmpty() || it.displayMessages.isNotEmpty() }
            .sortedByDescending { it.updatedAtMs }
            .take(MAX_SESSIONS)
        if (trimmedSessions.isEmpty()) {
            clearChatState()
            return
        }
        val activeId = if (trimmedSessions.any { it.id == state.activeSessionId }) {
            state.activeSessionId
        } else {
            trimmedSessions.first().id
        }

        val sessionsArr = JSONArray()
        val previewReferences = mutableMapOf<String, String>()
        for (session in trimmedSessions) {
            sessionsArr.put(
                JSONObject()
                    .put("id", session.id)
                    .put("title", session.title.ifBlank { deriveSessionTitle(session.displayMessages) })
                    .put("updatedAtMs", session.updatedAtMs)
                    .put("llmHistory", serializeLlmHistory(session.llmHistory.takeLast(MAX_LLM_HISTORY)))
                    .put("displayMessages", serializeDisplayMessages(session.displayMessages.takeLast(MAX_DISPLAY_HISTORY), previewReferences))
            )
        }

        val root = JSONObject()
            .put("schemaVersion", CHAT_SCHEMA_VERSION)
            .put("activeSessionId", activeId)
            .put("sessions", sessionsArr)
        chatDocument.write(root)
    }

    fun loadChatState(): PersistedChatState {
        val active = loadChatSessions().activeSession()
            ?: return PersistedChatState(emptyList(), emptyList())
        return PersistedChatState(active.llmHistory, active.displayMessages)
    }

    fun saveChatState(
        llmHistory: List<JSONObject>,
        displayMessages: List<ChatDisplayMessage>
    ) {
        val current = loadChatSessions()
        val targetId = current.activeSessionId.ifBlank { newId() }
        val existing = current.sessions.firstOrNull { it.id == targetId }
        val updatedSession = ChatSession(
            id = targetId,
            title = existing?.title?.takeIf { it.isNotBlank() && it != DEFAULT_SESSION_TITLE }
                ?: deriveSessionTitle(displayMessages),
            updatedAtMs = System.currentTimeMillis(),
            llmHistory = llmHistory.takeLast(MAX_LLM_HISTORY),
            displayMessages = displayMessages.takeLast(MAX_DISPLAY_HISTORY)
        )
        val merged = buildList {
            add(updatedSession)
            current.sessions.filterNot { it.id == targetId }.forEach(::add)
        }
        saveChatSessions(ChatSessionsState(activeSessionId = targetId, sessions = merged))
    }

    fun clearChatState() {
        chatDocument.write(JSONObject()
            .put("schemaVersion", CHAT_SCHEMA_VERSION)
            .put("activeSessionId", "")
            .put("sessions", JSONArray()))
    }

    private fun parseLlmHistory(llmArr: JSONArray?): List<JSONObject> = buildList {
        if (llmArr == null) return@buildList
        for (i in 0 until llmArr.length()) {
            val m = llmArr.optJSONObject(i) ?: continue
            val role = m.optString("role", "")
            val content = m.optString("content", "")
            if (role.isNotBlank() && content.isNotBlank()) {
                add(JSONObject().put("role", role).put("content", content))
            }
        }
    }

    private fun parseDisplayMessages(dispArr: JSONArray?): List<ChatDisplayMessage> = buildList {
        if (dispArr == null) return@buildList
        for (i in 0 until dispArr.length()) {
            val m = dispArr.optJSONObject(i) ?: continue
            val sender = m.optString("sender", "")
            val content = m.optString("content", "")
            val role = m.optString("role", "system")
            val reasoning = m.optString("reasoning", "")
            val timestampMs = m.optLong("timestampMs", 0L)
            val reasoningDurationMs = m.optLong("reasoningDurationMs", 0L)
            val cardObj = m.optJSONObject("playlistCard")
            val playlistCard = cardObj?.let { parsePlaylistCard(it) }
            val pending = parsePendingActions(m.optJSONArray("pendingActions"))
            val activities = buildList {
                val array = m.optJSONArray("activities") ?: return@buildList
                for (j in 0 until array.length()) {
                    val item = array.optJSONObject(j) ?: continue
                    val text = item.optString("text")
                    if (text.isBlank()) continue
                    val status = ActivityStatus.entries.firstOrNull { it.name == item.optString("status") } ?: ActivityStatus.UNKNOWN
                    add(ConversationActivity(text, item.optString("id"), item.optString("toolName"),
                        if (status == ActivityStatus.RUNNING) ActivityStatus.UNKNOWN else status))
                }
            }
            if (sender.isNotBlank() && (content.isNotBlank() || reasoning.isNotBlank() || playlistCard != null || pending.isNotEmpty() || activities.isNotEmpty())) {
                add(ChatDisplayMessage(sender, content, role, playlistCard, reasoning, timestampMs, reasoningDurationMs, pending, activities))
            }
        }
    }

    private fun serializeLlmHistory(llmHistory: List<JSONObject>): JSONArray = JSONArray().apply {
        for (m in llmHistory) {
            put(
                JSONObject()
                    .put("role", m.optString("role", "user"))
                    .put("content", m.optString("content", ""))
            )
        }
    }

    private fun serializeDisplayMessages(displayMessages: List<ChatDisplayMessage>, previewReferences: MutableMap<String, String>): JSONArray = JSONArray().apply {
        for (m in displayMessages) {
            val item = JSONObject()
                .put("sender", m.sender)
                .put("content", m.content)
                .put("role", m.role)
            if (m.reasoning.isNotBlank()) {
                item.put("reasoning", m.reasoning)
            }
            if (m.timestampMs > 0L) {
                item.put("timestampMs", m.timestampMs)
            }
            if (m.reasoningDurationMs > 0L) {
                item.put("reasoningDurationMs", m.reasoningDurationMs)
            }
            m.playlistCard?.let { card ->
                item.put("playlistCard", serializePlaylistCard(card))
            }
            if (m.activities.isNotEmpty()) {
                item.put("activities", JSONArray().apply {
                    m.activities.forEach { activity -> put(JSONObject()
                        .put("text", activity.text).put("id", activity.id)
                        .put("toolName", activity.toolName).put("status", activity.status.name)) }
                })
            }
            if (m.pendingActions.isNotEmpty()) {
                item.put("pendingActions", JSONArray().apply {
                    m.pendingActions.forEach { action -> put(JSONObject()
                        .put("id", action.id).put("toolName", action.toolName).put("title", action.title)
                        .put("summary", action.summary).put("status", action.status.name)
                        .put("resultMessage", action.resultMessage)
                        .put("reviewDetails", action.reviewDetails)
                        .put("coverPreviewRef", if (action.coverPreview.isEmpty()) action.coverPreviewReference
                            else previewReferences.getOrPut(action.coverPreview) { coverPreviews.save(action.coverPreview) })
                        .put("metadataPreview", metadataPreviewJson(action.metadataPreview))
                        .put("metadataResult", action.metadataResult?.let(::metadataResultJson))) }
                })
            }
            put(item)
        }
    }

    // -------------------- IO Helpers --------------------

    private fun parsePendingActions(array: JSONArray?): List<PendingHostAction> = buildList {
        if (array == null) return@buildList
        for (index in 0 until array.length()) {
            val obj = array.optJSONObject(index) ?: continue
            val stored = runCatching { PendingHostActionStatus.valueOf(obj.optString("status")) }.getOrNull()
            val status = when (stored) {
                PendingHostActionStatus.PENDING, null -> PendingHostActionStatus.EXPIRED
                PendingHostActionStatus.EXECUTING -> PendingHostActionStatus.UNKNOWN
                else -> stored
            }
            val message = when (stored) {
                PendingHostActionStatus.PENDING, null -> "操作预览来自上次运行，请重新生成并确认。"
                PendingHostActionStatus.EXECUTING -> "上次运行期间已开始执行，请先核实播放器状态，勿直接重试。"
                else -> obj.optString("resultMessage", "")
            }
            add(PendingHostAction(obj.optString("id", newId()), obj.optString("toolName", ""),
                obj.optString("title", "历史操作"), obj.optString("summary", ""), "", status, message,
                parseMetadataPreview(obj.optJSONArray("metadataPreview")), parseMetadataResult(obj.optJSONObject("metadataResult")),
                obj.optString("reviewDetails"), if (obj.has("coverPreviewRef")) "" else obj.optString("coverPreview"), obj.optString("coverPreviewRef")))
        }
    }

    private fun serializePlaylistCard(card: PersistedPlaylistCard): JSONObject {
        val tracksArr = JSONArray()
        for (t in card.tracks) {
            tracksArr.put(
                JSONObject()
                    .put("id", t.id)
                    .put("title", t.title)
                    .put("artist", t.artist)
                    .put("album", t.album)
                    .put("albumArtist", t.albumArtist)
                    .put("path", t.path)
                    .put("isFavorite", t.isFavorite)
            )
        }
        return JSONObject()
            .put("title", card.title)
            .put("description", card.description)
            .put("tracks", tracksArr)
    }

    private fun parsePlaylistCard(obj: JSONObject): PersistedPlaylistCard? {
        val title = obj.optString("title", "").ifBlank { "Aura 推荐歌单" }
        val description = obj.optString("description", "")
        val arr = obj.optJSONArray("tracks") ?: return null
        val tracks = buildList {
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val path = t.optString("path", "")
                if (path.isBlank()) continue
                add(
                    SavedPlaylistTrack(
                        id = t.optString("id", ""),
                        title = t.optString("title", ""),
                        artist = t.optString("artist", ""),
                        album = t.optString("album", ""),
                        albumArtist = t.optString("albumArtist", ""),
                        path = path,
                        isFavorite = t.optBoolean("isFavorite", false)
                    )
                )
            }
        }
        if (tracks.isEmpty()) return null
        return PersistedPlaylistCard(title, description, tracks)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val CHAT_SCHEMA_VERSION = 3
        const val DEFAULT_SESSION_TITLE = "新对话"
        private const val MAX_SESSIONS = 30
        private const val MAX_LLM_HISTORY = 20
        private const val MAX_DISPLAY_HISTORY = 80

        fun newId(): String = UUID.randomUUID().toString()

        fun deriveSessionTitle(displayMessages: List<ChatDisplayMessage>): String {
            val firstUser = displayMessages
                .firstOrNull { it.role == "user" && it.content.isNotBlank() }
                ?.content
                ?.replace('\n', ' ')
                ?.replace(Regex("\\s+"), " ")
                ?.trim()
                .orEmpty()
            if (firstUser.isEmpty()) return DEFAULT_SESSION_TITLE
            return if (firstUser.length <= 22) firstUser else firstUser.take(21) + "…"
        }

        fun defaultDataDir(): Path {
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: "."
            return Paths.get(home, ".spw-ai-assistant")
        }

        internal fun readJsonObject(path: Path): JSONObject? {
            return VersionedJsonDocument.readObject(path)
        }

        internal fun writeJsonAtomic(target: Path, content: String) {
            VersionedJsonDocument.writeAtomic(target, content)
        }
    }
}
