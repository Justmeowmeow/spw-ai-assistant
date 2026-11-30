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
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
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
import javax.swing.JTextPane
import javax.swing.ListSelectionModel
import javax.swing.SpinnerNumberModel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import javax.swing.border.EmptyBorder
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.StyleConstants

class AiChatWindow(
    private val libraryService: LibraryService,
    private val openAiClient: OpenAiClient,
    private val dataStore: LocalDataStore = LocalDataStore()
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
    private val smallFont = Font("Microsoft YaHei UI", Font.PLAIN, 12)
    private val boldFont = Font("Microsoft YaHei UI", Font.BOLD, 13)
    private val titleFont = Font("Microsoft YaHei UI", Font.BOLD, 15)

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
    private lateinit var chatPane: JTextPane
    private lateinit var inputArea: JTextArea
    private lateinit var sendButton: JButton
    private lateinit var statusLabel: JLabel
    private lateinit var metaLabel: JLabel
    private lateinit var presetCombo: JComboBox<ApiPreset>

    private lateinit var playlistTitleField: JTextField
    private lateinit var playlistDescLabel: JLabel
    private lateinit var trackListPanel: JPanel
    private lateinit var exportButton: JButton
    private lateinit var openFolderButton: JButton
    private val trackCheckBoxes = mutableListOf<Pair<JCheckBox, TrackEntry>>()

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
            size = Dimension(1100, 720)
            minimumSize = Dimension(880, 560)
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
        presetCombo = JComboBox<ApiPreset>().apply {
            font = smallFont
            background = bgInput
            foreground = textPrimary
            preferredSize = Dimension(190, 30)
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
                    setStatus("已切换 API 预设：${selected.name}（${selected.model}）", accentSuccess)
                }
            }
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
                dataStore.clearChatState()
                displayMessages.clear()
                chatPane.text = ""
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
            font = smallFont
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
                    cancelCurrentRequest()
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

        restorePersistedChat()
        return f
    }

    private fun buildPlaylistPanel(): JPanel {
        val panel = JPanel(BorderLayout(0, 8)).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(borderSubtle, 1),
                EmptyBorder(10, 12, 10, 12)
            )
            preferredSize = Dimension(350, 400)
        }

        val header = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
        }
        val heading = JLabel("AI 推荐歌单（可导出 M3U8）").apply {
            font = boldFont
            foreground = textPrimary
            alignmentX = Component.LEFT_ALIGNMENT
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
            alignmentX = Component.LEFT_ALIGNMENT
        }
        playlistDescLabel = JLabel("向 AI 提出选歌需求后，曲目清单将显示在这里").apply {
            font = smallFont
            foreground = textSecondary
            alignmentX = Component.LEFT_ALIGNMENT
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
        val selectAllBtn = styledButton("全选", bgInput, textPrimary).apply {
            addActionListener { trackCheckBoxes.forEach { it.first.isSelected = true } }
        }
        val unselectAllBtn = styledButton("全不选", bgInput, textPrimary).apply {
            addActionListener { trackCheckBoxes.forEach { it.first.isSelected = false } }
        }
        selectRow.add(selectAllBtn)
        selectRow.add(unselectAllBtn)

        val historyBtn = styledButton("导出记录", bgInput, textPrimary).apply {
            addActionListener { frame?.let { showExportHistoryDialog(it) } }
        }
        rowTop.add(selectRow, BorderLayout.WEST)
        rowTop.add(historyBtn, BorderLayout.EAST)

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

        footer.add(rowTop)
        footer.add(Box.createVerticalStrut(6))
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
            fixedCellHeight = 28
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

        modelList.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount == 2 && modelList.selectedValue != null) {
                    selectedModel = modelList.selectedValue
                    dialog.dispose()
                }
            }
        })

        val scroll = JScrollPane(modelList).apply {
            border = EmptyBorder(0, 12, 0, 12)
            viewport.background = bgMain
        }

        val btnRow = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 8)).apply {
            background = bgPanel
            border = BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle)
        }
        val cancelBtn = styledButton("取消", bgInput, textPrimary).apply {
            addActionListener { dialog.dispose() }
        }
        val okBtn = styledButton("使用所选模型", accent, Color.WHITE).apply {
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
                sender = "系统",
                content = "尚未配置 API Key，请先点击右上角「API 设置」填写你的接口信息（如使用本地 Ollama，填写 http://localhost:11434/v1 即可免 Key 使用）。",
                role = "system",
                senderColor = accentWarn,
                persist = false
            )
            frame?.let { showSettingsDialog(it) }
            return
        }

        inputArea.text = ""
        appendMessage("你", text, "user", accent, persist = true)
        setBusy(true)
        setStatus("正在准备请求...", textSecondary)

        val mySeq = requestSeq.incrementAndGet()
        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        val streamHeaderInserted = AtomicBoolean(false)

        currentTask = executor.submit {
            try {
                val reply = openAiClient.sendMessage(
                    userMessage = text,
                    settings = settings,
                    onStatus = { status ->
                        SwingUtilities.invokeLater {
                            if (requestSeq.get() == mySeq) {
                                setStatus(status, textSecondary)
                            }
                        }
                    },
                    onDelta = { chunk ->
                        SwingUtilities.invokeLater {
                            if (requestSeq.get() != mySeq) return@invokeLater
                            if (streamHeaderInserted.compareAndSet(false, true)) {
                                insertSenderHeader("AI 音乐助手", accentSuccess)
                                setStatus("正在接收流式回复...", textSecondary)
                            }
                            appendBodyText(chunk)
                        }
                    },
                    isCancelled = { cancelFlag.get() || requestSeq.get() != mySeq }
                )
                SwingUtilities.invokeLater {
                    if (requestSeq.get() != mySeq) return@invokeLater
                    if (streamHeaderInserted.get()) {
                        appendBodyText("\n\n")
                        displayMessages.add(ChatDisplayMessage("AI 音乐助手", reply.text, "assistant"))
                    } else {
                        appendMessage("AI 音乐助手", reply.text, "assistant", accentSuccess, persist = true)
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
                    if (streamHeaderInserted.get()) {
                        appendBodyText(" [已中止]\n\n")
                    }
                }
            } catch (e: Exception) {
                if (cancelFlag.get() || requestSeq.get() != mySeq) return@submit
                SwingUtilities.invokeLater {
                    if (requestSeq.get() != mySeq) return@invokeLater
                    if (streamHeaderInserted.get()) {
                        appendBodyText("\n\n")
                    }
                    val msg = e.message ?: e.javaClass.simpleName
                    appendMessage("错误", msg, "error", accentError, persist = false)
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
                    setStatus("曲库就绪（共 ${list.size} 首）", textSecondary)
                }
            } catch (e: Exception) {
                SwingUtilities.invokeLater {
                    updateMetaBadge()
                    val msg = e.message ?: "读取曲库失败"
                    setStatus(msg, accentWarn)
                    if (!libraryService.hasLibraryReadPermission() && !permissionHintShownInChat) {
                        permissionHintShownInChat = true
                        appendMessage(
                            sender = "系统",
                            content = "当前未授予曲库读取权限（library-read）。请在 Salt Player 的「创意工坊 / 插件管理」中勾选本插件的曲库读取权限，然后点击右上角「刷新曲库」。",
                            role = "system",
                            senderColor = accentWarn,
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
            runCatching { dataStore.addExportRecord(title, selected.size, file) }
            setStatus("已导出 ${selected.size} 首歌曲到：${file.toAbsolutePath()}", accentSuccess)
            appendMessage(
                sender = "系统",
                content = "歌单《$title》（${selected.size} 首）已导出：\n${file.toAbsolutePath()}\n可在 Salt Player 中选择「导入歌单」并播放。",
                role = "system",
                senderColor = accentSuccess,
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
            viewport.background = bgInput
            preferredSize = Dimension(320, 78)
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

        val fetchModelsBtn = styledButton("获取模型列表", bgInput, textPrimary).apply {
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

        val newPresetBtn = styledButton("新建预设", bgInput, textPrimary).apply {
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
        val deletePresetBtn = styledButton("删除", bgInput, accentError).apply {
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

        val testBtn = styledButton("测试连接", bgInput, textPrimary).apply {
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
        val cancelBtn = styledButton("取消", bgInput, textPrimary).apply {
            addActionListener { dialog.dispose() }
        }
        val saveBtn = styledButton("保存并启用", accent, Color.WHITE).apply {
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
            fixedCellHeight = 52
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
                            "&nbsp;&nbsp;<span style='color:#9EA6B8'>${escapeHtml(rec.exportedAt)}$statusTag</span><br>" +
                            "<span style='color:#8A92A3;font-size:11px'>${escapeHtml(rec.filePath)}</span></html>"
                    } else {
                        ""
                    }
                    return (super.getListCellRendererComponent(list, html, index, isSelected, cellHasFocus) as JLabel).apply {
                        background = if (isSelected) Color(0x2F, 0x3A, 0x4E) else bgMain
                        foreground = textPrimary
                        border = EmptyBorder(6, 10, 6, 10)
                    }
                }
            }
        }

        val scroll = JScrollPane(recordList).apply {
            border = EmptyBorder(10, 12, 10, 12)
            viewport.background = bgMain
        }

        val footer = JPanel(BorderLayout()).apply {
            background = bgPanel
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, borderSubtle),
                EmptyBorder(8, 12, 8, 12)
            )
        }

        val leftBtns = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply { isOpaque = false }
        val deleteBtn = styledButton("删除记录", bgInput, accentError).apply {
            addActionListener {
                val rec = recordList.selectedValue ?: return@addActionListener
                dataStore.deleteExportRecord(rec.id)
                reloadRecords()
            }
        }
        val clearAllBtn = styledButton("清空全部", bgInput, textSecondary).apply {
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
        val copyPathBtn = styledButton("复制路径", bgInput, textPrimary).apply {
            addActionListener {
                val rec = recordList.selectedValue ?: return@addActionListener
                runCatching {
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(rec.filePath), null)
                    setStatus("已复制路径：${rec.filePath}", accentSuccess)
                }
            }
        }
        val revealBtn = styledButton("定位文件", accent, Color.WHITE).apply {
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
        val closeBtn = styledButton("关闭", bgInput, textPrimary).apply {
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
            val color = when (msg.role) {
                "user" -> accent
                "assistant" -> accentSuccess
                "error" -> accentError
                else -> accentWarn
            }
            appendMessage(msg.sender, msg.content, msg.role, color, persist = true)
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
        val settings = PluginConfig.load()
        val count = libraryService.getCachedCount()
        val permHint = if (libraryService.hasLibraryReadPermission()) "曲库 $count 首" else "未授权曲库读取"
        metaLabel.text = "模型：${settings.model} · $permHint"
    }

    private fun setBusy(busy: Boolean) {
        sendButton.text = if (busy) "停止" else "发送"
        sendButton.background = if (busy) accentError else accent
        inputArea.isEditable = !busy
        presetCombo.isEnabled = !busy
    }

    private fun setStatus(text: String, color: Color) {
        statusLabel.text = text
        statusLabel.foreground = color
    }

    private fun appendWelcomeMessage(persist: Boolean) {
        appendMessage(
            sender = "AI 音乐助手",
            content = "你好！我可以读取你的 Salt Player 本地音乐库与当前播放歌曲。\n" +
                "你可以问我：\n" +
                "• 我的听歌品味是什么样的？\n" +
                "• 聊聊我现在正在听的这首歌\n" +
                "• 挑 15 首适合雨天/深夜/运动的歌，生成一份可导出的 M3U8 歌单\n\n" +
                "首次使用请先点击右上角「API 设置」填写你的 OpenAI 兼容接口信息（支持多组预设切换与本地 Ollama）。",
            role = "assistant",
            senderColor = accentSuccess,
            persist = persist
        )
    }

    private fun insertSenderHeader(sender: String, senderColor: Color) {
        val doc = chatPane.styledDocument
        val senderStyle = SimpleAttributeSet().apply {
            StyleConstants.setForeground(this, senderColor)
            StyleConstants.setBold(this, true)
            StyleConstants.setFontFamily(this, uiFont.family)
            StyleConstants.setFontSize(this, 13)
        }
        doc.insertString(doc.length, "[$sender]\n", senderStyle)
        chatPane.caretPosition = doc.length
    }

    private fun appendBodyText(text: String) {
        val doc = chatPane.styledDocument
        val bodyStyle = SimpleAttributeSet().apply {
            StyleConstants.setForeground(this, textPrimary)
            StyleConstants.setFontFamily(this, uiFont.family)
            StyleConstants.setFontSize(this, 13)
        }
        doc.insertString(doc.length, text, bodyStyle)
        chatPane.caretPosition = doc.length
    }

    private fun appendMessage(
        sender: String,
        content: String,
        role: String,
        senderColor: Color,
        persist: Boolean
    ) {
        insertSenderHeader(sender, senderColor)
        appendBodyText("$content\n\n")
        if (persist) {
            displayMessages.add(ChatDisplayMessage(sender, content, role))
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
            border = EmptyBorder(4, 8, 4, 8)
        }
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

    private fun escapeHtml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}
