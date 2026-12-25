package com.semanticunderstanding.core.ui

import com.semanticunderstanding.core.blocks.SemanticBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color

/**
 * Unit tests for palette groups and the readability of palettes derived from user-chosen accents.
 */
class CardPaletteTest {

    private val accents = listOf(
        0xFFFFFF, 0x000000, 0x808080, 0xFFFF00, 0x00FFFF, 0xFF00FF, 0xFF0000, 0x00FF00, 0x0000FF,
        0x2A6CD4, 0xC87A12, 0xE91E63, 0x1B1B1B, 0xF5F5DC, 0x7F6A00, 0x4B0082,
    )

    @Test
    fun `every block kind belongs to exactly one group`() {
        for (kind in SemanticBlockKind.entries) {
            assertEquals(kind.name, 1, CardPaletteGroup.entries.count { kind in it.kinds })
        }
    }

    @Test
    fun `derived palettes are readable for any accent`() {
        for (accent in accents) {
            for ((theme, colors) in listOf("light" to CardPaletteDerivation.light(accent), "dark" to CardPaletteDerivation.dark(accent))) {
                val name = "%06X %s %s".format(accent, theme, colors)
                assertContrast(name, 4.5, colors.text, colors.background)
                assertContrast(name, 4.5, colors.text, colors.badgeBackground)
                assertContrast(name, 4.5, colors.accent, colors.badgeBackground)
                assertContrast(name, 1.3, colors.border, colors.background)
                assertContrast(name, 1.1, colors.badgeBackground, colors.background)
            }
        }
    }

    @Test
    fun `derived surfaces follow the theme`() {
        for (accent in accents) {
            assertTrue(CardPaletteDerivation.contrast(CardPaletteDerivation.light(accent).background, 0x000000) > 10)
            assertTrue(CardPaletteDerivation.contrast(CardPaletteDerivation.dark(accent).background, 0xFFFFFF) > 8)
        }
    }

    /** Golden values shared with the VS Code extension's port of the derivation. */
    @Test
    fun `derives known colors`() {
        assertEquals(colors("EAF0FB", "AAC4EE", "2661BF", "D4E2F6", "0B1B35"), CardPaletteDerivation.light(0x2A6CD4))
        assertEquals(colors("202D42", "24467B", "759FE3", "223657", "DFE9F9"), CardPaletteDerivation.dark(0x2A6CD4))
        assertEquals(colors("FFFFE6", "D9D982", "666600", "F2F2C2", "404000"), CardPaletteDerivation.light(0xFFFF00))
        assertEquals(colors("47471C", "8F8F11", "FFFF00", "626218", "FFFFFF"), CardPaletteDerivation.dark(0xFFFF00))
    }

    @Test
    fun `computes WCAG contrast`() {
        assertEquals(21.0, CardPaletteDerivation.contrast(0x000000, 0xFFFFFF), 0.001)
        assertEquals(1.0, CardPaletteDerivation.contrast(0x123456, 0x123456), 0.001)
        assertEquals(4.48, CardPaletteDerivation.contrast(0x777777, 0xFFFFFF), 0.01)
    }

    @Test
    fun `parses and formats accent colors`() {
        assertEquals(0x2A6CD4, CardPalettes.parseHex("2A6CD4"))
        assertEquals(0x2A6CD4, CardPalettes.parseHex(" #2a6cd4 "))
        for (malformed in listOf("", "2A6CD", "2A6CD4FF", "blue", "-2A6CD")) {
            assertNull(malformed, CardPalettes.parseHex(malformed))
        }
        assertEquals("0A00FF", CardPalettes.toHex(Color(10, 0, 255, 40)))
    }

    @Test
    fun `overrides replace only their own group`() {
        val overrides = mapOf(CardPaletteGroup.ERROR.name to "FFFF00", CardPaletteGroup.REGION.name to "oops")

        val error = CardPalettes.paletteFor(CardPaletteGroup.ERROR, overrides)
        assertEquals(CardPaletteDerivation.light(0xFFFF00).background, error.background.rgb and 0xFFFFFF)
        assertSame("derived palettes are cached for painting", error, CardPalettes.paletteFor(CardPaletteGroup.ERROR, overrides))

        for (group in CardPaletteGroup.entries - CardPaletteGroup.ERROR) {
            assertEquals(CardPalettes.defaultPalette(group), CardPalettes.paletteFor(group, overrides))
        }
    }

    private fun assertContrast(name: String, minimum: Double, first: Int, second: Int) {
        val actual = CardPaletteDerivation.contrast(first, second)
        assertTrue("$name: contrast $actual < $minimum", actual >= minimum)
    }

    private fun colors(background: String, border: String, accent: String, badge: String, text: String) = CardThemeColors(
        background = background.toInt(16),
        border = border.toInt(16),
        accent = accent.toInt(16),
        badgeBackground = badge.toInt(16),
        text = text.toInt(16),
    )
}
