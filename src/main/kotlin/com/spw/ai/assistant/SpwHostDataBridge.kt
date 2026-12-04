package com.spw.ai.assistant

import java.util.Locale
import kotlin.coroutines.Continuation

data class HostTrackBehavior(
    val trackId: String,
    val path: String,
    val playCount: Int,
    val addedTimeMs: Long,
    val lastPlayedAtMs: Long,
    val totalListenDurationMs: Long,
    val isFavorite: Boolean
)

data class HostBehaviorSnapshot(
    val byId: Map<String, HostTrackBehavior>,
    val byNormalizedPath: Map<String, HostTrackBehavior>,
    val hasListenTableData: Boolean
) {
    fun findFor(id: String, path: String): HostTrackBehavior? {
        if (id.isNotBlank()) {
            byId[id]?.let { return it }
        }
        val norm = SpwHostDataBridge.normalizePathKey(path)
        if (norm.isNotBlank()) {
            byNormalizedPath[norm]?.let { return it }
        }
        return null
    }
}

data class NativePlaylistSaveOutcome(
    val title: String,
    val savedTrackCount: Int,
    val skippedTrackCount: Int
)

data class HostPlaylistSummary(
    val id: String,
    val title: String,
    val description: String,
    val createdTimeMs: Long,
    val trackCount: Int,
    val sortLabel: String = "手动顺序",
    val descending: Boolean = false
)

internal enum class NativePlaylistSort(val id: String, val hostName: String, val label: String) {
    CUSTOM("custom", "Custom", "手动顺序"), TITLE("title", "Title", "标题"), ARTIST("artist", "Artist", "歌手"),
    ALBUM("album", "Album", "专辑"), YEAR("year", "Year", "年份"), DURATION("duration", "Duration", "时长"),
    ADDED("added_time", "AddedToPlaylistTime", "加入歌单时间");
    companion object { fun fromId(id: String) = entries.single { it.id == id } }
}

data class NativePlaylistEditOutcome(
    val playlistId: String,
    val playlistTitle: String,
    val affectedTrackCount: Int,
    val skippedTrackCount: Int = 0
)

/**
 * SPW 宿主数据库桥接（只读听歌行为统计 + 创建原生 SPW 歌单）。
 * 所有反射与混淆符号均集中引用自 SpwHostSymbols；调用必须在后台线程进行。
 */
object SpwHostDataBridge {
    fun readTrackFormat(id: String, path: String): HostTrackFormat? {
        var format: HostTrackFormat? = null
        runReaderPreparedQuery(resolveAppDatabase(), "SELECT sampleRate, bitsPerSample FROM Track WHERE id = ? AND path = ?", listOf(id, path)) { stmt, api ->
            if (api.step(stmt)) format = HostTrackFormat(api.getInt(stmt, 0), api.getInt(stmt, 1))
        }
        return format
    }

    fun sortNativePlaylist(playlistId: String, sortBy: String, descending: Boolean): Result<String> = runCatching {
        val sort = NativePlaylistSort.fromId(sortBy)
        val appDb = resolveAppDatabase()
        val playlist = findHostPlaylistEntity(appDb, playlistId) ?: error("指定的原生歌单不存在。")
        val title = playlist.javaClass.getMethod("getTitle").invoke(playlist) as String
        val sortCls = Class.forName(SpwHostSymbols.PLAYLIST_SORT_CLASS)
        val value = sortCls.enumConstants.map { it as Enum<*> }.single { it.name == sort.hostName }
        val (repo, instance) = resolvePlaylistRepo()
        runHostBlocking { cont -> repo.getMethod(SpwHostSymbols.PLAYLIST_REPO_SORT_METHOD, String::class.java, sortCls, Continuation::class.java)
            .invoke(instance, playlistId, value, cont) }
        runHostBlocking { cont -> repo.getMethod(SpwHostSymbols.PLAYLIST_REPO_SORT_DESC_METHOD, String::class.java, Boolean::class.javaPrimitiveType, Continuation::class.java)
            .invoke(instance, playlistId, descending, cont) }
        val after = findHostPlaylistEntity(appDb, playlistId) ?: error("保存后无法读取歌单。")
        check(after.javaClass.getMethod(SpwHostSymbols.PLAYLIST_SORT_GETTER).invoke(after) == value.ordinal &&
            after.javaClass.getMethod(SpwHostSymbols.PLAYLIST_SORT_DESC_GETTER).invoke(after) == descending) { "排序设置尚未核实生效。" }
        "已将原生歌单《$title》设为按${sort.label}${if (descending) "降序" else "升序"}显示；保留原手动顺序，可用 custom 恢复。当前播放队列不随之重排。"
    }
    private data class RawTrackRow(
        val id: String,
        val path: String,
        val playCount: Int,
        val addedTimeMs: Long,
        val isFavorite: Boolean
    )

