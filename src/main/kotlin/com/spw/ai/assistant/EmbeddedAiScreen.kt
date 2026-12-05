package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 跟随只由用户意图或新问题恢复，程序滚动、流式完成和窗口重排不改变阅读模式。 */
internal class ChatReadingState {
    val list = LazyListState()
    var followLatest by mutableStateOf(true)
    var resumeAtBottom by mutableStateOf(false)
    // 恢复时会重建 UI 消息 ID，使用持久化字段识别同一问题。
    var lastUserMessage: Pair<Long, String>? = null
    var initialized = false

    fun scrollTowardHistory() {
        resumeAtBottom = false
        followLatest = false
    }

    fun scrollTowardLatest() { resumeAtBottom = true }
}

@Composable
fun EmbeddedAiScreen(
    controller: EmbeddedUiController,
    startInsetDp: Float = 0f
) {
    val palette = rememberSpwPalette()
    val artworkLoader = remember(controller, controller.openTriggerSeq, controller.hasLibraryPermission, controller.artworkRevision) {
        if (controller.hasLibraryPermission) MusicArtworkLoader() else null
    }
    val hostNavigator = rememberHostNavigator()
    val (hostTopInset, hostTitleBarHeight) = rememberHostScreenHeaderMetrics()
    var inputText by remember { mutableStateOf("") }
    var quoteDrafts by remember(controller.activeSessionId) { mutableStateOf(emptyList<ChatQuoteDraft>()) }
    var nextQuoteId by remember { mutableStateOf(1L) }
    var inputFocused by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    var inputComposing by remember { mutableStateOf(false) }
    var modelAnchor by remember { mutableStateOf<Rect?>(null) }
    var effortAnchor by remember { mutableStateOf<Rect?>(null) }
    var slashAnchor by remember { mutableStateOf<Rect?>(null) }
    var sessionAnchor by remember { mutableStateOf<Rect?>(null) }
    var inputMenuBounds by remember { mutableStateOf<Rect?>(null) }
    var sessionMenuBounds by remember { mutableStateOf<Rect?>(null) }
    var chatViewport by remember { mutableStateOf(Rect.Zero) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showEffortPicker by remember { mutableStateOf(false) }
    var showSessionMenu by remember { mutableStateOf(false) }
    var slashManualOpen by remember { mutableStateOf(false) }
    var slashDismissedForInput by remember { mutableStateOf<String?>(null) }
    var slashSelectedIndex by remember { mutableStateOf(0) }

    val slashAutoOpen = quoteDrafts.isEmpty() && AuraSlashCommands.isSlashTrigger(inputText) &&
        slashDismissedForInput != inputText
    val showSlashPalette = slashAutoOpen || slashManualOpen
    val filteredSlashCommands = remember(inputText, slashManualOpen) {
        AuraSlashCommands.filter(inputText, forceShowAll = slashManualOpen)
    }

    LaunchedEffect(inputText) {
        slashSelectedIndex = 0
        if (slashDismissedForInput != null && slashDismissedForInput != inputText) {
            slashDismissedForInput = null
        }
        if (AuraSlashCommands.isSlashTrigger(inputText)) {
            showModelPicker = false
            showEffortPicker = false
            showSessionMenu = false
        }
    }

    LaunchedEffect(controller.showSettingsOverlay, controller.isOpen) {
        if (controller.showSettingsOverlay || !controller.isOpen) {
            showModelPicker = false
            showEffortPicker = false
            showSessionMenu = false
            slashManualOpen = false
        }
    }

    fun dismissAllPopups() {
        inputFocusRequester.requestFocus()
        showModelPicker = false
        showEffortPicker = false
        showSessionMenu = false
        slashManualOpen = false
        if (AuraSlashCommands.isSlashTrigger(inputText)) {
            slashDismissedForInput = inputText
        }
    }

    fun executeSlashCommand(cmd: AuraSlashCommand) {
        showModelPicker = false
        showEffortPicker = false
        showSessionMenu = false
        slashManualOpen = false
        slashDismissedForInput = null
        when (cmd.kind) {
            SlashCommandKind.SEND_PROMPT -> {
                inputText = ""
                val prompt = composeQuotedPrompt(cmd.promptTemplate, quoteDrafts)
                quoteDrafts = emptyList()
                controller.sendMessage(prompt)
            }

            SlashCommandKind.FILL_TEMPLATE -> {
                inputText = cmd.promptTemplate
            }

            SlashCommandKind.ACTION_NEW_SESSION -> {
                inputText = ""
                quoteDrafts = emptyList()
                controller.startNewSession()
            }
        }
    }

    val currentHostRoute = rememberCurrentHostRoute()
    var initialRouteOnOpen by remember { mutableStateOf(currentHostRoute) }
    LaunchedEffect(currentHostRoute) {
        if (currentHostRoute != null && initialRouteOnOpen != null && currentHostRoute != initialRouteOnOpen) {
            controller.close()
        } else if (initialRouteOnOpen == null && currentHostRoute != null) {
            initialRouteOnOpen = currentHostRoute
        }
    }

    val hasConversation = controller.messages.any { it.role == "user" || it.playlistCard != null || it.role == "error" }
    val visibleMessages = controller.messages.filterNot {
        it.role == "assistant" &&
            it.playlistCard == null &&
            it == controller.messages.firstOrNull() &&
            (it.content.startsWith("你好！我已内嵌") || it.content.startsWith("你好！我是 Aura"))
    }
    val hasUserMessage = visibleMessages.any { it.role == "user" }
    val lastVisibleMsgId = visibleMessages.lastOrNull()?.id
    val showThinkingRow = controller.isBusy && controller.messages.lastOrNull()?.role == "user"
    val sessionReadingStates = remember { LinkedHashMap<String, ChatReadingState>() }
    val readingState = remember(controller.activeSessionId) {
        sessionReadingStates.getOrPut(controller.activeSessionId) { ChatReadingState() }.also {
            if (sessionReadingStates.size > 64) sessionReadingStates.keys.firstOrNull { id -> id != controller.activeSessionId }?.let(sessionReadingStates::remove)
        }
    }
    val chatListState = readingState.list
    val coroutineScope = rememberCoroutineScope()
    val totalItemCount = visibleMessages.size + if (showThinkingRow) 1 else 0
    val lastUserMessage = visibleMessages.lastOrNull { it.role == "user" }?.let { it.timestampMs to it.content }

    val autoFollowBottom = readingState.followLatest
    val isAtBottom by remember(chatListState) { derivedStateOf { !chatListState.canScrollForward } }

    LaunchedEffect(readingState, isAtBottom, readingState.resumeAtBottom) {
        if (isAtBottom && readingState.resumeAtBottom) readingState.followLatest = true
    }
    LaunchedEffect(readingState, lastUserMessage) {
        val previous = readingState.lastUserMessage
        if (readingState.initialized && lastUserMessage != null && previous != lastUserMessage &&
            (previous == null || lastUserMessage.first >= previous.first)) {
            readingState.followLatest = true
        }
        readingState.lastUserMessage = lastUserMessage
        readingState.initialized = true
    }
    LaunchedEffect(readingState, autoFollowBottom) {
        if (!autoFollowBottom) return@LaunchedEffect
        snapshotFlow {
            val layout = chatListState.layoutInfo
            Triple(layout.totalItemsCount, layout.viewportEndOffset,
                layout.visibleItemsInfo.lastOrNull()?.let { it.offset + it.size })
        }.collect { (count, _, _) ->
            if (count > 0) chatListState.scrollToItem(count - 1, scrollOffset = Int.MAX_VALUE / 2)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = startInsetDp.dp)
            .background(palette.canvasBg)
            .dismissOnOutsideMenuPress(
                showModelPicker || showEffortPicker || showSessionMenu || showSlashPalette,
                { if (showSessionMenu) sessionMenuBounds else inputMenuBounds },
                { listOf(modelAnchor, effortAnchor, slashAnchor, sessionAnchor) },
                ::dismissAllPopups
            )
            .onPreviewKeyEvent { event ->
                if (!inputComposing && event.type == KeyEventType.KeyDown && event.key == Key.Escape &&
                    (showModelPicker || showEffortPicker || showSessionMenu || showSlashPalette)) {
                    dismissAllPopups()
                    if (inputText == "/") inputText = ""
                    true
                } else false
            }
    ) {
        HostInputShield()
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = hostTopInset, bottom = 96.dp, start = 20.dp, end = 20.dp)
        ) {
            // 极简页面头（复用 SPW 原生 BasicScreenDefaults 顶部安全边距与 56dp DesktopTitleBar 高度）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(hostTitleBarHeight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                BasicText(
                    text = "Aura",
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Medium
                    )
                )

                Row(
                    modifier = Modifier.weight(1f).padding(start = 16.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GhostButton("用户手册", palette) {
                        dismissAllPopups()
                        controller.openUserManual()
                    }
                    val sessionCount = controller.sessions.size
                    Box(Modifier.onGloballyPositioned { sessionAnchor = it.boundsInRoot() }) {
                        GhostButton(if (sessionCount > 0) "历史 ($sessionCount)" else "历史", palette, selected = showSessionMenu) {
                            val next = !showSessionMenu
                            dismissAllPopups()
                            showSessionMenu = next
                        }
                    }
                    GhostButton("新对话", palette) {
                        dismissAllPopups()
                        controller.startNewSession()
                    }
                    GhostButton("刷新曲库", palette) {
                        controller.preloadLibraryAsync(forceRefresh = true)
                    }
                    val gearInteraction = remember { MutableInteractionSource() }
                    val gearHovered by gearInteraction.collectIsHoveredAsState()
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (gearHovered) palette.hoverBg else palette.cardBg)
                            .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                            .hoverable(interactionSource = gearInteraction)
                            .clickable {
                                showSessionMenu = false
                                if (!openHostPluginConfigPage(hostNavigator)) {
                                    controller.openSettingsOverlay()
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        SettingsGearIcon(color = palette.textPrimary, size = 15.dp)
                    }
                }
            }

            // 共用布局与菜单坐标，正文直接使用页面背景。
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { chatViewport = it.boundsInRoot() }
            ) {
                Column(Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .fadeOnContentChange(controller.activeSessionId to hasConversation)
                    ) {
                        if (!hasConversation) {
                            WelcomeEmptyState(
                                palette = palette,
                                trackCount = controller.cachedTrackCount,
                                hasPermission = controller.hasLibraryPermission,
                                artworkLoader = artworkLoader,
                                currentTrackProvider = { withContext(Dispatchers.IO) { controller.currentTrackForDisplay() } },
                                refreshCurrentTrack = controller.isOpen && !controller.showSettingsOverlay,
                                onSelectPrompt = { prompt -> controller.sendMessage(prompt) },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            CompatLazyColumn(
                                state = chatListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    // 监听滚轮向上动作：在布局重算前第一时间关闭自动跟随，防止与流式刷新抢滚动条
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown) {
                                            when (event.key) {
                                                Key.DirectionUp, Key.PageUp, Key.MoveHome -> readingState.scrollTowardHistory()
                                                Key.DirectionDown, Key.PageDown, Key.MoveEnd -> readingState.scrollTowardLatest()
                                            }
                                        }
                                        false
                                    }
                                    .focusable()
                                    .pointerInput(readingState) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                                if (event.type == PointerEventType.Move && event.changes.any { it.pressed }) {
                                                    val dy = event.changes.sumOf { (it.position.y - it.previousPosition.y).toDouble() }
                                                    if (dy > 0) readingState.scrollTowardHistory()
                                                    if (dy < 0) readingState.scrollTowardLatest()
                                                }
                                                if (event.type == PointerEventType.Scroll) {
                                                    val deltaY = event.changes.fold(0f) { acc, change -> acc + change.scrollDelta.y }
                                                    if (deltaY < 0f) {
                                                        readingState.scrollTowardHistory()
                                                    } else if (deltaY > 0f) {
                                                        readingState.scrollTowardLatest()
                                                    }
                                                }
                                            }
                                        }
                                    },
                                contentPadding = PaddingValues(horizontal = 22.dp, vertical = 18.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                items(visibleMessages, key = { it.id }) { msg ->
                                    val isLastMsg = msg.id == lastVisibleMsgId
                                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                        Box(Modifier.widthIn(max = if (msg.role == "assistant") ChatContentMaxWidth else ChatTextMaxWidth).fillMaxWidth()) {
                                            ChatBubble(
                                                msg = msg,
                                                palette = palette,
                                                artworkLoader = artworkLoader,
                                                isStreaming = controller.isBusy && isLastMsg && msg.role == "assistant",
                                                canRegenerate = !controller.isBusy && isLastMsg && hasUserMessage,
                                                canEdit = !controller.isBusy && msg.role == "user",
                                                canDelete = !controller.isBusy,
                                                onRegenerate = { controller.regenerateLastReply() },
                                                onEditAndResend = { newText -> controller.editAndResendMessage(msg.id, newText) },
                                                onDelete = { controller.deleteMessage(msg.id) },
                                                onQuote = { selected, comment ->
                                                    quoteDrafts = quoteDrafts + ChatQuoteDraft(nextQuoteId++, msg.id,
                                                        if (msg.role == "assistant") "Aura" else msg.sender, selected, comment)
                                                    dismissAllPopups()
                                                },
                                                quoteNumbers = quoteDrafts.mapIndexedNotNull { index, quote ->
                                                    (index + 1).takeIf { quote.messageId == msg.id }
                                                },
                                                onPlayPlaylist = { card, idx -> controller.playPlaylistCard(card, idx) },
                                                onAppendPlaylist = { card -> controller.appendPlaylistCardToQueue(card) },
                                                onSaveNativePlaylist = { card -> controller.savePlaylistCardToSpw(card) },
                                                onPlayTrackNext = { track -> controller.playTrackNext(track) },
                                                onRemoveTrack = { msgId, idx -> controller.removeTrackFromPlaylistCard(msgId, idx) },
                                                onConfirmPendingAction = { msgId, actId -> controller.confirmPendingAction(msgId, actId) },
                                                onCancelPendingAction = { msgId, actId -> controller.cancelPendingAction(msgId, actId) },
                                                onReviseMetadataAction = controller::reviseMetadataAction
                                            )
                                        }
                                    }
                                }

                                if (showThinkingRow) {
                                    item(key = "thinking-indicator") {
                                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                            Box(Modifier.widthIn(max = ChatTextMaxWidth).fillMaxWidth()) {
                                                ThinkingIndicatorRow(statusText = controller.statusText, palette = palette)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        val showScrollToBottom = hasConversation &&
                            !isAtBottom &&
                            !showSessionMenu &&
                            !showSlashPalette &&
                            !showModelPicker &&
                            !showEffortPicker
                        androidx.compose.animation.AnimatedVisibility(
                            visibleState = auraVisibilityState(showScrollToBottom),
                            enter = fadeIn(auraTween(140)),
                            exit = fadeOut(auraTween(110)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 12.dp)
                        ) {
                            val btnInteraction = remember { MutableInteractionSource() }
                            val btnHovered by btnInteraction.collectIsHoveredAsState()
                            val iconTint = when {
                                btnHovered -> palette.accent
                                controller.isBusy -> palette.accentText
                                else -> palette.textPrimary
                            }
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(if (btnHovered) palette.hoverBg else palette.popupBg)
                                    .border(
                                        1.dp,
                                        if (btnHovered || controller.isBusy) palette.accentBorder else palette.border,
                                        CircleShape
                                    )
                                    .hoverable(interactionSource = btnInteraction)
                                    .clickable {
                                        readingState.followLatest = true
                                        if (totalItemCount > 0) {
                                            coroutineScope.launch {
                                                chatListState.scrollToItem(
                                                    totalItemCount - 1,
                                                    scrollOffset = Int.MAX_VALUE / 2
                                                )
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                ScrollToBottomIcon(color = iconTint, size = 16.dp)
                            }
                        }

                    }

                    ChatInputArea(
                        controller = controller,
                        palette = palette,
                        inputText = inputText,
                        inputFocused = inputFocused,
                        modelPickerExpanded = showModelPicker,
                        effortPickerExpanded = showEffortPicker,
                        slashPaletteVisible = showSlashPalette,
                        slashCommands = filteredSlashCommands,
                        slashSelectedIndex = slashSelectedIndex,
                        onToggleModelPicker = {
                            val next = !showModelPicker
                            dismissAllPopups()
                            showModelPicker = next
                        },
                        onToggleEffortPicker = {
                            val next = !showEffortPicker
                            dismissAllPopups()
                            showEffortPicker = next
                        },
                        onToggleSlashPalette = {
                            val next = !showSlashPalette
                            dismissAllPopups()
                            slashManualOpen = next
                            slashSelectedIndex = 0
                        },
                        onDismissAllPopups = { dismissAllPopups() },
                        onSlashMoveSelection = { slashSelectedIndex = it },
                        onExecuteSlashCommand = { cmd -> executeSlashCommand(cmd) },
                        onInputChange = {
                            inputText = it
                            if (!AuraSlashCommands.isSlashTrigger(it)) {
                                slashManualOpen = false
                            }
                        },
                        onFocusChange = { inputFocused = it },
                        inputFocusRequester = inputFocusRequester,
                        onCompositionChange = { inputComposing = it },
                        onModelBounds = { modelAnchor = it },
                        onEffortBounds = { effortAnchor = it },
                        onSlashBounds = { slashAnchor = it },
                        quotes = quoteDrafts,
                        onRemoveQuote = { id -> quoteDrafts = quoteDrafts.filterNot { it.id == id } },
                        onQuoteCommentChange = { id, comment ->
                            quoteDrafts = quoteDrafts.map { if (it.id == id) it.copy(comment = comment) else it }
                        },
                        onQuotesSubmitted = { quoteDrafts = emptyList() }
                    )
                }

                androidx.compose.animation.AnimatedVisibility(
                    visibleState = auraVisibilityState(showSessionMenu),
                    enter = fadeIn(auraTween(120)),
                    exit = fadeOut(auraTween(90)),
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 12.dp)
                        .onGloballyPositioned { sessionMenuBounds = it.boundsInRoot() }
                ) {
                    SessionHistoryMenu(
                        sessions = controller.sessions,
                        activeSessionId = controller.activeSessionId,
                        palette = palette,
                        onSelect = { controller.switchSession(it); dismissAllPopups() },
                        onRename = { id, title -> controller.renameSession(id, title) },
                        onDelete = { controller.deleteSession(it) },
                        onNewSession = { controller.startNewSession(); dismissAllPopups() }
                    )
                }

                // 一个弹层承载三种输入菜单，切换时不保留拦截点击的退场菜单。
                androidx.compose.animation.AnimatedVisibility(
                    visibleState = auraVisibilityState(showModelPicker || showEffortPicker || showSlashPalette),
                    enter = fadeIn(auraTween(120)),
                    exit = fadeOut(auraTween(90)),
                    modifier = Modifier.fillMaxSize()
                ) {
                    val anchor = when {
                        showModelPicker -> modelAnchor
                        showEffortPicker -> effortAnchor
                        else -> slashAnchor
                    }
                    AnchoredOverlay(anchor, chatViewport, onBounds = { inputMenuBounds = it }) {
                        when {
                            showModelPicker -> ModelPickerMenu(
                                presets = controller.configuredPresets(),
                                activePresetId = controller.activePreset().id,
                                palette = palette,
                                onSelect = { controller.selectPreset(it.id); dismissAllPopups() },
                                onManageModels = { dismissAllPopups(); controller.openSettingsOverlay() }
                            )
                            showEffortPicker -> ReasoningEffortMenu(
                                activeEffort = controller.activeReasoningEffort(),
                                palette = palette,
                                onSelect = { controller.setReasoningEffort(it); dismissAllPopups() }
                            )
                            showSlashPalette -> SlashCommandPalette(
                                commands = filteredSlashCommands,
                                selectedIndex = slashSelectedIndex,
                                palette = palette,
                                onHoverIndex = { slashSelectedIndex = it },
                                onExecute = ::executeSlashCommand
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visibleState = auraVisibilityState(controller.showSettingsOverlay),
            enter = fadeIn(auraTween(160)),
            exit = fadeOut(auraTween(130))
        ) {
            EmbeddedSettingsModal(
                controller = controller,
                palette = palette,
                onDismiss = { controller.closeSettingsOverlay() }
            )
        }
    }
}

/**
 * 兼容 SPW 1.19.3.0 的 LazyColumn 桥接：
 * Compose 1.12 的 `LazyColumn` 新增了 `LazyLayoutCacheWindow` 参数，而 SPW 1.19.3.0 运行时提供的是无该参数的 12 参重载。
 * 通过直接调用宿主 `LazyDslKt.LazyColumn` 12 参重载确保 0 ABI 缺失。
 */
@OptIn(InternalComposeApi::class)
@Composable
internal fun CompatLazyColumn(
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp),
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: LazyListScope.() -> Unit
) {
    val method = remember {
        Class.forName(SpwHostSymbols.LAZY_DSL_CLASS).getMethod(
            "LazyColumn",
            Modifier::class.java,
            LazyListState::class.java,
            PaddingValues::class.java,
            Boolean::class.javaPrimitiveType,
            Arrangement.Vertical::class.java,
            Alignment.Horizontal::class.java,
            FlingBehavior::class.java,
            Boolean::class.javaPrimitiveType,
            Function1::class.java,
            Composer::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        )
    }
    // defaultMask = 64（第 6 位：仅 flingBehavior 使用 Compose 默认值）
    method.invoke(
        null,
        modifier,
        state,
        contentPadding,
        false,
        verticalArrangement,
        Alignment.Start,
        null,
        true,
        content,
        currentComposer,
        0,
        64
    )
}
