package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem

data class SavedPlaylistTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val path: String,
    val isFavorite: Boolean = false
) {
    companion object {
        fun fromMediaItem(item: MediaItem): SavedPlaylistTrack = SavedPlaylistTrack(
            id = item.id,
            title = item.title,
            artist = item.artist,
            album = item.album,
            albumArtist = item.albumArtist,
            path = item.path,
            isFavorite = item.isFavorite
        )
    }
}

data class QueuePlayOutcome(
    val trackCount: Int,
    val switchedFromModeLabel: String? = null
)

/**
 * 方案 A：通过反射调用 SPW 宿主内部 PlaybackController，
 * 直接将 AI 选出的歌曲替换为当前播放队列，若当前不是列表循环则自动切为列表循环并立即播放。
 *
 * 目标签名（基于 Salt Player for Windows 1.19.3.0）：
 * - com.xuncorp.pisces.PiscesMediaItem(id, title, artist, album, albumArtist, path)
 * - com.xuncorp.voxzen.service.PlaybackController.INSTANCE.setPlaybackQueue(List<PiscesMediaItem>, Int)
 * - com.xuncorp.voxzen.service.PlaybackController.INSTANCE.getPlaybackQueueState()
 * - com.xuncorp.voxzen.service.PlaybackController.INSTANCE.changePlaybackMode(PlaybackQueue$Mode)
 * - com.xuncorp.voxzen.service.PlaybackController.INSTANCE.play()
 */
object SpwPlaybackQueueBridge {
    fun playTracks(
        tracks: List<SavedPlaylistTrack>,
        startIndex: Int = 0,
        ensureListLoop: Boolean = true
    ): Result<QueuePlayOutcome> = runCatching {
        require(tracks.isNotEmpty()) { "歌单为空，无法播放。" }

        val piscesCls = Class.forName(SpwHostSymbols.PISCES_MEDIA_ITEM_CLASS)
        val ctor = piscesCls.getConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java
        )

        val piscesList = tracks.map { t ->
            ctor.newInstance(
                t.id,
                t.title,
                t.artist,
                t.album,
                t.albumArtist,
                t.path
            )
        }

        val controllerCls = Class.forName(SpwHostSymbols.PLAYBACK_CONTROLLER_CLASS)
        val instance = controllerCls.getField("INSTANCE").get(null)
            ?: error("无法获取 PlaybackController.INSTANCE")

        val switchedFrom = if (ensureListLoop) {
            ensureCirclePlaybackMode(controllerCls, instance)
        } else {
            null
        }

        val safeIndex = startIndex.coerceIn(0, piscesList.lastIndex)
        val setQueueMethod = controllerCls.getMethod(
            "setPlaybackQueue",
            List::class.java,
            Int::class.javaPrimitiveType
        )
        setQueueMethod.invoke(instance, piscesList, safeIndex)

        // 优先调用 playMusicAt(index, true) 显式加载并开始播放（修复替换队列后停在暂停态的问题），再补一层 play() 兜底
        val playedViaIndex = runCatching {
            val playAtMethod = controllerCls.getMethod(
                "playMusicAt",
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType
            )
            playAtMethod.invoke(instance, safeIndex, true)
            true
        }.getOrDefault(false)

        if (!playedViaIndex) {
            runCatching {
                controllerCls.getMethod("play").invoke(instance)
            }
        }

        QueuePlayOutcome(
            trackCount = piscesList.size,
            switchedFromModeLabel = switchedFrom
        )
    }

    private fun ensureCirclePlaybackMode(controllerCls: Class<*>, controllerInstance: Any): String? {
        return runCatching {
            val modeCls = Class.forName(SpwHostSymbols.PLAYBACK_MODE_CLASS)
            val stateFlowCls = Class.forName(SpwHostSymbols.STATE_FLOW_CLASS)
            val stateFlow = controllerCls.getMethod("getPlaybackQueueState").invoke(controllerInstance)
                ?: return null
            // 必须通过公开接口 kotlinx.coroutines.flow.StateFlow 调用 getValue()，避免 ReadonlyStateFlow 非公开类导致 IllegalAccessException
            val queueState = stateFlowCls.getMethod("getValue").invoke(stateFlow)
                ?: return null
            val modeGetter = queueState.javaClass.methods.firstOrNull {
                it.parameterCount == 0 && it.returnType == modeCls
            } ?: return null
            modeGetter.isAccessible = true
            val currentMode = modeGetter.invoke(queueState) as? Enum<*> ?: return null

            if (currentMode.name == "Circle") {
                return null
            }

            val circleMode = modeCls.getMethod("valueOf", String::class.java).invoke(null, "Circle")
                ?: return null
            val changeModeMethod = controllerCls.getMethod("changePlaybackMode", modeCls)
            changeModeMethod.invoke(controllerInstance, circleMode)

            modeDisplayName(currentMode.name)
        }.onFailure { err ->
            AuraLog.warn("自动切换列表循环失败", err)
        }.getOrNull()
    }

    private fun modeDisplayName(modeName: String): String = when (modeName) {
        "Random" -> "随机播放"
        "RepeatOne" -> "单曲循环"
        "CircleEnd" -> "顺序播完停止"
        "Circle" -> "列表循环"
        else -> modeName
    }
}
