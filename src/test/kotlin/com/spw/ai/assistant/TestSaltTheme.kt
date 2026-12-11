package com.spw.ai.assistant

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme

/** 统一为离线 Compose UI 测试提供真实的 SaltUI 3.1.0 主题环境，避免反射读取私有兜底色板。 */
@Composable
internal fun TestSaltTheme(
    dark: Boolean = false,
    reducedMotion: Boolean = true,
    content: @Composable (SpwPalette) -> Unit
) {
    SaltTheme(configs = SaltConfigs.default(isDarkTheme = dark)) {
        CompositionLocalProvider(LocalAuraReducedMotion provides reducedMotion) {
            content(rememberSpwPalette())
        }
    }
}
