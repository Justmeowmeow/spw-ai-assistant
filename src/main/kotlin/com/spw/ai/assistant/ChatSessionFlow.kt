package com.spw.ai.assistant

import org.json.JSONObject

internal data class SessionRenameOutcome(
    val state: ChatSessionsState,
    val title: String
)

internal data class SessionSwitchOutcome(
    val state: ChatSessionsState,
    val target: ChatSession
)

internal data class SessionDeleteOutcome(
    val state: ChatSessionsState,
    val deletedActive: Boolean,
    val fallback: ChatSession?
)

/**
 * 纯会话状态流转与消息/卡片投影协作者：
 * 不持有 Compose Snapshot、执行器或锁，所有并发边界和持久化 FIFO 仍归属 [EmbeddedUiController]。
 */
internal object ChatSessionFlow {
    fun rename(state: ChatSessionsState, sessionId: String, newRawTitle: String): SessionRenameOutcome? {
        val cleanTitle = newRawTitle.replace('\n', ' ').trim().take(40)
        if (cleanTitle.isEmpty()) return null
        if (state.sessions.none { it.id == sessionId }) return null
        val updatedSessions = state.sessions.map { session ->
            if (session.id == sessionId) session.copy(title = cleanTitle) else session
        }
        return SessionRenameOutcome(state.copy(sessions = updatedSessions), cleanTitle)
    }

    fun startNew(state: ChatSessionsState, hasRealUserTurn: Boolean): ChatSessionsState {
        val nextId = if (hasRealUserTurn) {
            LocalDataStore.newId()
        } else {
            state.activeSessionId.ifBlank { LocalDataStore.newId() }
        }
        return state.copy(activeSessionId = nextId)
    }

    fun switchTo(
        state: ChatSessionsState,
        sessionId: String,
        hasRealUserTurn: Boolean
    ): SessionSwitchOutcome? {
        val target = state.sessions.firstOrNull { it.id == sessionId } ?: return null
        if (sessionId == state.activeSessionId && hasRealUserTurn) return null
        return SessionSwitchOutcome(state.copy(activeSessionId = target.id), target)
    }

    fun delete(state: ChatSessionsState, sessionId: String): SessionDeleteOutcome {
        val remaining = state.sessions.filterNot { it.id == sessionId }
        val deletingActive = state.activeSessionId == sessionId
        return if (deletingActive) {
            val fallback = remaining.firstOrNull()
            val nextId = fallback?.id ?: LocalDataStore.newId()
            SessionDeleteOutcome(
                state = ChatSessionsState(activeSessionId = nextId, sessions = remaining),
                deletedActive = true,
                fallback = fallback
            )
        } else {
            SessionDeleteOutcome(
                state = state.copy(sessions = remaining),
                deletedActive = false,
                fallback = null
            )
        }
    }

    fun clearActive(state: ChatSessionsState): ChatSessionsState {
        val remaining = state.sessions.filterNot { it.id == state.activeSessionId }
        return ChatSessionsState(activeSessionId = LocalDataStore.newId(), sessions = remaining)
    }

    fun upsertActive(
        state: ChatSessionsState,
        llmSnapshot: List<JSONObject>,
        displaySnapshot: List<ChatDisplayMessage>,
        nowMs: Long = System.currentTimeMillis()
    ): ChatSessionsState {
        val targetId = state.activeSessionId.ifBlank { LocalDataStore.newId() }
        val existing = state.sessions.firstOrNull { it.id == targetId }
        val title = existing?.title?.takeIf { it.isNotBlank() && it != LocalDataStore.DEFAULT_SESSION_TITLE }
            ?: LocalDataStore.deriveSessionTitle(displaySnapshot)
        val updatedSession = ChatSession(
            id = targetId,
            title = title,
            updatedAtMs = nowMs,
            llmHistory = llmSnapshot,
            displayMessages = displaySnapshot
        )
        val merged = buildList {
            add(updatedSession)
            state.sessions.filterNot { it.id == targetId }.forEach(::add)
        }
        return ChatSessionsState(activeSessionId = targetId, sessions = merged)
    }

