package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.moriafly.salt.ui.dialog.DialogDefaults

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun ModelPickerSection(
    model: String,
    defaultModel: String,
    availableModels: List<String>,
    settingsBusy: Boolean,
    expanded: Boolean,
    palette: SpwPalette,
    onToggleExpanded: () -> Unit,
    onRefreshModels: () -> Unit,
    onTestConnection: () -> Unit,
    onSelectModel: (String) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val triggerInteraction = remember { MutableInteractionSource() }
        val triggerHovered by triggerInteraction.collectIsHoveredAsState()
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(SaltTheme.shapes.large)
                .background(if (triggerHovered) palette.hoverBg else palette.subtleBg)
                .border(
                    width = if (expanded) 1.dp else Dp.Hairline,
                    color = if (expanded) palette.accentBorder else palette.border,
                    shape = SaltTheme.shapes.large
                )
                .hoverable(interactionSource = triggerInteraction)
                .clickable(
                    interactionSource = triggerInteraction,
                    indication = LocalIndication.current,
                    role = Role.DropdownList,
                    onClick = onToggleExpanded
                )
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (settingsBusy && expanded) {
                    "正在拉取模型列表..."
                } else {
                    model.ifBlank { defaultModel }
                },
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontFamily = palette.fontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            ChevronIcon(expanded = expanded, color = palette.textSecondary)
        }
        GhostButton("测试连接", palette, onClick = onTestConnection)
    }

    if (expanded) {
        val mergedModels = buildList {
            addAll(availableModels)
            if (isEmpty()) {
                add(defaultModel)
            }
            if (model.isNotBlank() && !contains(model)) {
                add(0, model)
            }
        }.distinct()

        AuraPopupMenuSurface(
            palette = palette,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 5.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (availableModels.isNotEmpty()) {
                        "已拉取 ${availableModels.size} 个模型（点击即启用）"
                    } else {
                        "默认模型（点右侧刷新从接口拉取全部）"
                    },
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    fontFamily = palette.fontFamily
                )
                Text(
                    text = if (settingsBusy) "拉取中..." else "刷新列表",
                    color = palette.accentText,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.fontFamily,
                    modifier = Modifier.clickable(onClick = onRefreshModels)
                )
            }

            ItemDivider(
                modifier = Modifier.padding(vertical = 3.dp),
                color = palette.borderSubtle,
                startIndent = 0.dp
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                mergedModels.forEach { m ->
                    val selected = m == model
                    val rowInteraction = remember(m) { MutableInteractionSource() }
                    AuraPopupMenuRow(
                        palette = palette,
                        onClick = { onSelectModel(m) },
                        selected = selected,
                        role = Role.RadioButton,
                        interactionSource = rowInteraction,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = m,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            fontFamily = palette.fontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (selected) {
                            Spacer(Modifier.width(8.dp))
                            CheckMarkIcon(color = palette.accentText, size = 13.dp)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun ChatGptAuthCard(
    authState: ChatGptAuthState,
    authBusy: Boolean,
    palette: SpwPalette,
    onSignIn: () -> Unit,
    onCancelSignIn: () -> Unit,
    onSignOut: () -> Unit
) {
    val signedIn = authState.isSignedIn()
    val cardBg = if (signedIn) {
        palette.accentSoft
    } else {
        palette.subtleBg
    }
    val cardBorder = when {
        authBusy -> palette.warn.copy(alpha = 0.45f)
        signedIn -> palette.accentBorder
        else -> palette.border
    }

    val badgeGradient = when {
        signedIn -> listOf(Color(0xFF10A37F), Color(0xFF0D8A6A))
        authBusy -> listOf(Color(0xFFF59E0B), Color(0xFFD97706))
        else -> listOf(Color(0xFF10A37F), Color(0xFF1A7F64))
    }

    val pillText = when {
        authBusy -> "处理中"
        signedIn -> "已连接"
        else -> "免 API Key"
    }
    val pillBg = when {
        authBusy -> palette.warn.copy(alpha = 0.14f)
        signedIn -> palette.success.copy(alpha = 0.14f)
        else -> palette.accentSoft
    }
    val pillFg = when {
        authBusy -> palette.warn
        signedIn -> palette.success
        else -> palette.accentText
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.large,
        color = cardBg,
        border = BorderStroke(if (authBusy || signedIn) 1.dp else Dp.Hairline, cardBorder)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 13.dp),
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
                    .size(38.dp)
                    .clip(SaltTheme.shapes.large)
                    .background(Brush.linearGradient(colors = badgeGradient)),
                contentAlignment = Alignment.Center
            ) {
                ChatGptLogoIcon(color = Color.White, size = 22.dp)
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text(
                        text = when {
                            authBusy -> "正在处理 ChatGPT 账号"
                            signedIn -> authState.displayAccount()
                            else -> "Sign in with ChatGPT"
                        },
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = palette.fontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(
                        modifier = Modifier
                            .clip(SaltTheme.shapes.small)
                            .background(pillBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = pillText,
                            color = pillFg,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            fontFamily = palette.fontFamily,
                            maxLines = 1
                        )
                    }
                }
                Text(
                    text = when {
                        authBusy -> "登录时请在浏览器中确认授权，完成后自动返回"
                        signedIn -> "已授权使用 ChatGPT 订阅额度（OpenAI Responses API）"
                        else -> "官方 OAuth 登录，直接使用 ChatGPT Plus / Pro 订阅额度"
                    },
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontFamily = palette.fontFamily,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Spacer(Modifier.width(12.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            when {
                authBusy -> {
                    GhostButton("取消", palette, onClick = onCancelSignIn)
                }
                signedIn -> {
                    GhostButton("重新授权", palette, onClick = onSignIn)
                    SoftTagButton(
                        fontFamily = palette.fontFamily,
                        text = "退出",
                        bg = palette.errorSoft,
                        fg = palette.error,
                        borderColor = null,
                        onClick = onSignOut
                    )
                }
                else -> {
                    SoftTagButton(
                        fontFamily = palette.fontFamily,
                        text = "使用 ChatGPT 登录",
                        bg = palette.accent,
                        fg = Color.White,
                        borderColor = null,
                        onClick = onSignIn
                    )
                }
            }
        }
        }
    }
}


@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun UnsavedChangesConfirmDialog(
    palette: SpwPalette,
    onContinueEditing: () -> Unit,
    onDiscard: () -> Unit,
    onSaveAndClose: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.scrim)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onContinueEditing
            ),
        contentAlignment = Alignment.Center
    ) {
        val dialogShape = DialogDefaults.shape
        Card(
            modifier = Modifier
                .widthIn(max = 400.dp).fillMaxWidth()
                .dropShadow(shape = dialogShape, shadow = DialogDefaults.ambientShadow)
                .dropShadow(shape = dialogShape, shadow = DialogDefaults.keyShadow)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                ),
            shape = dialogShape,
            color = palette.popupBg,
            border = DialogDefaults.border ?: BorderStroke(Dp.Hairline, palette.border)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "放弃未保存的修改？",
                    style = DialogDefaults.titleTextStyle.copy(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                )
                Text(
                    text = "设置存在未保存的更改，直接关闭将丢失本次编辑。",
                    style = DialogDefaults.messageTextStyle.copy(
                        fontFamily = palette.fontFamily,
                        color = palette.textSecondary,
                        fontSize = 13.sp
                    )
                )
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GhostButton("继续编辑", palette, onClick = onContinueEditing)
                    SoftTagButton(
                        fontFamily = palette.fontFamily,
                        text = "放弃修改",
                        bg = palette.errorSoft,
                        fg = palette.error,
                        borderColor = null,
                        onClick = onDiscard
                    )
                    SoftTagButton(
                        fontFamily = palette.fontFamily,
                        text = "保存并关闭",
                        bg = palette.accent,
                        fg = Color.White,
                        borderColor = null,
                        onClick = onSaveAndClose
                    )
                }
            }
        }
    }
}

