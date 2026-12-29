package com.spw.ai.assistant

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.coroutines.Continuation

data class HostLibraryFolder(
    val vri: String,
    val displayPath: String,
    val addedTimeMs: Long,
    val isActive: Boolean,
    val customName: String
)

data class ScanPathsOutcome(
    val requestedCount: Int,
    val audioFileCount: Int,
    val scannedTrackCount: Int,
    val rereadMode: Boolean
)

/**
 * SPW 音乐库文件夹与扫描桥接：
 * - 读取 SPW 已加入的曲库根目录（Folder 表）
 * - 添加自定义文件夹到曲库（FolderRepo 事务 + 可选立即扫描）
 * - 从曲库移除文件夹（RepoService.deleteCustomFolder，保留歌单曲目；不删除磁盘文件）
 * - 触发增量扫描（LibraryScanner）或全量重建（RepoService.rebuildMusicLibrary）
 * - 扫描指定本地文件或目录（RepoService.addOrUpdateTracks / rereadTracks）
 */
object SpwLibraryFolderBridge {

    fun listHostFolders(): Result<List<HostLibraryFolder>> = runCatching {
        val appDb = SpwHostDataBridge.resolveAppDatabase()
        val list = ArrayList<HostLibraryFolder>()
        val sql = "SELECT vri, addedTime, isActive, customName FROM Folder ORDER BY addedTime ASC"
        SpwHostDataBridge.runReaderPreparedQuery(appDb, sql) { stmt, api ->
            while (api.step(stmt)) {
                val vri = api.getText(stmt, 0)
                list.add(
                    HostLibraryFolder(
                        vri = vri,
                        displayPath = PathRules.toDisplayFsPath(vri),
                        addedTimeMs = api.getLong(stmt, 1),
                        isActive = api.getInt(stmt, 2) != 0,
                        customName = api.getText(stmt, 3)
                    )
                )
            }
        }
        list
    }

    fun addLibraryFolder(
        folderPath: String,
        customName: String = "",
        scanImmediately: Boolean = true
    ): Result<HostLibraryFolder> = runCatching {
        val clean = PathRules.toDisplayFsPath(folderPath)
        require(clean.isNotBlank()) { "folder_path 不能为空。" }
        val localDir = Paths.get(clean).toAbsolutePath().normalize()
        require(Files.isDirectory(localDir)) { "本地文件夹不存在或不是目录：$localDir" }

        val vriObj = toHostVri(localDir.toString())
        val vriStr = vriValue(vriObj)
        val now = System.currentTimeMillis()
        val finalCustomName = customName.trim().take(80)

        val folderCls = Class.forName(SpwHostSymbols.FOLDER_ENTITY_CLASS)
        val folderEntity = folderCls.getConstructor(
            String::class.java,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            String::class.java
        ).newInstance(vriStr, now, true, finalCustomName)

        val repoCls = Class.forName(SpwHostSymbols.FOLDER_REPO_CLASS)
        val companion = repoCls.getField(SpwHostSymbols.FOLDER_REPO_COMPANION_FIELD).get(null)
            ?: error("无法获取 FolderRepository Companion")
        val repo = companion.javaClass.getMethod(SpwHostSymbols.FOLDER_REPO_INSTANCE_METHOD).invoke(companion)
            ?: error("无法获取 FolderRepository 单例")
        val addMethod = repoCls.getMethod(
            SpwHostSymbols.FOLDER_REPO_ADD_METHOD,
            folderCls,
            Continuation::class.java
        )
        val rawResult = SpwHostDataBridge.runHostBlocking { cont ->
            addMethod.invoke(repo, folderEntity, cont)
        }
        if (rawResult is Result<*>) rawResult.getOrThrow()

        if (scanImmediately) {
            triggerLibraryScan(rebuild = false)
        }

        HostLibraryFolder(
            vri = vriStr,
            displayPath = PathRules.toDisplayFsPath(vriStr),
            addedTimeMs = now,
            isActive = true,
            customName = finalCustomName
        )
    }

    fun removeLibraryFolder(
        folderPathOrVri: String,
        removeTracksFromLibrary: Boolean = true
    ): Result<String> = runCatching {
        val targetKey = PathRules.normalizeMatchKey(folderPathOrVri)
        require(targetKey.isNotBlank()) { "folder_path 不能为空。" }

        val folders = listHostFolders().getOrThrow()
        val matched = folders.firstOrNull {
            PathRules.normalizeMatchKey(it.vri) == targetKey || PathRules.normalizeMatchKey(it.displayPath) == targetKey
        } ?: error("未在 SPW 音乐库文件夹列表中找到：$folderPathOrVri")

        val folderCls = Class.forName(SpwHostSymbols.FOLDER_ENTITY_CLASS)
        val folderEntity = folderCls.getConstructor(
            String::class.java,
            Long::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            String::class.java
        ).newInstance(matched.vri, matched.addedTimeMs, matched.isActive, matched.customName)

        val repoServiceCls = Class.forName(SpwHostSymbols.REPO_SERVICE_CLASS)
        val repoService = repoServiceCls.getField("INSTANCE").get(null)
            ?: error("无法获取 RepoService.INSTANCE")
        val deleteMethod = repoServiceCls.getMethod(
            SpwHostSymbols.REPO_REMOVE_FOLDER_METHOD,
            folderCls,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Continuation::class.java
        )
        // SPW 1.20 的第二个布尔参数为 protectPlaylistTracks；该接口只移除曲库记录。
        SpwHostDataBridge.runHostBlocking { cont ->
            deleteMethod.invoke(repoService, folderEntity, removeTracksFromLibrary, true, cont)
        }
        matched.displayPath
    }

