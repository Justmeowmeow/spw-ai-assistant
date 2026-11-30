package com.spw.ai.assistant

import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Insets
import java.awt.LayoutManager
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.border.EmptyBorder
import javax.swing.plaf.basic.BasicScrollBarUI

internal object SpwTheme {
    val bgCanvas = Color(0x14, 0x14, 0x16)
    val bgSurface = Color(0x1D, 0x1E, 0x22)
    val bgElevated = Color(0x25, 0x27, 0x2D)
    val bgHover = Color(0x2F, 0x32, 0x3A)
    val borderSubtle = Color(0x2E, 0x30, 0x38)
    val borderHighlight = Color(0x43, 0x47, 0x54)

    val textPrimary = Color(0xF2, 0xF3, 0xF5)
    val textSecondary = Color(0x8E, 0x92, 0x9E)
    val textMuted = Color(0x6D, 0x72, 0x7E)

    val accent = Color(0x4E, 0x8E, 0xFF)
    val accentHover = Color(0x62, 0x9C, 0xFF)
    val userBubbleBg = Color(0x1E, 0x33, 0x54)
    val userBubbleBorder = Color(0x2E, 0x4C, 0x7A)
    val aiBubbleBg = Color(0x1D, 0x1E, 0x22)
    val systemBubbleBg = Color(0x22, 0x21, 0x1C)
    val errorBubbleBg = Color(0x2D, 0x1B, 0x1D)

    val success = Color(0x34, 0xC7, 0x7B)
    val successHover = Color(0x43, 0xD3, 0x88)
    val warning = Color(0xF0, 0xA0, 0x4B)
    val error = Color(0xEB, 0x57, 0x57)
    val errorHover = Color(0xF2, 0x6B, 0x6B)
    val favoriteGold = Color(0xF5, 0xB9, 0x42)

    val scrollThumb = Color(0x3B, 0x3E, 0x48)
    val scrollThumbHover = Color(0x52, 0x56, 0x64)
}

internal open class RoundedPanel(
    private val radius: Int = 12,
    private val fillColor: Color = SpwTheme.bgSurface,
    private val strokeColor: Color? = SpwTheme.borderSubtle,
    layout: LayoutManager? = null
) : JPanel() {
    init {
        isOpaque = false
        if (layout != null) {
            this.layout = layout
        }
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val w = width - 1
            val h = height - 1
            g2.color = fillColor
            g2.fillRoundRect(0, 0, w, h, radius, radius)
            if (strokeColor != null) {
                g2.color = strokeColor
                g2.drawRoundRect(0, 0, w, h, radius, radius)
            }
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }
}

internal class RoundedButton(
    text: String,
    private var normalBg: Color,
    private var hoverBg: Color,
    fg: Color,
    private val radius: Int = 10,
    private val strokeColor: Color? = null,
    padding: Insets = Insets(6, 12, 6, 12)
) : JButton(text) {
    private var hovered = false

    init {
        foreground = fg
        isContentAreaFilled = false
        isFocusPainted = false
        isBorderPainted = false
        isOpaque = false
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        border = EmptyBorder(padding)

        addMouseListener(object : MouseAdapter() {
            override fun mouseEntered(e: MouseEvent) {
                if (isEnabled) {
                    hovered = true
                    repaint()
                }
            }

            override fun mouseExited(e: MouseEvent) {
                hovered = false
                repaint()
            }
        })
    }

    fun setColors(normal: Color, hover: Color) {
        normalBg = normal
        hoverBg = hover
        repaint()
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val w = width - 1
            val h = height - 1
            val bg = when {
                !isEnabled -> Color(normalBg.red, normalBg.green, normalBg.blue, 110)
                model.isPressed -> normalBg.darker()
                hovered -> hoverBg
                else -> normalBg
            }
            g2.color = bg
            g2.fillRoundRect(0, 0, w, h, radius, radius)
            if (strokeColor != null) {
                g2.color = if (hovered && isEnabled) SpwTheme.borderHighlight else strokeColor
                g2.drawRoundRect(0, 0, w, h, radius, radius)
            }
        } finally {
            g2.dispose()
        }
        super.paintComponent(g)
    }
}

internal class ModernScrollBarUI : BasicScrollBarUI() {
    override fun configureScrollBarColors() {
        thumbColor = SpwTheme.scrollThumb
        trackColor = SpwTheme.bgCanvas
    }

    override fun createDecreaseButton(orientation: Int): JButton = zeroButton()
    override fun createIncreaseButton(orientation: Int): JButton = zeroButton()

    private fun zeroButton(): JButton = JButton().apply {
        preferredSize = Dimension(0, 0)
        minimumSize = Dimension(0, 0)
        maximumSize = Dimension(0, 0)
    }

    override fun paintTrack(g: Graphics, c: JComponent, trackBounds: Rectangle) {
        // Transparent minimal track
    }

    override fun paintThumb(g: Graphics, c: JComponent, thumbBounds: Rectangle) {
        if (thumbBounds.isEmpty || !scrollbar.isEnabled) return
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = if (isThumbRollover || isDragging) SpwTheme.scrollThumbHover else SpwTheme.scrollThumb
            val x = thumbBounds.x + 2
            val y = thumbBounds.y + 2
            val w = (thumbBounds.width - 4).coerceAtLeast(4)
            val h = (thumbBounds.height - 4).coerceAtLeast(16)
            g2.fillRoundRect(x, y, w, h, w, w)
        } finally {
            g2.dispose()
        }
    }

    override fun getPreferredSize(c: JComponent): Dimension =
        if (scrollbar.orientation == javax.swing.JScrollBar.VERTICAL) Dimension(10, 48) else Dimension(48, 10)
}

internal fun JScrollPane.applyModernScrollBars(bg: Color = SpwTheme.bgCanvas) {
    viewport.background = bg
    background = bg
    verticalScrollBar.setUI(ModernScrollBarUI())
    horizontalScrollBar.setUI(ModernScrollBarUI())
    verticalScrollBar.isOpaque = false
    horizontalScrollBar.isOpaque = false
    verticalScrollBar.unitIncrement = 18
}
