package com.spw.ai.assistant

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem

/** 未指定的读取表示夹具中无播放/队列/歌词，不连接真实播放器。 */
internal fun testLibrary(
    permissionChecker: () -> Boolean,
    tracksLoader: () -> List<MediaItem>,
    currentMediaProvider: () -> MediaItem? = { null },
    isPlayingProvider: () -> Boolean = { false },
    queueSnapshotProvider: () -> HostQueueSnapshot? = { null },
    behaviorSnapshotProvider: () -> HostBehaviorSnapshot? = { null },
    lyricsProvider: () -> List<LyricsLine> = { emptyList() },
    lyricsPositionProvider: () -> Long? = { null }
): LibraryService = LibraryService(
    permissionChecker, tracksLoader, currentMediaProvider, isPlayingProvider,
    queueSnapshotProvider, behaviorSnapshotProvider, lyricsProvider, lyricsPositionProvider
)
