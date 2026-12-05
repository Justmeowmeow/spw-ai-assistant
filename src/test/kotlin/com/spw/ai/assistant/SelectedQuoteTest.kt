@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SelectedQuoteTest {
    @Test
    fun `send combines the question and exact quote snapshots with their optional comments`() {
        val quotes = listOf(ChatQuoteDraft(1, 42, "Aura", "第一段\r\n\r\n第二段", "为什么？"),
            ChatQuoteDraft(2, 43, "我", "另一个片段"))
        assertEquals("原有问题  \n\n引用 1（Aura）：\n> 第一段\n>\n> 第二段\n评论：为什么？\n\n引用 2（我）：\n> 另一个片段",
            composeQuotedPrompt("原有问题  ", quotes))
        assertEquals("第一段\r\n\r\n第二段", quotes.first().text)
    }

    @Test
    fun `ordinary messages remain exact and quote only messages do not invent comments`() {
        assertEquals("未发送草稿\n", composeQuotedPrompt("未发送草稿\n", emptyList()))
        assertEquals("引用 1（Aura）：\n> 音乐推荐",
            composeQuotedPrompt("", listOf(ChatQuoteDraft(4, 42, "Aura", "音乐推荐"))))
        assertEquals("引用 1（我）：\n> 第二条\n评论：新的评论",
            composeQuotedPrompt("", listOf(ChatQuoteDraft(8, 43, "我", "第二条", "新的评论"))))
    }

    @Test
    fun `only unmodified control L key down triggers quoting`() {
        assertTrue(isQuoteShortcut(KeyEvent(Key.L, KeyEventType.KeyDown, isCtrlPressed = true)))
        for (event in listOf(
            KeyEvent(Key.L, KeyEventType.KeyUp, isCtrlPressed = true),
            KeyEvent(Key.L, KeyEventType.KeyDown),
            KeyEvent(Key.C, KeyEventType.KeyDown, isCtrlPressed = true),
            KeyEvent(Key.L, KeyEventType.KeyDown, isCtrlPressed = true, isAltPressed = true),
            KeyEvent(Key.L, KeyEventType.KeyDown, isCtrlPressed = true, isShiftPressed = true),
            KeyEvent(Key.L, KeyEventType.KeyDown, isCtrlPressed = true, isMetaPressed = true)
        )) assertFalse(isQuoteShortcut(event))
    }
}
