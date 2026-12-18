package com.semanticunderstanding.rustrover.ui

import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.CustomFoldRegionRenderer
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import com.semanticunderstanding.rustrover.blocks.SemanticBlock
import com.semanticunderstanding.rustrover.blocks.SemanticBlockKind
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D

/**
 * Renders a collapsed [SemanticBlock] as a color-coded rounded summary card inside the editor.
 *
 * @property block The parsed semantic block represented by this fold region.
 */
class SemanticCardFoldRenderer(val block: SemanticBlock) : CustomFoldRegionRenderer {

    private data class Palette(
        val background: Color,
        val border: Color,
        val accent: Color,
        val badgeBackground: Color,
        val text: Color,
    )

    override fun calcWidthInPixels(region: CustomFoldRegion): Int {
        val editor = region.editor
        val boldFont = editor.colorsScheme.getFont(EditorFontType.BOLD)
        val metrics = editor.contentComponent.getFontMetrics(boldFont)
        val summaryWidth = metrics.stringWidth(block.summary)
        val badgeWidth = metrics.stringWidth(block.kind.label) + metrics.stringWidth("${block.lineCount} lines") + 80
        val desired = summaryWidth + badgeWidth
        val visibleWidth = (editor.scrollingModel.visibleArea.width - 48).coerceAtLeast(360)
        return maxOf(desired, visibleWidth).coerceAtMost(960)
    }

    override fun calcHeightInPixels(region: CustomFoldRegion): Int {
        return region.editor.lineHeight + 8
    }

    override fun paint(
        region: CustomFoldRegion,
        g: Graphics2D,
        targetRegion: Rectangle2D,
        textAttributes: TextAttributes,
    ) {
        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)

            val palette = paletteFor(block.kind)
            val x = targetRegion.x + 2.0
            val y = targetRegion.y + 2.0
            val w = (targetRegion.width - 4.0).coerceAtLeast(40.0)
            val h = (targetRegion.height - 4.0).coerceAtLeast(16.0)

            // Card background & border
            val cardShape = RoundRectangle2D.Double(x, y, w, h, 8.0, 8.0)
            g2.color = palette.background
            g2.fill(cardShape)
            g2.color = palette.border
            g2.draw(cardShape)

            // Left accent strip
            val accentShape = RoundRectangle2D.Double(x, y, 5.0, h, 4.0, 4.0)
            g2.color = palette.accent
            g2.fill(accentShape)

            val editor = region.editor
            val baseFont = editor.colorsScheme.getFont(EditorFontType.BOLD)
            val pillFont = baseFont.deriveFont(Font.BOLD, (baseFont.size2D - 2f).coerceAtLeast(10f))
            val summaryFont = baseFont

            // Kind pill
            g2.font = pillFont
            val pillMetrics = g2.fontMetrics
            val kindText = block.kind.label
            val pillW = pillMetrics.stringWidth(kindText) + 12
            val pillH = (h - 6.0).coerceAtLeast(12.0)
            val pillX = x + 12.0
            val pillY = y + (h - pillH) / 2.0
            g2.color = palette.badgeBackground
            g2.fill(RoundRectangle2D.Double(pillX, pillY, pillW.toDouble(), pillH, 6.0, 6.0))
            g2.color = palette.accent
            g2.drawString(
                kindText,
                (pillX + 6.0).toFloat(),
                (pillY + (pillH + pillMetrics.ascent - pillMetrics.descent) / 2.0).toFloat(),
            )

            // Right-aligned line count
            val countText = "${block.lineCount} lines"
            val countW = pillMetrics.stringWidth(countText)
            val countX = x + w - countW - 12.0
            g2.color = JBColor(Color(100, 110, 125), Color(150, 160, 175))
            g2.drawString(
                countText,
                countX.toFloat(),
                (y + (h + pillMetrics.ascent - pillMetrics.descent) / 2.0).toFloat(),
            )

