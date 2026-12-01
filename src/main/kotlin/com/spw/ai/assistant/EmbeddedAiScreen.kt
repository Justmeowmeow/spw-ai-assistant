package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    val chatScrollState = rememberScrollState()
    val lastContentLen = controller.messages.lastOrNull()?.content?.length ?: 0
    LaunchedEffect(controller.messages.size, lastContentLen, chatScrollState.maxValue) {
        if (hasConversation) {
            chatScrollState.animateScrollTo(chatScrollState.maxValue)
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
            .padding(top = hostTopInset, bottom = 96.dp, start = 20.dp, end = 20.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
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
                    GhostButton("刷新曲库", palette) {
                        controller.preloadLibraryAsync(forceRefresh = true)
                    }
                    GhostButton("清空对话", palette) {
                        controller.clearConversation()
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
                if (!hasConversation) {
                    WelcomeEmptyState(
                        palette = palette,
                        trackCount = controller.cachedTrackCount,
                        hasPermission = controller.hasLibraryPermission,
                        onSelectPrompt = { prompt -> controller.sendMessage(prompt) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(chatScrollState)
                            .padding(horizontal = 22.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        controller.messages
                            .filterNot {
                                it.role == "assistant" &&
                                    it.playlistCard == null &&
                                    it == controller.messages.firstOrNull() &&
                                    (it.content.startsWith("你好！我已内嵌") || it.content.startsWith("你好！我是 Aura"))
                            }
                            .forEach { msg ->
                                ChatBubble(
                                    msg = msg,
                                    palette = palette,
                                    onPlayPlaylist = { card, idx -> controller.playPlaylistCard(card, idx) }
                                )
                            }

                        if (controller.isBusy && controller.messages.lastOrNull()?.role == "user") {
                            ThinkingIndicatorRow(statusText = controller.statusText, palette = palette)
                        }
                    }
                }

                // 细分隔线
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(palette.borderSubtle)
                )

                ChatInputArea(
                    controller = controller,
                    palette = palette,
                    inputText = inputText,
                    inputFocused = inputFocused,
                    onInputChange = { inputText = it },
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

@Composable
private fun ChatInputArea(
    controller: EmbeddedUiController,
    palette: SpwPalette,
    inputText: String,
    inputFocused: Boolean,
    onInputChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        val statusColor = when (controller.statusTone) {
            StatusTone.NORMAL -> palette.textSecondary
            StatusTone.SUCCESS -> palette.success
            StatusTone.WARN -> palette.warn
            StatusTone.ERROR -> palette.error
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = controller.statusText,
                style = TextStyle(fontFamily = palette.fontFamily, color = statusColor, fontSize = 11.sp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(12.dp))
            BasicText(
                text = "Enter 发送 · Shift+Enter 换行",
                style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted, fontSize = 11.sp),
                maxLines = 1
            )
        }
        Spacer(Modifier.height(8.dp))

        val inputBorderColor = if (inputFocused) palette.accentBorder else palette.border
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp, max = 128.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(palette.inputBg)
                .border(1.dp, inputBorderColor, RoundedCornerShape(12.dp))
                .padding(start = 14.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 34.dp, max = 112.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (inputText.isEmpty()) {
                    BasicText(
                        text = "问问 Aura 你的听歌品味，或让它从曲库挑歌直接生成临时歌单播放...",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textMuted,
                            fontSize = 13.sp
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = inputText,
                    onValueChange = { if (!controller.isBusy) onInputChange(it) },
                    textStyle = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 20.sp
                    ),
                    cursorBrush = SolidColor(palette.accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .onFocusChanged { onFocusChange(it.isFocused) }
                        .onPreviewKeyEvent { event ->
                            if (event.type == KeyEventType.KeyDown &&
                                (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                                !event.isShiftPressed
                            ) {
                                if (!controller.isBusy && inputText.isNotBlank()) {
                                    val toSend = inputText
                                    onInputChange("")
                                    controller.sendMessage(toSend)
                                }
                                true
                            } else {
                                false
                            }
                        }
                )
            }

            val canSend = !controller.isBusy && inputText.isNotBlank()
            val btnInteraction = remember { MutableInteractionSource() }
            val btnHovered by btnInteraction.collectIsHoveredAsState()
            val btnBg = when {
                controller.isBusy -> palette.error
                canSend && btnHovered -> palette.accent.copy(alpha = 0.88f)
                canSend -> palette.accent
                else -> palette.accent.copy(alpha = 0.35f)
            }
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(btnBg)
                    .hoverable(interactionSource = btnInteraction)
                    .clickable {
                        if (controller.isBusy) {
                            controller.stopCurrentRequest()
                        } else if (inputText.isNotBlank()) {
                            val toSend = inputText
                            onInputChange("")
                            controller.sendMessage(toSend)
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (controller.isBusy) {
                    StopSquareIcon(color = Color.White, size = 12.dp)
                } else {
                    SendArrowIcon(color = Color.White, size = 16.dp)
                }
            }
        }
    }
}
