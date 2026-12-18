package com.kiku.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceTest {
    @Test
    fun `new installs and stale preference values follow Android`() {
        val defaults = Appearance(ThemeMode.SYSTEM, ThemePalette.DYNAMIC)
        assertEquals(defaults, Appearance.restore(null, null))
        assertEquals(defaults, Appearance.restore("invalid", "removed"))
        assertTrue(defaults.mode.isDark(systemDark = true))
        assertFalse(defaults.mode.isDark(systemDark = false))
    }

    @Test
    fun `saved mode and colour choices are independent and survive a system theme change`() {
        ThemePalette.entries.forEach { palette ->
            val dark = Appearance.restore(ThemeMode.DARK.name, palette.name)
            assertEquals(Appearance(ThemeMode.DARK, palette), dark)
            assertTrue(dark.mode.isDark(systemDark = false))
            assertFalse(ThemeMode.LIGHT.isDark(systemDark = true))
            assertEquals(palette, Appearance.restore("unknown", palette.name).palette)
        }
    }

    @Test
    fun `fixed palettes have distinct accents and readable body and button colours in both modes`() {
        for (dark in listOf(false, true)) {
            val fixed = ThemePalette.entries.filter { it != ThemePalette.DYNAMIC }
            val themes = fixed.map { fixedColors(it, dark) }
            assertEquals(fixed.size, themes.map { it.live }.distinct().size)
            themes.forEach { colors ->
                assertEquals(dark, colors.isDark)
                for (surface in listOf(colors.surface, colors.surfaceRaised)) {
                    assertReadable(colors.ink, surface)
                    assertReadable(colors.inkMuted, surface)
                }
                assertReadable(colors.live, colors.onLive)
            }
        }
    }

    private fun assertReadable(ink: Color, paper: Color) {
        val high = maxOf(ink.luminance(), paper.luminance())
        val low = minOf(ink.luminance(), paper.luminance())
        assertTrue("$ink on $paper", (high + 0.05f) / (low + 0.05f) >= 4.5f)
    }
}
