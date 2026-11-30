package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.WorkshopApi
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.BorderFactory
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.JScrollPane
import javax.swing.JSpinner
import javax.swing.JSplitPane
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.ListSelectionModel
import javax.swing.Scrollable
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import javax.swing.border.EmptyBorder

class AiChatWindow(
    private val libraryService: LibraryService,
    private val openAiClient: OpenAiClient,
    private val dataStore: LocalDataStore = LocalDataStore()
) {
    private val bgMain = SpwTheme.bgCanvas
    private val bgPanel = SpwTheme.bgSurface
    private val bgInput = SpwTheme.bgElevated
    private val borderSubtle = SpwTheme.borderSubtle
    private val textPrimary = SpwTheme.textPrimary
    private val textSecondary = SpwTheme.textSecondary
    private val accent = SpwTheme.accent
    private val accentSuccess = SpwTheme.success
    private val accentWarn = SpwTheme.warning
    private val accentError = SpwTheme.error

    private val uiFont = Font("Microsoft YaHei UI", Font.PLAIN, 13)
    private val smallFont = Font("Microsoft YaHei UI", Font.PLAIN, 12)
    private val tinyFont = Font("Microsoft YaHei UI", Font.PLAIN, 11)
    private val boldFont = Font("Microsoft YaHei UI", Font.BOLD, 13)
    private val titleFont = Font("Microsoft YaHei UI", Font.BOLD, 16)

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "spw-ai-assistant-worker").apply { isDaemon = true }
    }
    private val auxExecutor: ExecutorService = Executors.newCachedThreadPool { r ->
        Thread(r, "spw-ai-assistant-aux").apply { isDaemon = true }
    }

    private val requestSeq = AtomicLong(0L)

    @Volatile
    private var activeCancelFlag: AtomicBoolean = AtomicBoolean(false)

    @Volatile
    private var currentTask: Future<*>? = null

    @Volatile
    private var lastExportedFile: Path? = null

    private var permissionHintShownInChat = false
    private var presetsState: PresetsState? = null
    private var updatingPresetCombo = false
    private val displayMessages = mutableListOf<ChatDisplayMessage>()

    private var frame: JFrame? = null
    private lateinit var chatListPanel: ScrollableColumnPanel
    private lateinit var chatScrollPane: JScrollPane
    private lateinit var inputArea: JTextArea
    private lateinit var sendButton: RoundedButton
    private lateinit var statusLabel: JLabel
    private lateinit var statusDotLabel: JLabel
    private lateinit var metaBadgeLabel: JLabel
    private lateinit var presetCombo: JComboBox<ApiPreset>

    private lateinit var playlistTitleField: JTextField
    private lateinit var playlistDescLabel: JLabel
    private lateinit var playlistCountBadge: JLabel
    private lateinit var trackListPanel: ScrollableColumnPanel
    private lateinit var exportButton: RoundedButton
    private lateinit var openFolderButton: RoundedButton
    private val trackCheckBoxes = mutableListOf<Pair<JCheckBox, TrackEntry>>()

    private class ScrollableColumnPanel : JPanel(), Scrollable {
        init {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }

        override fun getPreferredScrollableViewportSize(): Dimension = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = 24
        override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int): Int = 120
        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
    }

    private class MessageBubbleHandle(
        private val bodyArea: JTextArea,
        private val onLayoutChanged: () -> Unit
    ) {
        fun append(chunk: String) {
            bodyArea.append(chunk)
            onLayoutChanged()
        }

        fun fullText(): String = bodyArea.text
    }

    fun showWindow() {
        SwingUtilities.invokeLater {
            val f = frame ?: createFrame().also { frame = it }
            refreshPresetsFromDisk()
            updateMetaBadge()
            f.isVisible = true
            f.toFront()
            f.requestFocus()
            inputArea.requestFocusInWindow()
            preloadLibraryAsync(forceRefresh = false)
        }
    }

    fun disposeWindow() {
        requestSeq.incrementAndGet()
        activeCancelFlag.set(true)
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        executor.shutdownNow()
        auxExecutor.shutdownNow()
        SwingUtilities.invokeLater {
            frame?.dispose()
            frame = null
        }
    }

    private fun createFrame(): JFrame {
        val f = JFrame("Salt Player · AI 音乐助手").apply {
            defaultCloseOperation = WindowConstants.HIDE_ON_CLOSE
            size = Dimension(1140, 740)
            minimumSize = Dimension(900, 580)
            setLocationRelativeTo(null)
            contentPane.background = bgMain
            layout = BorderLayout(0, 0)
        }

        // 顶部导航栏（SPW 现代暗色风格）
        val topBar = JPanel(BorderLayout(12, 0)).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, borderSubtle),
                EmptyBorder(10, 16, 10, 16)
            )
        }

        val leftTitle = JPanel(FlowLayout(FlowLayout.LEFT, 10, 0)).apply {
            isOpaque = false
        }
        val iconBadge = RoundedPanel(
            radius = 10,
            fillColor = accent,
            strokeColor = null,
            layout = BorderLayout()
        ).apply {
            preferredSize = Dimension(28, 28)
            add(JLabel("✦", JLabel.CENTER).apply {
                foreground = Color.WHITE
                font = Font("Segoe UI Symbol", Font.BOLD, 14)
            }, BorderLayout.CENTER)
        }
        val titleLabel = JLabel("AI 音乐助手").apply {
            font = titleFont
            foreground = textPrimary
        }
        metaBadgeLabel = JLabel("准备中...").apply {
            font = smallFont
            foreground = textSecondary
            border = EmptyBorder(3, 10, 3, 10)
        }
        val metaPill = RoundedPanel(
            radius = 14,
            fillColor = bgInput,
            strokeColor = borderSubtle,
            layout = BorderLayout()
        ).apply {
            add(metaBadgeLabel, BorderLayout.CENTER)
        }
        leftTitle.add(iconBadge)
        leftTitle.add(titleLabel)
        leftTitle.add(metaPill)

        val rightActions = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            isOpaque = false
        }
        presetCombo = JComboBox<ApiPreset>().apply {
            font = smallFont
            background = bgInput
            foreground = textPrimary
            preferredSize = Dimension(205, 32)
            toolTipText = "快速切换 API 预设"
            renderer = darkComboRenderer()
            addActionListener {
                if (updatingPresetCombo) return@addActionListener
                val selected = selectedItem as? ApiPreset ?: return@addActionListener
                val state = presetsState ?: return@addActionListener
                if (selected.id != state.activePresetId) {
                    presetsState = dataStore.setActivePreset(state, selected.id)
                    PluginConfig.applyPreset(selected)
                    updateMetaBadge()
                    setStatus("已切换预设：${selected.name}（${selected.model}）", accentSuccess)
                }
            }
        }
        val refreshBtn = secondaryButton("刷新曲库").apply {
            addActionListener { preloadLibraryAsync(forceRefresh = true) }
        }
        val settingsBtn = secondaryButton("API 设置").apply {
            addActionListener { showSettingsDialog(f) }
        }
        val clearBtn = secondaryButton("清空对话").apply {
            addActionListener {
                openAiClient.clearHistory()
                dataStore.clearChatState()
                displayMessages.clear()
                clearChatBubbles()
                appendWelcomeMessage(persist = false)
                setStatus("对话与本地历史已清空", textSecondary)
            }
        }
        rightActions.add(presetCombo)
        rightActions.add(refreshBtn)
        rightActions.add(settingsBtn)
        rightActions.add(clearBtn)

        topBar.add(leftTitle, BorderLayout.WEST)
        topBar.add(rightActions, BorderLayout.EAST)

        // 快捷提问胶囊栏
        val quickBar = JPanel(FlowLayout(FlowLayout.LEFT, 8, 8)).apply {
            background = bgMain
            border = EmptyBorder(4, 14, 2, 14)
        }
        val quickPrompts = listOf(
            "✦ 分析我的听歌品味" to "请分析一下我的本地音乐库，总结我的听歌品味、偏好的曲风、歌手和年代特征。",
            "♪ 聊聊当前播放" to "帮我看看我现在正在听什么歌？聊聊它的风格和氛围，并从我曲库里找几首风格相近的歌。",
            "☾ 深夜放松歌单" to "从我的曲库里挑一份适合深夜放松听的歌单，偏舒缓、有氛围感。",
            "⚡ 节奏提神歌单" to "从我的曲库里挑一份适合工作提神或运动的歌单，节奏感强一些。"
        )
        for ((label, prompt) in quickPrompts) {
            val chip = RoundedButton(
                text = label,
                normalBg = bgPanel,
                hoverBg = SpwTheme.bgHover,
                fg = textPrimary,
                radius = 16,
                strokeColor = borderSubtle,
                padding = Insets(5, 13, 5, 13)
            ).apply {
                font = smallFont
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

        // 左侧对话卡片区
        chatListPanel = ScrollableColumnPanel().apply {
            border = EmptyBorder(10, 12, 14, 12)
        }
        chatScrollPane = JScrollPane(chatListPanel).apply {
            border = BorderFactory.createEmptyBorder()
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            applyModernScrollBars(bgMain)
        }
        val chatCard = RoundedPanel(
            radius = 16,
            fillColor = bgMain,
            strokeColor = borderSubtle,
            layout = BorderLayout()
        ).apply {
            add(chatScrollPane, BorderLayout.CENTER)
        }

        // 右侧推荐歌单卡片区
        val playlistCard = buildPlaylistPanel()

        val splitPane = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, chatCard, playlistCard).apply {
            resizeWeight = 0.64
            dividerSize = 10
            background = bgMain
            isOpaque = true
            border = EmptyBorder(4, 14, 10, 14)
        }
        f.add(splitPane, BorderLayout.CENTER)

        // 底部输入卡片区
        val bottomWrapper = JPanel(BorderLayout(0, 6)).apply {
            background = bgMain
            border = EmptyBorder(0, 14, 12, 14)
        }

        val statusRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            isOpaque = false
            border = EmptyBorder(0, 4, 0, 4)
        }
        statusDotLabel = JLabel("●").apply {
            font = tinyFont
            foreground = accentSuccess
        }
        statusLabel = JLabel("就绪 · Enter 发送，Shift+Enter 换行").apply {
            font = smallFont
            foreground = textSecondary
        }
        statusRow.add(statusDotLabel)
        statusRow.add(statusLabel)

        val composerCard = RoundedPanel(
            radius = 16,
            fillColor = bgPanel,
            strokeColor = borderSubtle,
            layout = BorderLayout(10, 0)
        ).apply {
            border = EmptyBorder(8, 12, 8, 10)
        }

        inputArea = JTextArea(2, 40).apply {
            lineWrap = true
            wrapStyleWord = true
            background = bgPanel
            foreground = textPrimary
            caretColor = textPrimary
            font = uiFont
            border = EmptyBorder(4, 4, 4, 4)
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
            border = BorderFactory.createEmptyBorder()
            preferredSize = Dimension(400, 56)
            applyModernScrollBars(bgPanel)
        }

        sendButton = RoundedButton(
            text = "发送",
            normalBg = accent,
            hoverBg = SpwTheme.accentHover,
            fg = Color.WHITE,
            radius = 12,
            strokeColor = null,
            padding = Insets(10, 22, 10, 22)
        ).apply {
            font = boldFont
            preferredSize = Dimension(92, 42)
            addActionListener {
                if (currentTask?.isDone == false) {
                    cancelCurrentRequest()
                } else {
                    triggerSend()
                }
            }
        }
        val sendHolder = JPanel(BorderLayout()).apply {
            isOpaque = false
            add(sendButton, BorderLayout.SOUTH)
        }

        composerCard.add(inputScroll, BorderLayout.CENTER)
        composerCard.add(sendHolder, BorderLayout.EAST)

        bottomWrapper.add(statusRow, BorderLayout.NORTH)
        bottomWrapper.add(composerCard, BorderLayout.CENTER)
        f.add(bottomWrapper, BorderLayout.SOUTH)

        restorePersistedChat()
        return f
    }

    private fun buildPlaylistPanel(): JPanel {
        val panel = RoundedPanel(
            radius = 16,
            fillColor = bgPanel,
            strokeColor = borderSubtle,
            layout = BorderLayout(0, 10)
        ).apply {
            border = EmptyBorder(14, 14, 12, 14)
            preferredSize = Dimension(370, 400)
        }

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        val headingRow = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            alignmentX = Component.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 28)
        }
        val heading = JLabel("AI 推荐歌单").apply {
            font = Font("Microsoft YaHei UI", Font.BOLD, 14)
            foreground = textPrimary
        }
        playlistCountBadge = JLabel("0 首").apply {
            font = tinyFont
            foreground = textSecondary
            border = EmptyBorder(2, 8, 2, 8)
        }
        val countPill = RoundedPanel(
            radius = 10,
            fillColor = bgInput,
            strokeColor = borderSubtle,
            layout = BorderLayout()
        ).apply {
            add(playlistCountBadge, BorderLayout.CENTER)
        }
        headingRow.add(heading, BorderLayout.WEST)
        headingRow.add(countPill, BorderLayout.EAST)

        playlistTitleField = styledTextField("AI 推荐歌单").apply {
            maximumSize = Dimension(Int.MAX_VALUE, 34)
            alignmentX = Component.LEFT_ALIGNMENT
        }
        playlistDescLabel = JLabel("向 AI 提出选歌需求后，曲目清单将显示在这里").apply {
            font = smallFont
            foreground = textSecondary
            alignmentX = Component.LEFT_ALIGNMENT
        }

        header.add(headingRow)
        header.add(Box.createVerticalStrut(8))
        header.add(playlistTitleField)
        header.add(Box.createVerticalStrut(6))
        header.add(playlistDescLabel)

        trackListPanel = ScrollableColumnPanel().apply {
            border = EmptyBorder(6, 6, 6, 6)
        }
        val listScroll = JScrollPane(trackListPanel).apply {
            border = BorderFactory.createLineBorder(borderSubtle, 1)
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
            applyModernScrollBars(bgMain)
        }

        val footer = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        val rowTop = JPanel(BorderLayout(6, 0)).apply {
            isOpaque = false
        }
        val selectRow = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            isOpaque = false
        }
        val selectAllBtn = compactSecondaryButton("全选").apply {
            addActionListener {
                trackCheckBoxes.forEach { it.first.isSelected = true }
                updateSelectedCountBadge()
            }
        }
        val unselectAllBtn = compactSecondaryButton("全不选").apply {
            addActionListener {
                trackCheckBoxes.forEach { it.first.isSelected = false }
                updateSelectedCountBadge()
            }
        }
        selectRow.add(selectAllBtn)
        selectRow.add(unselectAllBtn)

        val historyBtn = compactSecondaryButton("导出记录").apply {
            addActionListener { frame?.let { showExportHistoryDialog(it) } }
        }
        rowTop.add(selectRow, BorderLayout.WEST)
        rowTop.add(historyBtn, BorderLayout.EAST)

        val actionRow = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
            isOpaque = false
        }
        openFolderButton = secondaryButton("打开目录").apply {
            addActionListener {
                val file = lastExportedFile
                if (file != null) {
                    M3u8Exporter.revealInExplorer(file)
                } else {
                    M3u8Exporter.openDirectory(PluginConfig.load().resolveExportDir())
                }
            }
        }
        exportButton = RoundedButton(
            text = "一键导出 .m3u8",
            normalBg = accentSuccess,
            hoverBg = SpwTheme.successHover,
            fg = Color.WHITE,
            radius = 10,
            strokeColor = null,
            padding = Insets(7, 14, 7, 14)
        ).apply {
            font = boldFont
            isEnabled = false
            addActionListener { exportSelectedPlaylist() }
        }
        actionRow.add(openFolderButton)
        actionRow.add(exportButton)

        footer.add(rowTop)
        footer.add(Box.createVerticalStrut(8))
        footer.add(actionRow)

        panel.add(header, BorderLayout.NORTH)
        panel.add(listScroll, BorderLayout.CENTER)
        panel.add(footer, BorderLayout.SOUTH)
        return panel
    }

    private fun cancelCurrentRequest() {
        requestSeq.incrementAndGet()
        activeCancelFlag.set(true)
        openAiClient.cancelActiveConnection()
        currentTask?.cancel(true)
        setBusy(false)
        setStatus("已中止本次请求", accentWarn)
    }

    fun testConnectionFromSettings() {
        val settings = PluginConfig.load()
        runCatching {
            WorkshopApi.ui.toast(
                "正在测试 ${settings.provider.displayName}（${settings.model}）连接...",
                WorkshopApi.Ui.ToastType.Success
            )
        }
        auxExecutor.submit {
            try {
                val result = openAiClient.testConnection(settings)
                runCatching {
                    WorkshopApi.ui.toast(result, WorkshopApi.Ui.ToastType.Success)
                }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                runCatching {
                    WorkshopApi.ui.toast("测试连接失败：$msg", WorkshopApi.Ui.ToastType.Error)
                }
            }
        }
    }

    fun fetchAndPickModelFromSettings() {
        val settings = PluginConfig.load()
        runCatching {
            WorkshopApi.ui.toast(
                "正在从 ${settings.provider.displayName} 获取模型列表...",
                WorkshopApi.Ui.ToastType.Success
            )
        }
        auxExecutor.submit {
            try {
                val models = openAiClient.fetchModels(settings)
                if (models.isEmpty()) {
                    runCatching {
                        WorkshopApi.ui.toast("接口返回的模型列表为空，请手动输入模型名称", WorkshopApi.Ui.ToastType.Warning)
                    }
                    return@submit
                }
                SwingUtilities.invokeLater {
                    val chosen = showModelPickerDialog(frame, settings.provider.displayName, models, settings.model)
                    if (chosen != null) {
                        PluginConfig.updateModel(chosen)
                        val state = dataStore.loadPresets(PluginConfig.load())
                        val active = state.activePreset().copy(
                            providerId = settings.provider.id,
                            baseUrl = settings.effectiveBaseUrl(),
                            apiKey = settings.apiKey,
                            model = chosen
                        )
                        presetsState = dataStore.upsertPreset(state, active, setActive = true)
                        if (frame != null) {
                            syncTopPresetCombo(presetsState!!)
                            updateMetaBadge()
                        }
                        runCatching {
                            WorkshopApi.ui.toast("已选择模型：$chosen（重新进入设置页即可看到更新）", WorkshopApi.Ui.ToastType.Success)
                        }
                    }
                }
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                runCatching {
                    WorkshopApi.ui.toast(msg, WorkshopApi.Ui.ToastType.Error)
                }
            }
        }
    }

    private fun showModelPickerDialog(
        owner: Component?,
        providerName: String,
        models: List<String>,
        currentModel: String
    ): String? {
        var selectedModel: String? = null
        val dialog = JDialog(owner as? JFrame, "选择模型 · $providerName（共 ${models.size} 个）", true).apply {
            size = Dimension(480, 440)
            setLocationRelativeTo(owner)
            contentPane.background = bgPanel
            layout = BorderLayout(0, 8)
            isAlwaysOnTop = true
        }

        val searchField = styledTextField("").apply {
            toolTipText = "输入关键词筛选模型名称"
        }
        val top = JPanel(BorderLayout(8, 0)).apply {
            background = bgPanel
            border = EmptyBorder(10, 12, 0, 12)
            add(JLabel("筛选：").apply {
                foreground = textPrimary
                font = uiFont
            }, BorderLayout.WEST)
            add(searchField, BorderLayout.CENTER)
        }

        val listModel = DefaultListModel<String>()
        fun applyFilter(keyword: String) {
            listModel.clear()
            val q = keyword.trim().lowercase()
            val filtered = if (q.isEmpty()) models else models.filter { it.lowercase().contains(q) }
            filtered.forEach { listModel.addElement(it) }
        }
        applyFilter("")

        val modelList = JList(listModel).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            background = bgMain
            foreground = textPrimary
            font = uiFont
            fixedCellHeight = 30
            setSelectedValue(currentModel, true)
            cellRenderer = darkComboRenderer()
        }

        searchField.addKeyListener(object : KeyAdapter() {
            override fun keyReleased(e: KeyEvent) {
                applyFilter(searchField.text)
                if (!listModel.isEmpty) {
                    modelList.selectedIndex = 0
                }
            }
        })

        modelList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && modelList.selectedValue != null) {
                    selectedModel = modelList.selectedValue
                    dialog.dispose()
                }
            }
        })

        val scroll = JScrollPane(modelList).apply {
            border = EmptyBorder(0, 12, 0, 12)
            applyModernScrollBars(bgMain)
        }

        val btnRow = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 8)).apply {
            background = bgPanel
            border = BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle)
        }
        val cancelBtn = secondaryButton("取消").apply {
            addActionListener { dialog.dispose() }
        }
        val okBtn = primaryButton("使用所选模型").apply {
            addActionListener {
                selectedModel = modelList.selectedValue
                dialog.dispose()
            }
        }
        btnRow.add(cancelBtn)
        btnRow.add(okBtn)

        dialog.add(top, BorderLayout.NORTH)
        dialog.add(scroll, BorderLayout.CENTER)
        dialog.add(btnRow, BorderLayout.SOUTH)
        dialog.isVisible = true
        return selectedModel
    }

    private fun triggerSend() {
        val text = inputArea.text.trim()
        if (text.isEmpty()) return
        if (currentTask?.isDone == false) return

        val settings = PluginConfig.load()
        if (settings.requiresApiKey() && settings.apiKey.isBlank()) {
            appendMessage(
                sender = "系统提示",
                content = "尚未配置 API Key，请先点击右上角「API 设置」选择厂商并填写密钥（本地 Ollama 可免 Key 使用）。",
                role = "system",
                persist = false
            )
            frame?.let { showSettingsDialog(it) }
            return
        }

        inputArea.text = ""
        appendMessage("你", text, "user", persist = true)
        setBusy(true)
        setStatus("正在准备请求...", textSecondary)

        val mySeq = requestSeq.incrementAndGet()
        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        var activeBubble: MessageBubbleHandle? = null

        currentTask = executor.submit {
            try {
                val reply = openAiClient.sendMessage(
                    userMessage = text,
                    settings = settings,
                    onStatus = { status ->
                        SwingUtilities.invokeLater {
                            if (requestSeq.get() == mySeq) {
                                setStatus(status, accent)
                            }
                        }
                    },
                    onDelta = { chunk ->
                        SwingUtilities.invokeLater {
                            if (requestSeq.get() != mySeq) return@invokeLater
                            val bubble = activeBubble ?: addBubbleCard("AI 音乐助手", "", "assistant").also {
                                activeBubble = it
                                setStatus("正在接收流式回复...", accent)
                            }
                            bubble.append(chunk)
                        }
                    },
                    isCancelled = { cancelFlag.get() || requestSeq.get() != mySeq }
                )
                SwingUtilities.invokeLater {
                    if (requestSeq.get() != mySeq) return@invokeLater
                    if (activeBubble != null) {
                        displayMessages.add(ChatDisplayMessage("AI 音乐助手", reply.text, "assistant"))
                    } else {
                        appendMessage("AI 音乐助手", reply.text, "assistant", persist = true)
                    }
                    persistChatAsync()
                    reply.proposal?.let { renderProposal(it) }
                    updateMetaBadge()
                    setBusy(false)
                    setStatus("完成", accentSuccess)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                SwingUtilities.invokeLater {
                    activeBubble?.append(" [已中止]")
                }
            } catch (e: Exception) {
                if (cancelFlag.get() || requestSeq.get() != mySeq) return@submit
                SwingUtilities.invokeLater {
                    if (requestSeq.get() != mySeq) return@invokeLater
                    val msg = e.message ?: e.javaClass.simpleName
                    appendMessage("请求错误", msg, "error", persist = false)
                    setBusy(false)
                    setStatus("请求失败：$msg", accentError)
                }
            }
        }
    }

    private fun preloadLibraryAsync(forceRefresh: Boolean) {
        auxExecutor.submit {
            try {
                SwingUtilities.invokeLater {
                    setStatus(if (forceRefresh) "正在刷新曲库..." else "正在加载曲库索引...", textSecondary)
                }
                val list = libraryService.ensureLoaded(forceRefresh = forceRefresh)
                SwingUtilities.invokeLater {
                    updateMetaBadge()
                    setStatus("曲库就绪（共 ${list.size} 首）", accentSuccess)
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    updateMetaBadge()
                    val msg = e.message ?: "读取曲库失败"
                    setStatus(msg, accentWarn)
                    if (!libraryService.hasLibraryReadPermission() && !permissionHintShownInChat) {
                        permissionHintShownInChat = true
                        appendMessage(
                            sender = "系统提示",
                            content = "当前未授予曲库读取权限（library-read）。请在 Salt Player 的「创意工坊 / 插件管理」中勾选本插件的曲库读取权限，然后点击右上角「刷新曲库」。",
                            role = "system",
                            persist = false
                        )
                    }
                }
            }
        }
    }

    private fun renderProposal(proposal: PlaylistProposal) {
        playlistTitleField.text = proposal.title
        playlistDescLabel.text = if (proposal.description.isNotBlank()) {
            proposal.description
        } else {
            "由 AI 从你的本地曲库精选"
        }

        trackListPanel.removeAll()
        trackCheckBoxes.clear()

        for ((idx, entry) in proposal.tracks.withIndex()) {
            val item = entry.item
            val title = item.title.ifBlank { "未知标题" }
            val artist = item.artist.ifBlank { "未知歌手" }
            val yearText = if (item.year > 0) " · ${item.year}" else ""
            val favHtml = if (item.isFavorite) " <span style='color:#F5B942'>★</span>" else ""
            val labelHtml = "<html><b>${escapeHtml(title)}</b>$favHtml<br>" +
                "<span style='color:#8E929E;font-size:11px'>${escapeHtml(artist)}$yearText</span></html>"

            val rowCard = RoundedPanel(
                radius = 10,
                fillColor = bgPanel,
                strokeColor = borderSubtle,
                layout = BorderLayout()
            ).apply {
                border = EmptyBorder(6, 8, 6, 8)
                alignmentX = Component.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 56)
            }

            val cb = JCheckBox(labelHtml, true).apply {
                isOpaque = false
                foreground = textPrimary
                font = uiFont
                isFocusPainted = false
                toolTipText = item.path
                addActionListener { updateSelectedCountBadge() }
            }

            rowCard.add(cb, BorderLayout.CENTER)
            trackCheckBoxes.add(cb to entry)
            trackListPanel.add(rowCard)
            if (idx < proposal.tracks.lastIndex) {
                trackListPanel.add(Box.createVerticalStrut(6))
            }
        }

        exportButton.isEnabled = trackCheckBoxes.isNotEmpty()
        updateSelectedCountBadge()
        trackListPanel.revalidate()
        trackListPanel.repaint()
    }

    private fun updateSelectedCountBadge() {
        val total = trackCheckBoxes.size
        val selected = trackCheckBoxes.count { it.first.isSelected }
        playlistCountBadge.text = if (total == 0) "0 首" else "已选 $selected / $total 首"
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
            runCatching { dataStore.addExportRecord(title, selected.size, file) }
            setStatus("已导出 ${selected.size} 首歌曲到：${file.fileName}", accentSuccess)
            appendMessage(
                sender = "导出完成",
                content = "歌单《$title》（${selected.size} 首）已导出：\n${file.toAbsolutePath()}\n可在 Salt Player 中选择「导入歌单」并播放。",
                role = "system",
                persist = true
            )
            persistChatAsync()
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
        val currentSettings = PluginConfig.load()
        var state = dataStore.loadPresets(currentSettings)
        var editingPreset = state.activePreset()

        val dialog = JDialog(owner, "AI 接口预设与导出设置", true).apply {
            size = Dimension(650, 560)
            setLocationRelativeTo(owner)
            contentPane.background = bgPanel
            layout = BorderLayout()
        }

        val form = JPanel(GridBagLayout()).apply {
            background = bgPanel
            border = EmptyBorder(12, 16, 10, 16)
        }
        val gbc = GridBagConstraints().apply {
            insets = Insets(5, 4, 5, 4)
            fill = GridBagConstraints.HORIZONTAL
        }

        val dialogPresetCombo = JComboBox<ApiPreset>().apply {
            font = uiFont
            background = bgInput
            foreground = textPrimary
            renderer = darkComboRenderer()
        }
        val presetNameField = styledTextField(editingPreset.name)
        val providerCombo = JComboBox(ApiProvider.entries.toTypedArray()).apply {
            font = uiFont
            background = bgInput
            foreground = textPrimary
            renderer = darkComboRenderer()
        }
        val baseUrlField = styledTextField(editingPreset.baseUrl)
        val apiKeyField = JPasswordField(editingPreset.apiKey).apply {
            background = bgInput
            foreground = textPrimary
            caretColor = textPrimary
            font = uiFont
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderSubtle, 1),
                EmptyBorder(6, 8, 6, 8)
            )
        }
        val modelField = styledTextField(editingPreset.model)
        val systemPromptArea = JTextArea(editingPreset.systemPrompt, 4, 30).apply {
            lineWrap = true
            wrapStyleWord = true
            background = bgInput
            foreground = textPrimary
            caretColor = textPrimary
            font = smallFont
            border = EmptyBorder(6, 8, 6, 8)
        }
        val systemPromptScroll = JScrollPane(systemPromptArea).apply {
            border = BorderFactory.createLineBorder(borderSubtle, 1)
            preferredSize = Dimension(320, 78)
            applyModernScrollBars(bgInput)
        }
        val exportDirField = styledTextField(currentSettings.exportDir)
        val countSpinner = JSpinner(SpinnerNumberModel(currentSettings.defaultPlaylistCount, 5, 50, 1)).apply {
            font = uiFont
        }
        val testStatusLabel = JLabel("提示：选择模型厂商后无需手填 Base URL；本地 Ollama 可留空 API Key").apply {
            font = smallFont
            foreground = textSecondary
        }

        var syncingDialogCombo = false
        var syncingProvider = false

        fun updateBaseUrlFieldState(provider: ApiProvider) {
            val isCustom = provider == ApiProvider.CUSTOM
            baseUrlField.isEditable = isCustom
            baseUrlField.foreground = if (isCustom) textPrimary else textSecondary
            if (!isCustom) {
                baseUrlField.text = provider.defaultBaseUrl
            }
        }

        fun buildProbeSettings(): AiSettings {
            val selectedProvider = (providerCombo.selectedItem as? ApiProvider) ?: ApiProvider.CUSTOM
            val url = if (selectedProvider != ApiProvider.CUSTOM) {
                selectedProvider.defaultBaseUrl
            } else {
                baseUrlField.text.trim().ifEmpty { PluginConfig.DEFAULT_BASE_URL }
            }
            return AiSettings(
                providerId = selectedProvider.id,
                baseUrl = url,
                apiKey = String(apiKeyField.password).trim(),
                model = modelField.text.trim().ifEmpty { selectedProvider.defaultModel },
                systemPrompt = systemPromptArea.text.trim(),
                exportDir = exportDirField.text.trim(),
                defaultPlaylistCount = (countSpinner.value as Number).toInt()
            )
        }

        fun bindPresetToFields(p: ApiPreset) {
            editingPreset = p
            presetNameField.text = p.name
            val resolvedProvider = ApiProvider.fromId(p.providerId) ?: ApiProvider.inferFromBaseUrl(p.baseUrl)
            syncingProvider = true
            providerCombo.selectedItem = resolvedProvider
            syncingProvider = false
            baseUrlField.text = if (resolvedProvider != ApiProvider.CUSTOM) resolvedProvider.defaultBaseUrl else p.baseUrl
            updateBaseUrlFieldState(resolvedProvider)
            apiKeyField.text = p.apiKey
            modelField.text = p.model
            systemPromptArea.text = p.systemPrompt
        }

        fun reloadDialogCombo(selectedId: String) {
            syncingDialogCombo = true
            val model = DefaultComboBoxModel<ApiPreset>()
            state.presets.forEach { model.addElement(it) }
            dialogPresetCombo.model = model
            val target = state.presets.firstOrNull { it.id == selectedId } ?: state.presets.first()
            dialogPresetCombo.selectedItem = target
            bindPresetToFields(target)
            syncingDialogCombo = false
        }

        dialogPresetCombo.addActionListener {
            if (syncingDialogCombo) return@addActionListener
            val picked = dialogPresetCombo.selectedItem as? ApiPreset ?: return@addActionListener
            bindPresetToFields(picked)
        }

        providerCombo.addActionListener {
            if (syncingProvider) return@addActionListener
            val p = providerCombo.selectedItem as? ApiProvider ?: return@addActionListener
            updateBaseUrlFieldState(p)
            if (p != ApiProvider.CUSTOM) {
                modelField.text = p.defaultModel
            }
            testStatusLabel.text = if (p == ApiProvider.CUSTOM) {
                "自定义模式：请手动填写兼容 OpenAI 格式的 Base URL"
            } else {
                "已自动匹配 ${p.displayName} 接口地址：${p.defaultBaseUrl}"
            }
            testStatusLabel.foreground = textSecondary
        }

        val fetchModelsBtn = secondaryButton("获取模型列表").apply {
            addActionListener {
                val probe = buildProbeSettings()
                isEnabled = false
                testStatusLabel.text = "正在从 ${probe.provider.displayName} 获取模型列表..."
                testStatusLabel.foreground = textSecondary
                auxExecutor.submit {
                    try {
                        val models = openAiClient.fetchModels(probe)
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            if (models.isEmpty()) {
                                testStatusLabel.text = "接口未返回可用模型，请手动输入模型名称"
                                testStatusLabel.foreground = accentWarn
                            } else {
                                testStatusLabel.text = "已获取 ${models.size} 个可用模型"
                                testStatusLabel.foreground = accentSuccess
                                val picked = showModelPickerDialog(dialog, probe.provider.displayName, models, modelField.text.trim())
                                if (picked != null) {
                                    modelField.text = picked
                                    testStatusLabel.text = "已选择模型：$picked"
                                    testStatusLabel.foreground = accentSuccess
                                }
                            }
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater {
                            isEnabled = true
                            testStatusLabel.text = e.message ?: "获取模型列表失败"
                            testStatusLabel.foreground = accentError
                        }
                    }
                }
            }
        }

        val modelRow = JPanel(BorderLayout(6, 0)).apply {
            isOpaque = false
            add(modelField, BorderLayout.CENTER)
            add(fetchModelsBtn, BorderLayout.EAST)
        }

        val newPresetBtn = compactSecondaryButton("新建预设").apply {
            addActionListener {
                val templates = LocalDataStore.quickTemplates()
                val options = templates.map { "${it.name}（${it.model}）" }.toTypedArray()
                val chosen = JOptionPane.showInputDialog(
                    dialog,
                    "选择一个常用厂商模板创建新预设：",
                    "新建 API 预设",
                    JOptionPane.PLAIN_MESSAGE,
                    null,
                    options,
                    options.first()
                ) as? String ?: return@addActionListener
                val tpl = templates.getOrNull(options.indexOf(chosen)) ?: templates.first()
                val created = tpl.copy(id = LocalDataStore.newId())
                state = dataStore.upsertPreset(state, created, setActive = true)
                reloadDialogCombo(created.id)
                testStatusLabel.text = "已基于模板创建预设「${created.name}」，填写密钥后点击保存即可"
                testStatusLabel.foreground = accentSuccess
            }
        }
        val deletePresetBtn = RoundedButton(
            text = "删除",
            normalBg = bgInput,
            hoverBg = SpwTheme.bgHover,
            fg = accentError,
            radius = 8,
            strokeColor = borderSubtle,
            padding = Insets(4, 10, 4, 10)
        ).apply {
            font = smallFont
            addActionListener {
                if (state.presets.size <= 1) {
                    testStatusLabel.text = "至少需保留 1 组 API 预设"
                    testStatusLabel.foreground = accentWarn
                    return@addActionListener
                }
                val confirm = JOptionPane.showConfirmDialog(
                    dialog,
                    "确定删除预设「${editingPreset.name}」吗？",
                    "删除预设",
                    JOptionPane.YES_NO_OPTION
                )
                if (confirm == JOptionPane.YES_OPTION) {
                    state = dataStore.deletePreset(state, editingPreset.id)
                    reloadDialogCombo(state.activePresetId)
                    testStatusLabel.text = "已删除预设"
                    testStatusLabel.foreground = textSecondary
                }
            }
        }

        val presetBar = JPanel(BorderLayout(6, 0)).apply {
            isOpaque = false
            add(dialogPresetCombo, BorderLayout.CENTER)
            val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                isOpaque = false
                add(newPresetBtn)
                add(deletePresetBtn)
            }
            add(rightBtns, BorderLayout.EAST)
        }

        fun addRow(row: Int, label: String, comp: Component, weightY: Double = 0.0) {
            gbc.gridx = 0
            gbc.gridy = row
            gbc.gridwidth = 1
            gbc.weightx = 0.0
            gbc.weighty = 0.0
            gbc.anchor = GridBagConstraints.NORTHWEST
            form.add(JLabel(label).apply {
                foreground = textPrimary
                font = uiFont
            }, gbc)

            gbc.gridx = 1
            gbc.weightx = 1.0
            gbc.weighty = weightY
            gbc.fill = if (weightY > 0) GridBagConstraints.BOTH else GridBagConstraints.HORIZONTAL
            form.add(comp, gbc)
        }

        addRow(0, "选择预设：", presetBar)
        addRow(1, "预设名称：", presetNameField)
        addRow(2, "模型厂商：", providerCombo)
        addRow(3, "API Base URL：", baseUrlField)
        addRow(4, "API Key：", apiKeyField)
        addRow(5, "模型名称：", modelRow)
        addRow(6, "系统提示词（可选）：", systemPromptScroll, weightY = 1.0)
        addRow(7, "导出目录（可选）：", exportDirField)
        addRow(8, "默认推荐曲数：", countSpinner)

        gbc.gridx = 0
        gbc.gridy = 9
        gbc.gridwidth = 2
        gbc.weightx = 1.0
        gbc.weighty = 0.0
        gbc.fill = GridBagConstraints.HORIZONTAL
        form.add(testStatusLabel, gbc)

        reloadDialogCombo(state.activePresetId)

        val btnRow = JPanel(BorderLayout()).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle),
                EmptyBorder(8, 14, 8, 14)
            )
        }

        val testBtn = secondaryButton("测试连接").apply {
            addActionListener {
                val probeSettings = buildProbeSettings()
                isEnabled = false
                testStatusLabel.text = "正在测试连接..."
                testStatusLabel.foreground = textSecondary
                auxExecutor.submit {
                    try {
                        val result = openAiClient.testConnection(probeSettings)
                        SwingUtilities.invokeLater {
                            testStatusLabel.text = result
                            testStatusLabel.foreground = accentSuccess
                            isEnabled = true
                        }
                    } catch (e: Exception) {
                        SwingUtilities.invokeLater {
                            testStatusLabel.text = e.message ?: "连接失败"
                            testStatusLabel.foreground = accentError
                            isEnabled = true
                        }
                    }
                }
            }
        }

        val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            isOpaque = false
        }
        val cancelBtn = secondaryButton("取消").apply {
            addActionListener { dialog.dispose() }
        }
        val saveBtn = primaryButton("保存并启用").apply {
            addActionListener {
                val probe = buildProbeSettings()
                val updatedPreset = editingPreset.copy(
                    name = presetNameField.text.trim().ifEmpty { probe.provider.displayName },
                    providerId = probe.provider.id,
                    baseUrl = probe.effectiveBaseUrl(),
                    apiKey = probe.apiKey,
                    model = probe.model,
                    systemPrompt = probe.systemPrompt
                )
                state = dataStore.upsertPreset(state, updatedPreset, setActive = true)
                presetsState = state

                PluginConfig.save(probe)
                syncTopPresetCombo(state)
                updateMetaBadge()
                setStatus("已保存并启用预设：${updatedPreset.name}（${updatedPreset.model}）", accentSuccess)
                dialog.dispose()
            }
        }
        rightBtns.add(cancelBtn)
        rightBtns.add(saveBtn)

        btnRow.add(testBtn, BorderLayout.WEST)
        btnRow.add(rightBtns, BorderLayout.EAST)

        dialog.add(form, BorderLayout.CENTER)
        dialog.add(btnRow, BorderLayout.SOUTH)
        dialog.isVisible = true
    }

    private fun showExportHistoryDialog(owner: JFrame) {
        val dialog = JDialog(owner, "M3U8 歌单导出历史", true).apply {
            size = Dimension(640, 420)
            setLocationRelativeTo(owner)
            contentPane.background = bgPanel
            layout = BorderLayout()
        }

        val listModel = DefaultListModel<ExportHistoryRecord>()
        fun reloadRecords() {
            listModel.clear()
            dataStore.loadExportHistory().forEach { listModel.addElement(it) }
        }
        reloadRecords()

        val recordList = JList(listModel).apply {
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            background = bgMain
            foreground = textPrimary
            font = uiFont
            fixedCellHeight = 54
            cellRenderer = object : DefaultListCellRenderer() {
                override fun getListCellRendererComponent(
                    list: JList<*>,
                    value: Any?,
                    index: Int,
                    isSelected: Boolean,
                    cellHasFocus: Boolean
                ): Component {
                    val rec = value as? ExportHistoryRecord
                    val exists = rec != null && runCatching { Files.exists(Paths.get(rec.filePath)) }.getOrDefault(false)
                    val statusTag = if (exists) "" else " [文件不存在]"
                    val html = if (rec != null) {
                        "<html><b>${escapeHtml(rec.title)}</b>（${rec.trackCount} 首）" +
                            "&nbsp;&nbsp;<span style='color:#8E929E'>${escapeHtml(rec.exportedAt)}$statusTag</span><br>" +
                            "<span style='color:#6D727E;font-size:11px'>${escapeHtml(rec.filePath)}</span></html>"
                    } else {
                        ""
                    }
                    return (super.getListCellRendererComponent(list, html, index, isSelected, cellHasFocus) as JLabel).apply {
                        background = if (isSelected) SpwTheme.userBubbleBg else bgMain
                        foreground = textPrimary
                        border = EmptyBorder(6, 10, 6, 10)
                    }
                }
            }
        }

        val scroll = JScrollPane(recordList).apply {
            border = EmptyBorder(10, 12, 10, 12)
            applyModernScrollBars(bgMain)
        }

        val footer = JPanel(BorderLayout()).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle),
                EmptyBorder(8, 12, 8, 12)
            )
        }

        val leftBtns = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply { isOpaque = false }
        val deleteBtn = RoundedButton(
            text = "删除记录",
            normalBg = bgInput,
            hoverBg = SpwTheme.bgHover,
            fg = accentError,
            radius = 8,
            strokeColor = borderSubtle
        ).apply {
            font = smallFont
            addActionListener {
                val rec = recordList.selectedValue ?: return@addActionListener
                dataStore.deleteExportRecord(rec.id)
                reloadRecords()
            }
        }
        val clearAllBtn = compactSecondaryButton("清空全部").apply {
            addActionListener {
                if (listModel.isEmpty) return@addActionListener
                val confirm = JOptionPane.showConfirmDialog(
                    dialog,
                    "确定清空所有导出历史记录吗？（不会删除已导出的 .m3u8 文件）",
                    "清空历史",
                    JOptionPane.YES_NO_OPTION
                )
                if (confirm == JOptionPane.YES_OPTION) {
                    dataStore.clearExportHistory()
                    reloadRecords()
                }
            }
        }
        leftBtns.add(deleteBtn)
        leftBtns.add(clearAllBtn)

        val rightBtns = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply { isOpaque = false }
        val copyPathBtn = secondaryButton("复制路径").apply {
            addActionListener {
                val rec = recordList.selectedValue ?: return@addActionListener
                copyToClipboard(rec.filePath)
                setStatus("已复制路径：${rec.filePath}", accentSuccess)
            }
        }
        val revealBtn = primaryButton("定位文件").apply {
            addActionListener {
                val rec = recordList.selectedValue ?: return@addActionListener
                val path = Paths.get(rec.filePath)
                if (Files.exists(path)) {
                    M3u8Exporter.revealInExplorer(path)
                } else {
                    M3u8Exporter.openDirectory(path.parent)
                }
            }
        }
        val closeBtn = secondaryButton("关闭").apply {
            addActionListener { dialog.dispose() }
        }
        rightBtns.add(copyPathBtn)
        rightBtns.add(revealBtn)
        rightBtns.add(closeBtn)

        footer.add(leftBtns, BorderLayout.WEST)
        footer.add(rightBtns, BorderLayout.EAST)

        dialog.add(scroll, BorderLayout.CENTER)
        dialog.add(footer, BorderLayout.SOUTH)
        dialog.isVisible = true
    }

    private fun refreshPresetsFromDisk() {
        val current = PluginConfig.load()
        val state = dataStore.loadPresets(current)
        presetsState = state
        syncTopPresetCombo(state)
    }

    private fun syncTopPresetCombo(state: PresetsState) {
        updatingPresetCombo = true
        val model = DefaultComboBoxModel<ApiPreset>()
        state.presets.forEach { model.addElement(it) }
        presetCombo.model = model
        presetCombo.selectedItem = state.activePreset()
        updatingPresetCombo = false
    }

    private fun restorePersistedChat() {
        val persisted = dataStore.loadChatState()
        if (persisted.displayMessages.isEmpty()) {
            appendWelcomeMessage(persist = false)
            return
        }
        openAiClient.restoreHistory(persisted.llmHistory)
        displayMessages.clear()
        for (msg in persisted.displayMessages) {
            appendMessage(msg.sender, msg.content, msg.role, persist = true)
        }
        setStatus("已恢复上次本地对话（${persisted.displayMessages.size} 条消息）", textSecondary)
    }

    private fun persistChatAsync() {
        val llmSnapshot = openAiClient.exportHistory()
        val displaySnapshot = displayMessages.toList()
        auxExecutor.submit {
            runCatching { dataStore.saveChatState(llmSnapshot, displaySnapshot) }
        }
    }

    private fun updateMetaBadge() {
        val count = libraryService.getCachedCount()
        metaBadgeLabel.text = if (libraryService.hasLibraryReadPermission()) {
            "本地曲库 $count 首"
        } else {
            "未授权曲库读取"
        }
    }

    private fun setBusy(busy: Boolean) {
        sendButton.text = if (busy) "停止" else "发送"
        if (busy) {
            sendButton.setColors(accentError, SpwTheme.errorHover)
        } else {
            sendButton.setColors(accent, SpwTheme.accentHover)
        }
        inputArea.isEditable = !busy
        presetCombo.isEnabled = !busy
    }

    private fun setStatus(text: String, color: Color) {
        statusLabel.text = text
        statusLabel.foreground = color
        statusDotLabel.foreground = color
    }

    private fun clearChatBubbles() {
        chatListPanel.removeAll()
        chatListPanel.revalidate()
        chatListPanel.repaint()
    }

    private fun appendWelcomeMessage(persist: Boolean) {
        appendMessage(
            sender = "AI 音乐助手",
            content = "你好！我可以读取你的 Salt Player 本地音乐库与当前播放歌曲。\n" +
                "你可以点击上方快捷提问，或直接告诉我：\n" +
                "• 我的听歌品味是什么样的？\n" +
                "• 聊聊我现在正在听的这首歌\n" +
                "• 挑 15 首适合雨天 / 深夜 / 运动的歌，生成可导出的 M3U8 歌单\n\n" +
                "首次使用请点击右上角「API 设置」选择模型厂商并填写密钥（支持本地 Ollama 免 Key）。",
            role = "assistant",
            persist = persist
        )
    }

    private fun appendMessage(
        sender: String,
        content: String,
        role: String,
        persist: Boolean
    ) {
        addBubbleCard(sender, content, role)
        if (persist) {
            displayMessages.add(ChatDisplayMessage(sender, content, role))
        }
    }

    private fun addBubbleCard(sender: String, initialContent: String, role: String): MessageBubbleHandle {
        val (bubbleBg, bubbleBorder, senderColor, wrapperPadding) = when (role) {
            "user" -> BubbleStyle(
                SpwTheme.userBubbleBg,
                SpwTheme.userBubbleBorder,
                Color(0x9A, 0xC2, 0xFF),
                EmptyBorder(4, 64, 6, 2)
            )
            "assistant" -> BubbleStyle(
                SpwTheme.aiBubbleBg,
                SpwTheme.borderSubtle,
                accentSuccess,
                EmptyBorder(4, 2, 6, 40)
            )
            "error" -> BubbleStyle(
                SpwTheme.errorBubbleBg,
                Color(0x61, 0x2C, 0x30),
                accentError,
                EmptyBorder(4, 16, 6, 16)
            )
            else -> BubbleStyle(
                SpwTheme.systemBubbleBg,
                Color(0x4D, 0x42, 0x2B),
                accentWarn,
                EmptyBorder(4, 16, 6, 16)
            )
        }

        val bodyArea = JTextArea(initialContent).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            isOpaque = false
            foreground = textPrimary
            font = uiFont
            border = EmptyBorder(4, 0, 0, 0)
        }

        val headerRow = JPanel(BorderLayout()).apply {
            isOpaque = false
        }
        val senderLabel = JLabel(sender).apply {
            font = Font("Microsoft YaHei UI", Font.BOLD, 12)
            foreground = senderColor
        }
        headerRow.add(senderLabel, BorderLayout.WEST)

        if (role == "assistant") {
            val copyBtn = RoundedButton(
                text = "复制",
                normalBg = bgInput,
                hoverBg = SpwTheme.bgHover,
                fg = textSecondary,
                radius = 8,
                strokeColor = borderSubtle,
                padding = Insets(2, 8, 2, 8)
            ).apply {
                font = tinyFont
                addActionListener {
                    copyToClipboard(bodyArea.text)
                    setStatus("已复制回复内容", accentSuccess)
                }
            }
            headerRow.add(copyBtn, BorderLayout.EAST)
        }

        val card = RoundedPanel(
            radius = 14,
            fillColor = bubbleBg,
            strokeColor = bubbleBorder,
            layout = BorderLayout(0, 4)
        ).apply {
            border = EmptyBorder(10, 14, 10, 14)
            add(headerRow, BorderLayout.NORTH)
            add(bodyArea, BorderLayout.CENTER)
        }

        val wrapper = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = wrapperPadding
            alignmentX = Component.LEFT_ALIGNMENT
            add(card, BorderLayout.CENTER)
        }

        chatListPanel.add(wrapper)
        refreshChatScrollToBottom()
        return MessageBubbleHandle(bodyArea) { refreshChatScrollToBottom() }
    }

    private data class BubbleStyle(
        val bg: Color,
        val border: Color,
        val senderColor: Color,
        val padding: EmptyBorder
    )

    private fun refreshChatScrollToBottom() {
        chatListPanel.revalidate()
        chatListPanel.repaint()
        SwingUtilities.invokeLater {
            val bar = chatScrollPane.verticalScrollBar
            bar.value = bar.maximum
        }
    }

    private fun copyToClipboard(text: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }

    private fun darkComboRenderer(): DefaultListCellRenderer = object : DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>,
            value: Any?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean
        ): Component = (super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus) as JLabel).apply {
            background = if (isSelected) accent else bgInput
            foreground = if (isSelected) Color.WHITE else textPrimary
            border = EmptyBorder(5, 8, 5, 8)
        }
    }

    private fun styledTextField(initial: String): JTextField = JTextField(initial).apply {
        background = bgInput
        foreground = textPrimary
        caretColor = textPrimary
        font = uiFont
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(borderSubtle, 1),
            EmptyBorder(6, 10, 6, 10)
        )
    }

    private fun primaryButton(text: String): RoundedButton = RoundedButton(
        text = text,
        normalBg = accent,
        hoverBg = SpwTheme.accentHover,
        fg = Color.WHITE,
        radius = 10,
        strokeColor = null,
        padding = Insets(6, 14, 6, 14)
    ).apply {
        font = boldFont
    }

    private fun secondaryButton(text: String): RoundedButton = RoundedButton(
        text = text,
        normalBg = bgInput,
        hoverBg = SpwTheme.bgHover,
        fg = textPrimary,
        radius = 10,
        strokeColor = borderSubtle,
        padding = Insets(6, 12, 6, 12)
    ).apply {
        font = smallFont
    }

    private fun compactSecondaryButton(text: String): RoundedButton = RoundedButton(
        text = text,
        normalBg = bgInput,
        hoverBg = SpwTheme.bgHover,
        fg = textPrimary,
        radius = 8,
        strokeColor = borderSubtle,
        padding = Insets(4, 10, 4, 10)
    ).apply {
        font = smallFont
    }

    private fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}
