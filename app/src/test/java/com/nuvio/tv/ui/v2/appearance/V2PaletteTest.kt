package com.nuvio.tv.ui.v2.appearance

import com.nuvio.tv.domain.model.AppTheme
import com.nuvio.tv.domain.model.V2AppearancePreferences
import com.nuvio.tv.domain.model.VisualStyle
import com.nuvio.tv.ui.theme.ThemeColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class V2PaletteTest {
    @Test fun pureLiquidSignatureOwnsBlackAndMetallicSurfacesWithoutChangingAccents() {
        val accent = ThemeColors.getColorPalette(AppTheme.WHITE)
        val prefs = V2AppearancePreferences(visualStyle = VisualStyle.PURE_LIQUID_DARK)
        val liquid = v2Palette(accent, prefs)
        assertEquals(androidx.compose.ui.graphics.Color.Black, liquid.background)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF14212A), liquid.backgroundCard)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF101C24), liquid.modal)
        assertEquals(accent.secondary, liquid.secondary)
        assertEquals(accent.focusRingGradient, liquid.focusRingGradient)
        assertEquals(true, prefs.visualStyle.isSolidDark)
    }

    @Test fun obsidianaIsAnIndependentStaticPaletteWithExistingAccent() {
        val accent = ThemeColors.getColorPalette(AppTheme.WHITE)
        val before = V2AppearancePreferences(visualStyle = VisualStyle.PURE_LIQUID_DARK)
        val obsidiana = before.copy(visualStyle = VisualStyle.OBSIDIANA_STATIC)
        val result = v2Palette(accent, obsidiana)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF070B19), result.background)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF121B33), result.backgroundCard)
        assertEquals(accent.secondary, result.secondary)
        assertEquals(accent.focusRingGradient, result.focusRingGradient)
        assertNotEquals(v2Palette(accent, before).background, result.background)
        assertEquals(before.settingsBackground, obsidiana.settingsBackground)
        assertEquals(true, VisualStyle.OBSIDIANA_STATIC.isSolidDark)
        assertEquals(false, VisualStyle.CINEMATIC_GLASS.isSolidDark)
    }

    @Test
    fun `every existing theme remains an accent while style owns neutral surfaces`() {
        for (style in VisualStyle.entries) {
            val appearance = V2AppearancePreferences(visualStyle = style)
            val reference = v2Palette(ThemeColors.getColorPalette(AppTheme.WHITE), appearance)
            for (theme in AppTheme.entries) {
                val original = ThemeColors.getColorPalette(theme)
                val result = v2Palette(original, appearance)
                assertEquals(original.secondary, result.secondary)
                assertEquals(original.focusRing, result.focusRing)
                assertEquals(original.focusRingGradient, result.focusRingGradient)
                assertEquals(reference.background, result.background)
                assertEquals(reference.surface, result.surface)
                assertEquals(reference.modal, result.modal)
                assertEquals(original, ThemeColors.getColorPalette(theme))
            }
        }
    }

    @Test
    fun `style selection changes the background without replacing the selected accent`() {
        val accent = ThemeColors.getColorPalette(AppTheme.WHITE)
        val cinema = v2Palette(accent, V2AppearancePreferences())
        val dark = v2Palette(accent, V2AppearancePreferences(visualStyle = VisualStyle.PURE_LIQUID_DARK))
        assertNotEquals(cinema.background, dark.background)
        assertNotEquals(cinema.surface, dark.surface)
        assertNotEquals(cinema.panel, dark.panel)
        assertNotEquals(cinema.modal, dark.modal)
        assertEquals(cinema.secondary, dark.secondary)
    }
}
