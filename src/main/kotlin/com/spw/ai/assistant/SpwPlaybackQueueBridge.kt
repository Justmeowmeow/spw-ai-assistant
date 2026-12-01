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

data class HostQueueSnapshot(
    val modeName: String,
    val modeLabel: String,
    val currentIndex: Int,
    val items: List<SavedPlaylistTrack>
)

/**
 * 通过反射调用 SPW 宿主内部 PlaybackController，
 * 支持：读取当前播放队列、替换队列立即起播、追加到队列末尾、下一首播放。
 */
object SpwPlaybackQueueBridge {
    fun playTracks(
        tracks: List<SavedPlaylistTrack>,
        startIndex: Int = 0,
        ensureListLoop: Boolean = true
    ): Result<QueuePlayOutcome> = runCatching {
        require(tracks.isNotEmpty()) { "歌单为空，无法播放。" }

        val piscesList = buildPiscesMediaItems(tracks)
        val (controllerCls, instance) = resolveController()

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

        // 与 SPW 原生曲库/歌单起播完全一致的三步序列：setPlaybackQueue -> prepare() -> play()
        runCatching {
            controllerCls.getMethod("prepare").invoke(instance)
        }.onFailure { err ->
            AuraLog.warnOnce("playback-prepare", "调用 PlaybackController.prepare() 失败", err)
        }
        controllerCls.getMethod("play").invoke(instance)

        QueuePlayOutcome(
            trackCount = piscesList.size,
            switchedFromModeLabel = switchedFrom
        )
    }

    /**
     * 将歌单曲目追加到当前 SPW 播放队列末尾，不打断正在播放的歌曲。
     * 若当前队列为空，则自动转为载入并起播。
     */
    fun appendTracksToQueue(tracks: List<SavedPlaylistTrack>): Result<Int> = runCatching {
        require(tracks.isNotEmpty()) { "歌单为空，无法追加。" }
        val current = readCurrentQueue()
        if (current == null || current.items.isEmpty()) {
            playTracks(tracks, startIndex = 0, ensureListLoop = false).getOrThrow()
            return@runCatching tracks.size
        }
        invokeAddToPlayNext(tracks, insertModeName = "AtQueueEnd")
        tracks.size
    }

    /**
     * 将单曲插入到当前播放曲目的下一首位置。
     * 若当前队列为空，则直接载入并开始播放。
     */
    fun playTrackNext(track: SavedPlaylistTrack): Result<Unit> = runCatching {
        val current = readCurrentQueue()
        if (current == null || current.items.isEmpty()) {
            playTracks(listOf(track), startIndex = 0, ensureListLoop = false).getOrThrow()
            return@runCatching
        }
        invokeAddToPlayNext(listOf(track), insertModeName = "AfterCurrent")
    }

