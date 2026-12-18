package com.semanticunderstanding.rustrover.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.semanticunderstanding.rustrover.editor.AddYourselfActionHandler

/**
 * Handles mouse presses on collapsed [SemanticCardFoldRenderer] cards, routing clicks on
 * `+ Add yourself` to [AddYourselfActionHandler] and clicks elsewhere on the card to expand.
 */
class SemanticCardClickListener(private val editor: Editor) : EditorMouseListener {

    override fun mousePressed(e: EditorMouseEvent) {
        if (e.area != EditorMouseEventArea.EDITING_AREA) return
        val point = e.mouseEvent.point

        val clicked = editor.foldingModel.allFoldRegions
            .asSequence()
            .filterIsInstance<CustomFoldRegion>()
            .filter { !it.isExpanded }
            .firstOrNull { region ->
                val renderer = region.renderer as? SemanticCardFoldRenderer ?: return@firstOrNull false
                renderer.isCardHit(point)
            } ?: return

        val renderer = clicked.renderer as? SemanticCardFoldRenderer ?: return
        e.consume()

        if (renderer.isAddYourselfHit(point)) {
            ApplicationManager.getApplication().invokeLater {
                if (!editor.isDisposed) {
                    AddYourselfActionHandler.insertCommentAndFocus(editor, renderer.block, clicked)
                }
            }
        } else {
            editor.foldingModel.runBatchFoldingOperation {
                clicked.isExpanded = true
            }
        }
    }
}
