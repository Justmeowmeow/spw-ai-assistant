package com.spw.ai.assistant

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(UnstableSaltUiApi::class)
@Composable
internal fun PendingHostActionCard(
    action: PendingHostAction,
    palette: SpwPalette,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    onReviseMetadata: ((List<MetadataEdit>, (String?) -> Unit) -> Unit)? = null,
    coverPreviewLoader: (PendingHostAction) -> String = { it.coverPreview }
) {
    val metadata = action.toolName == "edit_track_metadata" || action.metadataPreview.isNotEmpty()
    val reviewed = action.reviewDetails.isNotBlank() || action.coverPreview.isNotBlank() || action.coverPreviewReference.isNotBlank()
    val collapsible = metadata || reviewed
    var expanded by remember(action.id) { mutableStateOf(false) }
    var showPaths by remember(action.id) { mutableStateOf(false) }
    var editingMetadata by remember(action.id) { mutableStateOf(false) }
    val headerInteraction = remember(action.id) { MutableInteractionSource() }
    val borderColor = when (action.status) {
        PendingHostActionStatus.PENDING -> palette.warn.copy(alpha = 0.45f)
        PendingHostActionStatus.EXECUTING -> palette.accentBorder
        PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN -> palette.warn.copy(alpha = 0.45f)
        PendingHostActionStatus.EXECUTED -> palette.success.copy(alpha = 0.4f)
        PendingHostActionStatus.FAILED -> palette.error.copy(alpha = 0.45f)
        PendingHostActionStatus.CANCELLED -> palette.border
    }
    val bgColor = when (action.status) {
        PendingHostActionStatus.PENDING -> palette.warn.copy(alpha = if (palette.isDark) 0.10f else 0.08f)
        PendingHostActionStatus.EXECUTING -> palette.accentSoft
        PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN -> palette.subtleBg
        PendingHostActionStatus.EXECUTED -> palette.success.copy(alpha = if (palette.isDark) 0.09f else 0.07f)
        PendingHostActionStatus.FAILED -> palette.errorSoft
        PendingHostActionStatus.CANCELLED -> palette.subtleBg
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.large,
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().then(if (collapsible && !editingMetadata)
                    Modifier.clickable(interactionSource = headerInteraction, indication = null) { expanded = !expanded } else Modifier),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = action.title,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = palette.fontFamily
                )
                val badgeText = when (action.status) {
                    PendingHostActionStatus.PENDING -> "待确认"
                    PendingHostActionStatus.EXECUTING -> "执行中"
                    PendingHostActionStatus.EXPIRED -> "已失效"
                    PendingHostActionStatus.UNKNOWN -> "结果待核实"
                    PendingHostActionStatus.EXECUTED -> "已执行"
                    PendingHostActionStatus.CANCELLED -> "已取消"
                    PendingHostActionStatus.FAILED -> "执行失败"
                }
                val badgeColor = when (action.status) {
                    PendingHostActionStatus.PENDING -> palette.warn
                    PendingHostActionStatus.EXECUTING -> palette.accentText
                    PendingHostActionStatus.EXPIRED, PendingHostActionStatus.UNKNOWN -> palette.warn
                    PendingHostActionStatus.EXECUTED -> palette.success
                    PendingHostActionStatus.CANCELLED -> palette.textMuted
                    PendingHostActionStatus.FAILED -> palette.error
                }
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = palette.fontFamily
                )
                if (collapsible) Box(Modifier.padding(start = 8.dp)) {
                    ChevronIcon(expanded = expanded, color = palette.textMuted)
                }
            }

            if (!metadata) Text(
                text = if (reviewed) action.summary.lineSequence().first().take(180) +
                    if (action.resultMessage.isNotBlank()) "\n展开查看结果与原操作范围。" else ""
                    else action.resultMessage.ifBlank { action.summary },
                color = palette.textSecondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontFamily = palette.fontFamily
            )

            if (reviewed) AnimatedVisibility(visibleState = auraVisibilityState(expanded),
                enter = fadeIn(auraTween(140)) + expandVertically(auraTween(160)),
                exit = shrinkVertically(auraTween(130)) + fadeOut(auraTween(110))) {
                Column(Modifier.fillMaxWidth().heightIn(max = ChatTrackListMaxHeight).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ChatSelectionContainer(palette) { Text(action.summary, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily) }
                    if (action.coverPreview.isNotBlank() || action.coverPreviewReference.isNotBlank()) {
                        CoverPreviewArtwork(action, expanded, coverPreviewLoader)
                    }
                    ChatSelectionContainer(palette) { Text(action.reviewDetails, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily) }
                    if (action.resultMessage.isNotBlank()) ChatSelectionContainer(palette) { Text(action.resultMessage,
                        color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily) }
                }
            }

            if (metadata) {
                val fields = action.metadataPreview.flatMap { it.changes }.map { it.field.label }.distinct()
                val result = action.metadataResult
                val summary = result?.tracks?.groupingBy { it.status }?.eachCount()?.let { counts ->
                    MetadataWriteStatus.entries.mapNotNull { status -> counts[status]?.let { "${status.label} $it 首" } }.joinToString(" · ")
                } ?: if (fields.isEmpty()) "展开查看修改详情" else "修改${fields.joinToString("、")}；其他标签与封面保留。"
                Text(summary, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily)
                if (result?.refreshMessage?.isNotBlank() == true) Text("曲库刷新未完成，展开查看详情。",
                    color = palette.warn, fontSize = 12.sp, fontFamily = palette.fontFamily)
                AnimatedVisibility(visibleState = auraVisibilityState(expanded && !editingMetadata),
                    enter = fadeIn(auraTween(140)) + expandVertically(auraTween(160)),
                    exit = shrinkVertically(auraTween(130)) + fadeOut(auraTween(110))) {
                    Column(Modifier.fillMaxWidth().heightIn(max = ChatTrackListMaxHeight).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (action.metadataPreview.isEmpty()) {
                            ChatSelectionContainer(palette) { Text(action.summary, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily) }
                        } else {
                            GhostButton(if (showPaths) "隐藏文件路径" else "显示文件路径", palette, onClick = { showPaths = !showPaths })
                            ChatSelectionContainer(palette) {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    action.metadataPreview.forEach { track ->
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text("《${track.title}》${track.artist.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}",
                                                color = palette.textPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium, fontFamily = palette.fontFamily)
                                            track.changes.forEach { change ->
                                                Text("${change.field.label}：${metadataDisplayValue(change.before)} → ${change.after.ifEmpty { "清空" }}",
                                                    color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily)
                                            }
                                            result?.tracks?.firstOrNull { it.index == track.index }?.let { outcome ->
                                                val color = when (outcome.status) {
                                                    MetadataWriteStatus.VERIFIED -> palette.success
                                                    MetadataWriteStatus.FAILED -> palette.error
                                                    MetadataWriteStatus.UNKNOWN -> palette.warn
                                                    MetadataWriteStatus.NOT_EXECUTED -> palette.textMuted
                                                }
                                                Text(if (outcome.status == MetadataWriteStatus.VERIFIED) outcome.status.label
                                                    else "${outcome.status.label} · ${outcome.message}",
                                                    color = color, fontSize = 11.sp, lineHeight = 17.sp, fontFamily = palette.fontFamily)
                                            }
                                            if (showPaths) Text(track.path, color = palette.textMuted, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = palette.fontFamily)
                                        }
                                    }
                                }
                            }
                        }
                        val resultDetail = result?.refreshMessage ?: action.resultMessage
                            .takeUnless { action.status == PendingHostActionStatus.EXECUTED }.orEmpty()
                        if (resultDetail.isNotBlank()) ChatSelectionContainer(palette) {
                            Text(resultDetail, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp, fontFamily = palette.fontFamily)
                        }
                    }
                }
                if (action.status == PendingHostActionStatus.PENDING) Text(
                    if (action.toolName == "timer") "确认后开始计时，到期写入音频文件；批量操作不支持跨文件撤销。"
                    else "确认后直接写入音频文件；批量操作不支持跨文件撤销。",
                    color = palette.textMuted, fontSize = 11.sp, lineHeight = 16.sp, fontFamily = palette.fontFamily)
            }

            if (action.status == PendingHostActionStatus.PENDING && editingMetadata && onReviseMetadata != null) {
                MetadataPreviewEditor(action.metadataPreview, palette, onReviseMetadata, onCancel = { editingMetadata = false })
            }
            if (action.status == PendingHostActionStatus.PENDING && !editingMetadata) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SoftTagButton(
                        fontFamily = palette.fontFamily,
                        text = "确认执行",
                        bg = palette.error,
                        fg = Color.White,
                        borderColor = null,
                        onClick = onConfirm
                    )
                    GhostButton("取消", palette, onClick = onCancel)
                    if (action.metadataPreview.isNotEmpty() && onReviseMetadata != null)
                        GhostButton("修改预览", palette, onClick = {
                            expanded = false
                            editingMetadata = true
                        })
                }
            }
        }
    }
}

@Composable
private fun CoverPreviewArtwork(action: PendingHostAction, expanded: Boolean, loader: (PendingHostAction) -> String) {
    val currentLoader by rememberUpdatedState(loader)
    var artwork by remember(action.coverPreview, action.coverPreviewReference) {
        mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null)
    }
    LaunchedEffect(expanded, action.coverPreview, action.coverPreviewReference) {
        artwork = null
        if (expanded) artwork = withContext(Dispatchers.IO) {
            val encoded = currentLoader(action)
            if (encoded.isEmpty()) return@withContext null
            try {
                org.jetbrains.skia.Image.makeFromEncoded(java.util.Base64.getDecoder().decode(encoded)).toComposeImageBitmap()
            } catch (error: IllegalArgumentException) {
                AuraLog.warnOnce("preview-decode", "封面预览无法显示，审阅文字仍保留（${error.javaClass.simpleName}）")
                null
            }
        }
    }
    artwork?.let { androidx.compose.foundation.Image(it, "封面预览", Modifier.size(192.dp), contentScale = ContentScale.Fit) }
}
