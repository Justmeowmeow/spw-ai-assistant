package com.spw.ai.assistant

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 集中维护 Salt Player for Windows (SPW 1.21.0) 宿主反射与字节码 Hook 符号。
 * 当未来 SPW 升级导致混淆符号变化时，只需在此文件统一核对更新。
 */
internal object SpwHostSymbols {
    // 按实际 Class 隔离缓存；包括空候选，避免失败时逐次扫描，也不固定宿主 ClassLoader。
    private val readGetters = object : ClassValue<Map<Class<*>, List<Method>>>() {
        override fun computeValue(type: Class<*>): Map<Class<*>, List<Method>> = type.methods
            .filter {
                it.parameterCount == 0 && it.declaringClass != Any::class.java &&
                    !Modifier.isStatic(it.modifiers) && !it.isBridge && !it.isSynthetic
            }
            .groupBy { it.returnType }
    }

    /** 仅用于桥接层已确认语义的只读 getter；同类型多个候选时不猜测。 */
    fun readGetter(owner: Class<*>, mappedName: String, returnType: Class<*>): Method {
        val candidates = readGetters.get(owner)[returnType].orEmpty()
        val mapped = candidates.singleOrNull { it.name == mappedName }
        if (mapped != null) return mapped
        val unique = candidates.singleOrNull()
            ?: throw NoSuchMethodException("${owner.name}: 只读 getter 不匹配，候选数=${candidates.size}")
        AuraLog.warnOnce(
            "host-getter:${owner.name}:$mappedName:${returnType.name}",
            "宿主只读 getter 已按唯一返回类型适配：${owner.name}.$mappedName → ${unique.name}"
        )
        return unique
    }

    // 主导航与页面叠加层
    const val MAIN_SURFACE_CLASS = "androidx.compose.ui.\u09A4"
    const val NAV_CONTENT_CLASS = "androidx.compose.ui.\u0431"
    const val NAV_CONTENT_METHOD = "\u037F"
    const val APP_NAVIGATION_CLASS = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
    const val APP_NAVIGATION_METHOD = "AppNavigation"
    const val NAV_CONTENT_SINGLETON_CLASS = "androidx.compose.ui.\u05D7"
    const val LAYER_CLASS = "com.moriafly.salt.ui.LayerKt"
    const val LAYER_METHOD = "Layer"

    // 路由与配置页
    const val NAVIGATOR_CLASS = "com.xuncorp.voxzen.ui.navigation.Navigator"
    const val SCREEN_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute"
    const val MOD_CONFIG_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$ModConfigContent"

    // 侧边栏入口与单选样式互斥
    const val SIDEBAR_CLASS = "androidx.compose.ui.\u03EB"
    const val SIDEBAR_METHOD = "\u037F"
    const val SIDEBAR_VIEW_MODEL_CLASS = "androidx.compose.ui.\u04B7"
    const val SIDEBAR_ROUTE_ITEM_CLASS = "androidx.compose.ui.\u0B61\$\u052A"
    const val SIDEBAR_ROUTE_GETTER = "\u0528"
    const val SIDEBAR_ROUTE_ITEM_METHOD = "\u037F" // public synthetic SidebarRouteItem 入口
    const val SIDEBAR_ITEMS_CONTENT_CLASS = "androidx.compose.ui.\u03EB\$\u052F"
    const val SETTINGS_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$Settings"
    const val SIDEBAR_ITEM_LAYOUT_CLASS = "androidx.compose.ui.\u04D7"
    const val SIDEBAR_ITEM_STYLE_LOCAL_GETTER = "\u037F"
    const val SIDEBAR_ITEM_STYLE_CLASS = "androidx.compose.ui.\u062E"
    const val SIDEBAR_STYLE_BG_METHOD = "\u037F"       // (ZZ)J
    const val SIDEBAR_STYLE_TEXT_COLOR_METHOD = "\u037F" // (Z)J
    const val SIDEBAR_STYLE_TEXT_STYLE_METHOD = "\u0528" // (Z)TextStyle
    const val SIDEBAR_STYLE_INDICATOR_METHOD = "\u052A"  // ()Z

