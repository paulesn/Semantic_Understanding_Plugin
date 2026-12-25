package com.semanticunderstanding.core.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.ui.JBColor
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import java.awt.Color
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Resolved colors used to paint one collapsed semantic card.
 */
data class CardPalette(
    val background: Color,
    val border: Color,
    val accent: Color,
    val badgeBackground: Color,
    val text: Color,
)

/**
 * Groups of [SemanticBlockKind]s sharing one card color. Each group's accent color can be customized in Settings.
 *
 * @property displayName Label shown next to the group's color picker.
 * @property kinds Block kinds painted with this group's palette.
 */
enum class CardPaletteGroup(val displayName: String, val kinds: Set<SemanticBlockKind>) {
    FUNCTION_AND_STEP("Functions & steps", setOf(SemanticBlockKind.STEP, SemanticBlockKind.FUNCTION)),
    TYPE_AND_IMPL("Types & impls", setOf(SemanticBlockKind.IMPL, SemanticBlockKind.TYPE)),
    FLOW_AND_VALIDATION("Control flow, validation & preprocessor", setOf(SemanticBlockKind.VALIDATION, SemanticBlockKind.CONTROL_FLOW, SemanticBlockKind.PREPROCESSOR)),
    LOOP_IO_AND_RESOURCE("Loops, I/O & resources", setOf(SemanticBlockKind.IO, SemanticBlockKind.LOOP, SemanticBlockKind.RESOURCE)),
    ERROR("Error handling", setOf(SemanticBlockKind.ERROR)),
    CLOSURE_ASYNC_AND_TRANSFORM("Closures, async, transforms & DSLs", setOf(SemanticBlockKind.TRANSFORM, SemanticBlockKind.CLOSURE, SemanticBlockKind.ASYNC, SemanticBlockKind.DSL)),
    REGION("Regions", setOf(SemanticBlockKind.REGION)),
    ;

    companion object {
        /** Returns the palette group painting blocks of [kind]. */
        fun of(kind: SemanticBlockKind): CardPaletteGroup = entries.first { kind in it.kinds }
    }
}

/**
 * Card colors of one theme variant as `0xRRGGBB` integers.
 */
data class CardThemeColors(
    val background: Int,
    val border: Int,
    val accent: Int,
    val badgeBackground: Int,
    val text: Int,
)

/**
 * Derives readable card colors from a single user-chosen accent color.
 *
 * Surfaces are tints of the accent over the theme's base color. Colors that carry text or outline a surface are
 * then moved towards black (light theme) or white (dark theme) until they reach a minimum WCAG contrast, so that
 * even white, black, or saturated yellow accents give a legible card.
 */
object CardPaletteDerivation {

    private const val WHITE = 0xFFFFFF
    private const val BLACK = 0x000000
    private const val DARK_BASE = 0x1E1F22

    /** Accent-colored badge labels are regular text. */
    private const val ACCENT_CONTRAST = 4.5

    /** Above the usual 4.5 because secondary card text is painted translucently. */
    private const val TEXT_CONTRAST = 7.0
    private const val BORDER_CONTRAST = 1.3
    private const val BADGE_CONTRAST = 1.1
    private const val CONTRAST_STEPS = 20

    /** Luminance at which black and white are equally distinguishable from a surface. */
    private const val MID_LUMINANCE = 0.179

    /** Derives the light theme colors of [accent] (`0xRRGGBB`). */
    fun light(accent: Int): CardThemeColors =
        derive(accent, base = WHITE, ink = BLACK, backgroundTint = 0.90, badgeTint = 0.80, borderTint = 0.60, textTint = 0.75)

    /** Derives the dark theme colors of [accent] (`0xRRGGBB`). */
    fun dark(accent: Int): CardThemeColors =
        derive(accent, base = DARK_BASE, ink = WHITE, backgroundTint = 0.82, badgeTint = 0.70, borderTint = 0.50, textTint = 0.85)

