package com.spw.ai.assistant

import java.lang.reflect.Method
import java.lang.reflect.Modifier

/**
 * 集中维护 Salt Player for Windows (SPW 1.20.0) 宿主反射与字节码 Hook 符号。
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
    const val MAIN_SURFACE_CLASS = "androidx.compose.ui.\u044F"
    const val NAV_CONTENT_CLASS = "androidx.compose.ui.\u07DC"
    const val NAV_CONTENT_METHOD = "\u037F"
    const val APP_NAVIGATION_CLASS = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
    const val APP_NAVIGATION_METHOD = "AppNavigation"
    const val SHARED_TRANSITION_SCOPE_CLASS = "androidx.compose.animation.SharedTransitionScopeKt"
    const val SHARED_TRANSITION_LAYOUT_METHOD = "SharedTransitionLayout"
    const val NAV_CONTENT_SINGLETON_CLASS = "androidx.compose.ui.\u01BC"

    // 路由与配置页
    const val NAVIGATOR_CLASS = "com.xuncorp.voxzen.ui.navigation.Navigator"
    const val SCREEN_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute"
    const val MOD_CONFIG_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$ModConfigContent"

    // 侧边栏入口与单选样式互斥
    const val SIDEBAR_CLASS = "androidx.compose.ui.\u09DD"
    const val SIDEBAR_METHOD = "\u037F"
    const val SIDEBAR_VIEW_MODEL_CLASS = "androidx.compose.ui.\u07D2"
    const val SIDEBAR_ROUTE_ITEM_CLASS = "androidx.compose.ui.\u02AD\$\u052A"
    const val SIDEBAR_ROUTE_GETTER = "\u0528"
    const val SIDEBAR_ROUTE_ITEM_METHOD = "\u037F" // public synthetic SidebarRouteItem 入口
    const val SIDEBAR_ITEMS_CONTENT_CLASS = "androidx.compose.ui.\u09DD\$\u052F"
    const val SETTINGS_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$Settings"
    const val LAZY_DSL_CLASS = "androidx.compose.foundation.lazy.LazyDslKt"
    const val SIDEBAR_ITEM_LAYOUT_CLASS = "androidx.compose.ui.\u060B"
    const val SIDEBAR_ITEM_STYLE_LOCAL_GETTER = "\u037F"
    const val SIDEBAR_ITEM_STYLE_CLASS = "androidx.compose.ui.\u0579"
    const val SIDEBAR_STYLE_BG_METHOD = "\u037F"       // (ZZ)J
    const val SIDEBAR_STYLE_TEXT_COLOR_METHOD = "\u037F" // (Z)J
    const val SIDEBAR_STYLE_TEXT_STYLE_METHOD = "\u0528" // (Z)TextStyle
    const val SIDEBAR_STYLE_INDICATOR_METHOD = "\u052A"  // ()Z

    // 顶部标题栏图标入口
    const val CAPTION_BUTTONS_CLASS = "androidx.compose.ui.\u0285"
    const val DEBUG_CAPTION_BUTTON_CLASS = "androidx.compose.ui.\u0920"
    const val DEBUG_CAPTION_BUTTON_METHOD = "\u037F"

    // 宿主主题、字体与 BasicScreenDefaults 顶部高度/安全边距
    const val APP_CONFIG_CLASS = "com.xuncorp.voxzen.util.AppConfig"
    const val SALT_THEME_CLASS = "com.moriafly.salt.ui.SaltTheme"
    const val SALT_THEME_INSTANCE = "INSTANCE"
    const val SALT_THEME_COLORS_METHOD = "getColors" // (Composer, int)SaltColors
    const val SALT_COLORS_HIGHLIGHT_METHOD = "getHighlight-0d7_KjU"
    const val SALT_COLORS_TEXT_METHOD = "getText-0d7_KjU"
    const val SALT_COLORS_SUB_TEXT_METHOD = "getSubText-0d7_KjU"
    const val SALT_COLORS_BACKGROUND_METHOD = "getBackground-0d7_KjU"
    const val SALT_COLORS_SUB_BACKGROUND_METHOD = "getSubBackground-0d7_KjU"
    const val SALT_COLORS_POPUP_METHOD = "getPopup-0d7_KjU"
    const val SALT_COLORS_STROKE_METHOD = "getStroke-0d7_KjU"
    const val MAIN_CONTENT_TINT_CLASS = "androidx.compose.ui.\u067A"
    const val MAIN_CONTENT_TINT_METHOD = "\u037F"          // (Composer)J (0x1E3A3A3A dark / 0x64FFFFFF light)
    const val SALT_THEME_TEXT_STYLES_METHOD = "getTextStyles" // (Composer, int)SaltTextStyles
    const val SALT_TEXT_STYLE_MAIN_METHOD = "getMain"
    const val BASIC_SCREEN_DEFAULTS_CLASS = "com.moriafly.salt.ui.screen.BasicScreenDefaults"
    const val BASIC_SCREEN_DEFAULTS_INSTANCE = "INSTANCE"
    const val BASIC_SCREEN_TITLE_BAR_HEIGHT_METHOD = "getTitleBarHeight-D9Ej5fM\$io_github_moriafly_ui2"
    const val BASIC_SCREEN_CONTENT_PADDING_METHOD = "getContentPadding"

    // 播放队列桥接（读写队列、替换起播、追加队列、下一首播放）
    const val PISCES_MEDIA_ITEM_CLASS = "com.xuncorp.pisces.PiscesMediaItem"
    const val PISCES_ITEM_ID_METHOD = "\u037F"
    const val PISCES_ITEM_TITLE_METHOD = "\u0528"
    const val PISCES_ITEM_ARTIST_METHOD = "\u0529"
    const val PISCES_ITEM_ALBUM_METHOD = "\u052A"
    const val PISCES_ITEM_ALBUM_ARTIST_METHOD = "\u052B"
    const val PISCES_ITEM_PATH_METHOD = "\u052C"
    const val PLAYBACK_CONTROLLER_CLASS = "com.xuncorp.voxzen.service.PlaybackController"
    const val PLAYBACK_MODE_CLASS = "androidx.compose.ui.\u0F4B\$\u0529"
    const val PLAYBACK_QUEUE_INSERT_MODE_CLASS = "androidx.compose.ui.\u0F4B\$\u037F"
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
    const val PISCES_PLAYER_MODE_METHOD = "\u0797"
    const val PISCES_PLAYER_VOLUME_METHOD = "\u079A"
    const val PISCES_PLAYER_ERROR_METHOD = "\u0799"
    const val PISCES_ERROR_CODE_METHOD = "\u037F"
    const val PISCES_DEVICE_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u052E"
    const val PISCES_DEVICE_ID_METHOD = "\u037F"
    const val PISCES_DEVICE_NAME_METHOD = "\u0528"
    const val PISCES_DEVICE_DISPLAY_METHOD = "\u0529"
    const val PISCES_DEVICE_ENABLED_METHOD = "\u052A"
    const val PISCES_DEVICE_INPUT_METHOD = "\u052B"
    const val PISCES_DEVICE_DEFAULT_METHOD = "\u052D"
    const val PLAYBACK_INFO_METHOD = "getPiscesInfo"
    const val PISCES_INFO_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u0620"
    const val PISCES_INFO_RATE_METHOD = "\u037F"
    const val PISCES_INFO_CHANNELS_METHOD = "\u0528"
    const val PISCES_INFO_BITS_FIELD = "\u052B"
    const val PISCES_BITS_CLASS = "com.xuncorp.pisces.PiscesPlayer\$\u05EF"
    const val APP_CONFIG_DEVICE_SETTER = "setAudioOutputDeviceId"

    // 宿主 Room 数据库、原生歌单与听歌行为桥接
    const val APP_DATABASE_HOLDER_CLASS = "com.xuncorp.voxzen.data.\u058F"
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
    const val PLAYLIST_REPO_CLASS = "androidx.compose.ui.\u095A"
    const val PLAYLIST_REPO_COMPANION_FIELD = "\u037F"
    const val PLAYLIST_REPO_INSTANCE_METHOD = "\u037F"
    const val PLAYLIST_REPO_CREATE_BLOCK_CLASS = "androidx.compose.ui.\u095A\$\u052C"
    const val PLAYLIST_REPO_DELETE_BLOCK_CLASS = "androidx.compose.ui.\u095A\$\u0528"
    const val PLAYLIST_REPO_ADD_TRACKS_METHOD = "\u037F"      // (List<Track>, Playlist, Continuation)
    const val PLAYLIST_REPO_REMOVE_TRACKS_METHOD = "\u037F"   // (List<Track>, String, Continuation)
    const val PLAYLIST_REPO_UPDATE_METHOD = "\u037F"          // (PlaylistUpdate, Continuation)
    const val PLAYLIST_SORT_CLASS = "androidx.compose.ui.\u0115"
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

    // SPW 原生流派与自带标签库；不维护第二份目录或标签运行时。
    const val GENRE_CATALOG_CLASS = "com.xuncorp.voxzen.tag.GenreCatalog"
    const val GENRE_VALUES_METHOD = "values"
    const val GENRE_TAGS_METHOD = "getTags"
    const val TAG_AUDIO_IO_CLASS = "org.jaudiotagger.audio.AudioFileIO"
    const val TAG_AUDIO_FILE_CLASS = "org.jaudiotagger.audio.AudioFile"
    const val TAG_CLASS = "org.jaudiotagger.tag.Tag"
    const val TAG_FIELD_KEY_CLASS = "org.jaudiotagger.tag.FieldKey"
    const val TAG_READ_METHOD = "read"
    const val TAG_GET_METHOD = "getTag"
    const val TAG_CREATE_METHOD = "getTagOrCreateAndSetDefault"
    const val TAG_ALL_METHOD = "getAll"
    const val TAG_SET_METHOD = "setField"
    const val TAG_DELETE_METHOD = "deleteField"
    const val TAG_COMMIT_METHOD = "commit"
    const val TAG_ARTWORK_CLASS = "org.jaudiotagger.tag.images.Artwork"
    const val TAG_STANDARD_ARTWORK_CLASS = "org.jaudiotagger.tag.images.StandardArtwork"
    const val TAG_ARTWORK_LIST_METHOD = "getArtworkList"
    const val TAG_ARTWORK_DELETE_METHOD = "deleteArtworkField"
    const val TAG_ARTWORK_DATA_METHOD = "getBinaryData"
    const val TAG_ARTWORK_DATA_SETTER = "setBinaryData"
    const val TAG_ARTWORK_MIME_SETTER = "setMimeType"
    const val TAG_ARTWORK_TYPE_SETTER = "setPictureType"
    const val TAG_FIELD_TITLE = "TITLE"
    const val TAG_FIELD_ARTIST = "ARTIST"
    const val TAG_FIELD_ALBUM = "ALBUM"
    const val TAG_FIELD_ALBUM_ARTIST = "ALBUM_ARTIST"
    const val TAG_FIELD_GENRE = "GENRE"
    const val TAG_FIELD_YEAR = "YEAR"
    const val TAG_FIELD_TRACK = "TRACK"
    const val TAG_FIELD_TRACK_TOTAL = "TRACK_TOTAL"
    const val TAG_FIELD_DISC = "DISC_NO"
    const val TAG_FIELD_DISC_TOTAL = "DISC_TOTAL"
    const val TAG_FIELD_COMMENT = "COMMENT"

    // 曲库文件夹管理与扫描（RepoService / Vri / Folder / FolderRepo / LibraryScanner）
    const val REPO_SERVICE_CLASS = "com.xuncorp.voxzen.service.RepoService"
    const val VRI_CLASS = "com.xuncorp.spc.v.Vri"
    const val VRI_COMPANION_FIELD = "\u037F"
    const val VRI_FROM_PATH_METHOD = "\u0528" // (String) -> Vri
    const val VRI_VALUE_METHOD = "\u037F"     // () -> String
    const val FOLDER_ENTITY_CLASS = "com.xuncorp.voxzen.data.entity.Folder"
    const val FOLDER_REPO_CLASS = "androidx.compose.ui.\u09A3"
    const val FOLDER_REPO_ADD_METHOD = "\u037F" // (Folder, Continuation) -> Object
    const val LIBRARY_SCANNER_CLASS = "androidx.compose.ui.\u0AAF"
    const val LIBRARY_SCANNER_INSTANCE_FIELD = "\u037F"
    const val LIBRARY_SCANNER_SCAN_METHOD = "\u0528" // () -> Unit
    const val REPO_REMOVE_FOLDER_METHOD = "deleteCustomFolder-BWLJW6A"
    const val REPO_REBUILD_LIBRARY_METHOD = "rebuildMusicLibrary"
    const val REPO_REREAD_TRACKS_METHOD = "rereadTracks-gIAlu-s"
    const val REPO_SCAN_TRACKS_METHOD = "addOrUpdateTracks-gIAlu-s"
}