    // 顶部标题栏图标入口
    const val CAPTION_BUTTONS_CLASS = "androidx.compose.ui.\u03F9"
    const val DEBUG_CAPTION_BUTTON_CLASS = "androidx.compose.ui.\u0682"
    const val DEBUG_CAPTION_BUTTON_METHOD = "\u037F"

    // 宿主窗口材质与主画布叠加色（SaltTheme / BasicScreenDefaults 已通过 compileOnly SaltUI 直接调用）
    const val APP_CONFIG_CLASS = "com.xuncorp.voxzen.util.AppConfig"
    const val MAIN_CONTENT_TINT_CLASS = "androidx.compose.ui.\u06B7"
    const val MAIN_CONTENT_TINT_METHOD = "\u037F"          // (Composer)J (0x1E3A3A3A dark / 0x64FFFFFF light)

    // 播放队列桥接（读写队列、替换起播、追加队列、下一首播放）
    const val PISCES_MEDIA_ITEM_CLASS = "com.xuncorp.pisces.PiscesMediaItem"
    const val PISCES_ITEM_ID_METHOD = "\u037F"
    const val PISCES_ITEM_TITLE_METHOD = "\u0528"
    const val PISCES_ITEM_ARTIST_METHOD = "\u0529"
    const val PISCES_ITEM_ALBUM_METHOD = "\u052A"
    const val PISCES_ITEM_ALBUM_ARTIST_METHOD = "\u052B"
    const val PISCES_ITEM_PATH_METHOD = "\u052C"
    const val PLAYBACK_CONTROLLER_CLASS = "com.xuncorp.voxzen.service.PlaybackController"
    const val PLAYBACK_MODE_CLASS = "androidx.compose.ui.\u10C1\$\u0529"
    const val PLAYBACK_QUEUE_INSERT_MODE_CLASS = "androidx.compose.ui.\u10C1\$\u037F"
    const val PLAYBACK_QUEUE_STATE_MODE_METHOD = "\u037F"
    const val PLAYBACK_QUEUE_STATE_NORMAL_LIST_METHOD = "\u0528"
    const val PLAYBACK_QUEUE_STATE_NORMAL_INDEX_METHOD = "\u0529"
    const val PLAYBACK_QUEUE_STATE_SHUFFLE_LIST_METHOD = "\u052A"
    const val PLAYBACK_QUEUE_STATE_SHUFFLE_INDEX_METHOD = "\u052B"
    const val PLAYBACK_QUEUE_ITEM_WRAPPER_GETTER = "\u0528"
    const val STATE_FLOW_CLASS = "kotlinx.coroutines.flow.StateFlow"

    // 播放检查与输出设备，按 SPW 1.20 实际构造参数及调用链核对。
    const val PLAYBACK_MONITOR_CLASS = "com.xuncorp.voxzen.service.PlaybackMonitor"
    const val PLAYBACK_LYRICS_TIME_METHOD = "getLyricsTime"
    const val PLAYBACK_DEVICE_LIST_METHOD = "getOutputDevices"
    const val PLAYBACK_DEVICE_ID_METHOD = "getCurrentDeviceId"
    const val PLAYBACK_CHANGE_DEVICE_METHOD = "changeDevice"
    const val PLAYBACK_SERVICE_GETTER = "getService\$Voxzen_composeApp"
    const val PLAYBACK_PLAYER_GETTER = "getPlayer"
    const val PISCES_PLAYER_STATE_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u0782"
    const val PISCES_PLAYER_CLASS = "com.xuncorp.pisces.PiscesPlayer"
    const val PISCES_PLAYER_MODE_METHOD = "\u0798"
    const val PISCES_PLAYER_VOLUME_METHOD = "\u079F"
    const val PISCES_PLAYER_ERROR_METHOD = "\u079A"
    const val PISCES_ERROR_CODE_METHOD = "\u037F"
    const val PISCES_DEVICE_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u052E"
    const val PISCES_DEVICE_ID_METHOD = "\u037F"
    const val PISCES_DEVICE_NAME_METHOD = "\u0528"
    const val PISCES_DEVICE_DISPLAY_METHOD = "\u0529"
    const val PISCES_DEVICE_ENABLED_METHOD = "\u052A"
    const val PISCES_DEVICE_INPUT_METHOD = "\u052C"
    const val PISCES_DEVICE_DEFAULT_METHOD = "\u052E"
    const val PLAYBACK_INFO_METHOD = "getPiscesInfo"
    const val PISCES_INFO_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u0620"
    const val PISCES_INFO_RATE_METHOD = "\u037F"
    const val PISCES_INFO_CHANNELS_METHOD = "\u0528"
    const val PISCES_INFO_BITS_FIELD = "\u052B"
    const val PISCES_BITS_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u05EF"
    const val APP_CONFIG_DEVICE_SETTER = "setAudioOutputDeviceId"

