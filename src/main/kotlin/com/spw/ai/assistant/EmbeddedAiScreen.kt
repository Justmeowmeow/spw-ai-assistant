package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

@Composable
private fun rememberHostNavigator(): Any? {
    val localNav = remember {
        runCatching {
            val cls = Class.forName("com.xuncorp.voxzen.ui.navigation.AppNavigationKt")
            cls.getMethod("getLocalNavigator").invoke(null) as? CompositionLocal<*>
        }.getOrNull()
    } ?: return null
    return localNav.current
}

@Composable
private fun rememberCurrentHostRoute(): Any? {
    val navigator = rememberHostNavigator() ?: return null
    return runCatching {
        val backStack = navigator.javaClass.getMethod("getNavBackStack").invoke(navigator) as? List<*>
        backStack?.lastOrNull()
    }.getOrNull()
}

@Suppress("UNCHECKED_CAST")
private fun nudgeHostNavBackStack(navigator: Any) {
    runCatching {
        val backStack = navigator.javaClass.getMethod("getNavBackStack").invoke(navigator) as? MutableList<Any?> ?: return
        if (backStack.isNotEmpty()) {
            val last = backStack[backStack.lastIndex]
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                backStack.add(last)
                backStack.removeAt(backStack.lastIndex)
            }
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun notifyOtherPluginsToLeave(navigator: Any) {
    runCatching {
        val backStack = navigator.javaClass.getMethod("getNavBackStack").invoke(navigator) as? List<*> ?: return
        val current = backStack.lastOrNull() ?: return
        val routeCls = Class.forName("com.xuncorp.voxzen.ui.navigation.ScreenRoute", false, navigator.javaClass.classLoader)
        val navigateMethod = navigator.javaClass.getMethod("navigate", routeCls)
        EmbeddedUiHooks.isSelfNavigationDispatching = true
        try {
            navigateMethod.invoke(navigator, current)
        } finally {
            EmbeddedUiHooks.isSelfNavigationDispatching = false
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun openHostPluginConfigPage(navigator: Any?): Boolean {
    if (navigator == null) return false
    return runCatching {
        val cl = navigator.javaClass.classLoader
        val modCfgCls = Class.forName("com.xuncorp.voxzen.ui.navigation.ScreenRoute\$ModConfigContent", false, cl)
        val route = modCfgCls.getConstructor(String::class.java).newInstance("com.spw.ai.assistant")
        val routeCls = Class.forName("com.xuncorp.voxzen.ui.navigation.ScreenRoute", false, cl)
        navigator.javaClass.getMethod("navigate", routeCls).invoke(navigator, route)
        true
    }.getOrDefault(false)
}

@Composable
fun HostSidebarSelectionSync(isOpen: Boolean, openTriggerSeq: Int = 0) {
    val navigator = rememberHostNavigator()
    var lastObservedOpen by remember { mutableStateOf(isOpen) }
    var lastObservedSeq by remember { mutableStateOf(openTriggerSeq) }
    LaunchedEffect(isOpen, openTriggerSeq, navigator) {
        val openedOrReopened = isOpen && (!lastObservedOpen || openTriggerSeq != lastObservedSeq)
        val closed = !isOpen && lastObservedOpen
        if (navigator != null && (openedOrReopened || closed)) {
            lastObservedOpen = isOpen
            lastObservedSeq = openTriggerSeq
            if (openedOrReopened) {
                notifyOtherPluginsToLeave(navigator)
            }
            nudgeHostNavBackStack(navigator)
        }
    }
}

@Composable
fun EmbeddedSidebarEntry(
    selected: Boolean,
    onClick: () -> Unit,
    onHostRouteChanged: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val palette = rememberSpwPalette()
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()

    val currentHostRoute = rememberCurrentHostRoute()
    var routeWhenOpened by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(selected) {
        routeWhenOpened = if (selected) currentHostRoute else null
    }
    LaunchedEffect(currentHostRoute) {
        if (selected && routeWhenOpened != null && currentHostRoute != routeWhenOpened) {
            onHostRouteChanged()
        }
    }

    val targetBg = when {
        selected -> palette.sidebarSelectedBg
        isHovered -> palette.sidebarSelectedBg.copy(alpha = 0.65f)
        else -> Color.Transparent
    }
    val bg by animateColorAsState(targetValue = targetBg, animationSpec = tween(140))
    val labelColor = if (selected) palette.textPrimary else palette.textPrimary.copy(alpha = 0.86f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp, vertical = 2.dp)
            .height(36.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick)
    ) {
        AnimatedVisibility(
            visible = selected,
            enter = fadeIn(tween(150)) + expandVertically(tween(160), expandFrom = Alignment.CenterVertically),
            exit = shrinkVertically(tween(130), shrinkTowards = Alignment.CenterVertically) + fadeOut(tween(130)),
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(palette.accent)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 5.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(28.dp),
                contentAlignment = Alignment.Center
            ) {
                AiMusicIcon(size = 20.dp)
            }
            Spacer(Modifier.width(12.dp))
            BasicText(
                text = "AI 音乐助手",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = labelColor,
                    fontSize = 14.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun EmbeddedTopBarEntry(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = rememberSpwPalette()
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val targetBg = when {
        isHovered && palette.isDark -> Color(0x18FFFFFF)
        isHovered -> Color(0x12000000)
        else -> Color.Transparent
    }
    val bg by animateColorAsState(targetValue = targetBg, animationSpec = tween(140))

    Box(
        modifier = modifier
            .size(width = 36.dp, height = 32.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        AiMusicIcon(size = 20.dp)
    }
}

@Composable
fun EmbeddedAiScreen(
    controller: EmbeddedUiController,
    startInsetDp: Float = 0f
) {
    val palette = rememberSpwPalette()
    val hostNavigator = rememberHostNavigator()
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
            .padding(top = 34.dp, bottom = 96.dp, start = 20.dp, end = 20.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 极简页面头（与 SPW 原生「音乐库 / 文件夹」顶部位置和字号对齐）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                BasicText(
                    text = "AI 音乐助手",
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
                            .filterNot { it.role == "assistant" && it.playlistCard == null && it == controller.messages.firstOrNull() && it.content.startsWith("你好！我已内嵌") }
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

                // 底部一体化输入区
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
                                    text = "问问 AI 你的听歌品味，或让它从曲库挑歌直接生成临时歌单播放...",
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
                                onValueChange = { if (!controller.isBusy) inputText = it },
                                textStyle = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textPrimary,
                                    fontSize = 14.sp,
                                    lineHeight = 20.sp
                                ),
                                cursorBrush = SolidColor(palette.accent),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .onFocusChanged { inputFocused = it.isFocused }
                                    .onPreviewKeyEvent { event ->
                                        if (event.type == KeyEventType.KeyDown &&
                                            (event.key == Key.Enter || event.key == Key.NumPadEnter) &&
                                            !event.isShiftPressed
                                        ) {
                                            if (!controller.isBusy && inputText.isNotBlank()) {
                                                val toSend = inputText
                                                inputText = ""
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
                                        inputText = ""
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
private fun WelcomeEmptyState(
    palette: SpwPalette,
    trackCount: Int,
    hasPermission: Boolean,
    onSelectPrompt: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val quickCards = remember {
        listOf(
            Triple("分析听歌品味", "总结你的曲风、歌手与年代偏好", "请分析一下我的本地音乐库，总结我的听歌品味、偏好的曲风、歌手和年代特征。"),
            Triple("聊聊当前播放", "解读正在听的歌并推荐相似曲目", "帮我看看我现在正在听什么歌？聊聊它的风格和氛围，并从我曲库里找几首风格相近的歌。"),
            Triple("深夜放松歌单", "精选舒缓有氛围感的曲目开播", "从我的曲库里挑一份适合深夜放松听的歌单，偏舒缓、有氛围感。"),
            Triple("节奏提神歌单", "适合工作提神或运动的律动选曲", "从我的曲库里挑一份适合工作提神或运动的歌单，节奏感强一些。")
        )
    }

    Box(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 600.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.linearGradient(
                            colors = if (palette.isDark) {
                                listOf(Color(0x240A84FF), Color(0x28A855F7))
                            } else {
                                listOf(Color(0x160A84FF), Color(0x1AA855F7))
                            }
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                AiMusicIcon(size = 38.dp)
            }

            Spacer(Modifier.height(14.dp))
            BasicText(
                text = "今天想听点什么？",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
            Spacer(Modifier.height(6.dp))
            val subtitle = if (hasPermission && trackCount > 0) {
                "已连接本地曲库（$trackCount 首），可直接聊音乐或智能生成临时歌单开播"
            } else {
                "可结合本地曲库与当前播放歌曲，为你分析品味或智能生成临时歌单开播"
            }
            BasicText(
                text = subtitle,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            )

            Spacer(Modifier.height(22.dp))

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                quickCards.chunked(2).forEach { rowCards ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowCards.forEach { (title, desc, prompt) ->
                            PromptSuggestionCard(
                                title = title,
                                subtitle = desc,
                                palette = palette,
                                onClick = { onSelectPrompt(prompt) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PromptSuggestionCard(
    title: String,
    subtitle: String,
    palette: SpwPalette,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hovered by interactionSource.collectIsHoveredAsState()
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (hovered) palette.hoverBg else palette.subtleBg)
            .border(
                width = 1.dp,
                color = if (hovered) palette.accentBorder else palette.borderSubtle,
                shape = RoundedCornerShape(12.dp)
            )
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            SparkleIcon(color = palette.accent, size = 13.dp)
            BasicText(
                text = title,
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicText(
            text = subtitle,
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 17.sp
            ),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun ThinkingIndicatorRow(
    statusText: String,
    palette: SpwPalette
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AiMusicIcon(size = 18.dp)
        BasicText(
            text = statusText.ifBlank { "正在思考..." },
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textSecondary,
                fontSize = 13.sp
            )
        )
    }
}

@Composable
private fun ChatBubble(
    msg: UiChatMessage,
    palette: SpwPalette,
    onPlayPlaylist: (PersistedPlaylistCard, Int) -> Unit
) {
    if (msg.role == "user") {
        // 右对齐紧凑用户气泡（与 AI 卡片统一使用 12.dp 四角圆角）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Box(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.userBubbleBg)
                    .border(
                        width = 1.dp,
                        color = palette.userBubbleBorder,
                        shape = RoundedCornerShape(12.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                BasicText(
                    text = msg.content,
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 14.sp,
                        lineHeight = 22.sp
                    )
                )
            }
        }
        return
    }

    val isError = msg.role == "error"
    val isSystem = msg.role == "system"
    val bubbleBg = when {
        isError -> palette.errorSoft
        isSystem -> palette.subtleBg
        else -> palette.assistantBubbleBg
    }
    val bubbleBorder = when {
        isError -> palette.error.copy(alpha = 0.28f)
        else -> palette.borderSubtle
    }
    var copied by remember(msg.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bubbleBg)
            .border(1.dp, bubbleBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 15.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (msg.role == "assistant") {
                    AiMusicIcon(size = 18.dp)
                } else {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isError) palette.error else palette.warn)
                    )
                }
                BasicText(
                    text = msg.sender,
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = if (isError) palette.error else palette.textPrimary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                )
            }

            if (msg.role == "assistant" && msg.content.isNotBlank()) {
                val copyInteraction = remember { MutableInteractionSource() }
                val copyHovered by copyInteraction.collectIsHoveredAsState()
                BasicText(
                    text = if (copied) "已复制" else "复制",
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = if (copied) palette.success else if (copyHovered) palette.textPrimary else palette.textMuted,
                        fontSize = 11.sp
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(5.dp))
                        .hoverable(interactionSource = copyInteraction)
                        .clickable {
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard
                                    .setContents(StringSelection(msg.content), null)
                                copied = true
                                WorkshopApi.ui.toast("已复制回复内容", WorkshopApi.Ui.ToastType.Success)
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        Spacer(Modifier.height(7.dp))
        if (msg.role == "assistant") {
            MarkdownContent(raw = msg.content, palette = palette)
        } else {
            BasicText(
                text = AnnotatedString(msg.content),
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 14.sp,
                    lineHeight = 23.sp
                )
            )
        }

        msg.playlistCard?.let { card ->
            Spacer(Modifier.height(12.dp))
            PlaylistActionBanner(
                card = card,
                palette = palette,
                onPlayAt = { idx -> onPlayPlaylist(card, idx) }
            )
        }
    }
}

@Composable
private fun PlaylistActionBanner(
    card: PersistedPlaylistCard,
    palette: SpwPalette,
    onPlayAt: (Int) -> Unit
) {
    var expanded by remember(card.title, card.tracks.size) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.accentSoft)
            .border(1.dp, palette.accentBorder, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            Brush.linearGradient(
                                colors = listOf(Color(0xFF0A84FF), Color(0xFF6366F1), Color(0xFFA855F7))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    WhiteMusicNoteGlyph(size = 20.dp)
                }

                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        BasicText(
                            text = card.title,
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(5.dp))
                                .background(palette.cardBg)
                                .border(1.dp, palette.accentBorder, RoundedCornerShape(5.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            BasicText(
                                text = "${card.tracks.size} 首",
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.accentText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    BasicText(
                        text = card.description.ifBlank { "点击「立即播放」载入 SPW 播放队列，或展开点播单曲" },
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textSecondary,
                            fontSize = 12.sp
                        ),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val toggleInteraction = remember { MutableInteractionSource() }
                val toggleHovered by toggleInteraction.collectIsHoveredAsState()
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (toggleHovered) palette.hoverBg else palette.cardBg)
                        .border(1.dp, palette.border, RoundedCornerShape(8.dp))
                        .hoverable(interactionSource = toggleInteraction)
                        .clickable { expanded = !expanded }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BasicText(
                        text = if (expanded) "收起" else "曲目",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                    ChevronIcon(expanded = expanded, color = palette.textSecondary)
                }

                val playInteraction = remember { MutableInteractionSource() }
                val playHovered by playInteraction.collectIsHoveredAsState()
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (playHovered) palette.accent.copy(alpha = 0.88f) else palette.accent)
                        .hoverable(interactionSource = playInteraction)
                        .clickable { onPlayAt(0) }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    PlayTriangleIcon(color = Color.White, size = 10.dp)
                    BasicText(
                        text = "立即播放",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = expanded && card.tracks.isNotEmpty(),
            enter = fadeIn(tween(160)) + expandVertically(tween(180)),
            exit = shrinkVertically(tween(150)) + fadeOut(tween(130))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.cardBg)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(10.dp))
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                card.tracks.forEachIndexed { idx, track ->
                    val rowInteraction = remember { MutableInteractionSource() }
                    val rowHovered by rowInteraction.collectIsHoveredAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (rowHovered) palette.hoverBg else Color.Transparent)
                            .hoverable(interactionSource = rowInteraction)
                            .clickable { onPlayAt(idx) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            BasicText(
                                text = "${idx + 1}",
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textMuted,
                                    fontSize = 12.sp
                                ),
                                modifier = Modifier.width(20.dp)
                            )
                            BasicText(
                                text = track.title.ifBlank { "未知标题" },
                                style = TextStyle(
                                    fontFamily = palette.fontFamily,
                                    color = palette.textPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (rowHovered) FontWeight.Medium else FontWeight.Normal
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (track.artist.isNotBlank()) {
                                BasicText(
                                    text = "· ${track.artist}",
                                    style = TextStyle(
                                        fontFamily = palette.fontFamily,
                                        color = palette.textSecondary,
                                        fontSize = 12.sp
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        PlayTriangleIcon(
                            color = if (rowHovered) palette.accent else palette.textMuted,
                            size = 10.dp
                        )
                    }
                }
            }
        }
    }
}
