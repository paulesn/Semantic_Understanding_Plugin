package com.semanticunderstanding.rustrover.ui

import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseListener
import com.semanticunderstanding.rustrover.editor.AddYourselfActionHandler

/**
 * Handles mouse clicks on collapsed [SemanticCardFoldRenderer] cards, routing clicks on
 * `+ Add yourself` to [AddYourselfActionHandler] and clicks elsewhere to expand the block.
 */
class SemanticCardClickListener(private val editor: Editor) : EditorMouseListener {

    override fun mouseClicked(e: EditorMouseEvent) {
        val point = e.mouseEvent.point
        val clicked = editor.foldingModel.allFoldRegions
            .asSequence()
            .filterIsInstance<CustomFoldRegion>()
            .filter { !it.isExpanded && it.renderer is SemanticCardFoldRenderer }
            .firstOrNull { region ->
                val loc = region.location ?: return@firstOrNull false
                point.x >= loc.x &&
                    point.x <= loc.x + region.widthInPixels &&
                    point.y >= loc.y &&
                    point.y <= loc.y + region.heightInPixels
            } ?: return

        val renderer = clicked.renderer as? SemanticCardFoldRenderer ?: return
        e.consume()

        if (renderer.isAddYourselfHit(point)) {
            AddYourselfActionHandler.insertCommentAndFocus(editor, renderer.block, clicked)
        } else {
            editor.foldingModel.runBatchFoldingOperation {
                clicked.isExpanded = true
            }
        }
    }
}
