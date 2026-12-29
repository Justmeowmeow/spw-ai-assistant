package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.PluginPermission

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

data class HostPlaybackStatus(
    val playerState: String,
    val playbackSpeed: Float,
    val modeName: String,
    val modeLabel: String,
    val currentIndex: Int,
    val queueSize: Int
)

/** 反射边界只降级访问/链接故障，不把宿主调用抛出的程序错误伪装成空数据。 */
internal fun <T> playbackHostQuery(label: String, read: () -> T): T? = try {
    read()
} catch (error: ReflectiveOperationException) {
    val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException
    if (cause is Error && cause !is LinkageError) throw cause
    if (cause is RuntimeException && cause !is SecurityException) throw cause
    if (cause is InterruptedException) Thread.currentThread().interrupt()
    AuraLog.warnOnce("playback-host:$label:${error.javaClass.name}", "$label 失败（${(cause ?: error).javaClass.simpleName}）")
    null
} catch (error: LinkageError) {
    AuraLog.warnOnce("playback-host:$label:${error.javaClass.name}", "$label：宿主接口不兼容（${error.javaClass.simpleName}）")
    null
} catch (error: SecurityException) {
    AuraLog.warnOnce("playback-host:$label:${error.javaClass.name}", "$label 被拒绝（${error.javaClass.simpleName}）")
    null
}

internal fun readHostPlaybackStatus(
    playerState: () -> String,
    playbackSpeed: () -> Float,
    queue: () -> HostQueueSnapshot?
): HostPlaybackStatus? = playbackHostQuery("读取 SPW 播放状态") {
    val currentQueue = queue() ?: throw ReflectiveOperationException("当前播放队列不可用")
    HostPlaybackStatus(playerState(), playbackSpeed(), currentQueue.modeName, currentQueue.modeLabel,
        currentQueue.currentIndex, currentQueue.items.size)
}

/**
 * 通过反射调用 SPW 宿主内部 PlaybackController，
 * 支持：读取播放状态与队列、播放控制（播/停/切歌/跳转/音量/倍速/循环模式）、
 * 替换队列起播、追加队列、下一首播放、移除队列曲目、调整顺序与清空队列。
 */
object SpwPlaybackQueueBridge {
    fun readOutputDevices(): Result<HostOutputDevices> = runCatching {
        val (controller, instance) = resolveController()
        val current = controller.getMethod(SpwHostSymbols.PLAYBACK_DEVICE_ID_METHOD).invoke(instance) as String
        val raw = controller.getMethod(SpwHostSymbols.PLAYBACK_DEVICE_LIST_METHOD).invoke(instance) as List<*>
        val default = Class.forName(SpwHostSymbols.PISCES_DEVICE_CLASS)
            .getMethod(SpwHostSymbols.PISCES_DEVICE_DEFAULT_METHOD).invoke(null)
        val devices = raw.map { decodeOutputDevice(requireNotNull(it)) }
        val system = decodeOutputDevice(default)
        HostOutputDevices(current, if (devices.any { it.id == system.id }) devices else listOf(system) + devices)
    }

    internal fun decodeOutputDevice(device: Any): HostOutputDevice {
        val cls = Class.forName(SpwHostSymbols.PISCES_DEVICE_CLASS)
        fun read(name: String) = cls.getMethod(name).invoke(device)
        return HostOutputDevice(read(SpwHostSymbols.PISCES_DEVICE_ID_METHOD) as String,
            read(SpwHostSymbols.PISCES_DEVICE_NAME_METHOD) as String,
            read(SpwHostSymbols.PISCES_DEVICE_DISPLAY_METHOD) as String,
            read(SpwHostSymbols.PISCES_DEVICE_ENABLED_METHOD) as Boolean,
            read(SpwHostSymbols.PISCES_DEVICE_INPUT_METHOD) as Boolean)
    }

    fun selectOutputDevice(deviceId: String): Result<String> = runCatching {
        val snapshot = readOutputDevices().getOrThrow()
        val target = snapshot.devices.singleOrNull { it.id == deviceId && it.enabled && !it.input }
            ?: error("指定输出设备已不可用，请重新查询设备列表。")
        val (controller, instance) = resolveController()
        controller.getMethod(SpwHostSymbols.PLAYBACK_CHANGE_DEVICE_METHOD, String::class.java).invoke(instance, deviceId)
        // 与原生设备菜单共用“切换运行状态 → 保存偏好”的顺序。
        val config = Class.forName(SpwHostSymbols.APP_CONFIG_CLASS)
        config.getMethod(SpwHostSymbols.APP_CONFIG_DEVICE_SETTER, String::class.java)
            .invoke(config.getField("INSTANCE").get(null), deviceId)
        val after = readOutputDevices().getOrThrow()
        if (after.currentId == deviceId) "已切换输出设备为「${target.name}」。"
        else "已提交切换到「${target.name}」的请求，当前设备 ID 仍为 ${after.currentId}；请再次查询确认生效。"
    }