    private data class RawListenAgg(
        val listenCount: Int,
        val lastPlayedAtMs: Long,
        val totalDurationMs: Long
    )

    fun readListeningBehavior(): HostBehaviorSnapshot? {
        return runCatching {
            val appDb = resolveAppDatabase()
            val trackRows = queryTracksBasic(appDb)
            val listenAgg = runCatching { queryListenAggregates(appDb) }
                .onFailure { err ->
                    AuraLog.warnOnce("read-listen-table", "读取 SPW Listen 听歌记录表失败，回退为 Track.playCount", err)
                }
                .getOrElse { emptyMap() }

            val byId = LinkedHashMap<String, HostTrackBehavior>(trackRows.size)
            val byPath = LinkedHashMap<String, HostTrackBehavior>(trackRows.size)
            for (row in trackRows) {
                val agg = listenAgg[row.id]
                val effectiveCount = maxOf(row.playCount, agg?.listenCount ?: 0)
                val behavior = HostTrackBehavior(
                    trackId = row.id,
                    path = row.path,
                    playCount = effectiveCount,
                    addedTimeMs = row.addedTimeMs,
                    lastPlayedAtMs = agg?.lastPlayedAtMs ?: 0L,
                    totalListenDurationMs = agg?.totalDurationMs ?: 0L,
                    isFavorite = row.isFavorite
                )
                if (row.id.isNotBlank()) byId[row.id] = behavior
                val norm = normalizePathKey(row.path)
                if (norm.isNotBlank()) byPath[norm] = behavior
            }

            HostBehaviorSnapshot(
                byId = byId,
                byNormalizedPath = byPath,
                hasListenTableData = listenAgg.isNotEmpty()
            )
        }.onFailure { err ->
            AuraLog.warnOnce("read-host-behavior", "读取 SPW 听歌行为统计失败，将使用基础曲库数据", err)
        }.getOrNull()
    }

