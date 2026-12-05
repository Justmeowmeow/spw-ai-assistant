package com.spw.ai.assistant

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
                .clip(RoundedCornerShape(10.dp))
                .background(if (triggerHovered) palette.hoverBg else palette.subtleBg)
                .border(
                    1.dp,
                    if (expanded) palette.accentBorder else palette.border,
                    RoundedCornerShape(10.dp)
                )
                .hoverable(interactionSource = triggerInteraction)
                .clickable(onClick = onToggleExpanded)
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = if (settingsBusy && expanded) {
                    "正在拉取模型列表..."
                } else {
                    model.ifBlank { defaultModel }
                },
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp
                ),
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

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.popupBg)
                .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                .padding(vertical = 6.dp, horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                BasicText(
                    text = if (availableModels.isNotEmpty()) {
                        "已拉取 ${availableModels.size} 个模型（点击即启用）"
                    } else {
                        "默认模型（点右侧刷新从接口拉取全部）"
                    },
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textMuted,
                        fontSize = 11.sp
                    )
                )
                BasicText(
                    text = if (settingsBusy) "拉取中..." else "刷新列表",
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.accentText,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    ),
                    modifier = Modifier.clickable(onClick = onRefreshModels)
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                mergedModels.forEach { m ->
                    val selected = m == model
                    val rowInteraction = remember { MutableInteractionSource() }
                    val rowHovered by rowInteraction.collectIsHoveredAsState()
                    val rowBg = when {
                        selected -> palette.sidebarSelectedBg
                        rowHovered -> palette.hoverBg
                        else -> Color.Transparent
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(rowBg)
                            .hoverable(interactionSource = rowInteraction)
                            .clickable { onSelectModel(m) }
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        BasicText(
                            text = m,
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textPrimary,
                                fontSize = 13.sp,
                                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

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

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(cardBg)
            .border(1.dp, cardBorder, RoundedCornerShape(12.dp))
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
                    .clip(RoundedCornerShape(10.dp))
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
                    BasicText(
                        text = when {
                            authBusy -> "正在处理 ChatGPT 账号"
                            signedIn -> authState.displayAccount()
                            else -> "Sign in with ChatGPT"
                        },
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(pillBg)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        BasicText(
                            text = pillText,
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = pillFg,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            maxLines = 1
                        )
                    }
                }
                BasicText(
                    text = when {
                        authBusy -> "登录时请在浏览器中确认授权，完成后自动返回"
                        signedIn -> "已授权使用 ChatGPT 订阅额度（OpenAI Responses API）"
                        else -> "官方 OAuth 登录，直接使用 ChatGPT Plus / Pro 订阅额度"
                    },
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    ),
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
        Column(
            modifier = Modifier
                .widthIn(max = 380.dp).fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(palette.popupBg)
                .border(1.dp, palette.border, RoundedCornerShape(14.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {}
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            BasicText(
                text = "放弃未保存的修改？",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )
            BasicText(
                text = "设置存在未保存的更改，直接关闭将丢失本次编辑。",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textSecondary,
                    fontSize = 13.sp
                )
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                GhostButton("继续编辑", palette, onClick = onContinueEditing)
                Spacer(Modifier.width(8.dp))
                SoftTagButton(
                    fontFamily = palette.fontFamily,
                    text = "放弃修改",
                    bg = palette.errorSoft,
                    fg = palette.error,
                    borderColor = null,
                    onClick = onDiscard
                )
                Spacer(Modifier.width(8.dp))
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

