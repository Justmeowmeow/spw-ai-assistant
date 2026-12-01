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

/**
 * SPW 宿主数据库桥接（只读听歌行为统计 + 创建原生 SPW 歌单）。
 * 所有反射与混淆符号均集中引用自 SpwHostSymbols；调用必须在后台线程进行。
 */
object SpwHostDataBridge {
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
            val norm = SpwHostDataBridge.normalizePathKey(path)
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

    private fun resolveAppDatabase(): Any {
        val holderCls = Class.forName(SpwHostSymbols.APP_DATABASE_HOLDER_CLASS)
        val holderInstance = holderCls.getField(SpwHostSymbols.APP_DATABASE_HOLDER_INSTANCE).get(null)
            ?: error("无法获取 AppDatabase 持有者实例")
        val getter = holderCls.getMethod(SpwHostSymbols.APP_DATABASE_GETTER)
        return getter.invoke(holderInstance) ?: error("无法获取 SPW AppDatabase 实例")
    }

    private fun loadAllHostTrackEntities(appDb: Any): List<Any?> {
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

    private class StatementApi(stmtCls: Class<*>) {
        private val stepMethod = stmtCls.getMethod("step")
        private val isNullMethod = stmtCls.getMethod("isNull", Int::class.javaPrimitiveType)
        private val getTextMethod = stmtCls.getMethod("getText", Int::class.javaPrimitiveType)
        private val getIntMethod = stmtCls.getMethod("getInt", Int::class.javaPrimitiveType)
        private val getLongMethod = stmtCls.getMethod("getLong", Int::class.javaPrimitiveType)

        fun step(stmt: Any): Boolean = stepMethod.invoke(stmt) as? Boolean ?: false
        fun isNull(stmt: Any, index: Int): Boolean = isNullMethod.invoke(stmt, index) as? Boolean ?: true
        fun getText(stmt: Any, index: Int): String = if (isNull(stmt, index)) "" else (getTextMethod.invoke(stmt, index) as? String ?: "")
        fun getInt(stmt: Any, index: Int): Int = if (isNull(stmt, index)) 0 else (getIntMethod.invoke(stmt, index) as? Int ?: 0)
        fun getLong(stmt: Any, index: Int): Long = if (isNull(stmt, index)) 0L else (getLongMethod.invoke(stmt, index) as? Long ?: 0L)
    }

    private fun runReaderPreparedQuery(
        appDb: Any,
        sql: String,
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

    private fun runHostBlocking(suspendTailCall: (Continuation<Any?>) -> Any?): Any? {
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
