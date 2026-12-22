package com.semanticunderstanding.core.ui

import com.intellij.codeInsight.hint.HintUtil
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.util.text.StringUtil
import com.intellij.ui.awt.RelativePoint
import com.semanticunderstanding.core.blocks.SemanticBlock
import java.awt.Cursor
import java.awt.Point

/**
 * Displays a hover tooltip with the full multi-line description when the user moves
 * the mouse over a collapsed [SemanticCardFoldRenderer] card, or the full raw annotations
 * anchored directly to an annotation icon chip when hovering over an icon.
 */
class SemanticBlockHoverListener(
    private val editor: Editor,
    private val dragHandler: SemanticCardDragHandler? = null,
) : EditorMouseMotionListener {

    private var lastHoveredRegion: CustomFoldRegion? = null
    private var lastHoveredBadgeAnnotations: List<String>? = null
    private var activeBalloon: Balloon? = null

    override fun mouseDragged(e: EditorMouseEvent) {
        if (dragHandler?.isDragging == true) {
            hideActiveBalloon()
            dragHandler.onMouseDragged(e)
        }
    }

    override fun mouseMoved(e: EditorMouseEvent) {
        if (dragHandler?.isDragging == true) {
            hideActiveBalloon()
            return
        }

        val point = e.mouseEvent.point
        val hovered = findCardAt(e, point)
        val renderer = hovered?.renderer as? SemanticCardFoldRenderer
        val overDragHandle = hovered != null && renderer != null && renderer.isDragHandleHit(hovered, point)

        if (overDragHandle) {
            editor.contentComponent.cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
            lastHoveredRegion = hovered
            lastHoveredBadgeAnnotations = null
            hideActiveBalloon()
            return
        } else if (hovered != null) {
            editor.contentComponent.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        } else if (lastHoveredRegion != null) {
            editor.contentComponent.cursor = Cursor.getDefaultCursor()
        }

        val badgeInfo = if (hovered != null && renderer != null) {
            renderer.findHoveredBadgeInfo(hovered, point)
        } else {
            null
        }
        val badgeAnnotations = badgeInfo?.annotations

        if (hovered == lastHoveredRegion && badgeAnnotations == lastHoveredBadgeAnnotations) return
        lastHoveredRegion = hovered
        lastHoveredBadgeAnnotations = badgeAnnotations

        hideActiveBalloon()
        if (hovered == null || renderer == null) return

        val html: String
        val anchorPoint: Point
        if (badgeInfo != null) {
            html = buildBadgeTooltipHtml(badgeInfo.annotations)
            anchorPoint = badgeInfo.anchorPoint
        } else {
            html = buildTooltipHtml(renderer.block, renderer)
            val cardLoc = hovered.location
            anchorPoint = if (cardLoc != null) {
                Point(point.x, cardLoc.y + 2)
            } else {
                point
            }
        }

        val balloon = JBPopupFactory.getInstance()
            .createHtmlTextBalloonBuilder(html, null, HintUtil.getInformationColor(), null)
            .setHideOnClickOutside(true)
            .setHideOnKeyOutside(true)
            .setHideOnAction(true)
            .setHideOnFrameResize(true)
            .setBlockClicksThroughBalloon(false)
            .setFadeoutTime(0)
            .createBalloon()
        activeBalloon = balloon
        balloon.show(RelativePoint(editor.contentComponent, anchorPoint), Balloon.Position.above)
    }

    private fun hideActiveBalloon() {
        activeBalloon?.hide()
        activeBalloon = null
    }

    private fun buildBadgeTooltipHtml(annotations: List<String>): String {
        val lines = annotations.joinToString("<br/>") {
            "<code>${StringUtil.escapeXmlEntities(it)}</code>"
        }
        return "<html>$lines</html>"
    }

    private fun findCardAt(e: EditorMouseEvent, point: java.awt.Point): CustomFoldRegion? {
        val direct = e.collapsedFoldRegion as? CustomFoldRegion
        val directRenderer = direct?.renderer as? SemanticCardFoldRenderer
        if (direct != null && direct.isValid && directRenderer != null && directRenderer.isCardHit(direct, point)) {
            return direct
        }
        return editor.foldingModel.allFoldRegions
            .asSequence()
            .filterIsInstance<CustomFoldRegion>()
            .filter { it.isValid }
            .firstOrNull { region ->
                val renderer = region.renderer as? SemanticCardFoldRenderer ?: return@firstOrNull false
                renderer.isCardHit(region, point)
            }
    }

    private fun buildTooltipHtml(block: SemanticBlock, renderer: SemanticCardFoldRenderer): String {
        val title = StringUtil.escapeXmlEntities(block.summary)
        val kind = StringUtil.escapeXmlEntities(block.kind.label)
        val lines = "Lines ${block.startLine + 1}–${block.endLine + 1} (${block.lineCount} lines)"
        val freshnessNote = when (renderer.effectiveFreshness) {
            com.semanticunderstanding.core.freshness.FreshnessStatus.STALE ->
                "<br/><span style='color:#E08B12;'><b>Potentially outdated</b> — click the amber dot to mark as accurate</span>"
            com.semanticunderstanding.core.freshness.FreshnessStatus.FRESH ->
                if (block.hasExplicitDescription) {
                    "<br/><span style='color:#2EA043;'>Description up to date</span>"
                } else {
                    ""
                }
            else -> ""
        }
        val displayedAnnotations = block.rawAnnotations.ifEmpty { block.badges }
        val badgesNote = if (displayedAnnotations.isNotEmpty()) {
            val escapedBadges = displayedAnnotations.joinToString("  ") { StringUtil.escapeXmlEntities(it) }
            "<br/><span style='color:#6B8EC4;'><code>$escapedBadges</code></span>"
        } else {
            ""
        }
        val body = if (block.description.isNotBlank()) {
            "<br/><br/>" + StringUtil.escapeXmlEntities(block.description).replace("\n", "<br/>")
        } else {
            ""
        }
        return "<html><b>[$kind] $title</b><br/><span style='color:gray;'>$lines</span>$badgesNote$freshnessNote$body</html>"
    }
}
