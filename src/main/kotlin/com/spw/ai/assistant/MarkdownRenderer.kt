package com.spw.ai.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal sealed interface MarkdownBlock {
    data class TextBlock(val text: String) : MarkdownBlock
    data class CodeBlock(val code: String, val language: String = "") : MarkdownBlock
    data class TableBlock(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
}

@Composable
internal fun MarkdownContent(
    raw: String,
    palette: SpwPalette,
    modifier: Modifier = Modifier
) {
    val blocks = remember(raw) { parseMarkdownBlocks(raw) }
    val codeBlockBg = if (palette.isDark) Color(0x14FFFFFF) else Color(0x0A000000)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.TextBlock -> {
                    val rendered = remember(block.text, palette.isDark, palette.fontFamily) {
                        renderMarkdownAnnotated(block.text, palette)
                    }
                    BasicText(
                        text = rendered,
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 14.sp,
                            lineHeight = 23.sp
                        )
                    )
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

@Composable
private fun MarkdownCodeBlockView(
    code: String,
    language: String,
    palette: SpwPalette,
    codeBg: Color
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(codeBg)
            .border(1.dp, palette.borderSubtle, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (language.isNotBlank()) {
            BasicText(
                text = language,
                style = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    color = palette.textMuted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium
                )
            )
        }
        BasicText(
            text = code,
            style = TextStyle(
                fontFamily = FontFamily.Monospace,
                color = palette.textPrimary,
                fontSize = 13.sp,
                lineHeight = 20.sp
            )
        )
    }
}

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

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(palette.cardBg)
            .border(1.dp, palette.border, RoundedCornerShape(10.dp))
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
                val styled = remember(cell, palette.isDark, palette.fontFamily) {
                    buildAnnotatedString { appendInlineMarkdown(cell, palette) }
                }
                BasicText(
                    text = styled,
                    style = TextStyle(
                        fontFamily = palette.fontFamily,
                        color = palette.textPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 19.sp
                    ),
                    modifier = Modifier.weight(weights[c])
                )
            }
        }

        // 数据行
        rows.forEachIndexed { rIdx, row ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(palette.borderSubtle)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (rIdx % 2 == 1) palette.assistantBubbleBg else palette.cardBg)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (c in 0 until colCount) {
                    val cell = row.getOrNull(c).orEmpty()
                    val styled = remember(cell, palette.isDark, palette.fontFamily) {
                        buildAnnotatedString { appendInlineMarkdown(cell, palette) }
                    }
                    BasicText(
                        text = styled,
                        style = TextStyle(
                            fontFamily = palette.fontFamily,
                            color = palette.textPrimary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        ),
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

internal fun renderMarkdownAnnotated(raw: String, palette: SpwPalette): AnnotatedString =
    buildAnnotatedString {
        val lines = raw.replace("\r\n", "\n").split("\n")
        var inCodeBlock = false

        lines.forEachIndexed { lineIdx, rawLine ->
            val trimmed = rawLine.trim()
            if (trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                if (lineIdx < lines.lastIndex) append("\n")
                return@forEachIndexed
            }

            if (inCodeBlock) {
                withStyle(
                    SpanStyle(
                        color = palette.accentText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp
                    )
                ) {
                    append("  $rawLine")
                }
                if (lineIdx < lines.lastIndex) append("\n")
                return@forEachIndexed
            }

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
        if (line[i] == '`') {
            val end = line.indexOf('`', i + 1)
            if (end > i + 1) {
                // 不使用 SpanStyle.background：Compose Desktop / Skia 会将背景按整行 lineHeight 向上撑开，
                // 导致直角底块与上一行文字重叠错位；改为主题强调色 + 等宽字重，清晰且基线完全对齐
                withStyle(
                    SpanStyle(
                        color = palette.accentText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Medium
                    )
                ) {
                    append(line.substring(i + 1, end))
                }
                i = end + 1
                continue
            }
        }
        if (i + 1 < n && ((line[i] == '*' && line[i + 1] == '*') || (line[i] == '_' && line[i + 1] == '_'))) {
            val marker = line.substring(i, i + 2)
            val end = line.indexOf(marker, i + 2)
            if (end > i + 2) {
                withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.textPrimary)) {
                    appendInlineMarkdown(line.substring(i + 2, end).trim(), palette)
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
