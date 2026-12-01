package com.spw.ai.assistant

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class MarkdownRendererTest {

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
}
