package com.spw.ai.assistant

import kotlin.coroutines.Continuation

/** 原生删除协程负责宿主的索引、歌单关联与队列；文件系统操作不藏在删除接口里。 */
internal object SpwLibraryMaintenanceBridge {
    fun remove(tracks: List<SavedPlaylistTrack>): Result<Int> = runCatching {
        val entities = exactEntities(tracks)
        val trackClass = Class.forName(SpwHostSymbols.TRACK_ENTITY_CLASS)
        val array = java.lang.reflect.Array.newInstance(trackClass, entities.size)
        entities.forEachIndexed { i, entity -> java.lang.reflect.Array.set(array, i, entity) }
        val blockClass = Class.forName(SpwHostSymbols.REPO_REMOVE_TRACKS_BLOCK_CLASS)
        val constructor = blockClass.getDeclaredConstructor(Boolean::class.javaPrimitiveType, array.javaClass, Continuation::class.java).apply { isAccessible = true }
        val block = constructor.newInstance(false, array, null)
        val invoke = blockClass.getMethod("invoke", Any::class.java, Any::class.java).apply { isAccessible = true }
        // 与 deleteTrack 的原生任务相同，但等待完成；保留其宿主 mutex，不能 fire-and-forget 后宣称成功。
        SpwHostDataBridge.runHostBlocking { continuation -> invoke.invoke(block, null, continuation) }
        val remaining = SpwHostDataBridge.loadAllHostTrackEntities(SpwHostDataBridge.resolveAppDatabase())
        val ids = tracks.map { it.id }.toSet()
        val getId = trackClass.getMethod("getId")
        check(remaining.filterNotNull().none { getId.invoke(it) in ids }) { "SPW 未确认全部曲目已移出音乐库。" }
        tracks.size
    }

    fun relocate(track: SavedPlaylistTrack, destination: String): Result<Unit> = runCatching {
        val source = exactEntities(listOf(track)).single().let { it.javaClass.getMethod("getPath").invoke(it) as String }
        val hostPath = SpwLibraryFolderBridge.vriValue(SpwLibraryFolderBridge.toHostVri(destination))
        writeTransaction { connection ->
            val count = query(connection, "SELECT COUNT(*) FROM Track WHERE id = ? AND path = ?", listOf(track.id, source))
            check(count == 1) { "原曲目身份已变化。" }
            check(query(connection, "SELECT COUNT(*) FROM Track WHERE path = ?", listOf(hostPath)) == 0) { "目标路径已经入库。" }
            execute(connection, "UPDATE Track SET path = ? WHERE id = ? AND path = ?", listOf(hostPath, track.id, source))
        }
        val updated = exactEntities(listOf(track.copy(path = destination))).single()
        // 不删除重建 Track，SyncTrack/PlaylistTrack 与听歌记录仍绑定原 ID。
        check(updated.javaClass.getMethod("getId").invoke(updated) == track.id)
    }

    fun favorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean): Result<Int> = runCatching {
        val entities = exactEntities(tracks)
        writeTransaction { connection ->
            tracks.forEachIndexed { index, track ->
                val source = entities[index].let { it.javaClass.getMethod("getPath").invoke(it) as String }
                check(query(connection, "SELECT COUNT(*) FROM Track WHERE id = ? AND path = ?", listOf(track.id, source)) == 1)
                val value = if (favorite) "1" else "0"
                execute(connection, "UPDATE Track SET isFavorite = ? WHERE id = ? AND path = ?", listOf(value, track.id, source))
                execute(connection, "UPDATE SyncTrack SET isFavorite = ? WHERE primaryTrackId = ? OR playbackTrackId = ?", listOf(value, track.id, track.id))
            }
        }
        check(exactEntities(tracks).all { it.javaClass.getMethod("isFavorite").invoke(it) == favorite })
        tracks.size
    }

    private fun exactEntities(tracks: List<SavedPlaylistTrack>): List<Any> {
        require(tracks.isNotEmpty())
        val type = Class.forName(SpwHostSymbols.TRACK_ENTITY_CLASS)
        val getId = type.getMethod("getId")
        val getPath = type.getMethod("getPath")
        val byId = SpwHostDataBridge.loadAllHostTrackEntities(SpwHostDataBridge.resolveAppDatabase())
            .filterNotNull().groupBy { getId.invoke(it) as String }
        return tracks.map { track ->
            val entity = byId[track.id]?.singleOrNull() ?: error("曲目已缺失或身份不唯一。")
            check(AuraLibraryMaintenance.pathKey(getPath.invoke(entity) as String) == AuraLibraryMaintenance.pathKey(track.path)) { "曲目路径已变化。" }
            entity
        }
    }

    private fun writeTransaction(block: (Any) -> Unit) {
        val db = SpwHostDataBridge.resolveAppDatabase()
        val method = Class.forName(SpwHostSymbols.ROOM_DB_UTIL_CLASS).getMethod(SpwHostSymbols.ROOM_PERFORM_SUSPENDING_METHOD,
            Class.forName(SpwHostSymbols.ROOM_DATABASE_CLASS), Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
            Function1::class.java, Continuation::class.java)
        val operation: (Any) -> Unit = block
        // DBUtil 管理写事务、失效通知与异常传播；不直接开第二个数据库连接。
        SpwHostDataBridge.runHostBlocking { continuation -> method.invoke(null, db, false, true, operation, continuation) }
    }

    private fun query(connection: Any, sql: String, parameters: List<String>): Int = statement(connection, sql, parameters) { stmt, api ->
        check(api.step(stmt)); api.getInt(stmt, 0)
    }
    private fun execute(connection: Any, sql: String, parameters: List<String>) = statement(connection, sql, parameters) { stmt, api -> api.step(stmt); Unit }

    private fun <T> statement(connection: Any, sql: String, parameters: List<String>, operation: (Any, SpwHostDataBridge.StatementApi) -> T): T {
        val stmt = Class.forName(SpwHostSymbols.SQLITE_CONNECTION_CLASS).getMethod("prepare", String::class.java).invoke(connection, sql)
        val type = Class.forName(SpwHostSymbols.SQLITE_STATEMENT_CLASS)
        val api = SpwHostDataBridge.StatementApi(type)
        try {
            parameters.forEachIndexed { i, value -> api.bindText(stmt, i + 1, value) }
            return operation(stmt, api)
        } finally { type.getMethod("close").invoke(stmt) }
    }
}
