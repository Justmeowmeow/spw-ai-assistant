package com.spw.ai.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text

internal enum class SlashCommandKind(val badgeLabel: String) {
    SEND_PROMPT("直达"),
    FILL_TEMPLATE("补全"),
    ACTION_NEW_SESSION("操作")
}

internal enum class SlashCommandIconType {
    VINYL,
    QUEUE,
    CONTINUE,
    GEM,
    TASTE,
    PLAYLIST,
    NEW_CHAT
}

internal data class AuraSlashCommand(
    val command: String,
    val aliases: List<String>,
    val title: String,
    val subtitle: String,
    val promptTemplate: String,
    val kind: SlashCommandKind,
    val icon: SlashCommandIconType
)

internal object AuraSlashCommands {
    val all: List<AuraSlashCommand> = listOf(
        AuraSlashCommand(
            command = "/当前",
            aliases = listOf("current", "now", "dq", "dangqian"),
            title = "聊聊当前播放",
            subtitle = "解读正在听的歌曲与歌词，并从曲库推荐相似曲目",
            promptTemplate = "帮我看看我现在正在听什么歌？聊聊它的风格、歌词与氛围，并从我曲库里找几首风格契合的歌。",
            kind = SlashCommandKind.SEND_PROMPT,
            icon = SlashCommandIconType.VINYL
        ),
        AuraSlashCommand(
            command = "/队列",
            aliases = listOf("queue", "dl", "duilie"),
            title = "分析当前播放队列",
            subtitle = "读取当前待播列表，点评风格走向并给出优化或重排建议",
            promptTemplate = "请读取我当前的播放队列，点评一下这份待播列表的风格和过渡是否顺滑，并给出优化或重新排序建议。",
            kind = SlashCommandKind.SEND_PROMPT,
            icon = SlashCommandIconType.QUEUE
        ),
        AuraSlashCommand(
            command = "/续写",
            aliases = listOf("continue", "next", "xx", "xuxie"),
            title = "顺着当前队列续写",
            subtitle = "延续当前播放队列的氛围与曲风，从曲库继续精选契合曲目",
            promptTemplate = "请查看我当前的播放队列，顺着现在的音乐风格和氛围，从本地曲库里继续挑一批契合的歌整理成续播歌单。",
            kind = SlashCommandKind.SEND_PROMPT,
            icon = SlashCommandIconType.CONTINUE
        ),
        AuraSlashCommand(
            command = "/宝藏",
            aliases = listOf("gem", "neglected", "bz", "baozang"),
            title = "重温遗忘宝藏",
            subtitle = "结合听歌记录，发掘久未重温或低播放的宝藏好歌",
            promptTemplate = "帮我从听歌记录里找出我很久没重温或播放很少的宝藏歌（若有收藏优先参考），整理成一份重温歌单。",
            kind = SlashCommandKind.SEND_PROMPT,
            icon = SlashCommandIconType.GEM
        ),
        AuraSlashCommand(
            command = "/品味",
            aliases = listOf("taste", "stats", "pw", "pinwei"),
            title = "分析我的听歌品味",
            subtitle = "综合曲库画像与听歌记录，总结曲风、歌手与年代偏好",
            promptTemplate = "请结合我的本地曲库画像和真实听歌记录，深度分析我的听歌品味、最常听的歌手与曲风特征。",
            kind = SlashCommandKind.SEND_PROMPT,
            icon = SlashCommandIconType.TASTE
        ),
        AuraSlashCommand(
            command = "/歌单",
            aliases = listOf("playlist", "scene", "gd", "gedan"),
            title = "按场景定制歌单",
            subtitle = "填入挑歌模板，补全场景（如深夜 / 雨天 / 专注 / 运动）即可生成",
            promptTemplate = "帮我从曲库里挑一份适合 ",
            kind = SlashCommandKind.FILL_TEMPLATE,
            icon = SlashCommandIconType.PLAYLIST
        ),
        AuraSlashCommand(
            command = "/新对话",
            aliases = listOf("new", "clear", "reset", "xdh", "xinduihua"),
            title = "开启新对话",
            subtitle = "保留当前历史会话，立即开启一段新的音乐对话",
            promptTemplate = "",
            kind = SlashCommandKind.ACTION_NEW_SESSION,
            icon = SlashCommandIconType.NEW_CHAT
        )
    )

    fun isSlashTrigger(inputText: String): Boolean {
        if (!inputText.startsWith("/")) return false
        if (inputText.contains('\n')) return false
        return !inputText.contains(' ')
    }