    fun triggerLibraryScan(rebuild: Boolean = false): Result<String> = runCatching {
        if (rebuild) {
            val repoServiceCls = Class.forName(SpwHostSymbols.REPO_SERVICE_CLASS)
            val repoService = repoServiceCls.getField("INSTANCE").get(null)
                ?: error("无法获取 RepoService.INSTANCE")
            repoServiceCls.getMethod(SpwHostSymbols.REPO_REBUILD_LIBRARY_METHOD).invoke(repoService)
            "已触发 SPW 全量重建音乐库（后台扫描进行中）。"
        } else {
            val scannerCls = Class.forName(SpwHostSymbols.LIBRARY_SCANNER_CLASS)
            val scanner = scannerCls.getField(SpwHostSymbols.LIBRARY_SCANNER_INSTANCE_FIELD).get(null)
                ?: error("无法获取 LibraryScanner 单例")
            scannerCls.getMethod(SpwHostSymbols.LIBRARY_SCANNER_SCAN_METHOD).invoke(scanner)
            "已触发 SPW 增量扫描全部已加入的音乐库文件夹（后台进行中）。"
        }
    }

    fun scanSpecificPaths(
        rawPaths: List<String>,
        rereadExisting: Boolean = false
    ): Result<ScanPathsOutcome> = runCatching {
        require(rawPaths.isNotEmpty()) { "paths 不能为空。" }
        val audioFiles = LinkedHashSet<Path>()
        for (raw in rawPaths) {
            val clean = PathRules.toDisplayFsPath(raw)
            if (clean.isBlank()) continue
            val p = Paths.get(clean).toAbsolutePath().normalize()
            if (!Files.exists(p)) continue
            if (Files.isRegularFile(p)) {
                if (PathRules.isSupportedAudioFile(p)) audioFiles.add(p)
            } else if (Files.isDirectory(p)) {
                Files.walk(p).use { stream ->
                    stream.filter { Files.isRegularFile(it) && PathRules.isSupportedAudioFile(it) }
                        .limit(MAX_SCAN_FILES.toLong())
                        .forEach { audioFiles.add(it) }
                }
            }
            if (audioFiles.size >= MAX_SCAN_FILES) break
        }
        require(audioFiles.isNotEmpty()) { "在指定路径下未找到可识别的音频文件（支持 flac/mp3/wav/m4a/ogg/opus/ape/dsf 等）。" }

        val vris = audioFiles.map { toHostVri(it.toString()) }
        val repoServiceCls = Class.forName(SpwHostSymbols.REPO_SERVICE_CLASS)
        val repoService = repoServiceCls.getField("INSTANCE").get(null)
            ?: error("无法获取 RepoService.INSTANCE")
        val methodName = if (rereadExisting) SpwHostSymbols.REPO_REREAD_TRACKS_METHOD else SpwHostSymbols.REPO_SCAN_TRACKS_METHOD
        val scanMethod = repoServiceCls.getMethod(methodName, List::class.java, Continuation::class.java)
        val rawResult = SpwHostDataBridge.runHostBlocking { cont ->
            scanMethod.invoke(repoService, vris, cont)
        }
        val scannedCount = scannedTrackCount(rawResult)
        ScanPathsOutcome(
            requestedCount = rawPaths.size,
            audioFileCount = vris.size,
            scannedTrackCount = scannedCount,
            rereadMode = rereadExisting
        )
    }

    internal fun scannedTrackCount(rawResult: Any?): Int {
        val value = if (rawResult is Result<*>) rawResult.getOrThrow() else rawResult
        check(value is List<*>) { "宿主扫描没有返回已确认的曲目列表。" }
        return value.size
    }

    internal fun toHostVri(localPath: String): Any {
        val vriCls = Class.forName(SpwHostSymbols.VRI_CLASS)
        val companion = vriCls.getField(SpwHostSymbols.VRI_COMPANION_FIELD).get(null)
            ?: error("无法获取 Vri.Companion")
        return companion.javaClass.getMethod(SpwHostSymbols.VRI_FROM_PATH_METHOD, String::class.java)
            .invoke(companion, localPath)
            ?: error("无法将路径转换为 SPW Vri：$localPath")
    }

    internal fun vriValue(vriObj: Any): String {
        return (vriObj.javaClass.getMethod(SpwHostSymbols.VRI_VALUE_METHOD).invoke(vriObj) as? String)
            ?: vriObj.toString()
    }

    private const val MAX_SCAN_FILES = 2000
}
