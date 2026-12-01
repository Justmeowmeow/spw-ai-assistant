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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun SessionHistoryMenu(
    sessions: List<ChatSession>,
    activeSessionId: String,
    palette: SpwPalette,
    onSelect: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onNewSession: () -> Unit,
    modifier: Modifier = Modifier
) {
    var searchQuery by remember { mutableStateOf("") }
    var renamingSessionId by remember { mutableStateOf<String?>(null) }
    var renameDraft by remember { mutableStateOf("") }

    val filteredSessions = remember(sessions, searchQuery) {
        filterChatSessions(sessions, searchQuery)
    }

    Column(
        modifier = modifier
            .width(316.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(palette.popupBg)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {}
            )
            .padding(vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            BasicText(
                text = "历史会话${if (sessions.isNotEmpty()) " (${sessions.size})" else ""}",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            )
            val newInteraction = remember { MutableInteractionSource() }
            val newHovered by newInteraction.collectIsHoveredAsState()
            BasicText(
                text = "+ 新对话",
                style = TextStyle(
                    fontFamily = palette.fontFamily,
                    color = if (newHovered) palette.textPrimary else palette.accentText,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .hoverable(interactionSource = newInteraction)
                    .clickable(onClick = onNewSession)
                    .padding(horizontal = 6.dp, vertical = 2.dp)
            )
        }

        if (sessions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(palette.inputBg)
                    .border(1.dp, palette.borderSubtle, RoundedCornerShape(8.dp))
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                SearchGlassIcon(color = palette.textMuted, size = 12.dp)
                Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (searchQuery.isEmpty()) {
                        BasicText(
                            text = "搜索会话标题或对话内容...",
                            style = TextStyle(
                                fontFamily = palette.fontFamily,
                                color = palette.textMuted,
                                fontSize = 11.5.sp
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    BasicTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 12.sp
                        ),
                        cursorBrush = SolidColor(if (palette.isDark) Color.White else palette.accent),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (searchQuery.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(16.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { searchQuery = "" },
                        contentAlignment = Alignment.Center
                    ) {
                        CloseCrossIcon(color = palette.textMuted, size = 8.dp)
                    }
                }
            }
        }

        Spacer(Modifier.height(3.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(palette.borderSubtle)
        )

        if (filteredSessions.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                BasicText(
                    text = if (sessions.isEmpty()) "暂无已保存的历史会话" else "未找到匹配的历史会话",
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textMuted,
                        fontSize = 12.sp
                    )
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                filteredSessions.forEach { session ->
                    val isActive = session.id == activeSessionId
                    val isRenaming = renamingSessionId == session.id
                    val rowInteraction = remember(session.id) { MutableInteractionSource() }
                    val rowHovered by rowInteraction.collectIsHoveredAsState()
                    val renameInteraction = remember(session.id) { MutableInteractionSource() }
                    val renameHovered by renameInteraction.collectIsHoveredAsState()
                    val delInteraction = remember(session.id) { MutableInteractionSource() }
                    val delHovered by delInteraction.collectIsHoveredAsState()

                    val rowBg = when {
                        isRenaming -> palette.subtleBg
                        rowHovered -> palette.hoverBg
                        isActive -> palette.subtleBg
                        else -> Color.Transparent
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(rowBg)
                            .hoverable(interactionSource = rowInteraction)
                            .clickable(enabled = !isRenaming) { onSelect(session.id) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(if (isActive) palette.accent else Color.Transparent)
                            )
                            if (isRenaming) {
                                BasicTextField(
                                    value = renameDraft,
                                    onValueChange = { renameDraft = it },
                                    singleLine = true,
                                    textStyle = TextStyle(
                                        fontFamily = palette.fontFamily,
                                        color = palette.textPrimary,
                                        fontSize = 12.5.sp
                                    ),
                                    cursorBrush = SolidColor(if (palette.isDark) Color.White else palette.accent),
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(palette.inputBg)
                                        .border(1.dp, palette.accentBorder, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 4.dp)
                                        .onPreviewKeyEvent { event ->
                                            if (event.type == KeyEventType.KeyDown) {
                                                when (event.key) {
                                                    Key.Enter, Key.NumPadEnter -> {
                                                        val trimmed = renameDraft.trim()
                                                        if (trimmed.isNotEmpty()) {
                                                            onRename(session.id, trimmed)
                                                        }
                                                        renamingSessionId = null
                                                        true
                                                    }

                                                    Key.Escape -> {
                                                        renamingSessionId = null
                                                        true
                                                    }

                                                    else -> false
                                                }
                                            } else {
                                                false
                                            }
                                        }
                                )
                            } else {
                                Column(modifier = Modifier.weight(1f)) {
                                    BasicText(
                                        text = session.title.ifBlank { LocalDataStore.DEFAULT_SESSION_TITLE },
                                        style = TextStyle(
                                            fontFamily = palette.fontFamily,
                                            color = palette.textPrimary,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val turnCount = session.displayMessages.count { it.role == "user" }
                                    val meta = buildString {
                                        append(formatSessionTime(session.updatedAtMs))
                                        if (turnCount > 0) append(" · $turnCount 轮")
                                    }
                                    BasicText(
                                        text = meta,
                                        style = TextStyle(
                                            fontFamily = palette.fontFamily,
                                            color = palette.textMuted,
                                            fontSize = 11.sp
                                        ),
                                        maxLines = 1
                                    )
                                }
                            }
                        }

                        if (isRenaming) {
                            Spacer(Modifier.width(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(palette.accentSoft)
                                        .clickable {
                                            val trimmed = renameDraft.trim()
                                            if (trimmed.isNotEmpty()) {
                                                onRename(session.id, trimmed)
                                            }
                                            renamingSessionId = null
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    CheckMarkIcon(color = palette.accentText, size = 11.dp)
                                }
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .clickable { renamingSessionId = null },
                                    contentAlignment = Alignment.Center
                                ) {
                                    CloseCrossIcon(color = palette.textMuted, size = 9.dp)
                                }
                            }
                        } else if (rowHovered || renameHovered || delHovered) {
                            Spacer(Modifier.width(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (renameHovered) palette.subtleBg else Color.Transparent)
                                        .hoverable(interactionSource = renameInteraction)
                                        .clickable {
                                            renameDraft = session.title.ifBlank { LocalDataStore.DEFAULT_SESSION_TITLE }
                                            renamingSessionId = session.id
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    EditPencilIcon(
                                        color = if (renameHovered) palette.textPrimary else palette.textMuted,
                                        size = 11.dp
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(22.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(if (delHovered) palette.errorSoft else Color.Transparent)
                                        .hoverable(interactionSource = delInteraction)
                                        .clickable { onDelete(session.id) },
                                    contentAlignment = Alignment.Center
                                ) {
                                    CloseCrossIcon(
                                        color = if (delHovered) palette.error else palette.textMuted,
                                        size = 9.dp
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun filterChatSessions(sessions: List<ChatSession>, query: String): List<ChatSession> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return sessions
    return sessions.filter { session ->
        session.title.lowercase().contains(q) ||
            session.displayMessages.any { msg -> msg.content.lowercase().contains(q) }
    }
}

private val SESSION_TIME_HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
private val SESSION_DATE_MMDD: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")

internal fun formatSessionTime(epochMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (epochMs <= 0L) return ""
    val diffSec = ((nowMs - epochMs) / 1000L).coerceAtLeast(0L)
    if (diffSec < 60L) return "刚刚"
    if (diffSec < 3600L) return "${diffSec / 60L} 分钟前"
    val zone = ZoneId.systemDefault()
    val dt = Instant.ofEpochMilli(epochMs).atZone(zone)
    val today = LocalDate.now(zone)
    return if (dt.toLocalDate() == today) {
        "今天 ${dt.format(SESSION_TIME_HHMM)}"
    } else {
        dt.format(SESSION_DATE_MMDD)
    }
}
