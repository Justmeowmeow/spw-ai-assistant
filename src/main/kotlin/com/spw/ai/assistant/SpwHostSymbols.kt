package com.spw.ai.assistant

/**
 * 集中维护 Salt Player for Windows (SPW 1.19.3.0) 宿主反射与字节码 Hook 符号。
 * 当未来 SPW 升级导致混淆符号变化时，只需在此文件统一核对更新。
 */
internal object SpwHostSymbols {
    // 主导航与页面叠加层
    const val MAIN_SURFACE_CLASS = "androidx.compose.ui.\u0525"
    const val NAV_CONTENT_CLASS = "androidx.compose.ui.\u092C"
    const val NAV_CONTENT_METHOD = "\u037F"
    const val APP_NAVIGATION_CLASS = "com.xuncorp.voxzen.ui.navigation.AppNavigationKt"
    const val APP_NAVIGATION_METHOD = "AppNavigation"
    const val SHARED_TRANSITION_SCOPE_CLASS = "androidx.compose.animation.SharedTransitionScopeKt"
    const val SHARED_TRANSITION_LAYOUT_METHOD = "SharedTransitionLayout"
    const val NAV_CONTENT_SINGLETON_CLASS = "androidx.compose.ui.\u024E"

    // 路由与配置页
    const val NAVIGATOR_CLASS = "com.xuncorp.voxzen.ui.navigation.Navigator"
    const val SCREEN_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute"
    const val MOD_CONFIG_ROUTE_CLASS = "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$ModConfigContent"

    // 侧边栏入口与单选样式互斥
    const val SIDEBAR_CLASS = "androidx.compose.ui.\u0B1A"
    const val SIDEBAR_METHOD = "\u037F"
    const val LAZY_DSL_CLASS = "androidx.compose.foundation.lazy.LazyDslKt"
    const val SIDEBAR_ITEM_LAYOUT_CLASS = "androidx.compose.ui.\u04CC"
    const val SIDEBAR_ITEM_STYLE_LOCAL_GETTER = "\u037F"
    const val SIDEBAR_ITEM_STYLE_CLASS = "androidx.compose.ui.\u098C"
    const val SIDEBAR_STYLE_BG_METHOD = "\u037F"       // (ZZ)J
    const val SIDEBAR_STYLE_TEXT_COLOR_METHOD = "\u037F" // (Z)J
    const val SIDEBAR_STYLE_TEXT_STYLE_METHOD = "\u0528" // (Z)TextStyle
    const val SIDEBAR_STYLE_INDICATOR_METHOD = "\u052A"  // ()Z

    // 顶部标题栏图标入口
    const val CAPTION_BUTTONS_CLASS = "androidx.compose.ui.\u0A88"
    const val DEBUG_CAPTION_BUTTON_CLASS = "androidx.compose.ui.\u0755"
    const val DEBUG_CAPTION_BUTTON_METHOD = "\u037F"

    // 宿主主题、字体与 BasicScreenDefaults 顶部高度/安全边距
    const val APP_CONFIG_CLASS = "com.xuncorp.voxzen.util.AppConfig"
    const val SALT_THEME_CLASS = "androidx.compose.ui.\u02B0"
    const val SALT_THEME_INSTANCE = "\u037F"
    const val SALT_THEME_COLORS_METHOD = "\u0528" // (Composer)SaltColors(0374)
    const val SALT_COLORS_HIGHLIGHT_METHOD = "\u037F"      // ()J
    const val SALT_COLORS_TEXT_METHOD = "\u0528"           // ()J
    const val SALT_COLORS_SUB_TEXT_METHOD = "\u0529"       // ()J
    const val SALT_COLORS_BACKGROUND_METHOD = "\u052A"     // ()J (#FF202020 in dark / #FFF3F3F3 in light)
    const val SALT_COLORS_SUB_BACKGROUND_METHOD = "\u052B" // ()J (8种样式各自的原生卡片半透明色)
    const val SALT_COLORS_POPUP_METHOD = "\u052C"          // ()J (原生不透明弹窗/浮层底色)
    const val SALT_COLORS_STROKE_METHOD = "\u052D"         // ()J (原生边框/分隔线色)
    const val MAIN_CONTENT_TINT_CLASS = "androidx.compose.ui.\u06BA"
    const val MAIN_CONTENT_TINT_METHOD = "\u037F"          // (Composer)J (0x1E3A3A3A dark / 0x64FFFFFF light)
    const val SALT_TEXT_STYLES_HOLDER_CLASS = "androidx.compose.ui.\u02B6"
    const val SALT_TEXT_STYLES_LOCAL_GETTER = "\u0529"
    const val BASIC_SCREEN_DEFAULTS_CLASS = "androidx.compose.ui.\u0F51"
    const val BASIC_SCREEN_DEFAULTS_INSTANCE = "\u037F"
    const val BASIC_SCREEN_DEFAULTS_METHOD = "\u037F"

