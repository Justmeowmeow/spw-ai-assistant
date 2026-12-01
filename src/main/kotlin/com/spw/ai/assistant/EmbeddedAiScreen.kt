package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.hoverable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.InternalComposeApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun EmbeddedAiScreen(
    controller: EmbeddedUiController,
    startInsetDp: Float = 0f
) {
    val palette = rememberSpwPalette()
    val hostNavigator = rememberHostNavigator()
    val (hostTopInset, hostTitleBarHeight) = rememberHostScreenHeaderMetrics()
    var inputText by remember { mutableStateOf("") }
    var inputFocused by remember { mutableStateOf(false) }
    var showModelPicker by remember { mutableStateOf(false) }
    var showEffortPicker by remember { mutableStateOf(false) }
    var showSessionMenu by remember { mutableStateOf(false) }
    var slashManualOpen by remember { mutableStateOf(false) }
    var slashDismissedForInput by remember { mutableStateOf<String?>(null) }
    var slashSelectedIndex by remember { mutableStateOf(0) }

    val slashAutoOpen = AuraSlashCommands.isSlashTrigger(inputText) &&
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
                controller.sendMessage(cmd.promptTemplate)
            }

            SlashCommandKind.FILL_TEMPLATE -> {
                inputText = cmd.promptTemplate
            }

            SlashCommandKind.ACTION_NEW_SESSION -> {
                inputText = ""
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
    val chatListState = rememberLazyListState()
    val lastContentLen = visibleMessages.lastOrNull()?.content?.length ?: 0
    val lastReasoningLen = visibleMessages.lastOrNull()?.reasoning?.length ?: 0
    val lastStreamLen = lastContentLen + lastReasoningLen
    val totalItemCount = visibleMessages.size + if (showThinkingRow) 1 else 0
    LaunchedEffect(totalItemCount, lastStreamLen, controller.isBusy) {
        if (hasConversation && totalItemCount > 0) {
            val targetIdx = totalItemCount - 1
            if (controller.isBusy) {
                // 流式输出期间使用即时 scrollToItem，避免高频重启滚动动画造成抖动
                chatListState.scrollToItem(targetIdx, scrollOffset = Int.MAX_VALUE / 2)
            } else {
                chatListState.animateScrollToItem(targetIdx)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = startInsetDp.dp)
            .background(palette.canvasBg)
            // 拦截所有未被子组件消费的点击/拖动/滚轮事件，防止穿透到底层 SPW 歌曲列表
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
    ) {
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val sessionCount = controller.sessions.size
                    GhostButton(if (sessionCount > 0) "历史 ($sessionCount)" else "历史", palette) {
                        val next = !showSessionMenu
                        dismissAllPopups()
                        showSessionMenu = next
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

            // 单栏通透主卡片
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.cardBg)
                    .border(1.dp, palette.border, RoundedCornerShape(14.dp))
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    if (!hasConversation) {
                        WelcomeEmptyState(
                            palette = palette,
                            trackCount = controller.cachedTrackCount,
                            hasPermission = controller.hasLibraryPermission,
                            onSelectPrompt = { prompt -> controller.sendMessage(prompt) },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        CompatLazyColumn(
                            state = chatListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 22.dp, vertical = 18.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(visibleMessages, key = { it.id }) { msg ->
                                val isLastMsg = msg.id == lastVisibleMsgId
                                ChatBubble(
                                    msg = msg,
                                    palette = palette,
                                    isStreaming = controller.isBusy && isLastMsg && msg.role == "assistant",
                                    canRegenerate = !controller.isBusy && isLastMsg && hasUserMessage,
                                    canEdit = !controller.isBusy && msg.role == "user",
                                    canDelete = !controller.isBusy,
                                    onRegenerate = { controller.regenerateLastReply() },
                                    onEditAndResend = { newText -> controller.editAndResendMessage(msg.id, newText) },
                                    onDelete = { controller.deleteMessage(msg.id) },
                                    onPlayPlaylist = { card, idx -> controller.playPlaylistCard(card, idx) },
                                    onAppendPlaylist = { card -> controller.appendPlaylistCardToQueue(card) },
                                    onSaveNativePlaylist = { card -> controller.savePlaylistCardToSpw(card) },
                                    onPlayTrackNext = { track -> controller.playTrackNext(track) },
                                    onRemoveTrack = { msgId, idx -> controller.removeTrackFromPlaylistCard(msgId, idx) }
                                )
                            }

                            if (showThinkingRow) {
                                item(key = "thinking-indicator") {
                                    ThinkingIndicatorRow(statusText = controller.statusText, palette = palette)
                                }
                            }
                        }
                    }

                    if (showModelPicker || showEffortPicker || showSessionMenu || showSlashPalette) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { dismissAllPopups() }
                                )
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showSessionMenu,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(90)),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 12.dp)
                    ) {
                        SessionHistoryMenu(
                            sessions = controller.sessions,
                            activeSessionId = controller.activeSessionId,
                            palette = palette,
                            onSelect = { sessionId ->
                                controller.switchSession(sessionId)
                                showSessionMenu = false
                            },
                            onRename = { sessionId, newTitle ->
                                controller.renameSession(sessionId, newTitle)
                            },
                            onDelete = { sessionId ->
                                controller.deleteSession(sessionId)
                            },
                            onNewSession = {
                                controller.startNewSession()
                                showSessionMenu = false
                            }
                        )
                    }

                    val configuredPresets = controller.configuredPresets()
                    val activePreset = controller.activePreset()
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showModelPicker && configuredPresets.isNotEmpty(),
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(90)),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, bottom = 6.dp)
                    ) {
                        ModelPickerMenu(
                            presets = configuredPresets,
                            activePresetId = activePreset.id,
                            palette = palette,
                            onSelect = { preset ->
                                controller.selectPreset(preset.id)
                                showModelPicker = false
                            },
                            onManageModels = {
                                showModelPicker = false
                                controller.openSettingsOverlay()
                            }
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showEffortPicker,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(90)),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 88.dp, bottom = 6.dp)
                    ) {
                        ReasoningEffortMenu(
                            activeEffort = controller.activeReasoningEffort(),
                            palette = palette,
                            onSelect = { effort ->
                                controller.setReasoningEffort(effort)
                                showEffortPicker = false
                            }
                        )
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = showSlashPalette,
                        enter = fadeIn(tween(110)),
                        exit = fadeOut(tween(80)),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, bottom = 6.dp)
                    ) {
                        SlashCommandPalette(
                            commands = filteredSlashCommands,
                            selectedIndex = slashSelectedIndex,
                            palette = palette,
                            onHoverIndex = { slashSelectedIndex = it },
                            onExecute = { cmd -> executeSlashCommand(cmd) }
                        )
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
                    onFocusChange = { inputFocused = it }
                )
            }
        }

        AnimatedVisibility(
            visible = controller.showSettingsOverlay,
            enter = fadeIn(tween(160)),
            exit = fadeOut(tween(130))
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
private fun CompatLazyColumn(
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