    /** WCAG 2 contrast ratio between two `0xRRGGBB` colors, from 1 (identical) to 21 (black on white). */
    fun contrast(first: Int, second: Int): Double {
        val a = luminance(first)
        val b = luminance(second)
        return (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    }

    private fun derive(
        accent: Int,
        base: Int,
        ink: Int,
        backgroundTint: Double,
        badgeTint: Double,
        borderTint: Double,
        textTint: Double,
    ): CardThemeColors {
        val background = mix(accent, base, backgroundTint)
        val badge = ensureContrast(mix(accent, base, badgeTint), background, BADGE_CONTRAST)
        return CardThemeColors(
            background = background,
            border = ensureContrast(mix(accent, base, borderTint), background, BORDER_CONTRAST),
            accent = ensureContrast(accent, badge, ACCENT_CONTRAST),
            badgeBackground = badge,
            text = ensureContrast(mix(accent, ink, textTint), badge, TEXT_CONTRAST),
        )
    }

    /** Moves [color] away from [surface] in small steps until their contrast reaches [ratio] (or black/white). */
    private fun ensureContrast(color: Int, surface: Int, ratio: Double): Int {
        val target = if (luminance(surface) > MID_LUMINANCE) BLACK else WHITE
        for (step in 0..CONTRAST_STEPS) {
            val candidate = mix(color, target, step.toDouble() / CONTRAST_STEPS)
            if (contrast(candidate, surface) >= ratio) return candidate
        }
        return target
    }

    /** Linear blend per sRGB channel; [amount] is the share of [other]. */
    private fun mix(color: Int, other: Int, amount: Double): Int {
        fun channel(shift: Int): Int {
            val from = color shr shift and 0xFF
            val to = other shr shift and 0xFF
            return (from + (to - from) * amount).roundToInt() shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    private fun luminance(color: Int): Double {
        fun channel(shift: Int): Double {
            val value = (color shr shift and 0xFF) / 255.0
            return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}

/**
 * Light/dark palettes for collapsed semantic cards: built-in ones, or ones derived from the user's accent colors.
 */
object CardPalettes {

    private val hexColor = Regex("#?([0-9a-fA-F]{6})")
    private val derivedPalettes = ConcurrentHashMap<Int, CardPalette>()

    /** Returns the palette used to paint a card of [kind], honoring the accent color chosen in Settings. */
    fun paletteFor(kind: SemanticBlockKind): CardPalette {
        val overrides = ApplicationManager.getApplication()
            ?.getService(SemanticUnderstandingSettings::class.java)
            ?.cardAccentOverrides
            .orEmpty()
        return paletteFor(CardPaletteGroup.of(kind), overrides)
    }

    /**
     * Returns the palette of [group] given accent [overrides] (group name to `RRGGBB`). Groups without a valid
     * override keep their built-in palette.
     */
    fun paletteFor(group: CardPaletteGroup, overrides: Map<String, String>): CardPalette {
        val accent = overrides[group.name]?.let(::parseHex) ?: return defaultPalette(group)
        return derivedPalettes.computeIfAbsent(accent) { derivedPalette(it) }
    }

    /** Parses an `RRGGBB` color (optionally prefixed with `#`), or returns `null` if [hex] is malformed. */
    fun parseHex(hex: String): Int? = hexColor.matchEntire(hex.trim())?.groupValues?.get(1)?.toInt(16)

    /** Formats [color] as an upper-case `RRGGBB` string, ignoring its alpha channel. */
    fun toHex(color: Color): String = "%06X".format(color.rgb and 0xFFFFFF)

    private fun derivedPalette(accent: Int): CardPalette {
        val light = CardPaletteDerivation.light(accent)
        val dark = CardPaletteDerivation.dark(accent)
        return CardPalette(
            background = JBColor(light.background, dark.background),
            border = JBColor(light.border, dark.border),
            accent = JBColor(light.accent, dark.accent),
            badgeBackground = JBColor(light.badgeBackground, dark.badgeBackground),
            text = JBColor(light.text, dark.text),
        )
    }

    /** Returns the built-in palette of [group]. */
    fun defaultPalette(group: CardPaletteGroup): CardPalette = when (group) {
        CardPaletteGroup.FUNCTION_AND_STEP -> CardPalette(
            background = JBColor(Color(236, 244, 255), Color(35, 48, 68)),
            border = JBColor(Color(175, 205, 245), Color(62, 92, 138)),
            accent = JBColor(Color(42, 108, 212), Color(102, 163, 255)),
            badgeBackground = JBColor(Color(214, 230, 252), Color(46, 67, 99)),
            text = JBColor(Color(24, 38, 60), Color(224, 235, 250)),
        )
        CardPaletteGroup.TYPE_AND_IMPL -> CardPalette(
            background = JBColor(Color(235, 246, 250), Color(32, 52, 62)),
            border = JBColor(Color(162, 210, 226), Color(54, 102, 122)),
            accent = JBColor(Color(24, 128, 160), Color(78, 186, 220)),
            badgeBackground = JBColor(Color(212, 236, 244), Color(42, 74, 88)),
            text = JBColor(Color(20, 48, 58), Color(216, 240, 248)),
        )
        CardPaletteGroup.FLOW_AND_VALIDATION -> CardPalette(
            background = JBColor(Color(255, 246, 230), Color(64, 50, 30)),
            border = JBColor(Color(240, 204, 140), Color(138, 102, 50)),
            accent = JBColor(Color(200, 122, 18), Color(245, 178, 72)),
            badgeBackground = JBColor(Color(252, 233, 198), Color(86, 66, 36)),
            text = JBColor(Color(60, 42, 16), Color(248, 235, 210)),
        )
        CardPaletteGroup.LOOP_IO_AND_RESOURCE -> CardPalette(
            background = JBColor(Color(234, 249, 240), Color(32, 60, 46)),
            border = JBColor(Color(162, 222, 186), Color(54, 118, 84)),
            accent = JBColor(Color(32, 142, 82), Color(86, 204, 138)),
            badgeBackground = JBColor(Color(208, 240, 220), Color(40, 82, 60)),
            text = JBColor(Color(20, 56, 36), Color(216, 245, 228)),
        )
        CardPaletteGroup.ERROR -> CardPalette(
            background = JBColor(Color(254, 238, 238), Color(68, 36, 40)),
            border = JBColor(Color(240, 175, 175), Color(142, 64, 72)),
            accent = JBColor(Color(204, 54, 54), Color(245, 108, 115)),
            badgeBackground = JBColor(Color(250, 214, 214), Color(92, 46, 52)),
            text = JBColor(Color(68, 20, 24), Color(250, 224, 226)),
        )
        CardPaletteGroup.CLOSURE_ASYNC_AND_TRANSFORM -> CardPalette(
            background = JBColor(Color(244, 238, 255), Color(52, 40, 72)),
            border = JBColor(Color(205, 180, 245), Color(102, 74, 148)),
            accent = JBColor(Color(124, 68, 212), Color(178, 132, 255)),
            badgeBackground = JBColor(Color(230, 216, 252), Color(70, 52, 100)),
            text = JBColor(Color(44, 24, 72), Color(235, 224, 252)),
        )
        CardPaletteGroup.REGION -> CardPalette(
            background = JBColor(Color(242, 244, 247), Color(46, 50, 58)),
            border = JBColor(Color(196, 202, 212), Color(84, 92, 106)),
            accent = JBColor(Color(92, 104, 122), Color(152, 164, 184)),
            badgeBackground = JBColor(Color(224, 228, 235), Color(62, 68, 78)),
            text = JBColor(Color(38, 44, 54), Color(224, 228, 236)),
        )
    }
}
