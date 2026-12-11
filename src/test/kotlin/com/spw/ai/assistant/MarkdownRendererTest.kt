package com.spw.ai.assistant

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MarkdownRendererTest {

    @Test
    fun `HTML manual exports the bundled content and opens only its local URI`() {
        val directory = TestWorkspace.directory("html-manual-")
        var opened: java.net.URI? = null
        val path = EmbeddedUserManual.open(directory) { opened = it }
        assertEquals(directory.resolve("index.html"), path)
        assertEquals(path.toUri(), opened)
        val html = java.nio.file.Files.readString(path)
        val original = checkNotNull(javaClass.getResourceAsStream("/manual.html")).use { it.readBytes() }
        assertTrue(original.contentEquals(java.nio.file.Files.readAllBytes(path)))
        listOf("AI 能做什么", "原值 → 新值", "API Key", "USERPROFILE", "复制代码").forEach { assertTrue(html.contains(it), it) }
        assertFalse(html.contains("id=\"search\""))
        assertFalse(html.contains("querySelector('#search')"))
        assertFalse(html.contains("__CHAPTERS__"))
        assertFalse(Regex("<(?:script|link|img)[^>]+(?:src|href)=\"https?://").containsMatchIn(html))
        assertTrue(html.contains("default-src 'none'"))
    }

    @Test
    fun `HTML manual launch error preserves the exported file and propagates the failure`() {
        val directory = TestWorkspace.directory("html-manual-open-failure-")
        kotlin.test.assertFailsWith<java.io.IOException> {
            EmbeddedUserManual.open(directory) { throw java.io.IOException("fixture") }
        }
        assertTrue(java.nio.file.Files.readString(directory.resolve("index.html")).startsWith("<!doctype html>"))
    }

    @Test
    fun `parseMarkdownBlocks keeps plain prose as single TextBlock`() {
        val raw = "# 曲库画像\n\n- 华语流行占比 70%\n- **林俊杰** 210 首"
        val blocks = parseMarkdownBlocks(raw)
        assertEquals(1, blocks.size)
        val text = assertIs<MarkdownBlock.TextBlock>(blocks.first())
        assertEquals(raw, text.text)
    }

    @Test
    fun `parseMarkdownBlocks splits prose and pipe table cleanly`() {
        val raw = """
            你的 Top 歌手如下：

            | 歌手 | 曲目数 | 占比 |
            | --- | :---: | ---: |
            | 林俊杰 | 215 | 7.0% |
            | 周杰伦 | 205 | 6.7% |

            以上就是主要偏好。
        """.trimIndent()

        val blocks = parseMarkdownBlocks(raw)
        assertEquals(3, blocks.size)

        val before = assertIs<MarkdownBlock.TextBlock>(blocks[0])
        assertEquals("你的 Top 歌手如下：", before.text)

        val table = assertIs<MarkdownBlock.TableBlock>(blocks[1])
        assertEquals(listOf("歌手", "曲目数", "占比"), table.headers)
        assertEquals(2, table.rows.size)
        assertEquals(listOf("林俊杰", "215", "7.0%"), table.rows[0])
        assertEquals(listOf("周杰伦", "205", "6.7%"), table.rows[1])

        val after = assertIs<MarkdownBlock.TextBlock>(blocks[2])
        assertEquals("以上就是主要偏好。", after.text)
    }

    @Test
    fun `parseMarkdownBlocks supports tables without outer pipes and ignores invalid separators`() {
        val validWithoutOuterPipes = """
            专辑 | 曲数
            --- | ---
            叶惠美 | 11
            七里香 | 10
        """.trimIndent()

        val blocks = parseMarkdownBlocks(validWithoutOuterPipes)
        assertEquals(1, blocks.size)
        val table = assertIs<MarkdownBlock.TableBlock>(blocks.first())
        assertEquals(listOf("专辑", "曲数"), table.headers)
        assertEquals(2, table.rows.size)

        val malformed = """
            不是表格 | 只是竖线
            这行不是分隔符 | abc
        """.trimIndent()
        val malformedBlocks = parseMarkdownBlocks(malformed)
        assertEquals(1, malformedBlocks.size)
        assertIs<MarkdownBlock.TextBlock>(malformedBlocks.first())
    }

    @Test
    fun `parseMarkdownBlocks splits fenced code blocks and keeps pipes inside code`() {
        val raw = """
            前文说明：

            ```json
            {"a": "1 | 2"}
            ```

            后文说明。
        """.trimIndent()

        val blocks = parseMarkdownBlocks(raw)
        assertEquals(3, blocks.size)
        assertEquals("前文说明：", assertIs<MarkdownBlock.TextBlock>(blocks[0]).text)
        val code = assertIs<MarkdownBlock.CodeBlock>(blocks[1])
        assertEquals("json", code.language)
        assertEquals("{\"a\": \"1 | 2\"}", code.code)
        assertEquals("后文说明。", assertIs<MarkdownBlock.TextBlock>(blocks[2]).text)
    }

    @Test
    fun `renderMarkdownAnnotated styles inline code without SpanStyle background overlap`() {
        val palette = SpwPalette(
            isDark = true,
            fontFamily = FontFamily.SansSerif,
            canvasBg = Color(0xFF232323),
            cardBg = Color(0x08FFFFFF),
            popupBg = Color(0xFF222224),
            subtleBg = Color(0x0CFFFFFF),
            hoverBg = Color(0x18FFFFFF),
            inputBg = Color(0x10FFFFFF),
            sidebarSelectedBg = Color(0x14FFFFFF),
            border = Color(0x1AEBEEF1),
            borderSubtle = Color(0x10EBEEF1),
            textPrimary = Color(0xFFEBEEF1),
            textSecondary = Color(0xBFE1E6EB),
            textMuted = Color(0x78E1E6EB),
            accent = Color(0xFF0088FF),
            accentSoft = Color(0x244CC2FF),
            accentBorder = Color(0x554CC2FF),
            accentText = Color(0xFF4CC2FF),
            userBubbleBg = Color(0x260088FF),
            userBubbleBorder = Color(0x4D4CC2FF),
            assistantBubbleBg = Color(0x0EFFFFFF),
            success = Color(0xFF22C55E),
            warn = Color(0xFFF59E0B),
            error = Color(0xFFEF4444),
            errorSoft = Color(0x33EF4444),
            scrim = Color(0x88000000)
        )

        val annotated = renderMarkdownAnnotated("Carpenters 的 `Hurting Each Other`、Taylor 的 `evermore`", palette)
        assertEquals("Carpenters 的 Hurting Each Other、Taylor 的 evermore", annotated.text)
        assertTrue(annotated.spanStyles.isNotEmpty())
        assertTrue(annotated.spanStyles.all { it.item.background == Color.Unspecified })

        val mixed = renderMarkdownAnnotated("存的是 `西班牙语流行音乐`，倾向 `Latin / MandarinPop`。", palette)
        assertEquals("存的是 西班牙语流行音乐，倾向 Latin / MandarinPop。", mixed.text)
        assertTrue(mixed.spanStyles.all { it.item.fontFamily == palette.fontFamily })
        assertTrue(mixed.spanStyles.all { it.item.fontSize == TextUnit.Unspecified })
        assertTrue(mixed.spanStyles.all { it.item.background == Color.Unspecified })
        assertEquals("保留 `反引号` 和 *星号*，内含 a`b。",
            renderMarkdownAnnotated("保留 \\`反引号\\` 和 \\*星号\\*，内含 ``a`b``。", palette).text)
        assertEquals("前 中间 后", renderMarkdownAnnotated("前** 中间 **后", palette).text)
    }

    @Test
    fun `splitMarkdownParagraphs separates paragraphs on blank lines for incremental caching`() {
        val raw = "# 曲库画像\n\n第一段第一行\n第一段第二行\n\n\n- 列表项一\n- 列表项二"
        val paragraphs = splitMarkdownParagraphs(raw)
        assertEquals(3, paragraphs.size)
        assertEquals("# 曲库画像", paragraphs[0])
        assertEquals("第一段第一行\n第一段第二行", paragraphs[1])
        assertEquals("- 列表项一\n- 列表项二", paragraphs[2])
    }

    @Test
    fun `renderMarkdownAnnotated supports ordered lists strikethrough and safe links`() {
        val palette = SpwPalette(
            isDark = true,
            fontFamily = FontFamily.SansSerif,
            canvasBg = Color(0xFF232323),
            cardBg = Color(0x08FFFFFF),
            popupBg = Color(0xFF222224),
            subtleBg = Color(0x0CFFFFFF),
            hoverBg = Color(0x18FFFFFF),
            inputBg = Color(0x10FFFFFF),
            sidebarSelectedBg = Color(0x14FFFFFF),
            border = Color(0x1AEBEEF1),
            borderSubtle = Color(0x10EBEEF1),
            textPrimary = Color(0xFFEBEEF1),
            textSecondary = Color(0xBFE1E6EB),
            textMuted = Color(0x78E1E6EB),
            accent = Color(0xFF0088FF),
            accentSoft = Color(0x244CC2FF),
            accentBorder = Color(0x554CC2FF),
            accentText = Color(0xFF4CC2FF),
            userBubbleBg = Color(0x260088FF),
            userBubbleBorder = Color(0x4D4CC2FF),
            assistantBubbleBg = Color(0x0EFFFFFF),
            success = Color(0xFF22C55E),
            warn = Color(0xFFF59E0B),
            error = Color(0xFFEF4444),
            errorSoft = Color(0x33EF4444),
            scrim = Color(0x88000000)
        )

        val ordered = renderMarkdownAnnotated("1. 第一首\n  2. 第二首", palette)
        assertEquals("1. 第一首\n  2. 第二首", ordered.text)
        assertTrue(ordered.spanStyles.any { it.item.color == palette.accent })

        val struck = renderMarkdownAnnotated("保留 ~~旧版编曲~~ 新版编曲", palette)
        assertEquals("保留 旧版编曲 新版编曲", struck.text)
        assertTrue(struck.spanStyles.any { it.item.textDecoration == TextDecoration.LineThrough })

        val safeLink = renderMarkdownAnnotated("参考 [维基百科](https://zh.wikipedia.org/wiki/Music)", palette)
        assertEquals("参考 维基百科", safeLink.text)
        val linkAnnotations = safeLink.getLinkAnnotations(0, safeLink.length)
        assertEquals(1, linkAnnotations.size)
        val urlAnnotation = assertIs<LinkAnnotation.Url>(linkAnnotations.first().item)
        assertEquals("https://zh.wikipedia.org/wiki/Music", urlAnnotation.url)

        val unsafeLink = renderMarkdownAnnotated("恶意 [点击](javascript:alert(1)) 与 [本地](file:///C:/test)", palette)
        assertTrue(unsafeLink.getLinkAnnotations(0, unsafeLink.length).isEmpty())
        assertTrue(unsafeLink.text.contains("[点击](javascript:alert(1))"))
        assertTrue(unsafeLink.text.contains("[本地](file:///C:/test)"))
        assertTrue(isSafeWebLinkUrl("https://example.com/a?b=1"))
        assertTrue(isSafeWebLinkUrl("http://example.com"))
        assertFalse(isSafeWebLinkUrl("javascript:alert(1)"))
        assertFalse(isSafeWebLinkUrl("file:///etc/passwd"))
    }
}