    /**
     * 通过 SPW 原生 PlaylistRepository 事务创建一个持久化歌单，并写入匹配到的曲库音轨。
     */
    fun saveNativePlaylist(
        title: String,
        description: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistSaveOutcome> = runCatching {
        val cleanTitle = title.trim().ifBlank { "Aura 精选歌单" }.take(64)
        val cleanDescription = description.trim().take(240)
        require(tracks.isNotEmpty()) { "歌单为空，无法保存。" }

        val appDb = resolveAppDatabase()
        val (matched, skipped) = resolveHostTrackEntities(appDb, tracks)
        require(matched.isNotEmpty()) { "歌单中的曲目在 SPW 曲库中均未找到对应记录，请先刷新曲库。" }

        val repoCls = Class.forName(SpwHostSymbols.PLAYLIST_REPO_CLASS)
        val companion = repoCls.getField(SpwHostSymbols.PLAYLIST_REPO_COMPANION_FIELD).get(null)
            ?: error("无法获取 PlaylistRepository Companion")
        val repoInstance = companion.javaClass.getMethod(SpwHostSymbols.PLAYLIST_REPO_INSTANCE_METHOD).invoke(companion)
            ?: error("无法获取 PlaylistRepository 单例")

        val createBlockCls = Class.forName(SpwHostSymbols.PLAYLIST_REPO_CREATE_BLOCK_CLASS)
        val createCtor = createBlockCls.getDeclaredConstructor(
            repoCls,
            String::class.java,
            String::class.java,
            List::class.java,
            Continuation::class.java
        )
        createCtor.isAccessible = true
        val createBlock = createCtor.newInstance(repoInstance, cleanTitle, cleanDescription, matched, null)

        val roomDbCls = Class.forName(SpwHostSymbols.ROOM_DATABASE_CLASS)
        val roomDbKtCls = Class.forName(SpwHostSymbols.ROOM_DATABASE_KT_CLASS)
        val useWriter = roomDbKtCls.getMethod(
            "useWriterConnection",
            roomDbCls,
            Function2::class.java,
            Continuation::class.java
        )

        runHostBlocking { cont ->
            useWriter.invoke(null, appDb, createBlock, cont)
        }

        NativePlaylistSaveOutcome(
            title = cleanTitle,
            savedTrackCount = matched.size,
            skippedTrackCount = skipped
        )
    }

    /** 列出所有 SPW 原生歌单（含曲目数、创建时间与简介）。 */
    fun listNativePlaylists(): Result<List<HostPlaylistSummary>> = runCatching {
        val appDb = resolveAppDatabase()
        val list = ArrayList<HostPlaylistSummary>()
        val sql = """
            SELECT P.id, P.title, P.description, P.createdTime,
                   (SELECT COUNT(*) FROM PlaylistTrack PT WHERE PT.playlistId = P.id AND PT.isRemoved = 0) AS trackCount,
                   P.trackSort, P.trackSortDescending
            FROM Playlist P
            ORDER BY P.`order` ASC, P.createdTime DESC
        """.trimIndent()
        runReaderPreparedQuery(appDb, sql) { stmt, api ->
            while (api.step(stmt)) {
                list.add(
                    HostPlaylistSummary(
                        id = api.getText(stmt, 0),
                        title = api.getText(stmt, 1),
                        description = api.getText(stmt, 2),
                        createdTimeMs = api.getLong(stmt, 3),
                        trackCount = api.getInt(stmt, 4),
                        sortLabel = playlistSortLabel(api.getInt(stmt, 5)),
                        descending = api.getInt(stmt, 6) != 0
                    )
                )
            }
        }
        list
    }

    private fun playlistSortLabel(ordinal: Int): String {
        val native = Class.forName(SpwHostSymbols.PLAYLIST_SORT_CLASS).enumConstants.getOrNull(ordinal) as? Enum<*>
        return NativePlaylistSort.entries.firstOrNull { it.hostName == native?.name }?.label ?: native?.name ?: "未知排序"
    }

    /** 查询指定 SPW 原生歌单中的有效曲目列表（按歌单内顺序）。 */
    fun getNativePlaylistTracks(playlistId: String): Result<List<SavedPlaylistTrack>> = runCatching {
        val id = playlistId.trim()
        require(id.isNotBlank()) { "playlist_id 不能为空。" }
        val appDb = resolveAppDatabase()
        val tracks = ArrayList<SavedPlaylistTrack>()
        val sql = """
            SELECT T.id, T.title, T.artist, T.album, T.albumArtist, T.path, T.isFavorite
            FROM PlaylistTrack PT
            JOIN SyncTrack S ON S.scopeId = PT.scopeId AND S.id = PT.syncTrackId
            JOIN Track T ON T.id = S.playbackTrackId
            WHERE PT.playlistId = ? AND PT.isRemoved = 0
            ORDER BY PT.`order` ASC, PT.addedTime ASC
        """.trimIndent()
        runReaderPreparedQuery(appDb, sql, bindParams = listOf(id)) { stmt, api ->
            while (api.step(stmt)) {
                tracks.add(
                    SavedPlaylistTrack(
                        id = api.getText(stmt, 0),
                        title = api.getText(stmt, 1),
                        artist = api.getText(stmt, 2),
                        album = api.getText(stmt, 3),
                        albumArtist = api.getText(stmt, 4),
                        path = api.getText(stmt, 5),
                        isFavorite = api.getInt(stmt, 6) != 0
                    )
                )
            }
        }
        tracks
    }

    /** 向已存在的 SPW 原生歌单追加曲目。 */
    fun addTracksToNativePlaylist(
        playlistId: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistEditOutcome> = runCatching {
        val id = playlistId.trim()
        require(id.isNotBlank()) { "playlist_id 不能为空。" }
        require(tracks.isNotEmpty()) { "待追加曲目为空。" }

        val appDb = resolveAppDatabase()
        val playlistEntity = findHostPlaylistEntity(appDb, id)
            ?: error("未找到 ID 为 $id 的 SPW 歌单。")
        val playlistTitle = playlistEntity.javaClass.getMethod("getTitle").invoke(playlistEntity) as? String ?: id
        val (matched, skipped) = resolveHostTrackEntities(appDb, tracks)
        require(matched.isNotEmpty()) { "指定的曲目在 SPW 曲库中均未找到对应记录，请先刷新曲库。" }

        val (repoCls, repoInstance) = resolvePlaylistRepo()
        val playlistCls = Class.forName(SpwHostSymbols.PLAYLIST_ENTITY_CLASS)
        val addMethod = repoCls.getMethod(
            SpwHostSymbols.PLAYLIST_REPO_ADD_TRACKS_METHOD,
            List::class.java,
            playlistCls,
            Continuation::class.java
        )
        runHostBlocking { cont ->
            addMethod.invoke(repoInstance, matched, playlistEntity, cont)
        }

        NativePlaylistEditOutcome(
            playlistId = id,
            playlistTitle = playlistTitle,
            affectedTrackCount = matched.size,
            skippedTrackCount = skipped
        )
    }

    /** 从指定 SPW 原生歌单中移除曲目。 */
    fun removeTracksFromNativePlaylist(
        playlistId: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistEditOutcome> = runCatching {
        val id = playlistId.trim()
        require(id.isNotBlank()) { "playlist_id 不能为空。" }
        require(tracks.isNotEmpty()) { "待移除曲目为空。" }

        val appDb = resolveAppDatabase()
        val playlistEntity = findHostPlaylistEntity(appDb, id)
            ?: error("未找到 ID 为 $id 的 SPW 歌单。")
        val playlistTitle = playlistEntity.javaClass.getMethod("getTitle").invoke(playlistEntity) as? String ?: id
        val (matched, skipped) = resolveHostTrackEntities(appDb, tracks)
        require(matched.isNotEmpty()) { "指定的曲目在 SPW 曲库中均未找到对应记录。" }

        val (repoCls, repoInstance) = resolvePlaylistRepo()
        val removeMethod = repoCls.getMethod(
            SpwHostSymbols.PLAYLIST_REPO_REMOVE_TRACKS_METHOD,
            List::class.java,
            String::class.java,
            Continuation::class.java
        )
        runHostBlocking { cont ->
            removeMethod.invoke(repoInstance, matched, id, cont)
        }

        NativePlaylistEditOutcome(
            playlistId = id,
            playlistTitle = playlistTitle,
            affectedTrackCount = matched.size,
            skippedTrackCount = skipped
        )
    }

    /** 重命名或更新 SPW 原生歌单简介。 */
    fun updateNativePlaylist(
        playlistId: String,
        newTitle: String? = null,
        newDescription: String? = null
    ): Result<HostPlaylistSummary> = runCatching {
        val id = playlistId.trim()
        require(id.isNotBlank()) { "playlist_id 不能为空。" }

        val appDb = resolveAppDatabase()
        val playlistEntity = findHostPlaylistEntity(appDb, id)
            ?: error("未找到 ID 为 $id 的 SPW 歌单。")
        val currentTitle = playlistEntity.javaClass.getMethod("getTitle").invoke(playlistEntity) as? String ?: ""
        val currentDesc = playlistEntity.javaClass.getMethod("getDescription").invoke(playlistEntity) as? String ?: ""
        val finalTitle = newTitle?.trim()?.takeIf { it.isNotBlank() }?.take(64) ?: currentTitle
        val finalDesc = (newDescription?.trim() ?: currentDesc).take(240)
        require(finalTitle.isNotBlank()) { "歌单标题不能为空。" }

        val updateCls = Class.forName(SpwHostSymbols.PLAYLIST_UPDATE_CLASS)
        val updateObj = updateCls.getConstructor(String::class.java, String::class.java, String::class.java)
            .newInstance(id, finalTitle, finalDesc)

        val (repoCls, repoInstance) = resolvePlaylistRepo()
        val updateMethod = repoCls.getMethod(
            SpwHostSymbols.PLAYLIST_REPO_UPDATE_METHOD,
            updateCls,
            Continuation::class.java
        )
        runHostBlocking { cont ->
            updateMethod.invoke(repoInstance, updateObj, cont)
        }

        val trackCount = getNativePlaylistTracks(id).getOrNull()?.size ?: 0
        val createdTime = (playlistEntity.javaClass.getMethod("getCreatedTime").invoke(playlistEntity) as? Long) ?: 0L
        HostPlaylistSummary(
            id = id,
            title = finalTitle,
            description = finalDesc,
            createdTimeMs = createdTime,
            trackCount = trackCount
        )
    }

    /** 删除指定 SPW 原生歌单（仅删除歌单，不删除本地音频文件）。 */
    fun deleteNativePlaylist(playlistId: String): Result<String> = runCatching {
        val id = playlistId.trim()
        require(id.isNotBlank()) { "playlist_id 不能为空。" }

        val appDb = resolveAppDatabase()
        val playlistEntity = findHostPlaylistEntity(appDb, id)
            ?: error("未找到 ID 为 $id 的 SPW 歌单。")
        val title = playlistEntity.javaClass.getMethod("getTitle").invoke(playlistEntity) as? String ?: id

        val (repoCls, repoInstance) = resolvePlaylistRepo()
        val playlistCls = Class.forName(SpwHostSymbols.PLAYLIST_ENTITY_CLASS)
        val deleteBlockCls = Class.forName(SpwHostSymbols.PLAYLIST_REPO_DELETE_BLOCK_CLASS)
        val deleteCtor = deleteBlockCls.getDeclaredConstructor(repoCls, playlistCls, Continuation::class.java)
        deleteCtor.isAccessible = true
        val deleteBlock = deleteCtor.newInstance(repoInstance, playlistEntity, null)

        val roomDbCls = Class.forName(SpwHostSymbols.ROOM_DATABASE_CLASS)
        val roomDbKtCls = Class.forName(SpwHostSymbols.ROOM_DATABASE_KT_CLASS)
        val useWriter = roomDbKtCls.getMethod(
            "useWriterConnection",
            roomDbCls,
            Function2::class.java,
            Continuation::class.java
        )
        runHostBlocking { cont ->
            useWriter.invoke(null, appDb, deleteBlock, cont)
        }
        title
    }

    /** 在宿主 Room 写事务中更新收藏，不能调用名称相同的原生曲目删除方法。 */
    fun setTracksFavorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean): Result<Int> =
        SpwLibraryMaintenanceBridge.favorite(tracks, favorite)

    private fun resolvePlaylistRepo(): Pair<Class<*>, Any> {
        val repoCls = Class.forName(SpwHostSymbols.PLAYLIST_REPO_CLASS)
        val companion = repoCls.getField(SpwHostSymbols.PLAYLIST_REPO_COMPANION_FIELD).get(null)
            ?: error("无法获取 PlaylistRepository Companion")
        val repoInstance = companion.javaClass.getMethod(SpwHostSymbols.PLAYLIST_REPO_INSTANCE_METHOD).invoke(companion)
            ?: error("无法获取 PlaylistRepository 单例")
        return repoCls to repoInstance
    }

    private fun findHostPlaylistEntity(appDb: Any, playlistId: String): Any? {
        val playlistDao = appDb.javaClass.getMethod(SpwHostSymbols.APP_DATABASE_PLAYLIST_DAO_METHOD).invoke(appDb)
            ?: error("无法获取 PlaylistDao")
        val findMethod = playlistDao.javaClass.getMethod(
            SpwHostSymbols.PLAYLIST_DAO_FIND_BY_ID_METHOD,
            String::class.java,
            Continuation::class.java
        )
        return runHostBlocking { cont ->
            findMethod.invoke(playlistDao, playlistId, cont)
        }
    }

    private fun resolveHostTrackEntities(
        appDb: Any,
        tracks: List<SavedPlaylistTrack>
    ): Pair<List<Any>, Int> {
        val allHostTracks = loadAllHostTrackEntities(appDb)
        if (allHostTracks.isEmpty()) {
            error("未能读取到 SPW 曲库数据库中的音轨记录。")
        }
        val trackCls = Class.forName(SpwHostSymbols.TRACK_ENTITY_CLASS)
        val getId = trackCls.getMethod("getId")
        val getPath = trackCls.getMethod("getPath")

        val hostById = LinkedHashMap<String, Any>(allHostTracks.size)
        val hostByPath = LinkedHashMap<String, Any>(allHostTracks.size)
        for (entity in allHostTracks) {
            if (entity == null || !trackCls.isInstance(entity)) continue
            val id = getId.invoke(entity) as? String ?: ""
            val path = getPath.invoke(entity) as? String ?: ""
            if (id.isNotBlank()) hostById[id] = entity
            val norm = normalizePathKey(path)
            if (norm.isNotBlank()) hostByPath[norm] = entity
        }

        val matched = ArrayList<Any>(tracks.size)
        val seenIds = HashSet<String>()
        var skipped = 0
        for (item in tracks) {
            val entity = (if (item.id.isNotBlank()) hostById[item.id] else null)
                ?: hostByPath[normalizePathKey(item.path)]
            if (entity == null) {
                skipped++
                continue
            }
            val entityId = getId.invoke(entity) as? String ?: ""
            if (entityId.isNotBlank() && !seenIds.add(entityId)) continue
            matched.add(entity)
        }
        return matched to skipped
    }

    internal fun resolveAppDatabase(): Any {
        val holderCls = Class.forName(SpwHostSymbols.APP_DATABASE_HOLDER_CLASS)
        val holderInstance = holderCls.getField(SpwHostSymbols.APP_DATABASE_HOLDER_INSTANCE).get(null)
            ?: error("无法获取 AppDatabase 持有者实例")
        val getter = holderCls.getMethod(SpwHostSymbols.APP_DATABASE_GETTER)
        return getter.invoke(holderInstance) ?: error("无法获取 SPW AppDatabase 实例")
    }

    internal fun loadAllHostTrackEntities(appDb: Any): List<Any?> {
        val trackDao = appDb.javaClass.getMethod(SpwHostSymbols.APP_DATABASE_TRACK_DAO_METHOD).invoke(appDb)
            ?: error("无法获取 TrackDao")
        val allMethod = trackDao.javaClass.getMethod(SpwHostSymbols.TRACK_DAO_ALL_METHOD, Continuation::class.java)
        val result = runHostBlocking { cont ->
            allMethod.invoke(trackDao, cont)
        }
        return result as? List<*> ?: emptyList()
    }

    private fun queryTracksBasic(appDb: Any): List<RawTrackRow> {
        val rows = ArrayList<RawTrackRow>()
        val sql = "SELECT id, path, playCount, addedTime, isFavorite FROM Track"
        runReaderPreparedQuery(appDb, sql) { stmt, api ->
            while (api.step(stmt)) {
                rows.add(
                    RawTrackRow(
                        id = api.getText(stmt, 0),
                        path = api.getText(stmt, 1),
                        playCount = api.getInt(stmt, 2),
                        addedTimeMs = api.getLong(stmt, 3),
                        isFavorite = api.getInt(stmt, 4) != 0
                    )
                )
            }
        }
        return rows
    }

    private fun queryListenAggregates(appDb: Any): Map<String, RawListenAgg> {
        val map = LinkedHashMap<String, RawListenAgg>()
        val sql = "SELECT trackId, COUNT(*), MAX(startTime), COALESCE(SUM(duration), 0) FROM Listen GROUP BY trackId"
        runReaderPreparedQuery(appDb, sql) { stmt, api ->
            while (api.step(stmt)) {
                val trackId = api.getText(stmt, 0)
                if (trackId.isBlank()) continue
                map[trackId] = RawListenAgg(
                    listenCount = api.getInt(stmt, 1),
                    lastPlayedAtMs = api.getLong(stmt, 2),
                    totalDurationMs = api.getLong(stmt, 3)
                )
            }
        }
        return map
    }

    internal class StatementApi(stmtCls: Class<*>) {
        private val bindTextMethod = stmtCls.getMethod("bindText", Int::class.javaPrimitiveType, String::class.java)
        private val stepMethod = stmtCls.getMethod("step")
        private val isNullMethod = stmtCls.getMethod("isNull", Int::class.javaPrimitiveType)
        private val getTextMethod = stmtCls.getMethod("getText", Int::class.javaPrimitiveType)
        private val getIntMethod = stmtCls.getMethod("getInt", Int::class.javaPrimitiveType)
        private val getLongMethod = stmtCls.getMethod("getLong", Int::class.javaPrimitiveType)

        fun bindText(stmt: Any, index: Int, value: String) {
            bindTextMethod.invoke(stmt, index, value)
        }
        fun step(stmt: Any): Boolean = stepMethod.invoke(stmt) as? Boolean ?: false
        fun isNull(stmt: Any, index: Int): Boolean = isNullMethod.invoke(stmt, index) as? Boolean ?: true
        fun getText(stmt: Any, index: Int): String = if (isNull(stmt, index)) "" else (getTextMethod.invoke(stmt, index) as? String ?: "")
        fun getInt(stmt: Any, index: Int): Int = if (isNull(stmt, index)) 0 else (getIntMethod.invoke(stmt, index) as? Int ?: 0)
        fun getLong(stmt: Any, index: Int): Long = if (isNull(stmt, index)) 0L else (getLongMethod.invoke(stmt, index) as? Long ?: 0L)
    }

    internal fun runReaderPreparedQuery(
        appDb: Any,
        sql: String,
        bindParams: List<String> = emptyList(),
        consumer: (stmt: Any, api: StatementApi) -> Unit
    ) {
        val roomDbCls = Class.forName(SpwHostSymbols.ROOM_DATABASE_CLASS)
        val roomDbKtCls = Class.forName(SpwHostSymbols.ROOM_DATABASE_KT_CLASS)
        val pooledConnCls = Class.forName(SpwHostSymbols.POOLED_CONNECTION_CLASS)
        val stmtCls = Class.forName(SpwHostSymbols.SQLITE_STATEMENT_CLASS)

        val useReader = roomDbKtCls.getMethod(
            "useReaderConnection",
            roomDbCls,
            Function2::class.java,
            Continuation::class.java
        )
        val usePrepared = pooledConnCls.getMethod(
            "usePrepared",
            String::class.java,
            Function1::class.java,
            Continuation::class.java
        )
        val stmtApi = StatementApi(stmtCls)

        val stmtHandler: (Any?) -> Any? = { stmt ->
            if (stmt != null) {
                bindParams.forEachIndexed { idx, value ->
                    stmtApi.bindText(stmt, idx + 1, value)
                }
                consumer(stmt, stmtApi)
            }
            Unit
        }
        val readerBlock: (Any?, Any?) -> Any? = { transactor, cont ->
            usePrepared.invoke(transactor, sql, stmtHandler, cont)
        }

        runHostBlocking { cont ->
            useReader.invoke(null, appDb, readerBlock, cont)
        }
    }

    internal fun runHostBlocking(suspendTailCall: (Continuation<Any?>) -> Any?): Any? {
        val buildersCls = Class.forName(SpwHostSymbols.COROUTINES_BUILDERS_KT_CLASS)
        val emptyCtxCls = Class.forName(SpwHostSymbols.EMPTY_COROUTINE_CONTEXT_CLASS)
        val emptyCtx = emptyCtxCls.getField("INSTANCE").get(null)
        val coroutineContextCls = Class.forName("kotlin.coroutines.CoroutineContext")
        val runBlockingMethod = buildersCls.getMethod("runBlocking", coroutineContextCls, Function2::class.java)
        val block: (Any?, Any?) -> Any? = { _, cont ->
            @Suppress("UNCHECKED_CAST")
            suspendTailCall(cont as Continuation<Any?>)
        }
        return runBlockingMethod.invoke(null, emptyCtx, block)
    }

    internal fun normalizePathKey(path: String): String {
        return path.trim().replace('\\', '/').lowercase(Locale.ROOT)
    }
}
