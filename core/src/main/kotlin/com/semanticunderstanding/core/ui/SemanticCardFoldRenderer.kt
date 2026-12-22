package com.semanticunderstanding.core.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.CustomFoldRegionRenderer
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/**
 * Renders a collapsed [SemanticBlock] as a color-coded rounded summary card inside the editor.
 *
 * Unannotated blocks also render interactive edit and AI generate icon buttons.
 * Because IntelliJ [CustomFoldRegion]s are non-expandable (`shouldNeverExpand = true`),
 * expanding is performed by removing the region via [onExpand].
 *
 * @property block The parsed semantic block represented by this fold region.
 * @property onExpand Callback invoked when the user clicks the gutter expand icon.
 */
class SemanticCardFoldRenderer(
    val block: SemanticBlock,
    private val onExpand: (CustomFoldRegion) -> Unit = {},
) : CustomFoldRegionRenderer {

    @Volatile
    var isGenerating: Boolean = false

    @Volatile
    var isDragging: Boolean = false

    @Volatile
    var freshnessOverride: com.semanticunderstanding.core.freshness.FreshnessStatus? = null

    /** Effective freshness status displayed on the left status dot. */
    val effectiveFreshness: com.semanticunderstanding.core.freshness.FreshnessStatus
        get() = freshnessOverride ?: block.freshness

    @Volatile
    private var relativeAddButtonBounds: Rectangle2D? = null

    @Volatile
    private var relativeGenerateButtonBounds: Rectangle2D? = null

    @Volatile
    private var relativeFreshnessDotBounds: Rectangle2D? = null

    @Volatile
    private var relativeDragHandleBounds: Rectangle2D? = null

    private data class BadgeIconHitTarget(
        val bounds: Rectangle2D,
        val annotations: List<String>,
    )

    @Volatile
    private var relativeBadgeIconTargets: List<BadgeIconHitTarget> = emptyList()

    @Volatile
    private var renderedIndentPx: Double = 0.0

    private data class Palette(
        val background: Color,
        val border: Color,
        val accent: Color,
        val badgeBackground: Color,
        val text: Color,
    )

    /**
     * Returns `true` if [point] (in editor content coordinates) hits [region]'s rendered card
     * (excluding empty leading indentation space to the left of indented cards).
     */
    fun isCardHit(region: CustomFoldRegion, point: Point): Boolean {
        val loc = region.location ?: return false
        val relX = point.x - loc.x
        val relY = point.y - loc.y
        return relX in renderedIndentPx.toInt()..region.widthInPixels && relY in 0..region.heightInPixels
    }

    /**
     * Returns `true` if [point] (in editor content coordinates) hits the pencil ("Add yourself") icon.
     */
    fun isAddYourselfHit(region: CustomFoldRegion, point: Point): Boolean {
        val bounds = relativeAddButtonBounds ?: return false
        val loc = region.location ?: return false
        val relX = (point.x - loc.x).toDouble()
        val relY = (point.y - loc.y).toDouble()
        return bounds.contains(relX, relY)
    }

    /**
     * Returns `true` if [point] (in editor content coordinates) hits the AI generate icon.
     */
    fun isGenerateHit(region: CustomFoldRegion, point: Point): Boolean {
        val bounds = relativeGenerateButtonBounds ?: return false
        val loc = region.location ?: return false
        val relX = (point.x - loc.x).toDouble()
        val relY = (point.y - loc.y).toDouble()
        return bounds.contains(relX, relY)
    }

    /**
     * Returns `true` if [point] (in editor content coordinates) hits the left-side freshness status dot.
     */
    fun isFreshnessDotHit(region: CustomFoldRegion, point: Point): Boolean {
        val bounds = relativeFreshnessDotBounds ?: return false
        val loc = region.location ?: return false
        val relX = (point.x - loc.x).toDouble()
        val relY = (point.y - loc.y).toDouble()
        return bounds.contains(relX, relY)
    }

    /**
     * Returns `true` if [point] (in editor content coordinates) hits the left-side drag grip handle (`⋮⋮`).
     */
    fun isDragHandleHit(region: CustomFoldRegion, point: Point): Boolean {
        val bounds = relativeDragHandleBounds ?: return false
        val loc = region.location ?: return false
        val relX = (point.x - loc.x).toDouble()
        val relY = (point.y - loc.y).toDouble()
        return bounds.contains(relX, relY)
    }

    /**
     * Full annotations and editor-content-space top-center anchor point for a hovered badge icon chip.
     */
    data class HoveredBadgeInfo(
        val annotations: List<String>,
        val anchorPoint: Point,
    )

    /**
     * Returns the full source annotations and exact top-center anchor point for the annotation
     * icon chip under [point] (in editor content coordinates), or `null` if not over any chip.
     */
    fun findHoveredBadgeInfo(region: CustomFoldRegion, point: Point): HoveredBadgeInfo? {
        val targets = relativeBadgeIconTargets
        if (targets.isEmpty()) return null
        val loc = region.location ?: return null
        val relX = (point.x - loc.x).toDouble()
        val relY = (point.y - loc.y).toDouble()
        val hit = targets.firstOrNull { it.bounds.contains(relX, relY) } ?: return null
        val anchor = Point(
            loc.x + hit.bounds.centerX.toInt(),
            loc.y + (hit.bounds.y + 2.0).toInt(),
        )
        return HoveredBadgeInfo(annotations = hit.annotations, anchorPoint = anchor)
    }

    /**
     * Returns the full source annotations associated with the annotation icon chip under [point]
     * (in editor content coordinates), or `null` if [point] is not over any icon chip.
     */
    fun findHoveredBadgeAnnotations(region: CustomFoldRegion, point: Point): List<String>? =
        findHoveredBadgeInfo(region, point)?.annotations

    override fun calcGutterIconRenderer(region: CustomFoldRegion): GutterIconRenderer {
        return object : GutterIconRenderer() {
            override fun getIcon(): Icon = AllIcons.General.ChevronRight

            override fun getTooltipText(): String = "Expand '${block.summary}'"

            override fun isNavigateAction(): Boolean = true

            override fun getClickAction(): AnAction = object : AnAction("Expand Semantic Block") {
                override fun actionPerformed(e: AnActionEvent) {
                    onExpand(region)
                }
            }

            override fun equals(other: Any?): Boolean = other === this

            override fun hashCode(): Int = System.identityHashCode(this)
        }
    }

    override fun calcWidthInPixels(region: CustomFoldRegion): Int {
        val visibleWidth = editorVisibleCardWidth(region)
        if (visibleWidth > 0) return visibleWidth
        val editor = region.editor
        val boldFont = editor.colorsScheme.getFont(EditorFontType.BOLD)
        val metrics = editor.contentComponent.getFontMetrics(boldFont)
        val primaryWidth = maxOf(
            metrics.stringWidth(block.summary),
            block.header?.let { metrics.stringWidth(it) } ?: 0,
        )
        val actionWidth = if (!block.hasExplicitDescription) 68 else 0
        val badgeWidth = metrics.stringWidth(block.kind.label) +
            metrics.stringWidth("${block.lineCount} lines") +
            actionWidth +
            88
        return (primaryWidth + badgeWidth).coerceIn(360, 1020)
    }

    private fun editorVisibleCardWidth(region: CustomFoldRegion): Int {
        val viewportWidth = region.editor.scrollingModel.visibleArea.width
        if (viewportWidth <= 0) return 0
        return (viewportWidth - 48).coerceIn(320, 1020)
    }

    override fun calcHeightInPixels(region: CustomFoldRegion): Int {
        val editor = region.editor
        val lineHeight = editor.lineHeight
        val maxCommentLines = configuredMaxCommentLines()
        val commentLines = computeDisplayCommentLines(
            editor = editor,
            totalCardWidth = calcWidthInPixels(region).toDouble(),
            maxCommentLines = maxCommentLines,
        )
        val commentRows = commentLines.size.coerceIn(1, maxCommentLines)
        return if (block.isTwoLineCard) {
            (lineHeight * (1 + commentRows)) + 12
        } else {
            (lineHeight * commentRows) + 8
        }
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
            if (isDragging) {
                g2.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.55f)
            }

            val editor = region.editor
            val baseFont = editor.colorsScheme.getFont(EditorFontType.BOLD)
            val plainFont = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            val italicFont = editor.colorsScheme.getFont(EditorFontType.ITALIC)
            val pillFont = baseFont.deriveFont(Font.BOLD, (baseFont.size2D - 2f).coerceAtLeast(10f))

            val indentPx = computeBlockIndentPx(editor, plainFont, targetRegion.width)
            renderedIndentPx = indentPx

            val palette = paletteFor(block.kind)
            val x = targetRegion.x + indentPx + 2.0
            val y = targetRegion.y + 2.0
            val w = (targetRegion.width - indentPx - 4.0).coerceAtLeast(40.0)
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

            val twoLine = block.isTwoLineCard
            val maxCommentLines = configuredMaxCommentLines()
            val singleRowH = (editor.lineHeight + 4.0).coerceAtMost(h)
            val row1Y = y
            val row1H = if (twoLine || h > singleRowH + 2.0) singleRowH else h

            // Compact 6-dot drag grip handle (⋮⋮) on the far left of Row 1
            var leftCursorX = x + 10.0
            val gripW = 8.0
            val gripH = 11.0
            val gripX = leftCursorX
            val gripY = row1Y + (row1H - gripH) / 2.0
            g2.color = JBColor(Color(135, 145, 160, 175), Color(130, 140, 158, 175))
            val dotSize = 2.0
            for (col in 0..1) {
                for (row in 0..2) {
                    val dx = gripX + col * 4.0
                    val dy = gripY + row * 4.0
                    g2.fill(java.awt.geom.Ellipse2D.Double(dx, dy, dotSize, dotSize))
                }
            }
            relativeDragHandleBounds = Rectangle2D.Double(
                gripX - targetRegion.x - 4.0,
                row1Y - targetRegion.y,
                gripW + 8.0,
                row1H,
            )
            leftCursorX += gripW + 6.0

            // Optional left-side freshness status dot (amber = stale, green = fresh/verified)
            val freshness = effectiveFreshness
            if (block.hasExplicitDescription && freshness != com.semanticunderstanding.core.freshness.FreshnessStatus.UNKNOWN) {
                val dotDiameter = 8.0
                val dotX = leftCursorX
                val dotY = row1Y + (row1H - dotDiameter) / 2.0
                val dotShape = java.awt.geom.Ellipse2D.Double(dotX, dotY, dotDiameter, dotDiameter)
                val dotFill = when (freshness) {
                    com.semanticunderstanding.core.freshness.FreshnessStatus.STALE ->
                        JBColor(Color(224, 139, 18), Color(245, 166, 35))
                    else ->
                        JBColor(Color(46, 160, 67), Color(76, 195, 102))
                }
                val dotBorder = when (freshness) {
                    com.semanticunderstanding.core.freshness.FreshnessStatus.STALE ->
                        JBColor(Color(170, 98, 8), Color(255, 200, 96))
                    else ->
                        JBColor(Color(30, 120, 48), Color(120, 224, 140))
                }
                g2.color = dotFill
                g2.fill(dotShape)
                g2.color = dotBorder
                g2.draw(dotShape)

                relativeFreshnessDotBounds = Rectangle2D.Double(
                    dotX - targetRegion.x - 4.0,
                    dotY - targetRegion.y - 4.0,
                    dotDiameter + 8.0,
                    dotDiameter + 8.0,
                )
                leftCursorX += dotDiameter + 8.0
            } else {
                relativeFreshnessDotBounds = null
            }

            // Kind pill (Row 1 left)
            g2.font = pillFont
            val pillMetrics = g2.fontMetrics
            val kindText = block.kind.label
            val pillW = pillMetrics.stringWidth(kindText) + 12
            val pillH = (row1H - 6.0).coerceAtLeast(12.0)
            val pillX = leftCursorX
            val pillY = row1Y + (row1H - pillH) / 2.0
            g2.color = palette.badgeBackground
            g2.fill(RoundRectangle2D.Double(pillX, pillY, pillW.toDouble(), pillH, 6.0, 6.0))
            g2.color = palette.accent
            g2.drawString(
                kindText,
                (pillX + 6.0).toFloat(),
                (pillY + (pillH + pillMetrics.ascent - pillMetrics.descent) / 2.0).toFloat(),
            )

            // Right-aligned line count (Row 1 right)
            val countText = "${block.lineCount} lines"
            val countW = pillMetrics.stringWidth(countText)
            val countX = x + w - countW - 12.0
            g2.color = JBColor(Color(100, 110, 125), Color(150, 160, 175))
            g2.drawString(
                countText,
                countX.toFloat(),
                (row1Y + (row1H + pillMetrics.ascent - pillMetrics.descent) / 2.0).toFloat(),
            )

            val textX = pillX + pillW + 10.0
            if (twoLine) {
                // Row 1: Annotation/attribute icons or text badges right-aligned before line count
                val badgeLeftBoundary = paintAnnotationBadges(
                    g2 = g2,
                    editor = editor,
                    targetRegion = targetRegion,
                    badges = block.badges,
                    rawAnnotations = block.rawAnnotations,
                    rightEdge = countX - 10.0,
                    minLeftX = textX + 160.0,
                    badgeY = pillY,
                    badgeH = pillH,
                    pillFont = pillFont,
                )

                // Row 1: Declaration header with highlighted function/struct/class symbol name
                val maxHeaderW = (badgeLeftBoundary - textX).coerceAtLeast(20.0).toInt()
                paintHighlightedHeader(
                    g2 = g2,
                    header = block.header.orEmpty(),
                    symbolName = block.symbolName,
                    x = textX,
                    rowY = row1Y,
                    rowH = row1H,
                    maxWidth = maxHeaderW,
                    plainFont = plainFont,
                    boldFont = baseFont,
                    palette = palette,
                )

                // Subtle separator between Row 1 (header) and Row 2 (description)
                val dividerY = (y + row1H).toInt()
                g2.color = JBColor(
                    Color(palette.border.red, palette.border.green, palette.border.blue, 90),
                    Color(palette.border.red, palette.border.green, palette.border.blue, 90),
                )
                g2.drawLine((x + 12.0).toInt(), dividerY, (x + w - 12.0).toInt(), dividerY)

                // Row 2+: Semantic summary/description + Edit button (and AI Generate button when unannotated)
                val row2Y = y + row1H
                val row2H = h - row1H
                val summaryX = x + 14.0
                val row2BtnH = (singleRowH - 6.0).coerceAtLeast(12.0)
                val row2BtnY = row2Y + (singleRowH - row2BtnH) / 2.0
                val row2RightBoundary = paintActionButtons(
                    g2 = g2,
                    editor = editor,
                    targetRegion = targetRegion,
                    rightEdge = x + w - 12.0,
                    btnY = row2BtnY,
                    btnH = row2BtnH,
                    pillFont = pillFont,
                    palette = palette,
                    showGenerate = !block.hasExplicitDescription,
                )

                val maxSummaryW = (row2RightBoundary - summaryX).coerceAtLeast(20.0).toInt()
                if (block.hasExplicitDescription) {
                    g2.font = plainFont
                    val summaryMetrics = g2.fontMetrics
                    val wrappedLines = wrapCommentLines(
                        summary = block.summary,
                        description = block.description,
                        hasExplicitDescription = true,
                        maxLines = maxCommentLines,
                        maxWidthPx = maxSummaryW,
                        measureWidth = { summaryMetrics.stringWidth(it) },
                    )
                    g2.color = palette.text
                    if (wrappedLines.size <= 1) {
                        val lineText = wrappedLines.firstOrNull().orEmpty()
                        g2.drawString(
                            lineText,
                            summaryX.toFloat(),
                            (row2Y + (row2H + summaryMetrics.ascent - summaryMetrics.descent) / 2.0).toFloat(),
                        )
                    } else {
                        val lineStep = editor.lineHeight.toDouble()
                        val topPad = ((row2H - wrappedLines.size * lineStep) / 2.0).coerceAtLeast(2.0)
                        wrappedLines.forEachIndexed { idx, lineText ->
                            val lineTop = row2Y + topPad + idx * lineStep
                            val baseline = lineTop + (lineStep + summaryMetrics.ascent - summaryMetrics.descent) / 2.0
                            g2.drawString(lineText, summaryX.toFloat(), baseline.toFloat())
                        }
                    }
                } else {
                    g2.font = italicFont
                    val placeholderMetrics = g2.fontMetrics
                    val placeholder = clipText("No description", placeholderMetrics, maxSummaryW)
                    g2.color = JBColor(Color(110, 120, 135), Color(145, 155, 170))
                    g2.drawString(
                        placeholder,
                        summaryX.toFloat(),
                        (row2Y + (row2H + placeholderMetrics.ascent - placeholderMetrics.descent) / 2.0).toFloat(),
                    )
                }
            } else {
                // Non-header card: Edit button (+ AI Generate when unannotated) + optional badges + 1..N comment lines
                val buttonsLeftBoundary = paintActionButtons(
                    g2 = g2,
                    editor = editor,
                    targetRegion = targetRegion,
                    rightEdge = countX - 10.0,
                    btnY = pillY,
                    btnH = pillH,
                    pillFont = pillFont,
                    palette = palette,
                    showGenerate = !block.hasExplicitDescription,
                )
                val rightBoundary = paintAnnotationBadges(
                    g2 = g2,
                    editor = editor,
                    targetRegion = targetRegion,
                    badges = block.badges,
                    rawAnnotations = block.rawAnnotations,
                    rightEdge = buttonsLeftBoundary,
                    minLeftX = textX + 160.0,
                    badgeY = pillY,
                    badgeH = pillH,
                    pillFont = pillFont,
                )

                g2.font = baseFont
                val summaryMetrics = g2.fontMetrics
                val maxTextW = (rightBoundary - textX).coerceAtLeast(20.0).toInt()
                val wrappedLines = wrapCommentLines(
                    summary = block.summary,
                    description = block.description,
                    hasExplicitDescription = block.hasExplicitDescription,
                    maxLines = maxCommentLines,
                    maxWidthPx = maxTextW,
                    measureWidth = { summaryMetrics.stringWidth(it) },
                )
                g2.color = palette.text
                if (wrappedLines.size <= 1) {
                    val lineText = wrappedLines.firstOrNull().orEmpty()
                    g2.drawString(
                        lineText,
                        textX.toFloat(),
                        (row1Y + (row1H + summaryMetrics.ascent - summaryMetrics.descent) / 2.0).toFloat(),
                    )
                } else {
                    // Line 1 (bold summary) aligned with Row 1 controls
                    g2.drawString(
                        wrappedLines[0],
                        textX.toFloat(),
                        (row1Y + (row1H + summaryMetrics.ascent - summaryMetrics.descent) / 2.0).toFloat(),
                    )
                    // Continuation lines (plain font) stacked directly below Row 1
                    g2.font = plainFont
                    val contMetrics = g2.fontMetrics
                    val lineStep = editor.lineHeight.toDouble()
                    for (idx in 1 until wrappedLines.size) {
                        val lineTop = row1Y + row1H + (idx - 1) * lineStep
                        val baseline = lineTop + (lineStep + contMetrics.ascent - contMetrics.descent) / 2.0
                        g2.drawString(wrappedLines[idx], textX.toFloat(), baseline.toFloat())
                    }
                }
            }
        } finally {
            g2.dispose()
        }
    }

    /**
     * Paints annotation/attribute indicators right-aligned ending at [rightEdge] according to
     * [com.semanticunderstanding.core.settings.AnnotationDisplayMode] (custom SVG icons by default,
     * text pills, or hidden), stopping if available width drops below [minLeftX].
     * Returns the remaining X boundary to the left of the painted indicators.
     */
    private fun paintAnnotationBadges(
        g2: Graphics2D,
        editor: com.intellij.openapi.editor.Editor,
        targetRegion: Rectangle2D,
        badges: List<String>,
        rawAnnotations: List<String>,
        rightEdge: Double,
        minLeftX: Double,
        badgeY: Double,
        badgeH: Double,
        pillFont: Font,
    ): Double {
        if (badges.isEmpty() || rightEdge <= minLeftX) {
            relativeBadgeIconTargets = emptyList()
            return rightEdge
        }

        val mode = runCatching {
            com.semanticunderstanding.core.settings.SemanticUnderstandingSettings.getInstance().annotationDisplayMode
        }.getOrDefault(com.semanticunderstanding.core.settings.AnnotationDisplayMode.ICONS)

        return when (mode) {
            com.semanticunderstanding.core.settings.AnnotationDisplayMode.HIDDEN -> {
                relativeBadgeIconTargets = emptyList()
                rightEdge
            }
            com.semanticunderstanding.core.settings.AnnotationDisplayMode.ICONS ->
                paintAnnotationIconChips(
                    g2,
                    editor,
                    targetRegion,
                    badges,
                    rawAnnotations,
                    rightEdge,
                    minLeftX,
                    badgeY,
                    badgeH,
                    pillFont,
                )
            com.semanticunderstanding.core.settings.AnnotationDisplayMode.TEXT_BADGES -> {
                relativeBadgeIconTargets = emptyList()
                paintAnnotationTextPills(g2, badges, rightEdge, minLeftX, badgeY, badgeH, pillFont)
            }
        }
    }

    private fun paintAnnotationIconChips(
        g2: Graphics2D,
        editor: com.intellij.openapi.editor.Editor,
        targetRegion: Rectangle2D,
        badges: List<String>,
        rawAnnotations: List<String>,
        rightEdge: Double,
        minLeftX: Double,
        badgeY: Double,
        badgeH: Double,
        pillFont: Font,
    ): Double {
        val grouped = LinkedHashMap<com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeCategory, MutableList<String>>()
        badges.forEachIndexed { idx, compact ->
            val category = com.semanticunderstanding.core.lang.AnnotationBadgeHelper.classifyCategory(compact)
            val fullText = rawAnnotations.getOrElse(idx) { compact }
            grouped.getOrPut(category) { mutableListOf() }.add(fullText)
        }
        val categories = grouped.keys.toList()
        if (categories.isEmpty()) {
            relativeBadgeIconTargets = emptyList()
            return rightEdge
        }

        val maxVisible = 5
        val visible = categories.take(maxVisible)
        val overflowCategories = categories.drop(maxVisible)
        val overflowCount = overflowCategories.size
        val hitTargets = mutableListOf<BadgeIconHitTarget>()

        g2.font = pillFont
        val metrics = g2.fontMetrics
        var cursorRight = rightEdge
        val gap = 4.0

        if (overflowCount > 0) {
            val label = "+$overflowCount"
            val pillW = metrics.stringWidth(label) + 8.0
            val pillX = cursorRight - pillW
            if (pillX >= minLeftX) {
                val (bg, border, fg) = badgeColors(com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.DEFAULT)
                val shape = RoundRectangle2D.Double(pillX, badgeY, pillW, badgeH, 6.0, 6.0)
                g2.color = bg
                g2.fill(shape)
                g2.color = border
                g2.draw(shape)
                g2.color = fg
                g2.drawString(
                    label,
                    (pillX + 4.0).toFloat(),
                    (badgeY + (badgeH + metrics.ascent - metrics.descent) / 2.0).toFloat(),
                )
                val overflowAnnotations = overflowCategories.flatMap { grouped[it].orEmpty() }
                hitTargets.add(
                    BadgeIconHitTarget(
                        bounds = Rectangle2D.Double(
                            pillX - targetRegion.x - 2.0,
                            badgeY - targetRegion.y - 2.0,
                            pillW + 4.0,
                            badgeH + 4.0,
                        ),
                        annotations = overflowAnnotations,
                    )
                )
                cursorRight = pillX - gap
            }
        }

        val chipBg = JBColor(Color(240, 243, 248, 220), Color(46, 52, 64, 220))
        val chipBorder = JBColor(Color(196, 204, 218), Color(78, 88, 106))

        for (category in visible.asReversed()) {
            val icon = AnnotationBadgeIcons.forCategory(category)
            val chipW = maxOf(badgeH + 2.0, icon.iconWidth + 6.0)
            val chipX = cursorRight - chipW
            if (chipX < minLeftX) break

            val shape = RoundRectangle2D.Double(chipX, badgeY, chipW, badgeH, 6.0, 6.0)
            g2.color = chipBg
            g2.fill(shape)
            g2.color = chipBorder
            g2.draw(shape)

            val iconX = (chipX + (chipW - icon.iconWidth) / 2.0).toInt()
            val iconY = (badgeY + (badgeH - icon.iconHeight) / 2.0).toInt()
            icon.paintIcon(editor.contentComponent, g2, iconX, iconY)
            hitTargets.add(
                BadgeIconHitTarget(
                    bounds = Rectangle2D.Double(
                        chipX - targetRegion.x - 2.0,
                        badgeY - targetRegion.y - 2.0,
                        chipW + 4.0,
                        badgeH + 4.0,
                    ),
                    annotations = grouped[category].orEmpty(),
                )
            )
            cursorRight = chipX - gap
        }

        relativeBadgeIconTargets = hitTargets
        return if (cursorRight < rightEdge) cursorRight - 4.0 else rightEdge
    }

    private fun paintAnnotationTextPills(
        g2: Graphics2D,
        badges: List<String>,
        rightEdge: Double,
        minLeftX: Double,
        badgeY: Double,
        badgeH: Double,
        pillFont: Font,
    ): Double {
        g2.font = pillFont
        val metrics = g2.fontMetrics
        val maxVisible = 3
        val visible = badges.take(maxVisible)
        val overflowCount = (badges.size - visible.size).coerceAtLeast(0)
        val displayItems = buildList {
            visible.forEach { add(it to com.semanticunderstanding.core.lang.AnnotationBadgeHelper.classifyTone(it)) }
            if (overflowCount > 0) {
                add("+$overflowCount" to com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.DEFAULT)
            }
        }

        var cursorRight = rightEdge
        val gap = 5.0
        for ((label, tone) in displayItems.asReversed()) {
            val pillW = metrics.stringWidth(label) + 10.0
            val pillX = cursorRight - pillW
            if (pillX < minLeftX) break

            val (bg, border, fg) = badgeColors(tone)
            val shape = RoundRectangle2D.Double(pillX, badgeY, pillW, badgeH, 6.0, 6.0)
            g2.color = bg
            g2.fill(shape)
            g2.color = border
            g2.draw(shape)
            g2.color = fg
            g2.drawString(
                label,
                (pillX + 5.0).toFloat(),
                (badgeY + (badgeH + metrics.ascent - metrics.descent) / 2.0).toFloat(),
            )
            cursorRight = pillX - gap
        }

        return if (cursorRight < rightEdge) cursorRight - 4.0 else rightEdge
    }

    private fun badgeColors(
        tone: com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone,
    ): Triple<Color, Color, Color> = when (tone) {
        com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.TEST -> Triple(
            JBColor(Color(223, 245, 229), Color(35, 62, 44)),
            JBColor(Color(112, 189, 134), Color(74, 138, 92)),
            JBColor(Color(28, 110, 52), Color(138, 224, 158)),
        )
        com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.DEPRECATED -> Triple(
            JBColor(Color(252, 232, 232), Color(68, 36, 38)),
            JBColor(Color(214, 120, 120), Color(156, 78, 82)),
            JBColor(Color(168, 42, 42), Color(242, 150, 150)),
        )
        com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.ASYNC -> Triple(
            JBColor(Color(238, 230, 252), Color(52, 40, 74)),
            JBColor(Color(154, 126, 212), Color(118, 92, 168)),
            JBColor(Color(92, 54, 168), Color(196, 174, 245)),
        )
        com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.TRANSACTION -> Triple(
            JBColor(Color(254, 242, 220), Color(68, 52, 28)),
            JBColor(Color(214, 162, 82), Color(158, 118, 56)),
            JBColor(Color(152, 92, 16), Color(245, 198, 118)),
        )
        com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone.DEFAULT -> Triple(
            JBColor(Color(234, 238, 245), Color(52, 58, 70)),
            JBColor(Color(178, 188, 204), Color(86, 96, 114)),
            JBColor(Color(68, 78, 96), Color(188, 198, 214)),
        )
    }

    /**
     * Paints the compact pencil (Edit / "Add yourself") button and, when [showGenerate] is true,
     * the AI generate icon button right-aligned ending at [rightEdge]. Records their hit bounds
     * relative to [targetRegion] and returns the remaining X boundary to the left of the buttons.
     */
    private fun paintActionButtons(
        g2: Graphics2D,
        editor: com.intellij.openapi.editor.Editor,
        targetRegion: Rectangle2D,
        rightEdge: Double,
        btnY: Double,
        btnH: Double,
        pillFont: Font,
        palette: Palette,
        showGenerate: Boolean,
    ): Double {
        g2.font = pillFont
        val pillMetrics = g2.fontMetrics

        val editIcon = AllIcons.Actions.Edit
        val editBtnW = maxOf(btnH + 6.0, editIcon.iconWidth + 8.0)
        val editBtnX = rightEdge - editBtnW
        val editBtnBounds = RoundRectangle2D.Double(editBtnX, btnY, editBtnW, btnH, 6.0, 6.0)
        g2.color = JBColor(Color(255, 255, 255, 210), Color(56, 66, 82))
        g2.fill(editBtnBounds)
        g2.color = palette.border
        g2.draw(editBtnBounds)

        val editIconX = (editBtnX + (editBtnW - editIcon.iconWidth) / 2.0).toInt()
        val editIconY = (btnY + (btnH - editIcon.iconHeight) / 2.0).toInt()
        editIcon.paintIcon(editor.contentComponent, g2, editIconX, editIconY)

        relativeAddButtonBounds = Rectangle2D.Double(
            editBtnX - targetRegion.x - 2.0,
            btnY - targetRegion.y - 2.0,
            editBtnW + 4.0,
            btnH + 4.0,
        )

        if (!showGenerate) {
            relativeGenerateButtonBounds = null
            return editBtnX - 10.0
        }

        val genIcon = AllIcons.Actions.AiIntentionBulb
        val genBtnW = if (isGenerating) {
            pillMetrics.stringWidth("...") + 14.0
        } else {
            maxOf(btnH + 6.0, genIcon.iconWidth + 8.0)
        }
        val genBtnX = editBtnX - 6.0 - genBtnW
        val genBtnBounds = RoundRectangle2D.Double(genBtnX, btnY, genBtnW, btnH, 6.0, 6.0)
        g2.color = JBColor(Color(255, 255, 255, 210), Color(56, 66, 82))
        g2.fill(genBtnBounds)
        g2.color = palette.border
        g2.draw(genBtnBounds)

        if (isGenerating) {
            g2.color = palette.accent
            g2.drawString(
                "...",
                (genBtnX + 7.0).toFloat(),
                (btnY + (btnH + pillMetrics.ascent - pillMetrics.descent) / 2.0).toFloat(),
            )
        } else {
            val genIconX = (genBtnX + (genBtnW - genIcon.iconWidth) / 2.0).toInt()
            val genIconY = (btnY + (btnH - genIcon.iconHeight) / 2.0).toInt()
            genIcon.paintIcon(editor.contentComponent, g2, genIconX, genIconY)
        }

        relativeGenerateButtonBounds = Rectangle2D.Double(
            genBtnX - targetRegion.x - 2.0,
            btnY - targetRegion.y - 2.0,
            genBtnW + 4.0,
            btnH + 4.0,
        )

        return genBtnX - 10.0
    }

    private fun paintHighlightedHeader(
        g2: Graphics2D,
        header: String,
        symbolName: String?,
        x: Double,
        rowY: Double,
        rowH: Double,
        maxWidth: Int,
        plainFont: Font,
        boldFont: Font,
        palette: Palette,
    ) {
        val (prefix, symbol, suffix) = splitHeaderAroundSymbol(header, symbolName)
        if (symbol.isEmpty()) {
            g2.font = boldFont
            val metrics = g2.fontMetrics
            val clipped = clipText(header, metrics, maxWidth)
            g2.color = palette.text
            g2.drawString(
                clipped,
                x.toFloat(),
                (rowY + (rowH + metrics.ascent - metrics.descent) / 2.0).toFloat(),
            )
            return
        }

        val mutedColor = JBColor(
            Color(palette.text.red, palette.text.green, palette.text.blue, 175),
            Color(palette.text.red, palette.text.green, palette.text.blue, 175),
        )
        var cursorX = x
        var remainingW = maxWidth

        // 1. Prefix (e.g. "pub fn ")
        if (prefix.isNotEmpty() && remainingW > 0) {
            g2.font = plainFont
            val pm = g2.fontMetrics
            val text = clipText(prefix, pm, remainingW)
            g2.color = mutedColor
            g2.drawString(
                text,
                cursorX.toFloat(),
                (rowY + (rowH + pm.ascent - pm.descent) / 2.0).toFloat(),
            )
            val w = pm.stringWidth(text)
            cursorX += w
            remainingW -= w
        }

        // 2. Highlighted symbol name (subtle badge tint + bold accent color)
        if (remainingW > 12) {
            g2.font = boldFont
            val bm = g2.fontMetrics
            val padX = 4
            val clippedSymbol = clipText(symbol, bm, (remainingW - padX * 2).coerceAtLeast(10))
            val symW = bm.stringWidth(clippedSymbol)
            val boxW = symW + padX * 2
            val boxH = (rowH - 6.0).coerceAtLeast(12.0)
            val boxY = rowY + (rowH - boxH) / 2.0

            g2.color = palette.badgeBackground
            g2.fill(RoundRectangle2D.Double(cursorX, boxY, boxW.toDouble(), boxH, 5.0, 5.0))
            g2.color = palette.accent
            g2.drawString(
                clippedSymbol,
                (cursorX + padX).toFloat(),
                (rowY + (rowH + bm.ascent - bm.descent) / 2.0).toFloat(),
            )
            cursorX += boxW + 2
            remainingW -= boxW + 2
        }

        // 3. Suffix (e.g. "(dir: &Path) -> Vec<PathBuf>")
        if (suffix.isNotEmpty() && remainingW > 12) {
            g2.font = plainFont
            val sm = g2.fontMetrics
            val text = clipText(suffix, sm, remainingW)
            g2.color = mutedColor
            g2.drawString(
                text,
                cursorX.toFloat(),
                (rowY + (rowH + sm.ascent - sm.descent) / 2.0).toFloat(),
            )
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
        SemanticBlockKind.STEP, SemanticBlockKind.FUNCTION -> Palette(
            background = JBColor(Color(236, 244, 255), Color(35, 48, 68)),
            border = JBColor(Color(175, 205, 245), Color(62, 92, 138)),
            accent = JBColor(Color(42, 108, 212), Color(102, 163, 255)),
            badgeBackground = JBColor(Color(214, 230, 252), Color(46, 67, 99)),
            text = JBColor(Color(24, 38, 60), Color(224, 235, 250)),
        )
        SemanticBlockKind.IMPL, SemanticBlockKind.TYPE -> Palette(
            background = JBColor(Color(235, 246, 250), Color(32, 52, 62)),
            border = JBColor(Color(162, 210, 226), Color(54, 102, 122)),
            accent = JBColor(Color(24, 128, 160), Color(78, 186, 220)),
            badgeBackground = JBColor(Color(212, 236, 244), Color(42, 74, 88)),
            text = JBColor(Color(20, 48, 58), Color(216, 240, 248)),
        )
        SemanticBlockKind.VALIDATION, SemanticBlockKind.CONTROL_FLOW, SemanticBlockKind.PREPROCESSOR -> Palette(
            background = JBColor(Color(255, 246, 230), Color(64, 50, 30)),
            border = JBColor(Color(240, 204, 140), Color(138, 102, 50)),
            accent = JBColor(Color(200, 122, 18), Color(245, 178, 72)),
            badgeBackground = JBColor(Color(252, 233, 198), Color(86, 66, 36)),
            text = JBColor(Color(60, 42, 16), Color(248, 235, 210)),
        )
        SemanticBlockKind.IO, SemanticBlockKind.LOOP, SemanticBlockKind.RESOURCE -> Palette(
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
        SemanticBlockKind.TRANSFORM, SemanticBlockKind.CLOSURE, SemanticBlockKind.ASYNC, SemanticBlockKind.DSL -> Palette(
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

    private fun computeBlockIndentPx(
        editor: com.intellij.openapi.editor.Editor,
        plainFont: Font,
        totalWidth: Double,
    ): Double {
        val document = editor.document
        if (document.lineCount == 0) return 0.0
        val candidateLines = listOf(block.startLine, block.annotationTargetLine)
        val lineText = candidateLines
            .filter { it in 0 until document.lineCount }
            .map { line ->
                document.charsSequence.subSequence(
                    document.getLineStartOffset(line),
                    document.getLineEndOffset(line),
                ).toString()
            }
            .firstOrNull { it.isNotBlank() }
            ?: return 0.0

        val tabSize = runCatching { editor.settings.getTabSize(editor.project) }.getOrDefault(4).coerceAtLeast(1)
        val columns = computeIndentColumns(lineText, tabSize)
        if (columns <= 0) return 0.0

        val spaceWidth = editor.contentComponent.getFontMetrics(plainFont).charWidth(' ').coerceAtLeast(4)
        val rawIndentPx = (columns * spaceWidth).toDouble()
        val maxIndentPx = (totalWidth - 260.0).coerceAtLeast(0.0)
        return rawIndentPx.coerceAtMost(maxIndentPx)
    }

    private fun configuredMaxCommentLines(): Int = runCatching {
        com.semanticunderstanding.core.settings.SemanticUnderstandingSettings.getInstance().maxCardSummaryLines
    }.getOrDefault(1).coerceIn(1, 10)

    private fun computeDisplayCommentLines(
        editor: com.intellij.openapi.editor.Editor,
        totalCardWidth: Double,
        maxCommentLines: Int,
    ): List<String> {
        if (maxCommentLines <= 1) return listOf(block.summary)
        val font = editor.colorsScheme.getFont(
            if (block.isTwoLineCard) EditorFontType.PLAIN else EditorFontType.BOLD,
        )
        val plainFont = editor.colorsScheme.getFont(EditorFontType.PLAIN)
        val metrics = editor.contentComponent.getFontMetrics(font)
        val indentPx = computeBlockIndentPx(editor, plainFont, totalCardWidth)
        val cardW = (totalCardWidth - indentPx - 4.0).coerceAtLeast(80.0)
        // Conservative horizontal allowance matching paint() controls (grip, dot, kind pill, buttons, line count)
        val reservedChrome = if (block.isTwoLineCard) 96.0 else 210.0
        val availableW = (cardW - reservedChrome).coerceAtLeast(80.0).toInt()
        return wrapCommentLines(
            summary = block.summary,
            description = block.description,
            hasExplicitDescription = block.hasExplicitDescription,
            maxLines = maxCommentLines,
            maxWidthPx = availableW,
            measureWidth = { metrics.stringWidth(it) },
        )
    }

    companion object {
        /**
         * Wraps [summary] (and optional multi-line [description] when [maxLines] > 1 and
         * [hasExplicitDescription] is `true`) into at most [maxLines] display lines fitting
         * within [maxWidthPx], clipping the final line with `…` if additional content remains.
         */
        fun wrapCommentLines(
            summary: String,
            description: String,
            hasExplicitDescription: Boolean,
            maxLines: Int,
            maxWidthPx: Int,
            measureWidth: (String) -> Int,
        ): List<String> {
            val limit = maxLines.coerceAtLeast(1)
            val width = maxWidthPx.coerceAtLeast(20)
            if (limit == 1 || !hasExplicitDescription) {
                return listOf(clipToWidth(summary, width, measureWidth))
            }

            val paragraphs = buildList {
                if (summary.isNotBlank()) add(summary.trim())
                if (description.isNotBlank()) {
                    description.lines()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .forEach { add(it) }
                }
            }
            if (paragraphs.isEmpty()) return listOf("")

            val wrapped = mutableListOf<String>()
            var truncated = false

            outer@ for (paraIdx in paragraphs.indices) {
                val words = paragraphs[paraIdx].split(Regex("\\s+")).filter { it.isNotEmpty() }
                if (words.isEmpty()) continue
                var current = ""

                for (wordIdx in words.indices) {
                    val word = words[wordIdx]
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (measureWidth(candidate) <= width) {
                        current = candidate
                    } else if (current.isEmpty()) {
                        // Single long word exceeds width
                        if (wrapped.size + 1 >= limit) {
                            wrapped.add(clipToWidth(word, width, measureWidth))
                            truncated = true
                            break@outer
                        }
                        wrapped.add(clipToWidth(word, width, measureWidth))
                    } else {
                        if (wrapped.size + 1 >= limit) {
                            wrapped.add(clipToWidth("$current $word", width, measureWidth))
                            truncated = true
                            break@outer
                        }
                        wrapped.add(current)
                        current = word
                    }
                }

                if (current.isNotEmpty()) {
                    if (wrapped.size + 1 >= limit) {
                        val hasMoreParagraphs = paraIdx < paragraphs.lastIndex
                        val finalLine = if (hasMoreParagraphs) {
                            clipToWidth("$current …", width, measureWidth)
                        } else {
                            clipToWidth(current, width, measureWidth)
                        }
                        wrapped.add(finalLine)
                        if (hasMoreParagraphs) truncated = true
                        break@outer
                    }
                    wrapped.add(current)
                }
            }

            if (wrapped.isEmpty()) return listOf(clipToWidth(summary, width, measureWidth))
            if (truncated && !wrapped.last().endsWith("…")) {
                wrapped[wrapped.lastIndex] = clipToWidth("${wrapped.last()}…", width, measureWidth)
            }
            return wrapped.take(limit)
        }

        private fun clipToWidth(text: String, maxWidthPx: Int, measureWidth: (String) -> Int): String {
            if (measureWidth(text) <= maxWidthPx) return text
            val ellipsis = "…"
            val ellipsisW = measureWidth(ellipsis)
            if (ellipsisW >= maxWidthPx) return ellipsis
            var end = text.length
            while (end > 0 && measureWidth(text.substring(0, end)) + ellipsisW > maxWidthPx) {
                end--
            }
            return text.substring(0, end).trimEnd() + ellipsis
        }

        /**
         * Computes the visual indentation column count for [lineText], expanding tabs by [tabSize].
         */
        fun computeIndentColumns(lineText: String, tabSize: Int = 4): Int {
            var cols = 0
            val effectiveTab = tabSize.coerceAtLeast(1)
            for (c in lineText) {
                when (c) {
                    ' ' -> cols++
                    '\t' -> cols += effectiveTab
                    else -> break
                }
            }
            return cols
        }

        /**
         * Splits [header] into `(prefix, symbol, suffix)` around the first identifier-boundary
         * occurrence of [symbolName], so [symbol] can be highlighted cleanly.
         */
        fun splitHeaderAroundSymbol(header: String, symbolName: String?): Triple<String, String, String> {
            val target = symbolName?.trim()?.takeIf { it.isNotEmpty() } ?: return Triple(header, "", "")
            val regex = Regex("""(?<![A-Za-z0-9_])${Regex.escape(target)}(?![A-Za-z0-9_])""")
            val match = regex.find(header) ?: return Triple(header, "", "")
            val start = match.range.first
            val endExclusive = match.range.last + 1
            return Triple(
                header.substring(0, start),
                header.substring(start, endExclusive),
                header.substring(endExclusive),
            )
        }
    }
}
