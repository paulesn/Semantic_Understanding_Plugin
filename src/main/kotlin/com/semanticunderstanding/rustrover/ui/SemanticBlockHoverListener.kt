package com.semanticunderstanding.rustrover.ui

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.util.text.StringUtil
import com.semanticunderstanding.rustrover.blocks.SemanticBlock

/**
 * Displays a hover tooltip with the full multi-line description when the user moves
 * the mouse over a collapsed [SemanticCardFoldRenderer] card.
 */
class SemanticBlockHoverListener(private val editor: Editor) : EditorMouseMotionListener {

    private var lastHoveredRegion: CustomFoldRegion? = null

    override fun mouseMoved(e: EditorMouseEvent) {
        val point = e.mouseEvent.point
        val hovered = editor.foldingModel.allFoldRegions
            .asSequence()
            .filterIsInstance<CustomFoldRegion>()
            .filter { !it.isExpanded && it.renderer is SemanticCardFoldRenderer }
            .firstOrNull { region ->
                val loc = region.location ?: return@firstOrNull false
                point.x >= loc.x &&
                    point.x <= loc.x + region.widthInPixels &&
                    point.y >= loc.y &&
                    point.y <= loc.y + region.heightInPixels
            }

        if (hovered == lastHoveredRegion) return
        lastHoveredRegion = hovered

        if (hovered == null) return
        val renderer = hovered.renderer as? SemanticCardFoldRenderer ?: return
        val html = buildTooltipHtml(renderer.block)
        HintManager.getInstance().showInformationHint(editor, html)
    }

    private fun buildTooltipHtml(block: SemanticBlock): String {
        val title = StringUtil.escapeXmlEntities(block.summary)
        val kind = StringUtil.escapeXmlEntities(block.kind.label)
        val lines = "Lines ${block.startLine + 1}–${block.endLine + 1} (${block.lineCount} lines)"
        val body = if (block.description.isNotBlank()) {
            "<br/><br/>" + StringUtil.escapeXmlEntities(block.description).replace("\n", "<br/>")
        } else {
            ""
        }
        return "<html><b>[$kind] $title</b><br/><span style='color:gray;'>$lines</span>$body</html>"
    }
}
