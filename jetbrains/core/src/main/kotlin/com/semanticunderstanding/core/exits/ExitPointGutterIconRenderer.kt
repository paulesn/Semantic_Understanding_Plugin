package com.semanticunderstanding.core.exits

import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.project.DumbAware
import javax.swing.Icon

/**
 * Gutter icon summarizing every exit point of one line.
 *
 * Equality ignores positions on purpose: the platform and [ExitPointController] compare renderers to decide
 * whether an icon has to be replaced, and text typed elsewhere must not make unchanged icons flicker.
 */
class ExitPointGutterIconRenderer(marker: ExitMarker) : GutterIconRenderer(), DumbAware {

    /** Kind determining the icon. */
    val kind: ExitPointKind = marker.primary.kind

    private val tooltip: String = ExitPointGrouping.tooltipHtml(marker.exits)

    override fun getIcon(): Icon = ExitPointIcons.forKind(kind)

    override fun getTooltipText(): String = tooltip

    override fun getAccessibleName(): String = "Exit point: ${kind.displayName}"

    /** Next to the code, so markers form one scannable column even on lines with other gutter icons. */
    override fun getAlignment(): Alignment = Alignment.RIGHT

    override fun equals(other: Any?): Boolean =
        other is ExitPointGutterIconRenderer && other.kind == kind && other.tooltip == tooltip

    override fun hashCode(): Int = 31 * kind.hashCode() + tooltip.hashCode()
}