    fun replaceAction(
        state: ChatSessionsState,
        sessionId: String,
        actionId: String,
        replacement: PendingHostAction
    ): ChatSessionsState = state.copy(
        sessions = state.sessions.map { session ->
            if (session.id != sessionId) {
                session
            } else {
                session.copy(
                    displayMessages = session.displayMessages.map { msg ->
                        msg.copy(pendingActions = msg.pendingActions.map { if (it.id == actionId) replacement else it })
                    }
                )
            }
        }
    )

    fun projectAction(state: ChatSessionsState, action: PendingHostAction): ChatSessionsState = state.copy(
        sessions = state.sessions.map { session ->
            session.copy(
                displayMessages = session.displayMessages.map { message ->
                    if (message.pendingActions.none { it.id == action.id }) {
                        message
                    } else {
                        message.copy(pendingActions = message.pendingActions.map { if (it.id == action.id) action else it })
                    }
                }
            )
        }
    )

    fun hasActionInSessions(state: ChatSessionsState, actionId: String): Boolean =
        state.sessions.any { session ->
            session.displayMessages.any { it.pendingActions.any { pending -> pending.id == actionId } }
        }

    fun appendMessageToStoredSession(
        state: ChatSessionsState,
        sessionId: String,
        message: ChatDisplayMessage,
        nowMs: Long = System.currentTimeMillis()
    ): ChatSessionsState? {
        val original = state.sessions.firstOrNull { it.id == sessionId } ?: return null
        val updated = original.copy(
            updatedAtMs = nowMs,
            displayMessages = original.displayMessages + message
        )
        return state.copy(sessions = state.sessions.map { if (it.id == sessionId) updated else it })
    }

    fun snapshotDisplayMessages(messages: List<UiChatMessage>): List<ChatDisplayMessage> =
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

    fun restoreUiMessages(
        displayMessages: List<ChatDisplayMessage>,
        nextId: () -> Long,
        resolveAction: (PendingHostAction) -> PendingHostAction
    ): List<UiChatMessage> {
        if (displayMessages.isEmpty()) return listOf(createWelcomeMessage(nextId()))
        return displayMessages.map { m ->
            UiChatMessage(
                id = nextId(),
                sender = m.sender,
                content = m.content,
                role = m.role,
                playlistCard = m.playlistCard,
                reasoning = m.reasoning,
                timestampMs = m.timestampMs,
                reasoningDurationMs = m.reasoningDurationMs,
                activities = m.activities,
                pendingActions = m.pendingActions.map(resolveAction)
            )
        }
    }

    fun createWelcomeMessage(id: Long): UiChatMessage = UiChatMessage(
        id = id,
        sender = "Aura",
        content = "你好！我是 Aura，已内嵌在 Salt Player 中，可直接读取你的本地曲库与当前播放歌曲。\n" +
            "你可以问我：\n" +
            "• 分析一下我的听歌品味\n" +
            "• 聊聊我现在正在听的这首歌\n" +
            "• 挑 15 首适合雨天 / 深夜 / 运动的歌（推荐完成后可直接一键加入播放队列并切换为列表循环播放）\n\n" +
            "点击入口可随时切换，点击左侧任意其他菜单将自动回到对应页面。",
        role = "assistant"
    )

    fun buildPlaylistCard(proposal: PlaylistProposal): PersistedPlaylistCard? {
        if (proposal.tracks.isEmpty()) return null
        val title = proposal.title.trim().ifEmpty { "Aura 推荐歌单" }
        val savedTracks = proposal.tracks.map { SavedPlaylistTrack.fromMediaItem(it.item) }
        return PersistedPlaylistCard(
            title = title,
            description = proposal.description,
            tracks = savedTracks
        )
    }
}
