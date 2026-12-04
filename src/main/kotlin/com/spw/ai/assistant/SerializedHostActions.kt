package com.spw.ai.assistant

/** 保留宿主端口抽象，只对有副作用的调用共享串行化边界。 */
internal class SerializedHostActions(
    private val delegate: AuraHostActions,
    private val service: HostActionService
) : AuraHostActions {
    override fun readTrackMetadata(track: SavedPlaylistTrack) = delegate.readTrackMetadata(track)
    override fun readTrackCover(track: SavedPlaylistTrack) = delegate.readTrackCover(track)
    override fun writeTrackCover(expected: HostTrackCover, asset: CoverAsset) = service.mutate { delegate.writeTrackCover(expected, asset) }
    override fun readMetadataGenres() = delegate.readMetadataGenres()
    override fun writeTrackMetadata(expected: HostTrackMetadata, patch: Map<MetadataField, String>) =
        service.mutate { delegate.writeTrackMetadata(expected, patch) }
    // 显式实现端口，新增抽象方法必须在这里决定是否串行化，不能被自动委托绕过。
    override fun readPlaybackStatus() = delegate.readPlaybackStatus()
    override fun readCurrentQueue() = delegate.readCurrentQueue()
    override fun readOutputDevices() = delegate.readOutputDevices()
    override fun readPlaybackDiagnostics() = delegate.readPlaybackDiagnostics()
    override fun selectOutputDevice(deviceId: String) = service.mutate { delegate.selectOutputDevice(deviceId) }
    override fun listNativePlaylists() = delegate.listNativePlaylists()
    override fun getNativePlaylistTracks(playlistId: String) = delegate.getNativePlaylistTracks(playlistId)
    override fun removeLibraryTracks(tracks: List<SavedPlaylistTrack>) = service.mutate { delegate.removeLibraryTracks(tracks) }
    override fun relocateLibraryTrack(track: SavedPlaylistTrack, destination: String) = service.mutate { delegate.relocateLibraryTrack(track, destination) }
    override fun listHostFolders() = delegate.listHostFolders()

    override fun controlPlayback(action: String, seekMs: Long?, volume: Float?, speed: Float?, mode: String?) =
        service.mutate { delegate.controlPlayback(action, seekMs, volume, speed, mode) }
    override fun playTracks(tracks: List<SavedPlaylistTrack>, startIndex: Int, ensureListLoop: Boolean) =
        service.mutate { delegate.playTracks(tracks, startIndex, ensureListLoop) }
    override fun appendTracksToQueue(tracks: List<SavedPlaylistTrack>) = service.mutate { delegate.appendTracksToQueue(tracks) }
    override fun playTrackNext(track: SavedPlaylistTrack) = service.mutate { delegate.playTrackNext(track) }
    override fun removeTracksFromQueue(tracks: List<SavedPlaylistTrack>) = service.mutate { delegate.removeTracksFromQueue(tracks) }
    override fun moveQueueItem(fromIndex: Int, toIndex: Int) = service.mutate { delegate.moveQueueItem(fromIndex, toIndex) }
    override fun playQueueIndex(index: Int) = service.mutate { delegate.playQueueIndex(index) }
    override fun clearPlaybackQueue() = service.mutate { delegate.clearPlaybackQueue() }
    override fun createNativePlaylist(title: String, description: String, tracks: List<SavedPlaylistTrack>) =
        service.mutate { delegate.createNativePlaylist(title, description, tracks) }
    override fun addTracksToNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>) =
        service.mutate { delegate.addTracksToNativePlaylist(playlistId, tracks) }
    override fun removeTracksFromNativePlaylist(playlistId: String, tracks: List<SavedPlaylistTrack>) =
        service.mutate { delegate.removeTracksFromNativePlaylist(playlistId, tracks) }
    override fun updateNativePlaylist(playlistId: String, newTitle: String?, newDescription: String?) =
        service.mutate { delegate.updateNativePlaylist(playlistId, newTitle, newDescription) }
    override fun deleteNativePlaylist(playlistId: String) = service.mutate { delegate.deleteNativePlaylist(playlistId) }
    override fun sortNativePlaylist(playlistId: String, sortBy: String, descending: Boolean) =
        service.mutate { delegate.sortNativePlaylist(playlistId, sortBy, descending) }
    override fun setTracksFavorite(tracks: List<SavedPlaylistTrack>, favorite: Boolean) =
        service.mutate { delegate.setTracksFavorite(tracks, favorite) }
    override fun addLibraryFolder(folderPath: String, customName: String, scanImmediately: Boolean) =
        service.mutate { delegate.addLibraryFolder(folderPath, customName, scanImmediately) }
    override fun removeLibraryFolder(folderPathOrVri: String, removeTracksFromLibrary: Boolean) =
        service.mutate { delegate.removeLibraryFolder(folderPathOrVri, removeTracksFromLibrary) }
    override fun triggerLibraryScan(rebuild: Boolean) = service.mutate { delegate.triggerLibraryScan(rebuild) }
    override fun scanSpecificPaths(rawPaths: List<String>, rereadExisting: Boolean) =
        service.mutate { delegate.scanSpecificPaths(rawPaths, rereadExisting) }
}
