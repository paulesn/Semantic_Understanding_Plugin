package com.semanticunderstanding.core.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.CustomFoldRegionRenderer
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.ui.JBColor
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeCategory
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.BadgeTone
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.settings.AnnotationDisplayMode
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Font
import java.awt.FontMetrics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import javax.swing.Icon

/**
 * Interactive parts of a collapsed card.
 */
enum class CardControl {
    /** Grip (`⋮⋮`) for reordering the block. */
    DRAG_HANDLE,

    /** Status dot showing whether the description still matches the code. */
    FRESHNESS_DOT,

    /** Pencil for writing or editing the description by hand. */
    EDIT,

    /** AI generation, or "Add model here" when no model is configured. */
    GENERATE,
}

/**
 * Renders a collapsed [SemanticBlock] as a color-coded rounded summary card inside the editor.
 *
 * Every card offers an edit button; blocks without a description of their own also get an AI button. Descriptions
 * inherited from another file are set in italics and name their source.
 * Because IntelliJ [CustomFoldRegion]s are non-expandable (`shouldNeverExpand = true`),
 * expanding is performed by removing the region via [onExpand].
 *
 * @property block The parsed semantic block represented by this fold region.
 * @property isModelConfigured Whether the AI button can generate a description; it leads to Settings otherwise.
 * @property onExpand Callback invoked when the user clicks the gutter expand icon.
 */
