package com.spw.ai.assistant

import org.json.JSONObject
import java.nio.file.Path

internal enum class DesktopPetMood(
    val resourcePath: String,
    val label: String
) {
    IDLE("/pet/idle.png", "待机"),
    LISTENING("/pet/listening.png", "听歌中"),
    VIBING("/pet/vibing.png", "高能律动"),
    THINKING("/pet/thinking.png", "深度思考"),
    SEARCHING("/pet/searching.png", "联网探索"),
    SLEEPY("/pet/sleepy.png", "小憩打盹"),
    HAPPY("/pet/happy.png", "开心雀跃"),
    DRAGGED("/pet/dragged.png", "被拎起来了");
}

internal enum class DesktopPetSize(val dp: Int, val label: String) {
    SMALL(96, "小"),
    MEDIUM(116, "中"),
    LARGE(140, "大");

    companion object {
        fun fromDp(dp: Int): DesktopPetSize =
            entries.minByOrNull { kotlin.math.abs(it.dp - dp) } ?: MEDIUM
    }
}

internal data class DesktopPetConfig(
    val sizeDp: Int = DesktopPetSize.MEDIUM.dp,
    val alwaysOnTop: Boolean = true,
    val anchorX: Int? = null,
    val anchorY: Int? = null
)

internal data class ScreenWorkArea(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int
)

internal data class WindowCoordinates(val x: Int, val y: Int)

internal data class PopoverWindowPlacement(val x: Int, val y: Int, val placeBelow: Boolean)

internal data class DesktopPetPlaybackState(
    val isPlaying: Boolean = false,
    val trackTitle: String = "",
    val trackArtist: String = "",
    val trackGenre: String = "",
    val playbackSpeed: Float = 1.0f,
    val trackId: String = ""
) {
    fun trackSummary(): String = when {
        trackTitle.isBlank() -> "尚未播放歌曲"
        trackArtist.isBlank() -> trackTitle
        else -> "$trackTitle - $trackArtist"
    }
}

internal data class DesktopPetQuickBubbleState(
    val headerText: String,
    val replyPreview: String,
    val isBusy: Boolean,
    val hasPlaylistCard: Boolean,
    val pendingActionCount: Int,
    val showOpenInSpwCta: Boolean,
    val hasReply: Boolean = false,
    val fullReplyText: String = ""
)