    // 宿主 Room 数据库、原生歌单与听歌行为桥接
    const val APP_DATABASE_HOLDER_CLASS = "com.xuncorp.voxzen.data.\u0780"
    const val APP_DATABASE_HOLDER_INSTANCE = "\u037F"
    const val APP_DATABASE_GETTER = "\u037F"
    const val APP_DATABASE_TRACK_DAO_METHOD = "\u0529"
    const val APP_DATABASE_PLAYLIST_DAO_METHOD = "\u0560"
    const val TRACK_DAO_ALL_METHOD = "\u037F" // (Continuation) -> List<Track>
    const val PLAYLIST_DAO_FIND_BY_ID_METHOD = "\u052A" // (String, Continuation) -> Playlist?
    const val TRACK_ENTITY_CLASS = "com.xuncorp.voxzen.data.entity.Track"
    const val TRACK_REPLAY_GAIN_CLASS = "com.xuncorp.voxzen.data.entity.ReplayGain"
    const val PLAYLIST_ENTITY_CLASS = "com.xuncorp.voxzen.data.entity.Playlist"
    const val PLAYLIST_UPDATE_CLASS = "com.xuncorp.voxzen.data.entity.PlaylistUpdate"
    const val REPO_REMOVE_TRACKS_BLOCK_CLASS = "com.xuncorp.voxzen.service.RepoService\$deleteTrack\$1"
    const val ROOM_DB_UTIL_CLASS = "androidx.room.util.DBUtil"
    const val ROOM_PERFORM_SUSPENDING_METHOD = "performSuspending"
    const val SQLITE_CONNECTION_CLASS = "androidx.sqlite.SQLiteConnection"
    const val PLAYLIST_REPO_CLASS = "androidx.compose.ui.\u037D"
    const val PLAYLIST_REPO_COMPANION_FIELD = "\u037F"
    const val PLAYLIST_REPO_INSTANCE_METHOD = "\u037F"
    const val PLAYLIST_REPO_CREATE_BLOCK_CLASS = "androidx.compose.ui.\u037D\$\u052C"
    const val PLAYLIST_REPO_DELETE_BLOCK_CLASS = "androidx.compose.ui.\u037D\$\u0528"
    const val PLAYLIST_REPO_ADD_TRACKS_METHOD = "\u037F"      // (List<Track>, Playlist, Continuation)
    const val PLAYLIST_REPO_REMOVE_TRACKS_METHOD = "\u037F"   // (List<Track>, String, Continuation)
    const val PLAYLIST_REPO_UPDATE_METHOD = "\u037F"          // (PlaylistUpdate, Continuation)
    const val PLAYLIST_SORT_CLASS = "androidx.compose.ui.\u03BC"
    const val PLAYLIST_REPO_SORT_METHOD = "\u037F" // (String, SortType, Continuation)
    const val PLAYLIST_REPO_SORT_DESC_METHOD = "\u037F" // (String, boolean, Continuation)
    const val PLAYLIST_SORT_GETTER = "getTrackSort"
    const val PLAYLIST_SORT_DESC_GETTER = "getTrackSortDescending"
    const val ROOM_DATABASE_CLASS = "androidx.room.RoomDatabase"
    const val ROOM_DATABASE_KT_CLASS = "androidx.room.RoomDatabaseKt"
    const val POOLED_CONNECTION_CLASS = "androidx.room.PooledConnection"
    const val SQLITE_STATEMENT_CLASS = "androidx.sqlite.SQLiteStatement"
    const val COROUTINES_BUILDERS_KT_CLASS = "kotlinx.coroutines.BuildersKt"
    const val EMPTY_COROUTINE_CONTEXT_CLASS = "kotlin.coroutines.EmptyCoroutineContext"

