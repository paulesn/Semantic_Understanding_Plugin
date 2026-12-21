package com.semanticunderstanding.core.ui

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.util.text.StringUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import java.awt.Cursor

/**
 * Displays a hover tooltip with the full multi-line description when the user moves
 * the mouse over a collapsed [SemanticCardFoldRenderer] card, and updates the mouse
 * cursor over interactive card targets.
 */
class SemanticBlockHoverListener(private val editor: Editor) : EditorMouseMotionListener {

    private var lastHoveredRegion: CustomFoldRegion? = null

    override fun mouseMoved(e: EditorMouseEvent) {
        val point = e.mouseEvent.point
        val hovered = findCardAt(e, point)

        if (hovered != null) {
            editor.contentComponent.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        } else if (lastHoveredRegion != null) {
            editor.contentComponent.cursor = Cursor.getDefaultCursor()
        }

        if (hovered == lastHoveredRegion) return
        lastHoveredRegion = hovered

        if (hovered == null) return
        val renderer = hovered.renderer as? SemanticCardFoldRenderer ?: return
        val html = buildTooltipHtml(renderer.block, renderer)
        HintManager.getInstance().showInformationHint(editor, html)
    }

    private fun findCardAt(e: EditorMouseEvent, point: java.awt.Point): CustomFoldRegion? {
        val direct = e.collapsedFoldRegion as? CustomFoldRegion
        if (direct != null && direct.isValid && direct.renderer is SemanticCardFoldRenderer) {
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
        val body = if (block.description.isNotBlank()) {
            "<br/><br/>" + StringUtil.escapeXmlEntities(block.description).replace("\n", "<br/>")
        } else {
            ""
        }
        return "<html><b>[$kind] $title</b><br/><span style='color:gray;'>$lines</span>$freshnessNote$body</html>"
    }
}
