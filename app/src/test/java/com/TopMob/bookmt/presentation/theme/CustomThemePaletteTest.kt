package com.TopMob.bookmt.presentation.theme

import androidx.compose.ui.graphics.Color
import com.TopMob.bookmt.domain.model.CustomThemeColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomThemePaletteTest {
    @Test
    fun `contrastRatio and isDark behave accurately across light and dark colors`() {
        val bw = CustomThemeColors.contrastRatio(0xFF000000.toInt(), 0xFFFFFFFF.toInt())
        assertEquals(21.0, bw, 0.05)

        val same = CustomThemeColors.contrastRatio(0xFF336699.toInt(), 0xFF336699.toInt())
        assertEquals(1.0, same, 0.001)

        val defaults = CustomThemeColors()
        assertTrue(CustomThemeColors.contrastRatio(defaults.backgroundArgb, defaults.textArgb) > 10.0)
        assertFalse(defaults.isDark())
        assertTrue(CustomThemeColors(backgroundArgb = 0xFF141C26.toInt()).isDark())
    }

    @Test
    fun `sanitized forces opaque alpha channel`() {
        val transparent = CustomThemeColors(
            backgroundArgb = 0x00123456,
            textArgb = 0x40ABCDEF,
            accentArgb = 0x10224466,
        ).sanitized()
        assertEquals(0xFF123456.toInt(), transparent.backgroundArgb)
        assertEquals(0xFFABCDEF.toInt(), transparent.textArgb)
        assertEquals(0xFF224466.toInt(), transparent.accentArgb)
    }

    @Test
    fun `fromCustom propagates colors and chooses readable onAccent`() {
        val darkAccent = CustomThemeColors(
            backgroundArgb = 0xFFF4EFE6.toInt(),
            textArgb = 0xFF2B2620.toInt(),
            accentArgb = 0xFF1A2B3C.toInt(),
        )
        val lightPalette = ComfortPalettes.fromCustom(darkAccent)
        assertEquals(Color(0xFFF4EFE6), lightPalette.background)
        assertEquals(Color(0xFFF4EFE6), lightPalette.readerBackground)
        assertEquals(Color(0xFF2B2620), lightPalette.text)
        assertEquals(Color(0xFF2B2620), lightPalette.readerText)
        assertEquals(Color(0xFF1A2B3C), lightPalette.accent)
        assertEquals(Color.White, lightPalette.onAccent)

        val brightAccent = darkAccent.copy(accentArgb = 0xFFE8D88A.toInt())
        val brightPalette = ComfortPalettes.fromCustom(brightAccent)
        assertEquals(Color(0xFF111111), brightPalette.onAccent)
    }
}
