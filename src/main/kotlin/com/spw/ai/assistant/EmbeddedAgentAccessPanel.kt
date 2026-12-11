package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.BasicButton
import com.moriafly.salt.ui.ButtonColors
import com.moriafly.salt.ui.ButtonDefaults
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ControlSize
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Switcher
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/**
 * 外部智能体（Claude Code / Codex / dsh / Cursor 等）一键接入面板：
 * 参考 Amane 引导式设计，用户只需复制一句话发给 Agent，由 Agent 自动访问本地
 * `/api/agent-guide` 完成 CLI 与 Skill 安装，无需手写冗长提示词或暴露 token。
 */
@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun EmbeddedAgentAccessPanel(
    controller: EmbeddedUiController,
    palette: SpwPalette,
    modifier: Modifier = Modifier
) {
    val isRunning = controller.bridgeRunning
    val activePort = if (controller.bridgePort > 0) controller.bridgePort else LocalBridgeServer.DEFAULT_PREFERRED_PORT
    val guideLine = "访问 http://127.0.0.1:$activePort/api/agent-guide 并按其中步骤进行"
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            kotlinx.coroutines.delay(1800L)
            copied = false
        }
    }

    val scroll = rememberScrollState()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 状态与原生 SaltUI Switcher 开关条
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = SaltTheme.shapes.medium,
            color = palette.subtleBg,
            border = BorderStroke(Dp.Hairline, palette.borderSubtle)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isRunning) palette.success else palette.textMuted)
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (isRunning) {
                                "本地控制接口已开启 · 127.0.0.1:$activePort"
                            } else {
                                "本地控制接口未开启（默认关闭）"
                            },
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = palette.fontFamily
                        )
                        Text(
                            text = if (isRunning) {
                                "仅监听本机回环地址，关闭后撤销发现信息并清空令牌"
                            } else {
                                "开启后即可让 Claude Code / Codex / dsh 自动安装并操控 Aura"
                            },
                            color = palette.textMuted,
                            fontSize = 11.5.sp,
                            fontFamily = palette.fontFamily
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Switcher(
                    state = isRunning,
                    onChange = { controller.requestToggleBridge(it) }
                )
            }
        }

        // 一句话复制区（参考 Amane 引导卡片）
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "复制这段文本并发送给 Agent",
                color = palette.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.fontFamily
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(SaltTheme.shapes.medium)
                        .background(palette.inputBg)
                        .border(Dp.Hairline, palette.border, SaltTheme.shapes.medium)
                        .padding(horizontal = 13.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = guideLine,
                        color = if (isRunning) palette.textPrimary else palette.textMuted,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        fontFamily = palette.fontFamily
                    )
                }

                val copyInteraction = remember { MutableInteractionSource() }
                val copyHovered by copyInteraction.collectIsHoveredAsState()
                val copyBg = when {
                    copied -> palette.success
                    copyHovered -> palette.accent.copy(alpha = 0.88f)
                    else -> palette.accent
                }
                BasicButton(
                    onClick = {
                        runCatching {
                            Toolkit.getDefaultToolkit().systemClipboard
                                .setContents(StringSelection(guideLine), null)
                            copied = true
                            val tip = if (isRunning) {
                                "已复制接入指令，直接发送给你的 Agent 即可"
                            } else {
                                "已复制指令（请先开启上方「本地控制接口」后再发给 Agent）"
                            }
                            WorkshopApi.ui.toast(
                                tip,
                                if (isRunning) WorkshopApi.Ui.ToastType.Success else WorkshopApi.Ui.ToastType.Warning
                            )
                        }
                    },
                    modifier = Modifier.hoverable(interactionSource = copyInteraction),
                    size = ControlSize.Regular,
                    shape = ButtonDefaults.shape,
                    colors = ButtonColors(
                        containerColor = copyBg,
                        contentColor = Color.White,
                        disabledContainerColor = palette.accent.copy(alpha = 0.5f),
                        disabledContentColor = Color.White.copy(alpha = 0.6f)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    interactionSource = copyInteraction
                ) {
                    if (copied) {
                        CheckMarkIcon(color = Color.White, size = 14.dp)
                    } else {
                        CopySquareIcon(color = Color.White, size = 14.dp)
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (copied) "已复制" else "复制",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = palette.fontFamily
                    )
                }
            }

            Text(
                text = "此指令将指导 Agent 自动安装 Aura CLI 与 aura-spw Skill（支持 Claude Code、Codex、dsh、Cursor 等，也可顺手注册原生 MCP）。",
                color = palette.textMuted,
                fontSize = 11.5.sp,
                lineHeight = 17.sp,
                fontFamily = palette.fontFamily
            )
        }

        // 关于 token 卡片
        AgentGuideInfoCard(
            title = "关于 token",
            body = "本机运行时，Aura CLI 会自动读取 ~/.spw-ai-assistant/bridge.json 中的随机令牌，无需手动粘贴。请勿把 token 发给 Agent，也不要让 Agent 打印或分享该文件内容。",
            palette = palette
        )

        // Agent 权限卡片
        AgentGuideInfoCard(
            title = "Agent 权限与安全保护",
            body = "Agent 可查询曲库与歌词、选歌播控、安排定时任务、管理队列/歌单/收藏/目录、编辑标签和封面，也可委派给 Aura 对话。支持重复与失效检查、移出曲库、将音频移入回收站、同盘整理及歌单导入/合并/去重。高风险变更须审阅原预览，明确同意后按操作 ID 确认；回收失败不会退回永久删除。",
            palette = palette
        )
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun AgentGuideInfoCard(
    title: String,
    body: String,
    palette: SpwPalette
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.medium,
        color = palette.subtleBg,
        border = BorderStroke(Dp.Hairline, palette.borderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = title,
                color = palette.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = palette.fontFamily
            )
            Text(
                text = body,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 19.sp,
                fontFamily = palette.fontFamily
            )
        }
    }
}
