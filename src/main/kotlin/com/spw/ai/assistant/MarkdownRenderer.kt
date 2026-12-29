package com.spw.ai.assistant

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Card
import com.moriafly.salt.ui.ItemDivider
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import com.moriafly.salt.ui.UnstableSaltUiApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.net.URI
import kotlinx.coroutines.delay

internal sealed interface MarkdownBlock {
    data class TextBlock(val text: String) : MarkdownBlock
    data class CodeBlock(val code: String, val language: String = "") : MarkdownBlock
    data class TableBlock(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
}

@Composable
internal fun MarkdownContent(
    raw: String,
    palette: SpwPalette,
    modifier: Modifier = Modifier,
    compact: Boolean = false
) {
    val blocks = remember(raw) { parseMarkdownBlocks(raw) }
    val codeBlockBg = if (palette.isDark) Color(0x14FFFFFF) else Color(0x0A000000)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.TextBlock -> {
                    val paragraphs = remember(block.text) { splitMarkdownParagraphs(block.text) }
                    paragraphs.forEach { paragraph ->
                        val rendered = remember(paragraph, palette) {
                            renderMarkdownAnnotated(paragraph, palette)
                        }
                        Text(
                            text = rendered,
                            modifier = Modifier.widthIn(max = ChatTextMaxWidth).fillMaxWidth(),
                            color = palette.textPrimary,
                            fontSize = if (compact) 12.sp else 14.sp,
                            lineHeight = if (compact) 18.sp else 23.sp,
                            fontFamily = palette.fontFamily
                        )
                    }
                }

                is MarkdownBlock.CodeBlock -> {
                    MarkdownCodeBlockView(
                        code = block.code,
                        language = block.language,
                        palette = palette,
                        codeBg = codeBlockBg
                    )
                }

                is MarkdownBlock.TableBlock -> {
                    MarkdownTableView(
                        headers = block.headers,
                        rows = block.rows,
                        palette = palette
                    )
                }
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun MarkdownCodeBlockView(
    code: String,
    language: String,
    palette: SpwPalette,
    codeBg: Color
) {
    var copied by remember(code) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800L)
            copied = false
        }
    }
    val copyInteraction = remember(code) { MutableInteractionSource() }
    val copyHovered by copyInteraction.collectIsHoveredAsState()

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.large,
        color = codeBg,
        border = BorderStroke(Dp.Hairline, palette.borderSubtle)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = language.ifBlank { "代码" },
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = FontFamily.Monospace
                )
                Row(
                    modifier = Modifier
                        .clip(SaltTheme.shapes.small)
                        .background(if (copyHovered) palette.hoverBg else Color.Transparent)
                        .hoverable(interactionSource = copyInteraction)
                        .clickable {
                            runCatching {
                                Toolkit.getDefaultToolkit().systemClipboard
                                    .setContents(StringSelection(code), null)
                                copied = true
                                WorkshopApi.ui.toast("已复制代码", WorkshopApi.Ui.ToastType.Success)
                            }
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (copied) {
                        CheckMarkIcon(color = palette.success, size = 12.dp)
                    } else {
                        CopySquareIcon(
                            color = if (copyHovered) palette.textPrimary else palette.textMuted,
                            size = 12.dp
                        )
                    }
                    Text(
                        text = if (copied) "已复制" else "复制",
                        color = if (copied) palette.success else if (copyHovered) palette.textPrimary else palette.textMuted,
                        fontSize = 11.sp,
                        fontFamily = palette.fontFamily
                    )
                }
            }
            ItemDivider(color = palette.borderSubtle, startIndent = 0.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 9.dp)
            ) {
                Text(
                    text = code,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    fontFamily = FontFamily.Monospace,
                    softWrap = false
                )
            }
        }
    }
}