internal class DesktopPetStore(
    baseDir: Path = LocalDataStore.defaultDataDir(),
    fileAccess: JsonFileAccess = NioJsonFileAccess
) {
    private val document = VersionedJsonDocument(
        path = baseDir.resolve("desktop_pet.json"),
        maximumVersion = SCHEMA_VERSION,
        access = fileAccess
    ) { obj ->
        !obj.has("sizeDp") || obj.optInt("sizeDp", -1) in 64..256
    }

    fun load(): DesktopPetConfig {
        val loaded = document.load() as? JsonLoadResult.Loaded ?: return DesktopPetConfig()
        val obj = loaded.value
        val size = DesktopPetSize.fromDp(obj.optInt("sizeDp", DesktopPetSize.MEDIUM.dp)).dp
        val alwaysOnTop = obj.optBoolean("alwaysOnTop", true)
        val anchorX = if (obj.has("anchorX") && !obj.isNull("anchorX")) obj.optInt("anchorX") else null
        val anchorY = if (obj.has("anchorY") && !obj.isNull("anchorY")) obj.optInt("anchorY") else null
        return DesktopPetConfig(
            sizeDp = size,
            alwaysOnTop = alwaysOnTop,
            anchorX = anchorX,
            anchorY = anchorY
        )
    }

    fun save(config: DesktopPetConfig) {
        val json = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("sizeDp", DesktopPetSize.fromDp(config.sizeDp).dp)
            .put("alwaysOnTop", config.alwaysOnTop)
        if (config.anchorX != null) json.put("anchorX", config.anchorX)
        if (config.anchorY != null) json.put("anchorY", config.anchorY)
        document.write(json)
    }

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

internal object DesktopPetStateMachine {
    const val SLEEP_TIMEOUT_MS: Long = 120_000L
    const val QUICK_BUBBLE_PREVIEW_LIMIT: Int = 1_200

    private val energeticGenreKeywords = listOf(
        "rock", "metal", "punk", "electronic", "edm", "dance", "house", "techno",
        "trance", "dubstep", "hip-hop", "hip hop", "rap", "trap", "funk", "disco",
        "j-rock", "anime", "k-pop", "摇滚", "金属", "朋克", "电音", "电子", "舞曲", "说唱", "嘻哈"
    )

    fun resolveMood(
        isDragged: Boolean,
        isAiBusy: Boolean,
        aiStatusText: String,
        happyUntilMs: Long,
        nowMs: Long,
        playback: DesktopPetPlaybackState,
        pausedSinceMs: Long?
    ): DesktopPetMood {
        if (isDragged) return DesktopPetMood.DRAGGED
        if (isAiBusy && isWebSearchStatus(aiStatusText)) return DesktopPetMood.SEARCHING
        if (isAiBusy) return DesktopPetMood.THINKING
        if (happyUntilMs > nowMs) return DesktopPetMood.HAPPY
        if (playback.isPlaying) {
            return if (isEnergeticPlayback(playback)) DesktopPetMood.VIBING else DesktopPetMood.LISTENING
        }
        if (pausedSinceMs != null && nowMs - pausedSinceMs >= SLEEP_TIMEOUT_MS) {
            return DesktopPetMood.SLEEPY
        }
        return DesktopPetMood.IDLE
    }

    fun isWebSearchStatus(statusText: String): Boolean =
        statusText.contains("联网搜索") || statusText.contains("web_search", ignoreCase = true)

    fun isEnergeticPlayback(playback: DesktopPetPlaybackState): Boolean {
        if (playback.playbackSpeed >= 1.15f) return true
        val genre = playback.trackGenre.trim().lowercase()
        if (genre.isEmpty()) return false
        return energeticGenreKeywords.any { genre.contains(it) }
    }

    const val EXPANDED_WINDOW_WIDTH: Int = 352

    fun petWindowSize(petSizeDp: Int): Pair<Int, Int> =
        maxOf(petSizeDp + 108, 232) to (petSizeDp + 64)

    fun clampAnchor(
        anchorX: Int,
        anchorY: Int,
        petWindowWidth: Int,
        petWindowHeight: Int,
        workArea: ScreenWorkArea
    ): WindowCoordinates {
        val minAnchorX = workArea.x + petWindowWidth / 2
        val maxAnchorX = (workArea.x + workArea.width - petWindowWidth / 2).coerceAtLeast(minAnchorX)
        val minAnchorY = workArea.y + petWindowHeight
        val maxAnchorY = (workArea.y + workArea.height).coerceAtLeast(minAnchorY)
        return WindowCoordinates(
            x = anchorX.coerceIn(minAnchorX, maxAnchorX),
            y = anchorY.coerceIn(minAnchorY, maxAnchorY)
        )
    }

    fun popoverBoundsForPet(
        anchorX: Int,
        anchorY: Int,
        petSizeDp: Int,
        popoverWidth: Int,
        popoverHeight: Int,
        menuOnly: Boolean,
        workArea: ScreenWorkArea
    ): PopoverWindowPlacement {
        val (_, petWindowHeight) = petWindowSize(petSizeDp)
        val petWinY = (anchorY - petWindowHeight).coerceIn(
            workArea.y,
            (workArea.y + workArea.height - petWindowHeight).coerceAtLeast(workArea.y)
        )
        val petBottomY = petWinY + petWindowHeight
        val aboveAnchorY = if (menuOnly) petBottomY - petSizeDp - 4 else petWinY + 6
        val aboveY = aboveAnchorY - popoverHeight
        val belowY = petBottomY - 6
        val maxY = (workArea.y + workArea.height - popoverHeight).coerceAtLeast(workArea.y)
        val (placeBelow, finalY) = when {
            aboveY >= workArea.y -> false to aboveY
            belowY + popoverHeight <= workArea.y + workArea.height ||
                (workArea.y + workArea.height - petBottomY) > (aboveAnchorY - workArea.y) ->
                true to belowY.coerceIn(workArea.y, maxY)
            else -> false to workArea.y
        }
        val maxX = (workArea.x + workArea.width - popoverWidth).coerceAtLeast(workArea.x)
        val finalX = (anchorX - popoverWidth / 2).coerceIn(workArea.x, maxX)
        return PopoverWindowPlacement(finalX, finalY, placeBelow)
    }

    /**
     * 桌宠以底部中心为逻辑锚点（anchorX, anchorY）。
     * 默认留出足够右侧边距（不贴边），确保首次展开 352px 聊天小窗时无需横向推挤位移。
     */
    fun defaultAnchor(
        workArea: ScreenWorkArea,
        petSizePx: Int,
        marginRightPx: Int = EXPANDED_WINDOW_WIDTH / 2 + 24,
        marginBottomPx: Int = 40
    ): WindowCoordinates {
        val anchorX = (workArea.x + workArea.width - marginRightPx)
            .coerceIn(workArea.x + petSizePx / 2 + 16, (workArea.x + workArea.width - petSizePx / 2 - 16).coerceAtLeast(workArea.x + petSizePx / 2))
        val anchorY = (workArea.y + workArea.height - marginBottomPx)
            .coerceAtLeast(workArea.y + petSizePx + 16)
        return WindowCoordinates(anchorX, anchorY)
    }

    /**
     * 计算窗口贴近屏幕边缘时，桌宠在窗口内的水平补偿偏移（px），
     * 使展开/收起聊天小窗或右键菜单时，桌宠本体在屏幕上的绝对坐标保持原地不动。
     */
    fun petHorizontalOffsetInWindow(
        anchorX: Int,
        windowX: Int,
        windowWidth: Int,
        petSizePx: Int
    ): Int {
        val windowCenterX = windowX + windowWidth / 2
        val desiredOffset = anchorX - windowCenterX
        val maxOffset = ((windowWidth - petSizePx) / 2 - 8).coerceAtLeast(0)
        return desiredOffset.coerceIn(-maxOffset, maxOffset)
    }

    fun windowBoundsForAnchor(
        anchorX: Int,
        anchorY: Int,
        windowWidth: Int,
        windowHeight: Int,
        workArea: ScreenWorkArea
    ): WindowCoordinates {
        val rawX = anchorX - windowWidth / 2
        val rawY = anchorY - windowHeight
        return clampWindowPosition(rawX, rawY, windowWidth, windowHeight, workArea)
    }

    fun clampWindowPosition(
        x: Int,
        y: Int,
        windowWidth: Int,
        windowHeight: Int,
        workArea: ScreenWorkArea
    ): WindowCoordinates {
        val minX = workArea.x
        val maxX = (workArea.x + workArea.width - windowWidth).coerceAtLeast(minX)
        val minY = workArea.y
        val maxY = (workArea.y + workArea.height - windowHeight).coerceAtLeast(minY)
        return WindowCoordinates(x.coerceIn(minX, maxX), y.coerceIn(minY, maxY))
    }

    fun buildQuickBubbleState(
        playback: DesktopPetPlaybackState,
        messages: List<UiChatMessage>,
        isBusy: Boolean,
        statusText: String
    ): DesktopPetQuickBubbleState {
        val firstMsg = messages.firstOrNull()
        val latest = messages.lastOrNull { msg ->
            (msg.role == "assistant" || msg.role == "error") &&
                !(msg === firstMsg && msg.playlistCard == null &&
                    (msg.content.startsWith("你好！我已内嵌") || msg.content.startsWith("你好！我是 Aura")))
        }
        val pendingCount = latest?.pendingActions?.count { it.status == PendingHostActionStatus.PENDING } ?: 0
        val hasPlaylist = latest?.playlistCard != null
        val hasReply = !isBusy && latest != null && latest.role == "assistant" && latest.content.isNotBlank()
        val fullReplyText = if (hasReply) latest.content.trim() else ""
        val preview = when {
            isBusy -> statusText.ifBlank { "正在思考..." }
            latest == null -> "直接在这里向 Aura 提问，例如查当前歌曲创作背景、续几首相似的歌，或安排定时播控。"
            latest.content.isNotBlank() -> latest.content.trim().take(QUICK_BUBBLE_PREVIEW_LIMIT).let {
                if (latest.content.trim().length > QUICK_BUBBLE_PREVIEW_LIMIT) "$it…" else it
            }
            hasPlaylist -> "已生成推荐歌单「${latest.playlistCard.title}」，可在 SPW 主窗口一键播放。"
            pendingCount > 0 -> "已生成 $pendingCount 项待确认操作预览，请在 SPW 主窗口审阅并确认。"
            else -> "已完成处理。"
        }
        return DesktopPetQuickBubbleState(
            headerText = playback.trackSummary(),
            replyPreview = preview,
            isBusy = isBusy,
            hasPlaylistCard = hasPlaylist,
            pendingActionCount = pendingCount,
            showOpenInSpwCta = hasPlaylist || pendingCount > 0 || (latest != null && latest.content.trim().length > QUICK_BUBBLE_PREVIEW_LIMIT),
            hasReply = hasReply,
            fullReplyText = fullReplyText
        )
    }
}
