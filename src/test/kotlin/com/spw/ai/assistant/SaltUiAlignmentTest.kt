@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.spw.ai.assistant

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.SaltColors
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltDynamicColors
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SaltUiAlignmentTest {
    @Test
    fun `sidebar entry matches native SPW SidebarItemLayout and SaltUI dimens pixel-for-pixel`() {
        P1UiProbeTest.Harness(IntSize(220, 200), density = 1f).use { h ->
            h.scene.setContent {
                SaltTheme(configs = SaltConfigs.default(isDarkTheme = false)) {
                    CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                        Column(Modifier.width(220.dp)) {
                            EmbeddedSidebarEntry(selected = true, onClick = {})
                            // 参照 SPW 1.20 SidebarItemLayout (Windows): outer=16dp/2dp, inner=6dp, iconBox=28dp, spacer=SaltTheme.dimens.padding(16dp)
                            val dimens = SaltTheme.dimens
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = dimens.padding, vertical = 2.dp)
                                    .heightIn(min = 36.dp, max = 36.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .fillMaxWidth()
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                                        Spacer(Modifier.size(dimens.itemIcon))
                                    }
                                    Spacer(Modifier.width(dimens.padding))
                                    Text(text = "设置", modifier = Modifier.weight(1f), maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
            repeat(4) { h.frame() }

            val auraBounds = h.text("Aura").boundsInRoot
            val settingsBounds = h.text("设置").boundsInRoot
            // 16(outer) + 6(inner) + 28(icon container) + 16(SaltTheme.dimens.padding) = 66dp
            assertEquals(66f, auraBounds.left, 0.5f, "Aura 文字起点应精确对齐 66dp")
            assertEquals(settingsBounds.left, auraBounds.left, 0.5f, "Aura 与原生「设置」文字左边缘应 0 像素误差对齐")
            // 每一项占 2 + 36 + 2 = 40dp 高度，两者垂直中心距应为 40dp
            val auraCenterY = (auraBounds.top + auraBounds.bottom) / 2f
            val settingsCenterY = (settingsBounds.top + settingsBounds.bottom) / 2f
            assertTrue(abs((settingsCenterY - auraCenterY) - 40f) <= 1f,
                "Aura 与原生「设置」文字垂直中心距应与行高一致（实际 ${settingsCenterY - auraCenterY}）")
        }
    }

    @Test
    fun `rememberSpwPalette reflects SaltTheme light and dark configs directly`() {
        for (dark in listOf(false, true)) {
            var observed: SpwPalette? = null
            P1UiProbeTest.Harness(IntSize(400, 200)).use { h ->
                h.scene.setContent {
                    SaltTheme(configs = SaltConfigs.default(isDarkTheme = dark)) {
                        observed = rememberSpwPalette()
                    }
                }
                repeat(2) { h.frame() }
            }
            assertEquals(dark, observed?.isDark, "rememberSpwPalette 应直接响应 SaltTheme.configs.isDarkTheme")
        }
    }

    @Test
    fun `rememberSpwPalette preserves all four SPW window styles in light and dark modes`() {
        data class ThemeCase(
            val label: String,
            val dark: Boolean,
            val subBackground: Color,
            val highlight: Color
        )
        val cases = listOf(
            ThemeCase("Light None", false, Color(0x80FFFFFF), Color(0xFF0470E6)),
            ThemeCase("Light Acrylic", false, Color(0x33FFFFFF), Color(0xFF0470E6)),
            ThemeCase("Light Mica", false, Color(0xB9FFFFFF), Color(0xFF0470E6)),
            ThemeCase("Light MicaAlt", false, Color(0x99FFFFFF), Color(0xFF0470E6)),
            ThemeCase("Dark None", true, Color(0x08FFFFFF), Color(0xFF4CC2FF)),
            ThemeCase("Dark Acrylic", true, Color(0x0DFFFFFF), Color(0xFF4CC2FF)),
            ThemeCase("Dark Mica", true, Color(0x0DFFFFFF), Color(0xFF4CC2FF)),
            ThemeCase("Dark MicaAlt", true, Color(0x0DFFFFFF), Color(0xFF4CC2FF)),
            ThemeCase("Dark Wallpaper", true, Color(0x33000000), Color(0xFF4CC2FF))
        )
        for (case in cases) {
            var observed: SpwPalette? = null
            val colors = if (case.dark) {
                SaltDynamicColors.default(
                    dark = SaltColors.defaultDark(
                        highlight = case.highlight,
                        subBackground = case.subBackground
                    )
                )
            } else {
                SaltDynamicColors.default(
                    light = SaltColors.defaultLight(
                        highlight = case.highlight,
                        subBackground = case.subBackground
                    )
                )
            }
            P1UiProbeTest.Harness(IntSize(400, 200)).use { h ->
                h.scene.setContent {
                    SaltTheme(
                        configs = SaltConfigs.default(isDarkTheme = case.dark),
                        dynamicColors = colors
                    ) {
                        observed = rememberSpwPalette()
                    }
                }
                repeat(2) { h.frame() }
            }
            assertEquals(case.dark, observed?.isDark, "${case.label}: isDark mismatch")
            assertEquals(case.subBackground, observed?.cardBg, "${case.label}: cardBg mismatch")
            assertEquals(case.highlight, observed?.accentText, "${case.label}: accentText mismatch")
        }
    }

    @Test
    fun `rememberSpwPalette keeps high contrast dark default accent and follows custom system accent`() {
        val defaultDarkHighlight = Color(0xFF4CC2FF)
        val expectedDefaultDarkButton = Color(0xFF0088FF)
        val customAccent = Color(0xFF8B5CF6)

        fun capture(dark: Boolean, highlight: Color): SpwPalette {
            var observed: SpwPalette? = null
            val colors = if (dark) {
                SaltDynamicColors.default(dark = SaltColors.defaultDark(highlight = highlight))
            } else {
                SaltDynamicColors.default(light = SaltColors.defaultLight(highlight = highlight))
            }
            P1UiProbeTest.Harness(IntSize(400, 200)).use { h ->
                h.scene.setContent {
                    SaltTheme(
                        configs = SaltConfigs.default(isDarkTheme = dark),
                        dynamicColors = colors
                    ) {
                        observed = rememberSpwPalette()
                    }
                }
                repeat(2) { h.frame() }
            }
            return observed!!
        }

        val defaultDark = capture(dark = true, highlight = defaultDarkHighlight)
        assertEquals(expectedDefaultDarkButton, defaultDark.accent)
        assertEquals(defaultDarkHighlight, defaultDark.accentText)
        assertEquals(expectedDefaultDarkButton.copy(alpha = 0.17f), defaultDark.userBubbleBg)

        val customDark = capture(dark = true, highlight = customAccent)
        assertEquals(customAccent, customDark.accent)
        assertEquals(customAccent, customDark.accentText)
        assertEquals(customAccent.copy(alpha = 0.17f), customDark.userBubbleBg)

        val customLight = capture(dark = false, highlight = customAccent)
        assertEquals(customAccent, customLight.accent)
        assertEquals(customAccent, customLight.accentText)
        assertEquals(customAccent.copy(alpha = 0.11f), customLight.userBubbleBg)
    }

    @Test
    fun `SaltUI styled popup menu, confirm dialog, and quote capsule interact cleanly in light and dark themes`() {
        for (dark in listOf(false, true)) {
            var pickedEffort: ReasoningEffort? = null
            var savedClose = false
            var quoted = false
            P1UiProbeTest.Harness(IntSize(520, 620), density = 1f).use { h ->
                h.scene.setContent {
                    SaltTheme(configs = SaltConfigs.default(isDarkTheme = dark)) {
                        CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                            val palette = rememberSpwPalette()
                            Column(Modifier.padding(12.dp)) {
                                ReasoningEffortMenu(
                                    activeEffort = ReasoningEffort.DEFAULT,
                                    palette = palette,
                                    onSelect = { pickedEffort = it }
                                )
                                QuoteCapsule(palette = palette, onClick = { quoted = true })
                            }
                        }
                    }
                }
                repeat(4) { h.frame() }
                h.click("高强度")
                assertEquals(ReasoningEffort.HIGH, pickedEffort)
                h.click("引用")
                assertTrue(quoted)
            }
            P1UiProbeTest.Harness(IntSize(520, 420), density = 1f).use { h ->
                h.scene.setContent {
                    SaltTheme(configs = SaltConfigs.default(isDarkTheme = dark)) {
                        CompositionLocalProvider(LocalAuraReducedMotion provides true) {
                            UnsavedChangesConfirmDialog(
                                palette = rememberSpwPalette(),
                                onContinueEditing = {},
                                onDiscard = {},
                                onSaveAndClose = { savedClose = true }
                            )
                        }
                    }
                }
                repeat(4) { h.frame() }
                h.click("保存并关闭")
                assertTrue(savedClose)
            }
        }
    }
}