    /**
     * 读取 SPW 当前活跃播放队列（随机模式下自动读取乱序播放序列）与当前曲目索引。
     */
    fun readCurrentQueue(): HostQueueSnapshot? {
        return runCatching {
            val (controllerCls, instance) = resolveController()
            val modeCls = Class.forName(SpwHostSymbols.PLAYBACK_MODE_CLASS)
            val stateFlowCls = Class.forName(SpwHostSymbols.STATE_FLOW_CLASS)
            val stateFlow = controllerCls.getMethod("getPlaybackQueueState").invoke(instance)
                ?: return null
            val queueState = stateFlowCls.getMethod("getValue").invoke(stateFlow)
                ?: return null

            val modeMethod = queueState.javaClass.methods.firstOrNull {
                it.name == SpwHostSymbols.PLAYBACK_QUEUE_STATE_MODE_METHOD &&
                    it.parameterCount == 0 && it.returnType == modeCls
            } ?: queueState.javaClass.methods.firstOrNull {
                it.parameterCount == 0 && it.returnType == modeCls
            } ?: return null
            modeMethod.isAccessible = true
            val modeName = (modeMethod.invoke(queueState) as? Enum<*>)?.name ?: "Circle"

            val useShuffled = modeName == "Random"
            val listMethodName = if (useShuffled) {
                SpwHostSymbols.PLAYBACK_QUEUE_STATE_SHUFFLE_LIST_METHOD
            } else {
                SpwHostSymbols.PLAYBACK_QUEUE_STATE_NORMAL_LIST_METHOD
            }
            val indexMethodName = if (useShuffled) {
                SpwHostSymbols.PLAYBACK_QUEUE_STATE_SHUFFLE_INDEX_METHOD
            } else {
                SpwHostSymbols.PLAYBACK_QUEUE_STATE_NORMAL_INDEX_METHOD
            }

            val rawList = queueState.javaClass.getMethod(listMethodName).invoke(queueState) as? List<*>
                ?: emptyList<Any?>()
            val rawIndex = (queueState.javaClass.getMethod(indexMethodName).invoke(queueState) as? Int) ?: -1

            val piscesCls = Class.forName(SpwHostSymbols.PISCES_MEDIA_ITEM_CLASS)
            val idGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ID_METHOD)
            val titleGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_TITLE_METHOD)
            val artistGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ARTIST_METHOD)
            val albumGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ALBUM_METHOD)
            val albumArtistGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ALBUM_ARTIST_METHOD)
            val pathGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_PATH_METHOD)

            var wrapperGetter: java.lang.reflect.Method? = null
            val items = ArrayList<SavedPlaylistTrack>(rawList.size)
            for (entry in rawList) {
                if (entry == null) continue
                val mediaObj = if (piscesCls.isInstance(entry)) {
                    entry
                } else {
                    val getter = wrapperGetter ?: entry.javaClass.getMethod(SpwHostSymbols.PLAYBACK_QUEUE_ITEM_WRAPPER_GETTER)
                        .also { wrapperGetter = it }
                    getter.invoke(entry)
                } ?: continue
                if (!piscesCls.isInstance(mediaObj)) continue
                items.add(
                    SavedPlaylistTrack(
                        id = idGetter.invoke(mediaObj) as? String ?: "",
                        title = titleGetter.invoke(mediaObj) as? String ?: "",
                        artist = artistGetter.invoke(mediaObj) as? String ?: "",
                        album = albumGetter.invoke(mediaObj) as? String ?: "",
                        albumArtist = albumArtistGetter.invoke(mediaObj) as? String ?: "",
                        path = pathGetter.invoke(mediaObj) as? String ?: ""
                    )
                )
            }

            HostQueueSnapshot(
                modeName = modeName,
                modeLabel = modeDisplayName(modeName),
                currentIndex = rawIndex,
                items = items
            )
        }.onFailure { err ->
            AuraLog.warnOnce("read-playback-queue", "读取 SPW 当前播放队列失败", err)
        }.getOrNull()
    }

    private fun invokeAddToPlayNext(tracks: List<SavedPlaylistTrack>, insertModeName: String) {
        val piscesCls = Class.forName(SpwHostSymbols.PISCES_MEDIA_ITEM_CLASS)
        val piscesItems = buildPiscesMediaItems(tracks)
        val array = java.lang.reflect.Array.newInstance(piscesCls, piscesItems.size)
        for (i in piscesItems.indices) {
            java.lang.reflect.Array.set(array, i, piscesItems[i])
        }

        val insertModeCls = Class.forName(SpwHostSymbols.PLAYBACK_QUEUE_INSERT_MODE_CLASS)
        val insertMode = insertModeCls.getMethod("valueOf", String::class.java).invoke(null, insertModeName)
            ?: error("无法解析 PlaybackQueue 插入模式：$insertModeName")

        val (controllerCls, instance) = resolveController()
        val addMethod = controllerCls.getMethod("addToPlayNext", insertModeCls, array.javaClass)
        addMethod.invoke(instance, insertMode, array)
    }

    private fun buildPiscesMediaItems(tracks: List<SavedPlaylistTrack>): List<Any> {
        val piscesCls = Class.forName(SpwHostSymbols.PISCES_MEDIA_ITEM_CLASS)
        val ctor = piscesCls.getConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java
        )
        return tracks.map { t ->
            ctor.newInstance(
                t.id,
                t.title,
                t.artist,
                t.album,
                t.albumArtist,
                t.path
            )
        }
    }

    private fun resolveController(): Pair<Class<*>, Any> {
        val controllerCls = Class.forName(SpwHostSymbols.PLAYBACK_CONTROLLER_CLASS)
        val instance = controllerCls.getField("INSTANCE").get(null)
            ?: error("无法获取 PlaybackController.INSTANCE")
        return controllerCls to instance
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
