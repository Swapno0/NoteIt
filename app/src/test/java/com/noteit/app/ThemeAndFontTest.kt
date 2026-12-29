package com.noteit.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import com.noteit.app.model.ThemeMode
import com.noteit.app.ui.theme.DarkColors
import com.noteit.app.ui.theme.JetBrainsMonoFamily
import com.noteit.app.ui.theme.ThemeTypefaces
import com.noteit.app.ui.theme.themeFontFamily
import com.noteit.app.ui.theme.typographyFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeAndFontTest {

    @Test
    fun `themeFontFamily and fontTagFor stay consistent for every theme mode`() {
        for (mode in ThemeMode.entries) {
            val expectedFamily = when (mode) {
                ThemeMode.OBSIDIAN -> JetBrainsMonoFamily
                ThemeMode.CIRCUIT -> FontFamily.Monospace
                else -> FontFamily.SansSerif
            }
            val expectedTag = when (mode) {
                ThemeMode.OBSIDIAN -> ThemeTypefaces.FONT_TAG_JETBRAINS_MONO
                ThemeMode.CIRCUIT -> ThemeTypefaces.FONT_TAG_MONOSPACE
                else -> ThemeTypefaces.FONT_TAG_SANS
            }
            assertEquals("fontFamily mismatch for $mode", expectedFamily, mode.themeFontFamily())
            assertEquals("fontTag mismatch for $mode", expectedTag, ThemeTypefaces.fontTagFor(mode))
        }
    }

    @Test
    fun `all 15 Material 3 typography slots follow the active theme font`() {
        for (mode in ThemeMode.entries) {
            val expected = mode.themeFontFamily()
            val t = typographyFor(mode)
            val slots = listOf(
                "displayLarge" to t.displayLarge,
                "displayMedium" to t.displayMedium,
                "displaySmall" to t.displaySmall,
                "headlineLarge" to t.headlineLarge,
                "headlineMedium" to t.headlineMedium,
                "headlineSmall" to t.headlineSmall,
                "titleLarge" to t.titleLarge,
                "titleMedium" to t.titleMedium,
                "titleSmall" to t.titleSmall,
                "bodyLarge" to t.bodyLarge,
                "bodyMedium" to t.bodyMedium,
                "bodySmall" to t.bodySmall,
                "labelLarge" to t.labelLarge,
                "labelMedium" to t.labelMedium,
                "labelSmall" to t.labelSmall
            )
            for ((name, style) in slots) {
                assertEquals("$mode.$name fontFamily mismatch", expected, style.fontFamily)
            }
        }
    }

    @Test
    fun `dark theme uses OLED black background, deep charcoal containers, and red accent`() {
        assertEquals(Color(0xFF000000), DarkColors.background)
        assertTrue(
            "surface should be near-black, got ${DarkColors.surface.luminance()}",
            DarkColors.surface.luminance() < 0.01f
        )
        assertTrue(
            "surfaceContainerHighest should stay deep charcoal, got ${DarkColors.surfaceContainerHighest.luminance()}",
            DarkColors.surfaceContainerHighest.luminance() < 0.02f
        )
        val p = DarkColors.primary
        assertTrue("primary should be red-dominant, got $p", p.red > 0.8f && p.red > p.green * 2f && p.red > p.blue * 2f)
    }
}