@OptIn(UnstableSaltUiApi::class)
@Composable
private fun MarkdownTableView(
    headers: List<String>,
    rows: List<List<String>>,
    palette: SpwPalette
) {
    val colCount = maxOf(headers.size, rows.maxOfOrNull { it.size } ?: 0).coerceAtLeast(1)
    // 第一列文字通常偏长（如曲风/歌名），在 3+ 列时适当分配更宽的权重，保证排版舒展
    val weights = remember(colCount, headers, rows) {
        if (colCount <= 2) {
            List(colCount) { 1f }
        } else {
            List(colCount) { idx ->
                val maxLen = maxOf(
                    headers.getOrNull(idx)?.length ?: 0,
                    rows.maxOfOrNull { it.getOrNull(idx)?.length ?: 0 } ?: 0
                )
                when {
                    maxLen >= 14 -> 2.1f
                    maxLen >= 8 -> 1.4f
                    else -> 0.85f
                }
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = SaltTheme.shapes.large,
        color = palette.cardBg,
        border = BorderStroke(1.dp, palette.border)
    ) {
        // 表头行
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(palette.subtleBg)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            for (c in 0 until colCount) {
                val cell = headers.getOrNull(c).orEmpty()
                val styled = remember(cell, palette) {
                    buildAnnotatedString { appendInlineMarkdown(cell, palette) }
                }
                Text(
                    text = styled,
                    color = palette.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 19.sp,
                    fontFamily = palette.fontFamily,
                    modifier = Modifier.weight(weights[c])
                )
            }
        }

        // 数据行
        rows.forEachIndexed { rIdx, row ->
            ItemDivider(color = palette.borderSubtle, startIndent = 0.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (rIdx % 2 == 1) palette.assistantBubbleBg else palette.cardBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (c in 0 until colCount) {
                    val cell = row.getOrNull(c).orEmpty()
                    val styled = remember(cell, palette) {
                        buildAnnotatedString { appendInlineMarkdown(cell, palette) }
                    }
                    Text(
                        text = styled,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        fontFamily = palette.fontFamily,
                        modifier = Modifier.weight(weights[c])
                    )
                }
            }
        }
    }
}

internal fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val lines = raw.replace("\r\n", "\n").split("\n")
    val blocks = mutableListOf<MarkdownBlock>()
    val textBuf = mutableListOf<String>()
    var i = 0

    fun flushText() {
        if (textBuf.isNotEmpty()) {
            val joined = textBuf.joinToString("\n").trim('\n')
            if (joined.isNotBlank()) {
                blocks.add(MarkdownBlock.TextBlock(joined))
            }
            textBuf.clear()
        }
    }

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        if (trimmed.startsWith("```")) {
            flushText()
            val language = trimmed.removePrefix("```").trim()
            i++
            val codeLines = mutableListOf<String>()
            while (i < lines.size) {
                if (lines[i].trim().startsWith("```")) {
                    i++
                    break
                }
                codeLines.add(lines[i])
                i++
            }
            val codeText = codeLines.joinToString("\n").trimEnd('\n')
            if (codeText.isNotEmpty() || language.isNotEmpty()) {
                blocks.add(MarkdownBlock.CodeBlock(code = codeText, language = language))
            }
            continue
        }
        if (i + 1 < lines.size && isTableRow(trimmed) && isTableSeparator(lines[i + 1].trim())) {
            flushText()
            val headers = splitTableRow(trimmed)
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size) {
                val rTrim = lines[i].trim()
                if (rTrim.isEmpty() || !isTableRow(rTrim)) break
                rows.add(splitTableRow(rTrim))
                i++
            }
            blocks.add(MarkdownBlock.TableBlock(headers, rows))
            continue
        }
        textBuf.add(line)
        i++
    }
    flushText()
    return blocks
}

private fun isTableRow(trimmed: String): Boolean {
    if (!trimmed.contains('|')) return false
    val cells = splitTableRow(trimmed)
    return cells.size >= 2
}

private fun isTableSeparator(trimmed: String): Boolean {
    if (!trimmed.contains('|') || !trimmed.contains('-')) return false
    val parts = trimmed.trim('|').split('|').map { it.trim() }
    if (parts.size < 2) return false
    return parts.all { p -> p.isNotEmpty() && p.all { it == '-' || it == ':' || it == ' ' } && p.contains('-') }
}

private fun splitTableRow(trimmed: String): List<String> {
    val core = trimmed.removePrefix("|").removeSuffix("|")
    return core.split('|').map { it.trim() }
}

private val PARAGRAPH_SPLIT_REGEX = Regex("\n{2,}")
private val ORDERED_LIST_REGEX = Regex("^(\\d+\\.)\\s+(.*)$")

/** 按空行切分文本段，流式追加思考或正文时已定型的段落可直接命中 remember 缓存。 */
internal fun splitMarkdownParagraphs(text: String): List<String> =
    text.replace("\r\n", "\n")
        .split(PARAGRAPH_SPLIT_REGEX)
        .map { it.trim('\n') }
        .filter { it.isNotBlank() }

internal fun isSafeWebLinkUrl(rawUrl: String): Boolean {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return false
    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
    val scheme = uri.scheme?.lowercase() ?: return false
    return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
}

private fun openExternalWebLink(url: String) {
    if (!isSafeWebLinkUrl(url)) return
    runCatching {
        if (Desktop.isDesktopSupported()) {
            Desktop.getDesktop().browse(URI(url))
        }
    }.onFailure { err ->
        AuraLog.warnOnce("markdown-open-link", "打开外部网页链接失败", err)
    }
}