    // SPW 原生流派与自带 Nebula 标签引擎（SPW 1.21.0 已移除 JAudioTagger）。
    const val GENRE_CATALOG_CLASS = "com.xuncorp.voxzen.tag.GenreCatalog"
    const val GENRE_VALUES_METHOD = "values"
    const val GENRE_TAGS_METHOD = "getTags"
    const val NEBULA_DESKTOP_KT_CLASS = "com.xuncorp.voxzen.tag.DesktopNebulaKt"
    const val NEBULA_DESKTOP_GETTER = "getDesktopNebula"
    const val NEBULA_CLASS = "com.xuncorp.nebula.Nebula"
    const val NEBULA_OPEN_METHOD = "\u037F"                 // (String) -> AudioFile
    const val NEBULA_AUDIO_FILE_CLASS = "com.xuncorp.nebula.AudioFile"
    const val NEBULA_AUDIO_READ_ARTWORK_METHOD = "\u037F"   // (ArtworkSelector) -> ByteArray?
    const val NEBULA_ARTWORK_SELECTOR_CLASS = "com.xuncorp.nebula.\u0588"
    const val NEBULA_ARTWORK_SELECTOR_COVER_FIELD = "\u037F" // "cover"
    const val NEBULA_JNI_CLASS = "com.xuncorp.nebula.NebulaJni"
    const val NEBULA_JNI_QUERY_METHOD = "query"             // ([BJI[BI)[B
    const val NEBULA_JNI_EDIT_METHOD = "edit"               // ([BJ[I[[BLjava/io/OutputStream;)[B
    const val NEBULA_READER_CLASS = "com.xuncorp.nebula.\u0620"
    const val NEBULA_READER_PROPERTIES_METHOD = "\u0528"    // () -> Map<String, List<String>>
    const val NEBULA_READER_WRITE_STATS_METHOD = "\u0560"   // () -> WriteStats

    // 曲库文件夹管理与扫描（RepoService / Vri / Folder / FolderRepo / LibraryScanner）
    const val REPO_SERVICE_CLASS = "com.xuncorp.voxzen.service.RepoService"
    const val VRI_CLASS = "com.xuncorp.spc.v.Vri"
    const val VRI_COMPANION_FIELD = "\u037F"
    const val VRI_FROM_PATH_METHOD = "\u0528" // (String) -> Vri
    const val VRI_VALUE_METHOD = "\u037F"     // () -> String
    const val FOLDER_ENTITY_CLASS = "com.xuncorp.voxzen.data.entity.Folder"
    const val FOLDER_REPO_CLASS = "androidx.compose.ui.\u0F52"
    const val FOLDER_REPO_COMPANION_FIELD = "\u037F"
    const val FOLDER_REPO_INSTANCE_METHOD = "\u037F"
    const val FOLDER_REPO_ADD_METHOD = "\u037F" // (Folder, Continuation) -> Object
    const val LIBRARY_SCANNER_CLASS = "androidx.compose.ui.\u0D2E"
    const val LIBRARY_SCANNER_INSTANCE_FIELD = "\u037F"
    const val LIBRARY_SCANNER_SCAN_METHOD = "\u0528" // () -> Unit
    const val REPO_REMOVE_FOLDER_METHOD = "deleteCustomFolder-BWLJW6A"
    const val REPO_REBUILD_LIBRARY_METHOD = "rebuildMusicLibrary"
    const val REPO_REREAD_TRACKS_METHOD = "rereadTracks-gIAlu-s"
    const val REPO_SCAN_TRACKS_METHOD = "addOrUpdateTracks-gIAlu-s"
}
