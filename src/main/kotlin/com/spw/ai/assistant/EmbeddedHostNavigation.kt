package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.screen.TitleBarButton

@Composable
internal fun rememberHostNavigator(): Any? {
    val localNav = remember {
        runCatching {
            val cls = Class.forName(SpwHostSymbols.APP_NAVIGATION_CLASS)
            cls.getMethod("getLocalNavigator").invoke(null) as? CompositionLocal<*>
        }.onFailure { err ->
            AuraLog.warnOnce("host-local-navigator", "获取宿主 LocalNavigator 失败", err)
        }.getOrNull()
    } ?: return null
    return localNav.current
}

@Composable
internal fun rememberCurrentHostRoute(): Any? {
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
            Snapshot.withMutableSnapshot {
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
        val routeCls = Class.forName(SpwHostSymbols.SCREEN_ROUTE_CLASS, false, navigator.javaClass.classLoader)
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
internal fun openHostPluginConfigPage(navigator: Any?): Boolean {
    if (navigator == null) return false
    return runCatching {
        val cl = navigator.javaClass.classLoader
        val modCfgCls = Class.forName(SpwHostSymbols.MOD_CONFIG_ROUTE_CLASS, false, cl)
        val route = modCfgCls.getConstructor(String::class.java).newInstance("com.spw.ai.assistant")
        val routeCls = Class.forName(SpwHostSymbols.SCREEN_ROUTE_CLASS, false, cl)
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

/**
 * 侧边栏 Aura 入口，严格对齐 SPW 原生 SidebarItemLayout 与 SaltUI 尺寸/形状/字体：
 * - 外边距 horizontal = SaltTheme.dimens.padding (16.dp), vertical = 2.dp
 * - 高度 36.dp，圆角 SaltTheme.shapes.medium
 * - 内边距 horizontal = 6.dp，图标容器 28.dp（图标 SaltTheme.dimens.itemIcon = 20.dp）
 * - 图标与文字间距 SaltTheme.dimens.padding (16.dp)，文字使用 SaltUI Text 与宿主 SidebarItemStyle
 */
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

    val sidebarStyle = rememberHostSidebarStyle(palette)
    val targetBg = when {
        selected -> sidebarStyle.selectedBg
        isHovered -> sidebarStyle.hoverBg
        else -> Color.Transparent
    }
    val bg by animateColorAsState(targetValue = targetBg, animationSpec = auraTween(140))
    val labelColor = if (selected) sidebarStyle.selectedTextColor else sidebarStyle.textColor
    val labelStyle = if (selected) sidebarStyle.selectedTextStyle else sidebarStyle.textStyle
    val dimens = SaltTheme.dimens

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = dimens.padding, vertical = 2.dp)
            .clip(SaltTheme.shapes.medium)
            .background(bg)
            .heightIn(min = 36.dp, max = 36.dp)
            .hoverable(interactionSource = interactionSource)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier.size(28.dp),
                contentAlignment = Alignment.Center
            ) {
                AiMusicIcon(size = dimens.itemIcon)
            }
            Spacer(Modifier.width(dimens.padding))
            Text(
                text = "Aura",
                modifier = Modifier.weight(1f),
                color = labelColor,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        AnimatedVisibility(
            visibleState = auraVisibilityState(selected && sidebarStyle.showIndicator),
            enter = fadeIn(auraTween(150)) + expandVertically(auraTween(160), expandFrom = Alignment.CenterVertically),
            exit = shrinkVertically(auraTween(130), shrinkTowards = Alignment.CenterVertically) + fadeOut(auraTween(130)),
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            Spacer(
                modifier = Modifier
                    .size(width = 3.dp, height = 16.dp)
                    .clip(CircleShape)
                    .background(SaltTheme.colors.highlight)
            )
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
fun EmbeddedTopBarEntry(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    TitleBarButton(
        onClick = onClick,
        modifier = modifier
    ) {
        AiMusicIcon(size = SaltTheme.dimens.itemIcon)
    }
}