internal fun renderMarkdownAnnotated(raw: String, palette: SpwPalette): AnnotatedString =
    buildAnnotatedString {
        val lines = raw.replace("\r\n", "\n").split("\n")
        lines.forEachIndexed { lineIdx, rawLine ->
            val trimmed = rawLine.trim()
            val orderedMatch = ORDERED_LIST_REGEX.matchEntire(trimmed)
            when {
                trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                    withStyle(SpanStyle(color = palette.border)) {
                        append("────────────────────────")
                    }
                }

                trimmed.startsWith("### ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = palette.textPrimary)) {
                        appendInlineMarkdown(trimmed.removePrefix("### ").trim(), palette)
                    }
                }

                trimmed.startsWith("## ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp, color = palette.textPrimary)) {
                        appendInlineMarkdown(trimmed.removePrefix("## ").trim(), palette)
                    }
                }

                trimmed.startsWith("# ") -> {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp, color = palette.textPrimary)) {
                        appendInlineMarkdown(trimmed.removePrefix("# ").trim(), palette)
                    }
                }

                trimmed.startsWith("> ") -> {
                    withStyle(SpanStyle(color = palette.accent)) {
                        append("▎ ")
                    }
                    withStyle(SpanStyle(color = palette.textSecondary, fontStyle = FontStyle.Italic)) {
                        appendInlineMarkdown(trimmed.removePrefix("> ").trim(), palette)
                    }
                }

                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    val indent = rawLine.takeWhile { it == ' ' }.length
                    if (indent >= 2) append("  ")
                    withStyle(SpanStyle(color = palette.accent, fontWeight = FontWeight.Bold)) {
                        append("• ")
                    }
                    appendInlineMarkdown(trimmed.substring(2), palette)
                }

                orderedMatch != null -> {
                    val indent = rawLine.takeWhile { it == ' ' }.length
                    if (indent >= 2) append("  ")
                    withStyle(SpanStyle(color = palette.accent, fontWeight = FontWeight.SemiBold)) {
                        append("${orderedMatch.groupValues[1]} ")
                    }
                    appendInlineMarkdown(orderedMatch.groupValues[2], palette)
                }

                else -> {
                    appendInlineMarkdown(rawLine, palette)
                }
            }

            if (lineIdx < lines.lastIndex) append("\n")
        }
    }

private fun AnnotatedString.Builder.appendInlineMarkdown(
    line: String,
    palette: SpwPalette
) {
    var i = 0
    val n = line.length
    while (i < n) {
        if (line[i] == '\\' && i + 1 < n && line[i + 1] in "\\`*_{}[]()#+-.!|>~") {
            append(line[i + 1])
            i += 2
            continue
        }
        if (line[i] == '`') {
            var count = 1
            while (i + count < n && line[i + count] == '`') count++
            val marker = "`".repeat(count)
            var end = line.indexOf(marker, i + count)
            while (end >= 0 && ((end > 0 && line[end - 1] == '`') || (end + count < n && line[end + count] == '`'))) {
                end = line.indexOf(marker, end + count)
            }
            if (end > i + count) {
                // 中文标签沿用宿主正文字体和字号，避免等宽字体触发 CJK 回退。
                // 不添加行内背景，保留 Skia 多行基线不重叠的行为。
                withStyle(
                    SpanStyle(
                        color = palette.accentText,
                        fontFamily = palette.fontFamily,
                        fontWeight = FontWeight.Medium
                    )
                ) {
                    append(line.substring(i + count, end))
                }
                i = end + count
                continue
            }
            append(marker)
            i += count
            continue
        }
        if (line[i] == '[') {
            val closeBracket = line.indexOf(']', i + 1)
            if (closeBracket > i + 1 && closeBracket + 1 < n && line[closeBracket + 1] == '(') {
                val closeParen = line.indexOf(')', closeBracket + 2)
                if (closeParen > closeBracket + 2) {
                    val label = line.substring(i + 1, closeBracket)
                    val url = line.substring(closeBracket + 2, closeParen).trim()
                    if (isSafeWebLinkUrl(url)) {
                        val linkStyle = SpanStyle(
                            color = palette.accentText,
                            textDecoration = TextDecoration.Underline
                        )
                        val link = LinkAnnotation.Url(
                            url = url,
                            styles = TextLinkStyles(style = linkStyle),
                            linkInteractionListener = LinkInteractionListener { openExternalWebLink(url) }
                        )
                        withLink(link) {
                            appendInlineMarkdown(label, palette)
                        }
                        i = closeParen + 1
                        continue
                    }
                }
            }
        }
        if (i + 1 < n && line[i] == '~' && line[i + 1] == '~') {
            val end = line.indexOf("~~", i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(color = palette.textMuted, textDecoration = TextDecoration.LineThrough)) {
                    appendInlineMarkdown(line.substring(i + 2, end), palette)
                }
                i = end + 2
                continue
            }
        }
        if (i + 1 < n && ((line[i] == '*' && line[i + 1] == '*') || (line[i] == '_' && line[i + 1] == '_'))) {
            val marker = line.substring(i, i + 2)
            val end = line.indexOf(marker, i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.textPrimary)) {
                    appendInlineMarkdown(line.substring(i + 2, end), palette)
                }
                i = end + 2
                continue
            }
        }
        if (line[i] == '*' && (i + 1 < n && line[i + 1] != ' ')) {
            val end = line.indexOf('*', i + 1)
            if (end > i + 1 && line[end - 1] != ' ') {
                withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(line.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }
        append(line[i])
        i++
    }
}