            // Summary text
            g2.font = summaryFont
            val summaryMetrics = g2.fontMetrics
            val textX = pillX + pillW + 10.0
            val maxTextW = (countX - textX - 12.0).coerceAtLeast(20.0)
            val summary = clipText(block.summary, summaryMetrics, maxTextW.toInt())
            g2.color = palette.text
            g2.drawString(
                summary,
                textX.toFloat(),
                (y + (h + summaryMetrics.ascent - summaryMetrics.descent) / 2.0).toFloat(),
            )
        } finally {
            g2.dispose()
        }
    }

    private fun clipText(text: String, metrics: java.awt.FontMetrics, maxWidth: Int): String {
        if (metrics.stringWidth(text) <= maxWidth) return text
        val ellipsis = "..."
        val ellipsisWidth = metrics.stringWidth(ellipsis)
        var end = text.length
        while (end > 0 && metrics.stringWidth(text.substring(0, end)) + ellipsisWidth > maxWidth) {
            end--
        }
        return if (end <= 0) ellipsis else text.substring(0, end) + ellipsis
    }

    private fun paletteFor(kind: SemanticBlockKind): Palette = when (kind) {
        SemanticBlockKind.STEP -> Palette(
            background = JBColor(Color(236, 244, 255), Color(35, 48, 68)),
            border = JBColor(Color(175, 205, 245), Color(62, 92, 138)),
            accent = JBColor(Color(42, 108, 212), Color(102, 163, 255)),
            badgeBackground = JBColor(Color(214, 230, 252), Color(46, 67, 99)),
            text = JBColor(Color(24, 38, 60), Color(224, 235, 250)),
        )
        SemanticBlockKind.VALIDATION -> Palette(
            background = JBColor(Color(255, 246, 230), Color(64, 50, 30)),
            border = JBColor(Color(240, 204, 140), Color(138, 102, 50)),
            accent = JBColor(Color(200, 122, 18), Color(245, 178, 72)),
            badgeBackground = JBColor(Color(252, 233, 198), Color(86, 66, 36)),
            text = JBColor(Color(60, 42, 16), Color(248, 235, 210)),
        )
        SemanticBlockKind.IO -> Palette(
            background = JBColor(Color(234, 249, 240), Color(32, 60, 46)),
            border = JBColor(Color(162, 222, 186), Color(54, 118, 84)),
            accent = JBColor(Color(32, 142, 82), Color(86, 204, 138)),
            badgeBackground = JBColor(Color(208, 240, 220), Color(40, 82, 60)),
            text = JBColor(Color(20, 56, 36), Color(216, 245, 228)),
        )
        SemanticBlockKind.ERROR -> Palette(
            background = JBColor(Color(254, 238, 238), Color(68, 36, 40)),
            border = JBColor(Color(240, 175, 175), Color(142, 64, 72)),
            accent = JBColor(Color(204, 54, 54), Color(245, 108, 115)),
            badgeBackground = JBColor(Color(250, 214, 214), Color(92, 46, 52)),
            text = JBColor(Color(68, 20, 24), Color(250, 224, 226)),
        )
        SemanticBlockKind.TRANSFORM -> Palette(
            background = JBColor(Color(244, 238, 255), Color(52, 40, 72)),
            border = JBColor(Color(205, 180, 245), Color(102, 74, 148)),
            accent = JBColor(Color(124, 68, 212), Color(178, 132, 255)),
            badgeBackground = JBColor(Color(230, 216, 252), Color(70, 52, 100)),
            text = JBColor(Color(44, 24, 72), Color(235, 224, 252)),
        )
        SemanticBlockKind.REGION -> Palette(
            background = JBColor(Color(242, 244, 247), Color(46, 50, 58)),
            border = JBColor(Color(196, 202, 212), Color(84, 92, 106)),
            accent = JBColor(Color(92, 104, 122), Color(152, 164, 184)),
            badgeBackground = JBColor(Color(224, 228, 235), Color(62, 68, 78)),
            text = JBColor(Color(38, 44, 54), Color(224, 228, 236)),
        )
    }
}
