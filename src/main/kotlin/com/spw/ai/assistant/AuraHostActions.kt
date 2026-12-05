package com.spw.ai.assistant

import java.util.UUID

data class HostOutputDevice(val id: String, val name: String, val deviceName: String, val enabled: Boolean, val input: Boolean)
data class HostOutputDevices(val currentId: String, val devices: List<HostOutputDevice>)
data class HostTrackFormat(val sampleRate: Int, val bitsPerSample: Int)
data class HostPlaybackDiagnostics(
    val playerState: String?, val engine: String?, val volume: Float?,
    val output: HostOutputDevices?, val sampleRate: Int?, val channels: Int?, val bitDepth: String?,
    val errorCode: String?, val source: HostTrackFormat?, val unavailable: List<String> = emptyList()
)

enum class PendingHostActionStatus {
    PENDING,
    EXECUTING,
    EXECUTED,
    CANCELLED,
    FAILED,
    EXPIRED,
    UNKNOWN
}

data class PendingHostAction(
    val id: String = UUID.randomUUID().toString(),
    val toolName: String,
    val title: String,
    val summary: String,
    val argsJson: String,
    val status: PendingHostActionStatus = PendingHostActionStatus.PENDING,
    val resultMessage: String = "",
    val metadataPreview: List<MetadataTrackPreview> = emptyList(),
    val metadataResult: MetadataBatchResult? = null,
    val reviewDetails: String = "",
    val coverPreview: String = "",
    val coverPreviewReference: String = ""
)

data class DirectToolResult(
    val ok: Boolean,
    val message: String,
    val requiresConfirmation: Boolean = false,
    val pendingAction: PendingHostAction? = null,
    val proposal: PlaylistProposal? = null,
    val outcomeUnknown: Boolean = false,
    val timerTasks: List<TimerTaskView>? = null,
    val metadataResult: MetadataBatchResult? = null
)

/** 宿主 Result.failure 不承诺没有副作用，不能自动重试或声称完全未执行。 */
internal fun hostMutationFailure(error: Throwable, context: String): DirectToolResult {
    if (error is Error) throw error
    if (error is InterruptedException || error.cause is InterruptedException) Thread.currentThread().interrupt()
    AuraLog.warn("宿主变更无法确认（${error.javaClass.simpleName}）")
    return DirectToolResult(false, "$context 操作可能已部分生效，请先检查播放器状态，勿重复执行。", outcomeUnknown = true)
}

/**
 * Aura 宿主读写操作抽象，便于业务层（AuraToolRegistry / LocalBridgeServer）
 * 统一调用 SPW 播控、队列、歌单与收藏操作，同时支持离线单元测试注入 Mock 实现。
 */
interface AuraHostActions {
    // 写方法的失败可能发生在宿主已接受命令之后；调用方不得把 Result.failure 当作回滚证明。
    fun controlPlayback(
        action: String,
        seekMs: Long? = null,
        volume: Float? = null,
        speed: Float? = null,
        mode: String? = null
    ): Result<String>

    fun readPlaybackStatus(): HostPlaybackStatus?
    fun readCurrentQueue(): HostQueueSnapshot? = null
    fun readOutputDevices(): Result<HostOutputDevices>
    fun selectOutputDevice(deviceId: String): Result<String>
    fun readPlaybackDiagnostics(): Result<HostPlaybackDiagnostics>
    fun readTrackMetadata(track: SavedPlaylistTrack): Result<HostTrackMetadata>
    fun readTrackCover(track: SavedPlaylistTrack): Result<HostTrackCover>
    fun writeTrackCover(expected: HostTrackCover, asset: CoverAsset): Result<HostMetadataWriteOutcome>
    fun readMetadataGenres(): Result<List<HostMetadataGenre>>
    fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>): Result<HostMetadataWriteOutcome>

    fun playTracks(
        tracks: List<SavedPlaylistTrack>,
        startIndex: Int = 0,
        ensureListLoop: Boolean = true
    ): Result<QueuePlayOutcome>

    fun appendTracksToQueue(tracks: List<SavedPlaylistTrack>): Result<Int>
    fun playTrackNext(track: SavedPlaylistTrack): Result<Unit>
    fun removeTracksFromQueue(tracks: List<SavedPlaylistTrack>): Result<Int>
    fun moveQueueItem(fromIndex: Int, toIndex: Int): Result<Unit>
    fun playQueueIndex(index: Int): Result<Unit>
    fun clearPlaybackQueue(): Result<Unit>

    fun listNativePlaylists(): Result<List<HostPlaylistSummary>>
    fun getNativePlaylistTracks(playlistId: String): Result<List<SavedPlaylistTrack>>
    fun createNativePlaylist(
        title: String,
        description: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistSaveOutcome>

    fun addTracksToNativePlaylist(
        playlistId: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistEditOutcome>

    fun removeTracksFromNativePlaylist(
        playlistId: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistEditOutcome>

    fun updateNativePlaylist(
        playlistId: String,
        newTitle: String? = null,
        newDescription: String? = null
    ): Result<HostPlaylistSummary>

    fun deleteNativePlaylist(playlistId: String): Result<String>
    fun sortNativePlaylist(playlistId: String, sortBy: String, descending: Boolean): Result<String>
    fun setTracksFavorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean): Result<Int>

    fun removeLibraryTracks(tracks: List<SavedPlaylistTrack>): Result<Int>
    fun relocateLibraryTrack(track: SavedPlaylistTrack, destination: String): Result<Unit>

    fun listHostFolders(): Result<List<HostLibraryFolder>>
    fun addLibraryFolder(
        folderPath: String,
        customName: String = "",
        scanImmediately: Boolean = true
    ): Result<HostLibraryFolder>

    fun removeLibraryFolder(
        folderPathOrVri: String,
        removeTracksFromLibrary: Boolean = true
    ): Result<String>

    fun triggerLibraryScan(rebuild: Boolean = false): Result<String>
    fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean = false): Result<ScanPathsOutcome>
}