    // 播放队列桥接（读写队列、替换起播、追加队列、下一首播放）
    const val PISCES_MEDIA_ITEM_CLASS = "com.xuncorp.pisces.PiscesMediaItem"
    const val PISCES_ITEM_ID_METHOD = "\u037F"
    const val PISCES_ITEM_TITLE_METHOD = "\u0528"
    const val PISCES_ITEM_ARTIST_METHOD = "\u0529"
    const val PISCES_ITEM_ALBUM_METHOD = "\u052A"
    const val PISCES_ITEM_ALBUM_ARTIST_METHOD = "\u052B"
    const val PISCES_ITEM_PATH_METHOD = "\u052C"
    const val PLAYBACK_CONTROLLER_CLASS = "com.xuncorp.voxzen.service.PlaybackController"
    const val PLAYBACK_MODE_CLASS = "com.xuncorp.spc.core.queue.PlaybackQueue\$Mode"
    const val PLAYBACK_QUEUE_INSERT_MODE_CLASS = "com.xuncorp.spc.core.queue.PlaybackQueue\$\u037F"
    const val PLAYBACK_QUEUE_STATE_MODE_METHOD = "\u037F"
    const val PLAYBACK_QUEUE_STATE_NORMAL_LIST_METHOD = "\u0528"
    const val PLAYBACK_QUEUE_STATE_NORMAL_INDEX_METHOD = "\u0529"
    const val PLAYBACK_QUEUE_STATE_SHUFFLE_LIST_METHOD = "\u052A"
    const val PLAYBACK_QUEUE_STATE_SHUFFLE_INDEX_METHOD = "\u052B"
    const val PLAYBACK_QUEUE_ITEM_WRAPPER_GETTER = "\u0528"
    const val STATE_FLOW_CLASS = "kotlinx.coroutines.flow.StateFlow"

    // 宿主 Room 数据库、原生歌单与听歌行为桥接
    const val APP_DATABASE_HOLDER_CLASS = "com.xuncorp.voxzen.data.\u058F"
    const val APP_DATABASE_HOLDER_INSTANCE = "\u037F"
    const val APP_DATABASE_GETTER = "\u037F"
    const val APP_DATABASE_TRACK_DAO_METHOD = "\u0529"
    const val TRACK_DAO_ALL_METHOD = "\u037F" // (Continuation) -> List<Track>
    const val TRACK_ENTITY_CLASS = "com.xuncorp.voxzen.data.entity.Track"
    const val PLAYLIST_REPO_CLASS = "androidx.compose.ui.\u0B9A"
    const val PLAYLIST_REPO_COMPANION_FIELD = "\u037F"
    const val PLAYLIST_REPO_INSTANCE_METHOD = "\u037F"
    const val PLAYLIST_REPO_CREATE_BLOCK_CLASS = "androidx.compose.ui.\u0B9A\$\u052C"
    const val ROOM_DATABASE_CLASS = "androidx.room.RoomDatabase"
    const val ROOM_DATABASE_KT_CLASS = "androidx.room.RoomDatabaseKt"
    const val POOLED_CONNECTION_CLASS = "androidx.room.PooledConnection"
    const val SQLITE_STATEMENT_CLASS = "androidx.sqlite.SQLiteStatement"
    const val COROUTINES_BUILDERS_KT_CLASS = "kotlinx.coroutines.BuildersKt"
    const val EMPTY_COROUTINE_CONTEXT_CLASS = "kotlin.coroutines.EmptyCoroutineContext"
}
