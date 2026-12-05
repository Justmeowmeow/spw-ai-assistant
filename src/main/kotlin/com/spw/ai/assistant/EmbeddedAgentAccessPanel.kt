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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/**
 * 外部智能体（Claude Code / Codex / dsh / Cursor 等）一键接入面板：
 * 参考 Amane 引导式设计，用户只需复制一句话发给 Agent，由 Agent 自动访问本地
 * `/api/agent-guide` 完成 CLI 与 Skill 安装，无需手写冗长提示词或暴露 token。
 */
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
        // 状态与即时开关条
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(palette.subtleBg)
                .border(1.dp, palette.borderSubtle, RoundedCornerShape(10.dp))
                .padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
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
                    BasicText(
                        text = if (isRunning) {
                            "本地控制接口已开启 · 127.0.0.1:$activePort"
                        } else {
                            "本地控制接口未开启（默认关闭）"
                        },
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                    BasicText(
                        text = if (isRunning) {
                            "仅监听本机回环地址，关闭后撤销发现信息并清空令牌"
                        } else {
                            "开启后即可让 Claude Code / Codex / dsh 自动安装并操控 Aura"
                        },
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textMuted,
                            fontSize = 11.5.sp
                        )
                    )
                }
            }
            SoftTagButton(
                fontFamily = palette.fontFamily,
                text = if (isRunning) "关闭接口" else "开启接口",
                bg = if (isRunning) palette.subtleBg else palette.accent,
                fg = if (isRunning) palette.textPrimary else Color.White,
                borderColor = if (isRunning) palette.border else null
            ) {
                controller.requestToggleBridge(!isRunning)
            }
        }

        // 一句话复制区（参考 Amane 引导卡片）
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText(
                text = "复制这段文本并发送给 Agent",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.inputBg)
                        .border(1.dp, palette.border, RoundedCornerShape(9.dp))
                        .padding(horizontal = 13.dp, vertical = 10.dp)
                ) {
                    BasicText(
                        text = guideLine,
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = if (isRunning) palette.textPrimary else palette.textMuted,
                            fontSize = 12.5.sp,
                            lineHeight = 18.sp
                        )
                    )
                }

                val copyInteraction = remember { MutableInteractionSource() }
                val copyHovered by copyInteraction.collectIsHoveredAsState()
                val copyBg = when {
                    copied -> palette.success
                    copyHovered -> palette.accent.copy(alpha = 0.88f)
                    else -> palette.accent
                }
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(9.dp))
                        .background(copyBg)
                        .hoverable(interactionSource = copyInteraction)
                        .clickable {
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard
                                    .setContents(StringSelection(guideLine), null)
                                copied = true
                                val tip = if (isRunning) {
                                    "已复制接入指令，直接发送给你的 Agent 即可"
                                } else {
                                    "已复制指令（请先点击上方「开启接口」后再发给 Agent）"
                                }
                                WorkshopApi.ui.toast(
                                    tip,
                                    if (isRunning) WorkshopApi.Ui.ToastType.Success else WorkshopApi.Ui.ToastType.Warning
                                )
                            }
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (copied) {
                        CheckMarkIcon(color = Color.White, size = 14.dp)
                    } else {
                        CopySquareIcon(color = Color.White, size = 14.dp)
                    }
                    BasicText(
                        text = if (copied) "已复制" else "复制",
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    )
                }
            }

            BasicText(
                text = "此指令将指导 Agent 自动安装 Aura CLI 与 aura-spw Skill（支持 Claude Code、Codex、dsh、Cursor 等，也可顺手注册原生 MCP）。",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textMuted,
                    fontSize = 11.5.sp,
                    lineHeight = 17.sp
                )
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

@Composable
private fun AgentGuideInfoCard(
    title: String,
    body: String,
    palette: SpwPalette
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.subtleBg)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        BasicText(
            text = title,
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textPrimary,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold
            )
        )
        BasicText(
            text = body,
            style = TextStyle(
                fontFamily = palette.fontFamily,
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 19.sp
            )
        )
    }
}
