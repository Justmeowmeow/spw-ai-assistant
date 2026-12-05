package com.spw.ai.assistant

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MetadataPreviewEditor(
    preview: List<MetadataTrackPreview>,
    palette: SpwPalette,
    onSave: (List<MetadataEdit>, (String?) -> Unit) -> Unit,
    onCancel: () -> Unit
) {
    var selected by remember { mutableStateOf(preview.map { it.index }.toSet()) }
    var values by remember { mutableStateOf(preview.flatMap { track ->
        track.changes.map { (track.index to it.field) to it.after }
    }.toMap()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText("排除不需要修改的歌曲，或直接调整新值。保存后核对新预览，再确认执行。",
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 12.sp))
        Column(Modifier.fillMaxWidth().heightIn(max = ChatTrackListMaxHeight).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            preview.forEach { track ->
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton(if (track.index in selected) "✓ 已选择" else "已排除", palette,
                            selected = track.index in selected, onClick = {
                                if (!busy) selected = if (track.index in selected) selected - track.index else selected + track.index
                            })
                        BasicText("#${track.index} 《${track.title}》", modifier = Modifier.weight(1f),
                            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary, fontSize = 12.sp))
                    }
                    if (track.index in selected) track.changes.forEach { change ->
                        BasicText("${change.field.label} · 原值：${metadataDisplayValue(change.before)}",
                            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 11.sp))
                        val key = track.index to change.field
                        CompactTextField(values.getValue(key), { if (!busy) values = values + (key to it) }, "留空表示清空", palette,
                            singleLine = change.field != MetadataField.COMMENT)
                    }
                }
            }
        }
        if (error.isNotEmpty()) BasicText(error,
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.error, fontSize = 12.sp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(if (busy) "正在生成新预览…" else "保存修改并预览", palette, onClick = {
                if (!busy) {
                    if (selected.isEmpty()) error = "请至少选择一首歌曲；放弃全部修改可取消原操作。"
                    else {
                        val edits = preview.filter { it.index in selected }.map { track ->
                            MetadataEdit(track.index, track.changes.associate { it.field to values.getValue(track.index to it.field) })
                        }
                        busy = true
                        error = ""
                        onSave(edits) { failure ->
                            busy = false
                            if (failure == null) onCancel() else error = failure
                        }
                    }
                }
            })
            GhostButton("返回原预览", palette, onClick = { if (!busy) onCancel() })
        }
    }
}

@Composable
internal fun PersonalPreferencesPanel(
    text: String,
    onChange: (String) -> Unit,
    ready: Boolean,
    busy: Boolean,
    feedback: String,
    palette: SpwPalette,
    modifier: Modifier = Modifier,
    onSave: () -> Unit
) {
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText("本地记忆", style = TextStyle(fontFamily = palette.fontFamily, color = palette.textPrimary, fontSize = 15.sp))
        BasicText("在这里编辑你希望 Aura 记住的选歌与整理偏好，每行一条。保存后跨会话与模型预设共用；删除某一行即可忘记对应内容。",
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 12.sp, lineHeight = 18.sp))
        BasicText("仅保存你明确指定的规则，不根据听歌、移除歌曲等行为自动推断。规则会随之后的对话发送给所选模型服务；本轮明确要求优先。",
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted, fontSize = 12.sp, lineHeight = 18.sp))
        CompactTextField(text, { if (ready && !busy) onChange(it) }, "例如：工作时只推荐纯音乐\n标签整理保留艺术家的英文原名", palette, singleLine = false)
        BasicText("${text.lineSequence().count { it.isNotBlank() }} / 50 条 · 每条最多 500 字，合计最多 8000 字",
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted, fontSize = 11.sp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GhostButton(if (busy) "正在保存…" else "保存记忆", palette, onClick = { if (ready && !busy) onSave() })
            GhostButton("清空内容", palette, onClick = { if (ready && !busy) onChange("") })
        }
        BasicText("编辑和清空仅修改草稿，点击「保存记忆」后生效。",
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textMuted, fontSize = 12.sp))
        if (feedback.isNotEmpty()) BasicText(feedback,
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.textSecondary, fontSize = 12.sp))
        if (!ready) BasicText("记忆尚未加载或文件不可读，暂时不能修改。",
            style = TextStyle(fontFamily = palette.fontFamily, color = palette.warn, fontSize = 12.sp))
    }
}
