package com.semanticunderstanding.core.settings

import com.intellij.ui.ColorPanel
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.Panel
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.core.ui.CardPalette
import com.semanticunderstanding.core.ui.CardPaletteGroup
import com.semanticunderstanding.core.ui.CardPalettes
import java.awt.Color
import javax.swing.border.CompoundBorder

/**
 * "Card colors" section of the settings page: one accent color per [CardPaletteGroup] with a preview of the
 * colors derived from it.
 */
internal class CardAccentForm {

    private val overrides = mutableMapOf<CardPaletteGroup, String>()

    private val colorPanels = CardPaletteGroup.entries.associateWith { group ->
        ColorPanel().apply { addActionListener { choose(group, selectedColor) } }
    }
    private val previews = CardPaletteGroup.entries.associateWith { JBLabel("Summary").apply { isOpaque = true } }
    private val resetLinks = CardPaletteGroup.entries.associateWith { group ->
        ActionLink("Reset") { choose(group, null) }
    }
    private val resetAllLink = ActionLink("Reset All Colors") {
        CardPaletteGroup.entries.forEach { choose(it, null) }
    }

    /** Adds this section's rows to [panel]. */
    fun addTo(panel: Panel) = with(panel) {
        for (group in CardPaletteGroup.entries) {
            // A prebuilt label, since plain row labels turn the "&" in these names into a mnemonic.
            row(JBLabel("${group.displayName}:")) {
                cell(colorPanels.getValue(group))
                cell(previews.getValue(group))
                cell(resetLinks.getValue(group))
            }
        }
        row("") {
            cell(resetAllLink).comment(
                "Background, border, and text are derived from the accent color for light and dark themes.",
                MAX_LINE_LENGTH_WORD_WRAP,
            )
        }
    }

    /** Uses [color] as accent of [group], or its built-in palette if [color] is `null`. */
    fun choose(group: CardPaletteGroup, color: Color?) {
        if (color == null) overrides.remove(group) else overrides[group] = CardPalettes.toHex(color)
        render(group)
    }

    /** Whether the section differs from the stored settings. */
    fun isModified(): Boolean = overrides != storedOverrides()

    /** Stores the chosen colors. */
    fun apply() {
        SemanticUnderstandingSettings.getInstance().cardAccentOverrides = overrides.mapKeys { (group, _) -> group.name }
    }

    /** Shows the stored colors. */
    fun reset() {
        overrides.clear()
        overrides.putAll(storedOverrides())
        CardPaletteGroup.entries.forEach(::render)
    }

    private fun storedOverrides(): Map<CardPaletteGroup, String> {
        val stored = SemanticUnderstandingSettings.getInstance().cardAccentOverrides
        return buildMap {
            for (group in CardPaletteGroup.entries) {
                val hex = stored[group.name] ?: continue
                if (CardPalettes.parseHex(hex) != null) put(group, hex)
            }
        }
    }

    private fun render(group: CardPaletteGroup) {
        val hex = overrides[group]
        val palette = CardPalettes.paletteFor(group, if (hex == null) emptyMap() else mapOf(group.name to hex))
        colorPanels.getValue(group).selectedColor = hex?.let { Color(CardPalettes.parseHex(it) ?: 0) } ?: palette.accent
        resetLinks.getValue(group).isEnabled = hex != null
        resetAllLink.isEnabled = overrides.isNotEmpty()
        previews.getValue(group).showPalette(palette)
    }

    private fun JBLabel.showPalette(palette: CardPalette) {
        background = palette.background
        foreground = palette.text
        border = CompoundBorder(
            CompoundBorder(JBUI.Borders.customLine(palette.border), JBUI.Borders.customLineLeft(palette.accent)),
            JBUI.Borders.empty(2, 8),
        )
    }
}
