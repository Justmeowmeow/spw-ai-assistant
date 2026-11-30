package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.nio.file.Path
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.JTextPane
import javax.swing.SpinnerNumberModel
import javax.swing.JSpinner
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import javax.swing.border.EmptyBorder
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

class AiChatWindow(
    private val libraryService: LibraryService,
    private val openAiClient: OpenAiClient
) {
    private val bgMain = Color(0x18, 0x1A, 0x1F)
    private val bgPanel = Color(0x21, 0x24, 0x2B)
    private val bgInput = Color(0x2A, 0x2E, 0x37)
    private val borderSubtle = Color(0x35, 0x3A, 0x45)
    private val textPrimary = Color(0xEC, 0xEF, 0xF4)
    private val textSecondary = Color(0x9E, 0xA6, 0xB8)
    private val accent = Color(0x4C, 0x8D, 0xFF)
    private val accentSuccess = Color(0x3E, 0xB4, 0x7A)
    private val accentWarn = Color(0xE8, 0x9B, 0x48)
    private val accentError = Color(0xE0, 0x5A, 0x5A)

    private val uiFont = Font("Microsoft YaHei UI", Font.PLAIN, 13)
    private val boldFont = Font("Microsoft YaHei UI", Font.BOLD, 13)
    private val titleFont = Font("Microsoft YaHei UI", Font.BOLD, 15)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-assistant-worker").apply { isDaemon = true }
    }

    @Volatile
    private var currentTask: Future<*>? = null

    @Volatile
    private var lastExportedFile: Path? = null

    private var frame: JFrame? = null
    private lateinit var chatPane: JTextPane
    private lateinit var inputArea: JTextArea
    private lateinit var sendButton: JButton
    private lateinit var statusLabel: JLabel
    private lateinit var metaLabel: JLabel

    private lateinit var playlistTitleField: JTextField
    private lateinit var playlistDescLabel: JLabel
    private lateinit var trackListPanel: JPanel
    private lateinit var exportButton: JButton
    private lateinit var openFolderButton: JButton
    private val trackCheckBoxes = mutableListOf<Pair<JCheckBox, TrackEntry>>()

    fun showWindow() {
        SwingUtilities.invokeLater {
            val f = frame ?: createFrame().also { frame = it }
            updateMetaBadge()
            f.isVisible = true
            f.toFront()
            f.requestFocus()
            inputArea.requestFocusInWindow()
            preloadLibraryAsync(forceRefresh = false)
        }
    }

    fun disposeWindow() {
        currentTask?.cancel(true)
        executor.shutdownNow()
        SwingUtilities.invokeLater {
            frame?.dispose()
            frame = null
        }
    }

    private fun createFrame(): JFrame {
        val f = JFrame("Salt Player · AI 音乐助手").apply {
            defaultCloseOperation = WindowConstants.HIDE_ON_CLOSE
            size = Dimension(1060, 700)
            minimumSize = Dimension(840, 540)
            setLocationRelativeTo(null)
            contentPane.background = bgMain
            layout = BorderLayout()
        }

        // 顶部栏
        val topBar = JPanel(BorderLayout()).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, borderSubtle),
                EmptyBorder(10, 14, 10, 14)
            )
        }

        val leftTitle = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)).apply {
            isOpaque = false
        }
        val titleLabel = JLabel("AI 音乐助手").apply {
            font = titleFont
            foreground = textPrimary
        }
        metaLabel = JLabel("准备中...").apply {
            font = uiFont
            foreground = textSecondary
        }
        leftTitle.add(titleLabel)
        leftTitle.add(metaLabel)

        val rightActions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            isOpaque = false
        }
        val refreshBtn = styledButton("刷新曲库", bgInput, textPrimary).apply {
            addActionListener { preloadLibraryAsync(forceRefresh = true) }
        }
        val settingsBtn = styledButton("API 设置", bgInput, textPrimary).apply {
            addActionListener { showSettingsDialog(f) }
        }
        val clearBtn = styledButton("清空对话", bgInput, textPrimary).apply {
            addActionListener {
                openAiClient.clearHistory()
                chatPane.text = ""
                appendWelcomeMessage()
                setStatus("对话已清空", textSecondary)
            }
        }
        rightActions.add(refreshBtn)
        rightActions.add(settingsBtn)
        rightActions.add(clearBtn)

        topBar.add(leftTitle, BorderLayout.WEST)
        topBar.add(rightActions, BorderLayout.EAST)

        // 快捷提示词栏
        val quickBar = JPanel(FlowLayout(FlowLayout.LEFT, 8, 6)).apply {
            background = bgMain
            border = EmptyBorder(6, 12, 4, 12)
        }
        val quickPrompts = listOf(
            "分析我的听歌品味" to "请分析一下我的本地音乐库，总结我的听歌品味、偏好的曲风、歌手和年代特征。",
            "聊聊当前播放" to "帮我看看我现在正在听什么歌？聊聊它的风格和氛围，并从我曲库里找几首风格相近的歌。",
            "深夜放松歌单" to "从我的曲库里挑一份适合深夜放松听的歌单，偏舒缓、有氛围感。",
            "节奏提神歌单" to "从我的曲库里挑一份适合工作提神或运动的歌单，节奏感强一些。"
        )
        for ((label, prompt) in quickPrompts) {
            val chip = styledButton(label, bgPanel, textPrimary).apply {
                border = BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(borderSubtle, 1),
                    EmptyBorder(4, 10, 4, 10)
                )
                addActionListener {
                    inputArea.text = prompt
                    triggerSend()
                }
            }
            quickBar.add(chip)
        }

        val northContainer = JPanel(BorderLayout()).apply {
            background = bgMain
            add(topBar, BorderLayout.NORTH)
            add(quickBar, BorderLayout.SOUTH)
        }
        f.add(northContainer, BorderLayout.NORTH)

        // 左侧对话区
        chatPane = JTextPane().apply {
            isEditable = false
            background = bgMain
            foreground = textPrimary
            font = uiFont
            border = EmptyBorder(12, 14, 12, 14)
        }
        val chatScroll = JScrollPane(chatPane).apply {
            border = BorderFactory.createLineBorder(borderSubtle, 1)
            viewport.background = bgMain
            verticalScrollBar.unitIncrement = 16
        }

        // 右侧推荐歌单区
        val playlistPanel = buildPlaylistPanel()

        val splitPane = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, chatScroll, playlistPanel).apply {
            resizeWeight = 0.65
            dividerSize = 6
            background = bgMain
            border = EmptyBorder(4, 12, 8, 12)
        }
        f.add(splitPane, BorderLayout.CENTER)

        // 底部输入区
        val bottomPanel = JPanel(BorderLayout(8, 6)).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle),
                EmptyBorder(10, 14, 10, 14)
            )
        }

        statusLabel = JLabel("就绪 · Enter 发送，Shift+Enter 换行").apply {
            font = Font("Microsoft YaHei UI", Font.PLAIN, 12)
            foreground = textSecondary
        }

        inputArea = JTextArea(3, 40).apply {
            lineWrap = true
            wrapStyleWord = true
            background = bgInput
            foreground = textPrimary
            caretColor = textPrimary
            font = uiFont
            border = EmptyBorder(8, 10, 8, 10)
            addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent) {
                    if (e.keyCode == KeyEvent.VK_ENTER && !e.isShiftDown) {
                        e.consume()
                        triggerSend()
                    }
                }
            })
        }
        val inputScroll = JScrollPane(inputArea).apply {
            border = BorderFactory.createLineBorder(borderSubtle, 1)
            viewport.background = bgInput
        }

        sendButton = styledButton("发送", accent, Color.WHITE).apply {
            preferredSize = Dimension(96, 42)
            addActionListener {
                if (currentTask?.isDone == false) {
                    currentTask?.cancel(true)
                    setBusy(false)
                    setStatus("已中止本次请求", accentWarn)
                } else {
                    triggerSend()
                }
            }
        }

        val inputRow = JPanel(BorderLayout(10, 0)).apply {
            isOpaque = false
            add(inputScroll, BorderLayout.CENTER)
            add(sendButton, BorderLayout.EAST)
        }

        bottomPanel.add(statusLabel, BorderLayout.NORTH)
        bottomPanel.add(inputRow, BorderLayout.CENTER)
        f.add(bottomPanel, BorderLayout.SOUTH)

        appendWelcomeMessage()
        return f
    }

    private fun buildPlaylistPanel(): JPanel {
        val panel = JPanel(BorderLayout(0, 8)).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderSubtle, 1),
                EmptyBorder(10, 12, 10, 12)
            )
            preferredSize = Dimension(340, 400)
        }

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        val heading = JLabel("AI 推荐歌单（可导出 M3U8）").apply {
            font = boldFont
            foreground = textPrimary
            alignmentX = LEFT_ALIGNMENT
        }
        playlistTitleField = JTextField("AI 推荐歌单").apply {
            background = bgInput
            foreground = textPrimary
            caretColor = textPrimary
            font = uiFont
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderSubtle, 1),
                EmptyBorder(5, 8, 5, 8)
            )
            maximumSize = Dimension(Int.MAX_VALUE, 32)
            alignmentX = LEFT_ALIGNMENT
        }
        playlistDescLabel = JLabel("向 AI 提出选歌需求后，曲目清单将显示在这里").apply {
            font = Font("Microsoft YaHei UI", Font.PLAIN, 12)
            foreground = textSecondary
            alignmentX = LEFT_ALIGNMENT
        }

        header.add(heading)
        header.add(Box.createVerticalStrut(6))
        header.add(playlistTitleField)
        header.add(Box.createVerticalStrut(4))
        header.add(playlistDescLabel)

        trackListPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            background = bgMain
            border = EmptyBorder(6, 6, 6, 6)
        }
        val listScroll = JScrollPane(trackListPanel).apply {
            border = BorderFactory.createLineBorder(borderSubtle, 1)
            viewport.background = bgMain
            verticalScrollBar.unitIncrement = 16
        }

        val footer = JPanel(BorderLayout(6, 6)).apply {
            isOpaque = false
        }
        val selectRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            isOpaque = false
        }
        val selectAllBtn = styledButton("全选", bgInput, textPrimary).apply {
            addActionListener { trackCheckBoxes.forEach { it.first.isSelected = true } }
        }
        val unselectAllBtn = styledButton("全不选", bgInput, textPrimary).apply {
            addActionListener { trackCheckBoxes.forEach { it.first.isSelected = false } }
        }
        selectRow.add(selectAllBtn)
        selectRow.add(unselectAllBtn)

        val actionRow = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
            isOpaque = false
        }
        openFolderButton = styledButton("打开目录", bgInput, textPrimary).apply {
            addActionListener {
                val file = lastExportedFile
                if (file != null) {
                    M3u8Exporter.revealInExplorer(file)
                } else {
                    M3u8Exporter.openDirectory(PluginConfig.load().resolveExportDir())
                }
            }
        }
        exportButton = styledButton("一键导出 .m3u8", accentSuccess, Color.WHITE).apply {
            isEnabled = false
            addActionListener { exportSelectedPlaylist() }
        }
        actionRow.add(openFolderButton)
        actionRow.add(exportButton)

        footer.add(selectRow, BorderLayout.WEST)
        footer.add(actionRow, BorderLayout.EAST)

        panel.add(header, BorderLayout.NORTH)
        panel.add(listScroll, BorderLayout.CENTER)
        panel.add(footer, BorderLayout.SOUTH)
        return panel
    }

    private fun triggerSend() {
        val text = inputArea.text.trim()
        if (text.isEmpty()) return
        if (currentTask?.isDone == false) return

        val settings = PluginConfig.load()
        if (settings.apiKey.isBlank()) {
            appendMessage("系统", "尚未配置 API Key，请先点击右上角“API 设置”填写你的接口信息。", accentWarn)
            frame?.let { showSettingsDialog(it) }
            return
        }

        inputArea.text = ""
        appendMessage("你", text, accent)
        setBusy(true)
        setStatus("正在准备请求...", textSecondary)

        currentTask = executor.submit {
            try {
                val reply = openAiClient.sendMessage(
                    userMessage = text,
                    settings = settings,
                    onStatus = { status ->
                        SwingUtilities.invokeLater { setStatus(status, textSecondary) }
                    }
                )
                SwingUtilities.invokeLater {
                    appendMessage("AI 音乐助手", reply.text, accentSuccess)
                    reply.proposal?.let { renderProposal(it) }
                    updateMetaBadge()
                    setBusy(false)
                    setStatus("完成", accentSuccess)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    val msg = e.message ?: e.javaClass.simpleName
                    appendMessage("错误", msg, accentError)
                    setBusy(false)
                    setStatus("请求失败：$msg", accentError)
                }
            }
        }
    }

    private fun preloadLibraryAsync(forceRefresh: Boolean) {
        executor.submit {
            try {
                SwingUtilities.invokeLater {
                    setStatus(if (forceRefresh) "正在刷新曲库..." else "正在加载曲库索引...", textSecondary)
                }
                val list = libraryService.ensureLoaded(forceRefresh = forceRefresh)
                SwingUtilities.invokeLater {
                    updateMetaBadge()
                    setStatus("曲库就绪（共 ${list.size} 首）", textSecondary)
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    updateMetaBadge()
                    setStatus(e.message ?: "读取曲库失败", accentWarn)
                }
            }
        }
    }

    private fun renderProposal(proposal: PlaylistProposal) {
        playlistTitleField.text = proposal.title
        playlistDescLabel.text = if (proposal.description.isNotBlank()) {
            "${proposal.description}（共 ${proposal.tracks.size} 首）"
        } else {
            "共精选 ${proposal.tracks.size} 首曲目"
        }

        trackListPanel.removeAll()
        trackCheckBoxes.clear()

        for (entry in proposal.tracks) {
            val item = entry.item
            val title = item.title.ifBlank { "未知标题" }
            val artist = item.artist.ifBlank { "未知歌手" }
            val yearText = if (item.year > 0) " · ${item.year}" else ""
            val favText = if (item.isFavorite) " ★" else ""
            val cb = JCheckBox("$title - $artist$yearText$favText", true).apply {
                background = bgMain
                foreground = textPrimary
                font = uiFont
                isFocusPainted = false
                toolTipText = item.path
                border = EmptyBorder(4, 4, 4, 4)
            }
            trackCheckBoxes.add(cb to entry)
            trackListPanel.add(cb)
        }

        exportButton.isEnabled = trackCheckBoxes.isNotEmpty()
        trackListPanel.revalidate()
        trackListPanel.repaint()
    }

    private fun exportSelectedPlaylist() {
        val selected = trackCheckBoxes.filter { it.first.isSelected }.map { it.second }
        if (selected.isEmpty()) {
            JOptionPane.showMessageDialog(frame, "请至少勾选一首歌曲。", "提示", JOptionPane.WARNING_MESSAGE)
            return
        }
        val title = playlistTitleField.text.trim().ifEmpty { "AI 推荐歌单" }
        val exportDir = PluginConfig.load().resolveExportDir()

        try {
            val file = M3u8Exporter.export(title, selected, exportDir)
            lastExportedFile = file
            setStatus("已导出 ${selected.size} 首歌曲到：${file.toAbsolutePath()}", accentSuccess)
            appendMessage(
                "系统",
                "歌单《$title》（${selected.size} 首）已导出：\n${file.toAbsolutePath()}\n可在 Salt Player 中选择“导入歌单”并播放。",
                accentSuccess
            )
            runCatching {
                WorkshopApi.ui.toast(
                    "已导出 M3U8 歌单（${selected.size} 首）：${file.fileName}",
                    WorkshopApi.Ui.ToastType.Success
                )
            }
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            setStatus("导出失败：$msg", accentError)
            JOptionPane.showMessageDialog(frame, "导出失败：$msg", "错误", JOptionPane.ERROR_MESSAGE)
        }
    }

    private fun showSettingsDialog(owner: JFrame) {
        val current = PluginConfig.load()
        val dialog = JDialog(owner, "AI 接口与导出设置", true).apply {
            size = Dimension(520, 360)
            setLocationRelativeTo(owner)
            contentPane.background = bgPanel
            layout = BorderLayout()
        }

        val form = JPanel(GridBagLayout()).apply {
            background = bgPanel
            border = EmptyBorder(14, 16, 10, 16)
        }
        val gbc = GridBagConstraints().apply {
            insets = Insets(6, 4, 6, 4)
            fill = GridBagConstraints.HORIZONTAL
        }

        val baseUrlField = styledTextField(current.baseUrl)
        val apiKeyField = JPasswordField(current.apiKey).apply {
            background = bgInput
            foreground = textPrimary
            caretColor = textPrimary
            font = uiFont
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderSubtle, 1),
                EmptyBorder(6, 8, 6, 8)
            )
        }
        val modelField = styledTextField(current.model)
        val exportDirField = styledTextField(current.exportDir)
        val countSpinner = JSpinner(SpinnerNumberModel(current.defaultPlaylistCount, 5, 50, 1)).apply {
            font = uiFont
        }

        fun addRow(row: Int, label: String, comp: java.awt.Component) {
            gbc.gridx = 0
            gbc.gridy = row
            gbc.weightx = 0.0
            form.add(JLabel(label).apply {
                foreground = textPrimary
                font = uiFont
            }, gbc)

            gbc.gridx = 1
            gbc.weightx = 1.0
            form.add(comp, gbc)
        }

        addRow(0, "API Base URL：", baseUrlField)
        addRow(1, "API Key：", apiKeyField)
        addRow(2, "模型名称：", modelField)
        addRow(3, "导出目录（可选）：", exportDirField)
        addRow(4, "默认推荐曲数：", countSpinner)

        val btnRow = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 10)).apply {
            background = bgPanel
            border = BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle)
        }
        val cancelBtn = styledButton("取消", bgInput, textPrimary).apply {
            addActionListener { dialog.dispose() }
        }
        val saveBtn = styledButton("保存配置", accent, Color.WHITE).apply {
            addActionListener {
                val updated = AiSettings(
                    baseUrl = baseUrlField.text.trim(),
                    apiKey = String(apiKeyField.password).trim(),
                    model = modelField.text.trim(),
                    systemPrompt = current.systemPrompt,
                    exportDir = exportDirField.text.trim(),
                    defaultPlaylistCount = (countSpinner.value as Number).toInt()
                )
                PluginConfig.save(updated)
                updateMetaBadge()
                setStatus("配置已保存", accentSuccess)
                dialog.dispose()
            }
        }
        btnRow.add(cancelBtn)
        btnRow.add(saveBtn)

        dialog.add(form, BorderLayout.CENTER)
        dialog.add(btnRow, BorderLayout.SOUTH)
        dialog.isVisible = true
    }

    private fun updateMetaBadge() {
        val settings = PluginConfig.load()
        val count = libraryService.getCachedCount()
        val permHint = if (libraryService.hasLibraryReadPermission()) "曲库 $count 首" else "未授权曲库读取"
        metaLabel.text = "模型：${settings.model} · $permHint"
    }

    private fun setBusy(busy: Boolean) {
        sendButton.text = if (busy) "停止" else "发送"
        sendButton.background = if (busy) accentError else accent
        inputArea.isEditable = !busy
    }

    private fun setStatus(text: String, color: Color) {
        statusLabel.text = text
        statusLabel.foreground = color
    }

    private fun appendWelcomeMessage() {
        appendMessage(
            "AI 音乐助手",
            "你好！我可以读取你的 Salt Player 本地音乐库与当前播放歌曲。\n" +
                "你可以问我：\n" +
                "• 我的听歌品味是什么样的？\n" +
                "• 聊聊我现在正在听的这首歌\n" +
                "• 挑 15 首适合雨天/深夜/运动的歌，生成一份可导出的 M3U8 歌单\n\n" +
                "首次使用请先点击右上角「API 设置」填写你的 OpenAI 兼容接口信息。",
            accentSuccess
        )
    }

    private fun appendMessage(sender: String, content: String, senderColor: Color) {
        val doc = chatPane.styledDocument
        val senderStyle = SimpleAttributeSet().apply {
            StyleConstants.setForeground(this, senderColor)
            StyleConstants.setBold(this, true)
            StyleConstants.setFontFamily(this, uiFont.family)
            StyleConstants.setFontSize(this, 13)
        }
        val bodyStyle = SimpleAttributeSet().apply {
            StyleConstants.setForeground(this, textPrimary)
            StyleConstants.setFontFamily(this, uiFont.family)
            StyleConstants.setFontSize(this, 13)
        }
        doc.insertString(doc.length, "[$sender]\n", senderStyle)
        doc.insertString(doc.length, "$content\n\n", bodyStyle)
        chatPane.caretPosition = doc.length
    }

    private fun styledTextField(initial: String): JTextField = JTextField(initial).apply {
        background = bgInput
        foreground = textPrimary
        caretColor = textPrimary
        font = uiFont
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(borderSubtle, 1),
            EmptyBorder(6, 8, 6, 8)
        )
    }

    private fun styledButton(text: String, bg: Color, fg: Color): JButton = JButton(text).apply {
        background = bg
        foreground = fg
        font = boldFont
        isFocusPainted = false
        isBorderPainted = false
        isOpaque = true
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        border = EmptyBorder(6, 12, 6, 12)
    }
}
