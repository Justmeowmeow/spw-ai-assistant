package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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

    val (nativeSelectedBg, nativeHoverBg) = rememberHostSidebarBgColors(palette)
    val targetBg = when {
        selected -> nativeSelectedBg
        isHovered -> nativeHoverBg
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
                text = "Aura",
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
