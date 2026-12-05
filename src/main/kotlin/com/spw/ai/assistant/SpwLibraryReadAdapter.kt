package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import java.util.concurrent.TimeUnit

/** 入口侧装配；构造时不读取宿主，查询仍由调用方在原后台线程执行。 */
internal fun createSpwLibraryService(): LibraryService = LibraryService(
    permissionChecker = {
        WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)
    },
    tracksLoader = {
        WorkshopApi.library.getAllTracks()
            .toCompletableFuture()
            .get(30, TimeUnit.SECONDS)
    },
    currentMediaProvider = { WorkshopApi.playback.getCurrentMediaItem() },
    isPlayingProvider = { WorkshopApi.playback.isPlaying() },
    queueSnapshotProvider = { SpwPlaybackQueueBridge.readCurrentQueue() },
    behaviorSnapshotProvider = { SpwHostDataBridge.readListeningBehavior() },
    lyricsProvider = { WorkshopApi.playback.getLyricsLines() },
    lyricsPositionProvider = { SpwPlaybackQueueBridge.readLyricsPosition() }
)
