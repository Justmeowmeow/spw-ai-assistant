@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.test.*

class CollaborativeUiTest {
    private fun palette(dark: Boolean): SpwPalette = Class.forName("com.spw.ai.assistant.AiThemeKt")
        .getDeclaredField(if (dark) "DarkSpwPalette" else "LightSpwPalette").apply { isAccessible = true }.get(null) as SpwPalette

    private fun P1UiProbeTest.Harness.edit(before: String, after: String) {
        val field = nodes().first { it.config.getOrNull(SemanticsProperties.EditableText)?.text == before }
        assertTrue(field.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(after)))
        repeat(4) { frame() }
    }

    @Test
    fun `metadata editor excludes a song edits values and never confirms while editing`() {
        val dir = TestWorkspace.directory("collaborative-preview-ui")
        for (dark in listOf(false, true)) {
            val palette = palette(dark)
            var edits: List<MetadataEdit>? = null
            var confirms = 0
            val action = PendingHostAction(toolName = "edit_track_metadata", title = "编辑 2 首歌曲的文件标签", summary = "逐首核对后执行", argsJson = "{}",
                metadataPreview = listOf(
                    MetadataTrackPreview(1, "雨夜", "Artist", "C:/fixture/1.flac", listOf(MetadataFieldChange(MetadataField.YEAR, listOf("2020"), "2025"))),
                    MetadataTrackPreview(2, "现场", "Artist", "C:/fixture/2.flac", listOf(MetadataFieldChange(MetadataField.TITLE, listOf("Live"), "New title")))))
            P1UiProbeTest.Harness(IntSize(820, 780)).use { h ->
                h.scene.setContent {
                    CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                        Box(Modifier.fillMaxSize().background(palette.canvasBg).padding(20.dp)) {
                            PendingHostActionCard(action, palette, onConfirm = { confirms++ }, onCancel = {},
                                onReviseMetadata = { requested, complete -> edits = requested; complete(null) })
                        }
                    }
                }
                repeat(6) { h.frame() }
                h.click("修改预览")
                assertFalse(h.nodes().any { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "确认执行" } == true })
                val selected = h.nodes().filter { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "✓ 已选择" } == true }
                h.click(selected.last().boundsInRoot.center)
                h.edit("2025", "2024")
                h.capture(dir.resolve("metadata-edit-${if (dark) "dark" else "light"}.png"), IntSize(820, 780))
                h.click("保存修改并预览")
                assertEquals(listOf(MetadataEdit(1, mapOf(MetadataField.YEAR to "2024"))), edits)
                assertEquals(0, confirms)
            }
        }
    }

    @Test
    fun `empty selection and rejected changes preserve the editor and its draft`() {
        val preview = listOf(MetadataTrackPreview(1, "歌曲", "Artist", "fixture", listOf(MetadataFieldChange(MetadataField.YEAR, emptyList(), "2025"))))
        var calls = 0
        P1UiProbeTest.Harness(IntSize(820, 600)).use { h ->
            h.scene.setContent {
                MetadataPreviewEditor(preview, palette(false), onSave = { _, complete -> calls++; complete("年份请使用四位数字") }, onCancel = {})
            }
            repeat(6) { h.frame() }
            h.click("✓ 已选择")
            h.click("保存修改并预览")
            assertEquals(0, calls)
            h.text("请至少选择一首歌曲；放弃全部修改可取消原操作。")
            h.click("已排除")
            h.edit("2025", "invalid")
            h.click("保存修改并预览")
            h.text("年份请使用四位数字")
            assertTrue(h.nodes().any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "invalid" })
        }
    }

    @Test
    fun `local memory panel supports multiline editing and clearing only on explicit save in both themes`() {
        val dir = TestWorkspace.directory("personal-preferences-ui")
        for (dark in listOf(false, true)) {
            var text by mutableStateOf("工作时只听纯音乐")
            var saved = ""
            P1UiProbeTest.Harness(IntSize(820, 650)).use { h ->
                h.scene.setContent {
                    Box(Modifier.fillMaxSize().background(palette(dark).canvasBg).padding(20.dp)) {
                        PersonalPreferencesPanel(text, { text = it }, true, false, "", palette(dark)) { saved = text }
                    }
                }
                repeat(6) { h.frame() }
                h.edit(text, "工作时只听纯音乐\n保留艺术家原名")
                assertEquals("", saved)
                h.capture(dir.resolve("preferences-${if (dark) "dark" else "light"}.png"), IntSize(820, 650))
                h.click("保存记忆")
                assertEquals("工作时只听纯音乐\n保留艺术家原名", saved)
                h.click("清空内容")
                assertEquals("", text)
                assertEquals("工作时只听纯音乐\n保留艺术家原名", saved)
                h.click("保存记忆")
                assertEquals("", saved)
            }
        }
    }
}