class SemanticCardFoldRenderer(
    val block: SemanticBlock,
    private val isModelConfigured: () -> Boolean = { ModelAvailability.isModelConfigured },
    private val onExpand: (CustomFoldRegion) -> Unit = {},
) : CustomFoldRegionRenderer {

    @Volatile
    var isGenerating: Boolean = false

    @Volatile
    var isDragging: Boolean = false

    /** `true` while "Fade Unrelated Code" mode considers this card unrelated to the focused symbol. */
    @Volatile
    var isDimmed: Boolean = false

    @Volatile
    var freshnessOverride: FreshnessStatus? = null

    /** Effective freshness status displayed on the left status dot. */
    val effectiveFreshness: FreshnessStatus
        get() = freshnessOverride ?: block.freshness

    /** Hit areas relative to the painted region, see AGENTS.md on the painter's viewport shift. */
    @Volatile
    private var relativeControlBounds: Map<CardControl, Rectangle2D> = emptyMap()

    /** Whether the card shows a description, as opposed to a label derived from the code. */
    private val showsDescription: Boolean
        get() = block.hasExplicitDescription || block.externalDescriptionSource != null

    /** Carries over what is not derived from the block when its card is replaced by an up-to-date one. */
    fun adoptStateOf(previous: SemanticCardFoldRenderer) {
        isGenerating = previous.isGenerating
        isDimmed = previous.isDimmed
    }

    private data class BadgeIconHitTarget(
        val bounds: Rectangle2D,
        val annotations: List<String>,
    )

    @Volatile
    private var relativeBadgeIconTargets: List<BadgeIconHitTarget> = emptyList()

    @Volatile
    private var renderedIndentPx: Double = 0.0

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
     * Returns the control under [point] (in editor content coordinates), or `null` if there is none.
     */
    fun findControlAt(region: CustomFoldRegion, point: Point): CardControl? {
        val loc = region.location ?: return null
        val relX = (point.x - loc.x).toDouble()
        val relY = (point.y - loc.y).toDouble()
        // Declaration order resolves the slight overlap of neighboring hit areas
        return CardControl.entries.firstOrNull { relativeControlBounds[it]?.contains(relX, relY) == true }
    }

    /**
     * Returns the top-center point of [control] in editor content coordinates for anchoring its tooltip.
     */
    fun controlAnchor(region: CustomFoldRegion, control: CardControl): Point? {
        val bounds = relativeControlBounds[control] ?: return null
        val loc = region.location ?: return null
        return Point(loc.x + bounds.centerX.toInt(), loc.y + (bounds.y + 2.0).toInt())
    }

    /**
     * Describes what [control] does for this card in its current state.
     */
    fun controlTooltip(control: CardControl): String = when (control) {
        CardControl.DRAG_HANDLE -> "Drag to move this block"
        CardControl.FRESHNESS_DOT -> if (effectiveFreshness == FreshnessStatus.STALE) {
            "Potentially outdated: click to mark the description as accurate, right-click to show the changes"
        } else {
            "Description up to date"
        }
        CardControl.EDIT -> if (block.hasExplicitDescription) "Edit description" else "Add description yourself"
        CardControl.GENERATE -> when {
            isGenerating -> "Generating description..."
            isModelConfigured() -> "Generate description with AI"
            else -> "Add model here: configure a model connection in Settings"
        }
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
            region = region,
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
            if (isDragging || isDimmed) {
                val alpha = if (isDragging) 0.55f else DIMMED_CARD_ALPHA
                g2.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
            }

            val editor = region.editor
            val baseFont = editor.colorsScheme.getFont(EditorFontType.BOLD)
            val plainFont = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            val italicFont = editor.colorsScheme.getFont(EditorFontType.ITALIC)
            val pillFont = baseFont.deriveFont(Font.BOLD, (baseFont.size2D - 2f).coerceAtLeast(10f))

            val controlBounds = mutableMapOf<CardControl, Rectangle2D>()
            val indentPx = computeBlockIndentPx(region, plainFont, targetRegion.width)
            renderedIndentPx = indentPx

            val palette = CardPalettes.paletteFor(block.kind)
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
                    g2.fill(Ellipse2D.Double(dx, dy, dotSize, dotSize))
                }
            }
            controlBounds[CardControl.DRAG_HANDLE] = Rectangle2D.Double(
                gripX - targetRegion.x - 4.0,
                row1Y - targetRegion.y,
                gripW + 8.0,
                row1H,
            )
            leftCursorX += gripW + 6.0

            // Optional left-side freshness status dot (amber = stale, green = fresh/verified)
            val freshness = effectiveFreshness
            if (block.hasExplicitDescription && freshness != FreshnessStatus.UNKNOWN) {
                val dotDiameter = 8.0
                val dotX = leftCursorX
                val dotY = row1Y + (row1H - dotDiameter) / 2.0
                val dotShape = Ellipse2D.Double(dotX, dotY, dotDiameter, dotDiameter)
                val dotFill = when (freshness) {
                    FreshnessStatus.STALE ->
                        JBColor(Color(224, 139, 18), Color(245, 166, 35))
                    else ->
                        JBColor(Color(46, 160, 67), Color(76, 195, 102))
                }
                val dotBorder = when (freshness) {
                    FreshnessStatus.STALE ->
                        JBColor(Color(170, 98, 8), Color(255, 200, 96))
                    else ->
                        JBColor(Color(30, 120, 48), Color(120, 224, 140))
                }
                g2.color = dotFill
                g2.fill(dotShape)
                g2.color = dotBorder
                g2.draw(dotShape)

                controlBounds[CardControl.FRESHNESS_DOT] = Rectangle2D.Double(
                    dotX - targetRegion.x - 4.0,
                    dotY - targetRegion.y - 4.0,
                    dotDiameter + 8.0,
                    dotDiameter + 8.0,
                )
                leftCursorX += dotDiameter + 8.0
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
                    controlBounds = controlBounds,
                )

                val maxSummaryW = (row2RightBoundary - summaryX).coerceAtLeast(20.0).toInt()
                if (showsDescription) {
                    g2.font = if (block.hasExplicitDescription) plainFont else italicFont
                    val summaryMetrics = g2.fontMetrics
                    val note = sourceNote(summaryMetrics, maxSummaryW)
                    val wrappedLines = wrapDescription(summaryMetrics, maxSummaryW, note, maxCommentLines)
                    // A single line is centered in the row, several lines are stacked with the editor's line height
                    val lineStep = if (wrappedLines.size == 1) row2H else editor.lineHeight.toDouble()
                    val topPad = if (wrappedLines.size == 1) {
                        0.0
                    } else {
                        ((row2H - wrappedLines.size * lineStep) / 2.0).coerceAtLeast(2.0)
                    }
                    wrappedLines.forEachIndexed { idx, lineText ->
                        val lineTop = row2Y + topPad + idx * lineStep
                        val baseline = lineTop + (lineStep + summaryMetrics.ascent - summaryMetrics.descent) / 2.0
                        g2.color = palette.text
                        g2.drawString(lineText, summaryX.toFloat(), baseline.toFloat())
                        if (idx == wrappedLines.lastIndex) {
                            paintSourceNote(g2, note, summaryX + summaryMetrics.stringWidth(lineText), baseline)
                        }
                    }
                } else {
                    g2.font = italicFont
                    val placeholderMetrics = g2.fontMetrics
                    val placeholder = clipText("No description", placeholderMetrics, maxSummaryW)
                    g2.color = MUTED_TEXT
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
                    controlBounds = controlBounds,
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

                val isInherited = !block.hasExplicitDescription && showsDescription
                g2.font = if (isInherited) italicFont else baseFont
                val summaryMetrics = g2.fontMetrics
                val maxTextW = (rightBoundary - textX).coerceAtLeast(20.0).toInt()
                val note = sourceNote(summaryMetrics, maxTextW)
                val wrappedLines = wrapDescription(summaryMetrics, maxTextW, note, maxCommentLines)
                // Line 1 is aligned with the Row 1 controls, continuation lines are stacked directly below
                val lineStep = editor.lineHeight.toDouble()
                wrappedLines.forEachIndexed { idx, lineText ->
                    if (idx == 1) g2.font = if (isInherited) italicFont else plainFont
                    val metrics = g2.fontMetrics
                    val lineTop = if (idx == 0) row1Y else row1Y + row1H + (idx - 1) * lineStep
                    val lineH = if (idx == 0) row1H else lineStep
                    val baseline = lineTop + (lineH + metrics.ascent - metrics.descent) / 2.0
                    g2.color = palette.text
                    g2.drawString(lineText, textX.toFloat(), baseline.toFloat())
                    if (idx == wrappedLines.lastIndex) {
                        paintSourceNote(g2, note, textX + metrics.stringWidth(lineText), baseline)
                    }
                }
            }
            relativeControlBounds = controlBounds
        } finally {
            g2.dispose()
        }
    }

    /** Subtle note naming the file an inherited description comes from, unless it would crowd out the text. */
    private fun sourceNote(metrics: FontMetrics, maxWidth: Int): String {
        val source = block.externalDescriptionSource ?: return ""
        val note = "  from $source"
        return if (metrics.stringWidth(note) <= maxWidth / 2) note else ""
    }

    /** Wraps the displayed text into lines at most [maxWidth] wide, leaving room for [note] after the last one. */
    private fun wrapDescription(metrics: FontMetrics, maxWidth: Int, note: String, maxLines: Int): List<String> {
        val wrapped = wrapCommentLines(
            summary = block.summary,
            description = block.description,
            hasExplicitDescription = showsDescription,
            maxLines = maxLines,
            maxWidthPx = maxWidth,
            measureWidth = metrics::stringWidth,
        )
        if (note.isEmpty()) return wrapped
        return wrapped.dropLast(1) + clipToWidth(wrapped.last(), maxWidth - metrics.stringWidth(note), metrics::stringWidth)
    }

    private fun paintSourceNote(g2: Graphics2D, note: String, x: Double, baseline: Double) {
        if (note.isEmpty()) return
        g2.color = MUTED_TEXT
        g2.drawString(note, x.toFloat(), baseline.toFloat())
    }

    /**
     * Paints annotation/attribute indicators right-aligned ending at [rightEdge] according to
     * [AnnotationDisplayMode] (custom SVG icons by default,
     * text pills, or hidden), stopping if available width drops below [minLeftX].
     * Returns the remaining X boundary to the left of the painted indicators.
     */
    private fun paintAnnotationBadges(
        g2: Graphics2D,
        editor: Editor,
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
            SemanticUnderstandingSettings.getInstance().annotationDisplayMode
        }.getOrDefault(AnnotationDisplayMode.ICONS)

        return when (mode) {
            AnnotationDisplayMode.HIDDEN -> {
                relativeBadgeIconTargets = emptyList()
                rightEdge
            }
            AnnotationDisplayMode.ICONS ->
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
            AnnotationDisplayMode.TEXT_BADGES -> {
                relativeBadgeIconTargets = emptyList()
                paintAnnotationTextPills(g2, badges, rightEdge, minLeftX, badgeY, badgeH, pillFont)
            }
        }
    }

    private fun paintAnnotationIconChips(
        g2: Graphics2D,
        editor: Editor,
        targetRegion: Rectangle2D,
        badges: List<String>,
        rawAnnotations: List<String>,
        rightEdge: Double,
        minLeftX: Double,
        badgeY: Double,
        badgeH: Double,
        pillFont: Font,
    ): Double {
        val grouped = LinkedHashMap<BadgeCategory, MutableList<String>>()
        badges.forEachIndexed { idx, compact ->
            val fullText = rawAnnotations.getOrElse(idx) { compact }
            val category = AnnotationBadgeHelper.classifyCategory(ExtractedAnnotation(compact, fullText))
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
                val (bg, border, fg) = badgeColors(BadgeTone.DEFAULT)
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
            visible.forEach { add(it to AnnotationBadgeHelper.classifyTone(it)) }
            if (overflowCount > 0) {
                add("+$overflowCount" to BadgeTone.DEFAULT)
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
        tone: BadgeTone,
    ): Triple<Color, Color, Color> = when (tone) {
        BadgeTone.TEST -> Triple(
            JBColor(Color(223, 245, 229), Color(35, 62, 44)),
            JBColor(Color(112, 189, 134), Color(74, 138, 92)),
            JBColor(Color(28, 110, 52), Color(138, 224, 158)),
        )
        BadgeTone.DEPRECATED -> Triple(
            JBColor(Color(252, 232, 232), Color(68, 36, 38)),
            JBColor(Color(214, 120, 120), Color(156, 78, 82)),
            JBColor(Color(168, 42, 42), Color(242, 150, 150)),
        )
        BadgeTone.ASYNC -> Triple(
            JBColor(Color(238, 230, 252), Color(52, 40, 74)),
            JBColor(Color(154, 126, 212), Color(118, 92, 168)),
            JBColor(Color(92, 54, 168), Color(196, 174, 245)),
        )
        BadgeTone.TRANSACTION -> Triple(
            JBColor(Color(254, 242, 220), Color(68, 52, 28)),
            JBColor(Color(214, 162, 82), Color(158, 118, 56)),
            JBColor(Color(152, 92, 16), Color(245, 198, 118)),
        )
        BadgeTone.DEFAULT -> Triple(
            JBColor(Color(234, 238, 245), Color(52, 58, 70)),
            JBColor(Color(178, 188, 204), Color(86, 96, 114)),
            JBColor(Color(68, 78, 96), Color(188, 198, 214)),
        )
    }

    /**
     * Paints the compact pencil (Edit / "Add yourself") button and, when [showGenerate] is true,
     * the AI button (a gear leading to Settings while no model is configured) right-aligned ending at
     * [rightEdge]. Records their hit bounds relative to [targetRegion] in [controlBounds] and returns the
     * remaining X boundary to the left of the buttons.
     */
    private fun paintActionButtons(
        g2: Graphics2D,
        editor: Editor,
        targetRegion: Rectangle2D,
        rightEdge: Double,
        btnY: Double,
        btnH: Double,
        pillFont: Font,
        palette: CardPalette,
        showGenerate: Boolean,
        controlBounds: MutableMap<CardControl, Rectangle2D>,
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

        controlBounds[CardControl.EDIT] = Rectangle2D.Double(
            editBtnX - targetRegion.x - 2.0,
            btnY - targetRegion.y - 2.0,
            editBtnW + 4.0,
            btnH + 4.0,
        )

        if (!showGenerate) return editBtnX - 10.0

        val genIcon = generateIcon()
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

        controlBounds[CardControl.GENERATE] = Rectangle2D.Double(
            genBtnX - targetRegion.x - 2.0,
            btnY - targetRegion.y - 2.0,
            genBtnW + 4.0,
            btnH + 4.0,
        )

        return genBtnX - 10.0
    }

    /** Icon of [CardControl.GENERATE]: the gear announces that clicking leads to Settings first. */
    internal fun generateIcon(): Icon =
        if (isModelConfigured()) AllIcons.Actions.AiIntentionBulb else AllIcons.General.GearPlain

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
        palette: CardPalette,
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

    private fun clipText(text: String, metrics: FontMetrics, maxWidth: Int): String {
        if (metrics.stringWidth(text) <= maxWidth) return text
        val ellipsis = "..."
        val ellipsisWidth = metrics.stringWidth(ellipsis)
        var end = text.length
        while (end > 0 && metrics.stringWidth(text.substring(0, end)) + ellipsisWidth > maxWidth) {
            end--
        }
        return if (end <= 0) ellipsis else text.substring(0, end) + ellipsis
    }

    private fun computeBlockIndentPx(
        region: CustomFoldRegion,
        plainFont: Font,
        totalWidth: Double,
    ): Double {
        val editor = region.editor
        val document = editor.document
        if (document.lineCount == 0) return 0.0
        // The block may have moved since it was extracted. While the region is still being created (which is when
        // its height is first queried) it has no valid offsets, but the block is up to date.
        val startLine = if (region.isValid) document.getLineNumber(region.startOffset) else block.startLine
        val candidateLines = listOf(startLine, startLine + block.annotationTargetLine - block.startLine)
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
        SemanticUnderstandingSettings.getInstance().maxCardSummaryLines
    }.getOrDefault(1).coerceIn(1, 10)

    private fun computeDisplayCommentLines(
        region: CustomFoldRegion,
        totalCardWidth: Double,
        maxCommentLines: Int,
    ): List<String> {
        if (maxCommentLines <= 1) return listOf(block.summary)
        val editor = region.editor
        val fontType = when {
            showsDescription && !block.hasExplicitDescription -> EditorFontType.ITALIC
            block.isTwoLineCard -> EditorFontType.PLAIN
            else -> EditorFontType.BOLD
        }
        val metrics = editor.contentComponent.getFontMetrics(editor.colorsScheme.getFont(fontType))
        val indentPx = computeBlockIndentPx(region, editor.colorsScheme.getFont(EditorFontType.PLAIN), totalCardWidth)
        val cardW = (totalCardWidth - indentPx - 4.0).coerceAtLeast(80.0)
        // Conservative horizontal allowance matching paint() controls (grip, dot, kind pill, buttons, line count)
        val reservedChrome = if (block.isTwoLineCard) 96.0 else 210.0
        val availableW = (cardW - reservedChrome).coerceAtLeast(80.0).toInt()
        return wrapDescription(metrics, availableW, sourceNote(metrics, availableW), maxCommentLines)
    }

    companion object {
        private const val DIMMED_CARD_ALPHA = 0.4f
        private val MUTED_TEXT = JBColor(Color(110, 120, 135), Color(145, 155, 170))

        /**
         * Returns the collapsed card under the mouse, or `null` when [event] did not hit any card.
         */
        internal fun findCardAt(event: EditorMouseEvent): CustomFoldRegion? {
            val point = event.mouseEvent.point
            fun isHit(region: CustomFoldRegion): Boolean =
                region.isValid && (region.renderer as? SemanticCardFoldRenderer)?.isCardHit(region, point) == true

            val direct = event.collapsedFoldRegion as? CustomFoldRegion
            if (direct != null && isHit(direct)) return direct
            return event.editor.foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .firstOrNull(::isHit)
        }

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