object SpwAuraHostActions : AuraHostActions {
    override fun controlPlayback(
        action: String,
        seekMs: Long?,
        volume: Float?,
        speed: Float?,
        mode: String?
    ): Result<String> = SpwPlaybackQueueBridge.controlPlayback(action, seekMs, volume, speed, mode)

    override fun readPlaybackStatus(): HostPlaybackStatus? = SpwPlaybackQueueBridge.readPlaybackStatus()
    override fun readCurrentQueue(): HostQueueSnapshot? = SpwPlaybackQueueBridge.readCurrentQueue()
    override fun readOutputDevices() = SpwPlaybackQueueBridge.readOutputDevices()
    override fun selectOutputDevice(deviceId: String) = SpwPlaybackQueueBridge.selectOutputDevice(deviceId)
    override fun readPlaybackDiagnostics() = SpwPlaybackQueueBridge.readPlaybackDiagnostics()
    override fun readTrackMetadata(track: SavedPlaylistTrack) = SpwMetadataBridge.read(track)
    override fun readTrackCover(track: SavedPlaylistTrack) = SpwMetadataBridge.readCover(track)
    override fun writeTrackCover(expected: HostTrackCover, asset: CoverAsset) = SpwMetadataBridge.writeCover(expected, asset)
    override fun readMetadataGenres() = SpwMetadataBridge.genres()
    override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>) = SpwMetadataBridge.write(expected, patch)

    override fun playTracks(
        tracks: List<SavedPlaylistTrack>,
        startIndex: Int,
        ensureListLoop: Boolean
    ): Result<QueuePlayOutcome> = SpwPlaybackQueueBridge.playTracks(tracks, startIndex, ensureListLoop)

    override fun appendTracksToQueue(tracks: List<SavedPlaylistTrack>): Result<Int> =
        SpwPlaybackQueueBridge.appendTracksToQueue(tracks)

    override fun playTrackNext(track: SavedPlaylistTrack): Result<Unit> =
        SpwPlaybackQueueBridge.playTrackNext(track)

    override fun removeTracksFromQueue(tracks: List<SavedPlaylistTrack>): Result<Int> =
        SpwPlaybackQueueBridge.removeTracksFromQueue(tracks)

    override fun moveQueueItem(fromIndex: Int, toIndex: Int): Result<Unit> =
        SpwPlaybackQueueBridge.moveQueueItem(fromIndex, toIndex)

    override fun playQueueIndex(index: Int): Result<Unit> =
        SpwPlaybackQueueBridge.playQueueIndex(index)

    override fun clearPlaybackQueue(): Result<Unit> =
        SpwPlaybackQueueBridge.clearPlaybackQueue()

    override fun listNativePlaylists(): Result<List<HostPlaylistSummary>> =
        SpwHostDataBridge.listNativePlaylists()

    override fun getNativePlaylistTracks(playlistId: String): Result<List<SavedPlaylistTrack>> =
        SpwHostDataBridge.getNativePlaylistTracks(playlistId)

    override fun createNativePlaylist(
        title: String,
        description: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistSaveOutcome> = SpwHostDataBridge.saveNativePlaylist(title, description, tracks)

    override fun addTracksToNativePlaylist(
        playlistId: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistEditOutcome> = SpwHostDataBridge.addTracksToNativePlaylist(playlistId, tracks)

    override fun removeTracksFromNativePlaylist(
        playlistId: String,
        tracks: List<SavedPlaylistTrack>
    ): Result<NativePlaylistEditOutcome> = SpwHostDataBridge.removeTracksFromNativePlaylist(playlistId, tracks)

    override fun updateNativePlaylist(
        playlistId: String,
        newTitle: String?,
        newDescription: String?
    ): Result<HostPlaylistSummary> = SpwHostDataBridge.updateNativePlaylist(playlistId, newTitle, newDescription)

    override fun deleteNativePlaylist(playlistId: String): Result<String> =
        SpwHostDataBridge.deleteNativePlaylist(playlistId)

    override fun sortNativePlaylist(playlistId: String, sortBy: String, descending: Boolean) =
        SpwHostDataBridge.sortNativePlaylist(playlistId, sortBy, descending)

    override fun setTracksFavorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean): Result<Int> =
        SpwHostDataBridge.setTracksFavorite(tracks, favorite)

    override fun removeLibraryTracks(tracks: List<SavedPlaylistTrack>) = SpwLibraryMaintenanceBridge.remove(tracks)
    override fun relocateLibraryTrack(track: SavedPlaylistTrack, destination: String) = SpwLibraryMaintenanceBridge.relocate(track, destination)

    override fun listHostFolders(): Result<List<HostLibraryFolder>> =
        SpwLibraryFolderBridge.listHostFolders()

    override fun addLibraryFolder(
        folderPath: String,
        customName: String,
        scanImmediately: Boolean
    ): Result<HostLibraryFolder> = SpwLibraryFolderBridge.addLibraryFolder(folderPath, customName, scanImmediately)

    override fun removeLibraryFolder(
        folderPathOrVri: String,
        removeTracksFromLibrary: Boolean
    ): Result<String> = SpwLibraryFolderBridge.removeLibraryFolder(folderPathOrVri, removeTracksFromLibrary)

    override fun triggerLibraryScan(rebuild: Boolean): Result<String> =
        SpwLibraryFolderBridge.triggerLibraryScan(rebuild)

    override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean): Result<ScanPathsOutcome> =
        SpwLibraryFolderBridge.scanSpecificPaths(rawPaths, rereadExisting)
}
