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
    val systemPrompt: String = ""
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
    val playlistCard: PersistedPlaylistCard? = null
)

data class PersistedChatState(
    val llmHistory: List<JSONObject>,
    val displayMessages: List<ChatDisplayMessage>
)

class LocalDataStore(
    private val baseDir: Path = defaultDataDir()
) {
    private val presetsFile: Path get() = baseDir.resolve("presets.json")
    private val chatHistoryFile: Path get() = baseDir.resolve("chat_history.json")

    // -------------------- API Presets --------------------

    fun loadPresets(fallbackSettings: AiSettings): PresetsState =
        loadPresets { fallbackSettings }

    fun loadPresets(seedProvider: () -> AiSettings): PresetsState {
        val obj = readJsonObject(presetsFile)
        if (obj != null) {
            val arr = obj.optJSONArray("presets")
            val list = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val item = arr.optJSONObject(i) ?: continue
                        val id = item.optString("id", "").ifBlank { newId() }
                        val name = item.optString("name", "").ifBlank { "未命名预设" }
                        val baseUrl = item.optString("baseUrl", PluginConfig.DEFAULT_BASE_URL)
                            .ifBlank { PluginConfig.DEFAULT_BASE_URL }
                        val rawProvider = item.optString("providerId", "")
                        val provider = ApiProvider.fromId(rawProvider) ?: ApiProvider.inferFromBaseUrl(baseUrl)
                        val apiKey = item.optString("apiKey", "")
                        val model = item.optString("model", provider.defaultModel)
                            .ifBlank { provider.defaultModel }
                        val systemPrompt = item.optString("systemPrompt", "")
                        add(ApiPreset(id, name, provider.id, baseUrl, apiKey, model, systemPrompt))
                    }
                }
            }
            if (list.isNotEmpty()) {
                val activeId = obj.optString("activePresetId", list.first().id)
                    .takeIf { id -> list.any { it.id == id } } ?: list.first().id
                return PresetsState(activeId, list)
            }
        }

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
        savePresets(initial)
        return initial
    }

    fun savePresets(state: PresetsState) {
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
            )
        }
        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("activePresetId", state.activePresetId)
            .put("presets", arr)
        writeJsonAtomic(presetsFile, root.toString(2))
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

    // -------------------- Chat History --------------------

    fun loadChatState(): PersistedChatState {
        val obj = readJsonObject(chatHistoryFile)
            ?: return PersistedChatState(emptyList(), emptyList())

        val llmArr = obj.optJSONArray("llmHistory")
        val llmList = buildList {
            if (llmArr != null) {
                for (i in 0 until llmArr.length()) {
                    val m = llmArr.optJSONObject(i) ?: continue
                    val role = m.optString("role", "")
                    val content = m.optString("content", "")
                    if (role.isNotBlank() && content.isNotBlank()) {
                        add(JSONObject().put("role", role).put("content", content))
                    }
                }
            }
        }

        val dispArr = obj.optJSONArray("displayMessages")
        val dispList = buildList {
            if (dispArr != null) {
                for (i in 0 until dispArr.length()) {
                    val m = dispArr.optJSONObject(i) ?: continue
                    val sender = m.optString("sender", "")
                    val content = m.optString("content", "")
                    val role = m.optString("role", "system")
                    val cardObj = m.optJSONObject("playlistCard")
                    val playlistCard = cardObj?.let { parsePlaylistCard(it) }
                    if (sender.isNotBlank() && content.isNotBlank()) {
                        add(ChatDisplayMessage(sender, content, role, playlistCard))
                    }
                }
            }
        }

        return PersistedChatState(llmList, dispList)
    }

    fun saveChatState(
        llmHistory: List<JSONObject>,
        displayMessages: List<ChatDisplayMessage>
    ) {
        val trimmedLlm = llmHistory.takeLast(MAX_LLM_HISTORY)
        val trimmedDisplay = displayMessages.takeLast(MAX_DISPLAY_HISTORY)

        val llmArr = JSONArray()
        for (m in trimmedLlm) {
            llmArr.put(
                JSONObject()
                    .put("role", m.optString("role", "user"))
                    .put("content", m.optString("content", ""))
            )
        }

        val dispArr = JSONArray()
        for (m in trimmedDisplay) {
            val item = JSONObject()
                .put("sender", m.sender)
                .put("content", m.content)
                .put("role", m.role)
            m.playlistCard?.let { card ->
                item.put("playlistCard", serializePlaylistCard(card))
            }
            dispArr.put(item)
        }

        val root = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("llmHistory", llmArr)
            .put("displayMessages", dispArr)
        writeJsonAtomic(chatHistoryFile, root.toString(2))
    }

    fun clearChatState() {
        runCatching { Files.deleteIfExists(chatHistoryFile) }
    }

    // -------------------- IO Helpers --------------------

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
        private const val MAX_LLM_HISTORY = 20
        private const val MAX_DISPLAY_HISTORY = 80

        fun newId(): String = UUID.randomUUID().toString()

        fun defaultDataDir(): Path {
            val home = System.getProperty("user.home")?.takeIf { it.isNotBlank() } ?: "."
            return Paths.get(home, ".spw-ai-assistant")
        }

        internal fun readJsonObject(path: Path): JSONObject? {
            if (!Files.exists(path)) return null
            return runCatching {
                val content = Files.readString(path, StandardCharsets.UTF_8)
                if (content.isBlank()) null else JSONObject(content)
            }.getOrNull()
        }

        internal fun writeJsonAtomic(target: Path, content: String) {
            target.parent?.let { Files.createDirectories(it) }
            val tmp = target.resolveSibling("${target.fileName}.tmp")
            Files.writeString(tmp, content, StandardCharsets.UTF_8)
            runCatching {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.onFailure {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }
}
