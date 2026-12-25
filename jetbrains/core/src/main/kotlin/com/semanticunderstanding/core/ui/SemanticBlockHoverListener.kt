package com.semanticunderstanding.core.ui

import com.intellij.codeInsight.hint.HintUtil
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.ui.popup.Balloon
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.awt.RelativePoint
import java.awt.Cursor
import java.awt.Point

/**
 * Displays a hover tooltip above collapsed [SemanticCardFoldRenderer] cards: what a control does, the full raw
 * annotations behind an annotation icon, or otherwise the block's complete description.
 */
class SemanticBlockHoverListener(
    private val editor: Editor,
    private val dragHandler: SemanticCardDragHandler? = null,
) : EditorMouseMotionListener {

    /** The part of a card under the mouse; the card itself when neither [control] nor [annotations] is set. */
    private data class HoverTarget(
        val region: CustomFoldRegion,
        val control: CardControl?,
        val annotations: List<String>?,
    )

    private var hovered: HoverTarget? = null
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
        val region = SemanticCardFoldRenderer.findCardAt(e)
        val renderer = region?.renderer as? SemanticCardFoldRenderer
        if (region == null || renderer == null) {
            if (hovered != null) editor.contentComponent.cursor = Cursor.getDefaultCursor()
            hovered = null
            hideActiveBalloon()
            return
        }

        val control = renderer.findControlAt(region, point)
        val badge = if (control == null) renderer.findHoveredBadgeInfo(region, point) else null
        editor.contentComponent.cursor = Cursor.getPredefinedCursor(
            if (control == CardControl.DRAG_HANDLE) Cursor.MOVE_CURSOR else Cursor.HAND_CURSOR,
        )

        val target = HoverTarget(region, control, badge?.annotations)
        if (target == hovered) return
        hovered = target
        hideActiveBalloon()
        when {
            control != null -> showBalloon(
                SemanticTooltipBuilder.buildControlTooltip(renderer.controlTooltip(control)),
                renderer.controlAnchor(region, control) ?: point,
            )
            badge != null -> showBalloon(
                SemanticTooltipBuilder.buildAnnotationTooltip(badge.annotations),
                badge.anchorPoint,
            )
            else -> showBalloon(
                SemanticTooltipBuilder.buildBlockTooltip(
                    block = renderer.block,
                    freshness = renderer.effectiveFreshness,
                    startLine = editor.document.getLineNumber(region.startOffset),
                ),
                region.location?.let { Point(point.x, it.y + 2) } ?: point,
            )
        }
    }

    private fun showBalloon(html: String, anchorPoint: Point) {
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
}