    fun filter(inputText: String, forceShowAll: Boolean = false): List<AuraSlashCommand> {
        if (forceShowAll && !inputText.startsWith("/")) {
            return all
        }
        if (!isSlashTrigger(inputText)) return emptyList()
        val query = inputText.removePrefix("/").trim().lowercase()
        if (query.isEmpty()) return all
        return all.filter { cmd ->
            cmd.command.removePrefix("/").lowercase().contains(query) ||
                cmd.aliases.any { it.contains(query) } ||
                cmd.title.lowercase().contains(query) ||
                cmd.subtitle.lowercase().contains(query)
        }
    }

    fun findExactMatch(inputText: String): AuraSlashCommand? {
        val trimmed = inputText.trim()
        if (!trimmed.startsWith("/")) return null
        val q = trimmed.removePrefix("/").lowercase()
        return all.firstOrNull { cmd ->
            cmd.command.removePrefix("/").equals(q, ignoreCase = true) ||
                cmd.aliases.any { it.equals(q, ignoreCase = true) }
        }
    }
}

@Composable
internal fun SlashCommandPalette(
    commands: List<AuraSlashCommand>,
    selectedIndex: Int,
    palette: SpwPalette,
    onHoverIndex: (Int) -> Unit,
    onExecute: (AuraSlashCommand) -> Unit,
    modifier: Modifier = Modifier
) {
    AuraPopupMenuSurface(
        palette = palette,
        modifier = modifier.widthIn(min = 340.dp, max = 460.dp),
        contentPadding = PaddingValues(vertical = 6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SlashCommandIcon(color = palette.accentText, size = 12.dp)
                Text(
                    text = "快捷指令",
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = palette.fontFamily
                )
            }
            Text(
                text = "↑↓ 选择 · Enter / Tab 执行 · Esc 关闭",
                color = palette.textMuted,
                fontSize = 10.5.sp,
                fontFamily = palette.fontFamily
            )
        }

        Spacer(Modifier.height(4.dp))
        ItemDivider(color = palette.borderSubtle, startIndent = 0.dp)

        if (commands.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "未匹配到快捷指令，可尝试 /当前、/队列、/续写、/宝藏、/品味",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                    fontFamily = palette.fontFamily
                )
            }
        } else {
            val safeSelected = selectedIndex.coerceIn(0, commands.lastIndex)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 310.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 4.dp, vertical = 5.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                commands.forEachIndexed { idx, cmd ->
                    val isSelected = idx == safeSelected
                    val rowInteraction = remember(cmd.command) { MutableInteractionSource() }
                    val rowHovered by rowInteraction.collectIsHoveredAsState()
                    LaunchedEffect(rowHovered) {
                        if (rowHovered) onHoverIndex(idx)
                    }
                    val iconBadgeBg = if (isSelected) palette.accentSoft else palette.subtleBg
                    val iconColor = if (isSelected) palette.accentText else palette.textSecondary

                    AuraPopupMenuRow(
                        palette = palette,
                        onClick = { onExecute(cmd) },
                        highlighted = isSelected,
                        interactionSource = rowInteraction,
                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 7.dp)
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(SaltTheme.shapes.medium)
                                    .background(iconBadgeBg)
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) palette.accentBorder else palette.borderSubtle,
                                        shape = SaltTheme.shapes.medium
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                SlashCommandGlyph(type = cmd.icon, color = iconColor, size = 14.dp)
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = cmd.command,
                                        color = if (isSelected) palette.accentText else palette.textPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = palette.fontFamily,
                                        maxLines = 1
                                    )
                                    Text(
                                        text = cmd.title,
                                        color = palette.textPrimary,
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFamily = palette.fontFamily,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = cmd.subtitle,
                                    color = palette.textSecondary,
                                    fontSize = 11.sp,
                                    fontFamily = palette.fontFamily,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(SaltTheme.shapes.small)
                                .background(if (isSelected) palette.accentSoft else palette.subtleBg)
                                .border(
                                    1.dp,
                                    if (isSelected) palette.accentBorder else palette.borderSubtle,
                                    SaltTheme.shapes.small
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = cmd.kind.badgeLabel,
                                color = if (isSelected) palette.accentText else palette.textMuted,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                fontFamily = palette.fontFamily
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SlashCommandGlyph(
    type: SlashCommandIconType,
    color: Color,
    size: androidx.compose.ui.unit.Dp
) {
    when (type) {
        SlashCommandIconType.VINYL -> VinylDiscIcon(color = color, size = size)
        SlashCommandIconType.QUEUE -> QueueListIcon(color = color, size = size)
        SlashCommandIconType.CONTINUE -> SparkleIcon(color = color, size = size)
        SlashCommandIconType.GEM -> GemDiamondIcon(color = color, size = size)
        SlashCommandIconType.TASTE -> EqualizerBarsIcon(color = color, size = size)
        SlashCommandIconType.PLAYLIST -> PlaylistNoteIcon(color = color, size = size)
        SlashCommandIconType.NEW_CHAT -> PlusCircleIcon(color = color, size = size)
    }
}