    fun readLyricsPosition(): Long? {
        return try {
            val monitor = Class.forName(SpwHostSymbols.PLAYBACK_MONITOR_CLASS)
            val flow = monitor.getMethod(SpwHostSymbols.PLAYBACK_LYRICS_TIME_METHOD).invoke(monitor.getField("INSTANCE").get(null))
            (Class.forName(SpwHostSymbols.STATE_FLOW_CLASS).getMethod("getValue").invoke(flow) as Number).toLong()
        } catch (error: Exception) {
            AuraLog.warnOnce("lyrics-position", "无法读取当前歌词时间", error)
            null
        }
    }

    fun readPlaybackDiagnostics(): Result<HostPlaybackDiagnostics> = runCatching {
        val (controller, instance) = resolveController()
        val unavailable = mutableListOf<String>()
        fun <T> section(label: String, read: () -> T): T? = try { read() } catch (error: Exception) {
            unavailable.add(label)
            AuraLog.warn("读取播放诊断的${label}失败（${error.javaClass.simpleName}）")
            null
        }
        val state = section("播放状态") { (controller.getMethod("getPlayerState").invoke(instance) as Enum<*>).name }
        val output = section("输出设备") { readOutputDevices().getOrThrow() }
        val player = section("音频引擎") {
            val service = controller.getMethod(SpwHostSymbols.PLAYBACK_SERVICE_GETTER).invoke(instance)
            service.javaClass.getMethod(SpwHostSymbols.PLAYBACK_PLAYER_GETTER).invoke(service)
        }
        val playerCls = Class.forName(SpwHostSymbols.PISCES_PLAYER_CLASS)
        val engine = player?.let { section("引擎模式") { (playerCls.getMethod(SpwHostSymbols.PISCES_PLAYER_MODE_METHOD).invoke(it) as Enum<*>).name } }
        val volume = player?.let { section("引擎音量") { playerCls.getMethod(SpwHostSymbols.PISCES_PLAYER_VOLUME_METHOD).invoke(it) as Float } }
        val errorCode = player?.let { section("引擎错误") {
            val error = playerCls.getMethod(SpwHostSymbols.PISCES_PLAYER_ERROR_METHOD).invoke(it)
            error?.let { value -> (value.javaClass.getMethod(SpwHostSymbols.PISCES_ERROR_CODE_METHOD).invoke(value) as Enum<*>).name }
        } }
        val info = section("引擎格式") { controller.getMethod(SpwHostSymbols.PLAYBACK_INFO_METHOD).invoke(instance)?.let(::decodeAudioFormat) }
        val source = section("文件格式") {
            if (WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ))
                WorkshopApi.playback.getCurrentMediaItem()?.let { SpwHostDataBridge.readTrackFormat(it.id, it.path) }
            else { unavailable.add("文件格式（缺少曲库权限）"); null }
        }
        HostPlaybackDiagnostics(state, engine, volume, output, info?.first, info?.second, info?.third, errorCode, source, unavailable)
    }

    internal fun decodeAudioFormat(info: Any): Triple<Int, Int, String> {
        val cls = Class.forName(SpwHostSymbols.PISCES_INFO_CLASS)
        val bits = cls.getDeclaredField(SpwHostSymbols.PISCES_INFO_BITS_FIELD).apply { isAccessible = true }.get(info) as Enum<*>
        return Triple(cls.getMethod(SpwHostSymbols.PISCES_INFO_RATE_METHOD).invoke(info) as Int,
            cls.getMethod(SpwHostSymbols.PISCES_INFO_CHANNELS_METHOD).invoke(info) as Int, bits.name)
    }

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
        controllerCls.getMethod("prepare").invoke(instance)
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
     * 通用播放控制：play / pause / toggle / next / previous / stop / seek / volume / speed / mode。
     */
    fun controlPlayback(
        action: String,
        seekMs: Long? = null,
        volume: Float? = null,
        speed: Float? = null,
        mode: String? = null
    ): Result<String> = runCatching {
        val (controllerCls, instance) = resolveController()
        when (action.trim().lowercase()) {
            "play" -> {
                controllerCls.getMethod("play").invoke(instance)
                "已继续播放"
            }

            "pause" -> {
                controllerCls.getMethod("pause").invoke(instance)
                "已暂停播放"
            }

            "toggle", "play_or_pause" -> {
                controllerCls.getMethod("playOrPause").invoke(instance)
                "已切换播放/暂停状态"
            }

            "next" -> {
                controllerCls.getMethod("next").invoke(instance)
                "已切换到下一首"
            }

            "previous", "prev" -> {
                controllerCls.getMethod("previous").invoke(instance)
                "已切换到上一首"
            }

            "stop" -> {
                controllerCls.getMethod("stop").invoke(instance)
                "已停止播放"
            }

            "seek" -> {
                val targetMs = (seekMs ?: error("seek 操作需要提供 position_ms（毫秒）")).coerceAtLeast(0L)
                controllerCls.getMethod("seekTo", Long::class.javaPrimitiveType).invoke(instance, targetMs)
                "已跳转到 ${targetMs / 1000} 秒处"
            }

            "volume" -> {
                val raw = volume ?: error("volume 操作需要提供 volume（0.0 ~ 1.0）")
                val clamped = raw.coerceIn(0f, 1f)
                controllerCls.getMethod("changeVolume", Float::class.javaPrimitiveType).invoke(instance, clamped)
                "已将音量调整为 ${(clamped * 100).toInt()}%"
            }

            "speed" -> {
                val raw = speed ?: error("speed 操作需要提供 speed（0.5 ~ 2.0）")
                val clamped = raw.coerceIn(0.5f, 2.0f)
                controllerCls.getMethod("changeSpeed", Float::class.javaPrimitiveType).invoke(instance, clamped)
                "已将倍速调整为 ${"%.2f".format(clamped)}x"
            }

            "mode" -> {
                val canonical = normalizePlaybackModeName(mode)
                    ?: error("不支持的播放模式：$mode（支持 circle / random / repeat_one / circle_end）")
                val modeCls = Class.forName(SpwHostSymbols.PLAYBACK_MODE_CLASS)
                val enumVal = modeCls.getMethod("valueOf", String::class.java).invoke(null, canonical)
                    ?: error("无法解析播放模式：$canonical")
                controllerCls.getMethod("changePlaybackMode", modeCls).invoke(instance, enumVal)
                "已切换播放模式为：${modeDisplayName(canonical)}"
            }

            else -> error("不支持的播控动作：$action")
        }
    }

    /** 从当前播放队列中移除指定曲目。 */
    fun removeTracksFromQueue(tracks: List<SavedPlaylistTrack>): Result<Int> = runCatching {
        require(tracks.isNotEmpty()) { "待移除曲目列表为空。" }
        val piscesCls = Class.forName(SpwHostSymbols.PISCES_MEDIA_ITEM_CLASS)
        val piscesItems = buildPiscesMediaItems(tracks)
        val array = java.lang.reflect.Array.newInstance(piscesCls, piscesItems.size)
        for (i in piscesItems.indices) {
            java.lang.reflect.Array.set(array, i, piscesItems[i])
        }
        val (controllerCls, instance) = resolveController()
        controllerCls.getMethod("removeMediaItems", array.javaClass).invoke(instance, array)
        tracks.size
    }

    /** 调整当前播放队列中曲目的位置（0-based 索引）。 */
    fun moveQueueItem(fromIndex: Int, toIndex: Int): Result<Unit> = runCatching {
        val queue = readCurrentQueue() ?: error("无法读取当前播放队列。")
        require(fromIndex in queue.items.indices && toIndex in queue.items.indices) {
            "队列索引越界（当前队列共 ${queue.items.size} 首，索引范围 0..${queue.items.lastIndex}）。"
        }
        val (controllerCls, instance) = resolveController()
        controllerCls.getMethod(
            "moveMediaItem",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        ).invoke(instance, fromIndex, toIndex)
    }

    /** 跳转到当前播放队列指定序号（0-based）并立即起播。 */
    fun playQueueIndex(index: Int): Result<Unit> = runCatching {
        val queue = readCurrentQueue() ?: error("无法读取当前播放队列。")
        require(index in queue.items.indices) {
            "队列索引越界（当前队列共 ${queue.items.size} 首，索引范围 0..${queue.items.lastIndex}）。"
        }
        val (controllerCls, instance) = resolveController()
        controllerCls.getMethod(
            "playMusicAt",
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType
        ).invoke(instance, index, true)
        controllerCls.getMethod("play").invoke(instance)
    }

    /** 清空当前播放队列。 */
    fun clearPlaybackQueue(): Result<Unit> = runCatching {
        val (controllerCls, instance) = resolveController()
        controllerCls.getMethod("clearPlaybackQueue").invoke(instance)
    }

    /** 仅读取当前播放倍速（O(1)，不反射遍历整个播放队列）。 */
    fun readPlaybackSpeed(): Float? = playbackHostQuery("读取 SPW 播放倍速") {
        val (controllerCls, instance) = resolveController()
        controllerCls.getMethod("getPlaybackSpeed").invoke(instance) as? Float
            ?: throw ReflectiveOperationException("播放倍速类型不匹配")
    }

    /** 读取当前播放状态快照（播放/暂停态、倍速、循环模式、队列长度与索引）。 */
    fun readPlaybackStatus(): HostPlaybackStatus? = playbackHostQuery("读取 SPW 播放控制器") {
        val (controllerCls, instance) = resolveController()
        readHostPlaybackStatus(
            playerState = {
                (controllerCls.getMethod("getPlayerState").invoke(instance) as? Enum<*>)?.name
                    ?: throw ReflectiveOperationException("播放状态类型不匹配")
            },
            playbackSpeed = {
                controllerCls.getMethod("getPlaybackSpeed").invoke(instance) as? Float
                    ?: throw ReflectiveOperationException("播放倍速类型不匹配")
            },
            queue = ::readCurrentQueue
        )
    }

    internal fun normalizePlaybackModeName(raw: String?): String? = when (raw?.trim()?.lowercase()) {
        "circle", "list", "list_loop", "loop", "列表循环" -> "Circle"
        "random", "shuffle", "随机", "随机播放" -> "Random"
        "repeat_one", "repeatone", "single", "single_loop", "单曲循环" -> "RepeatOne"
        "circle_end", "circleend", "sequence", "order", "顺序播放", "顺序播完停止" -> "CircleEnd"
        else -> null
    }

    /**
     * 读取 SPW 当前活跃播放队列（随机模式下自动读取乱序播放序列）与当前曲目索引。
     */
    fun readCurrentQueue(): HostQueueSnapshot? = playbackHostQuery("读取 SPW 当前播放队列") {
        val (controllerCls, instance) = resolveController()
        val modeCls = Class.forName(SpwHostSymbols.PLAYBACK_MODE_CLASS)
        val stateFlowCls = Class.forName(SpwHostSymbols.STATE_FLOW_CLASS)
        val stateFlow = controllerCls.getMethod("getPlaybackQueueState").invoke(instance)
            ?: throw ReflectiveOperationException("队列状态流不可用")
        val queueState = stateFlowCls.getMethod("getValue").invoke(stateFlow)
            ?: throw ReflectiveOperationException("队列状态不可用")

        val modeMethod = SpwHostSymbols.readGetter(
            queueState.javaClass, SpwHostSymbols.PLAYBACK_QUEUE_STATE_MODE_METHOD, modeCls
        )
        modeMethod.isAccessible = true
        val modeName = (modeMethod.invoke(queueState) as? Enum<*>)?.name
            ?: throw ReflectiveOperationException("队列模式类型不匹配")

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
            ?: throw ReflectiveOperationException("队列列表类型不匹配")
        val rawIndex = queueState.javaClass.getMethod(indexMethodName).invoke(queueState) as? Int
            ?: throw ReflectiveOperationException("队列索引类型不匹配")

        val piscesCls = Class.forName(SpwHostSymbols.PISCES_MEDIA_ITEM_CLASS)
        val idGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ID_METHOD)
        val titleGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_TITLE_METHOD)
        val artistGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ARTIST_METHOD)
        val albumGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ALBUM_METHOD)
        val albumArtistGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_ALBUM_ARTIST_METHOD)
        val pathGetter = piscesCls.getMethod(SpwHostSymbols.PISCES_ITEM_PATH_METHOD)

        val items = ArrayList<SavedPlaylistTrack>(rawList.size)
        for (entry in rawList) {
            if (entry == null) throw ReflectiveOperationException("队列包含无效条目")
            val mediaObj = if (piscesCls.isInstance(entry)) {
                entry
            } else {
                val getter = SpwHostSymbols.readGetter(
                    // SPW 1.20 的队列项为泛型包装，getter 的 JVM 返回类型擦除为 Object。
                    entry.javaClass, SpwHostSymbols.PLAYBACK_QUEUE_ITEM_WRAPPER_GETTER, Any::class.java
                )
                getter.invoke(entry)
            } ?: throw ReflectiveOperationException("队列包装条目为空")
            if (!piscesCls.isInstance(mediaObj)) throw ReflectiveOperationException("队列条目类型不匹配")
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
            ?: throw ReflectiveOperationException("无法获取 PlaybackController.INSTANCE")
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
            val modeGetter = SpwHostSymbols.readGetter(
                queueState.javaClass, SpwHostSymbols.PLAYBACK_QUEUE_STATE_MODE_METHOD, modeCls
            )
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
