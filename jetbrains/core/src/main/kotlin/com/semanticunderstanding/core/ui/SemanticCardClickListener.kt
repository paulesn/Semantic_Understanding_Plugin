package com.semanticunderstanding.core.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.options.ShowSettingsUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.editor.AddYourselfActionHandler
import com.semanticunderstanding.core.editor.GenerateDescriptionActionHandler
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.settings.SemanticUnderstandingConfigurable
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import javax.swing.SwingUtilities

/**
 * Handles mouse presses on collapsed [SemanticCardFoldRenderer] cards, routing clicks on:
 * - Pencil icon -> [AddYourselfActionHandler]
 * - Generate icon -> [GenerateDescriptionActionHandler] (or Settings if no model is configured)
 * - Status dot -> marks the description as accurate
 * - Grip -> starts dragging via [SemanticCardDragHandler]
 * - Card body -> expands by removing the [CustomFoldRegion].
 */
class SemanticCardClickListener(
    private val editor: Editor,
    private val dragHandler: SemanticCardDragHandler? = null,
) : EditorMouseListener {

    private var consumeNextRelease = false

    override fun mousePressed(e: EditorMouseEvent) {
        consumeNextRelease = false
        if (e.area != EditorMouseEventArea.EDITING_AREA) return
        if (!SwingUtilities.isLeftMouseButton(e.mouseEvent)) return
        val point = e.mouseEvent.point

        val clicked = SemanticCardFoldRenderer.findCardAt(e) ?: return
        val renderer = clicked.renderer as? SemanticCardFoldRenderer ?: return

        e.consume()
        consumeNextRelease = true

        val control = renderer.findControlAt(clicked, point)
        if (control == CardControl.DRAG_HANDLE && dragHandler != null) {
            dragHandler.tryStartDrag(clicked, point)
            return
        }
        ApplicationManager.getApplication().invokeLater {
            if (editor.isDisposed) return@invokeLater
            when (control) {
                CardControl.FRESHNESS_DOT -> SemanticFoldingController.markBlockAccurate(editor, clicked)
                CardControl.EDIT -> AddYourselfActionHandler.insertCommentAndFocus(editor, renderer.block, clicked)
                CardControl.GENERATE -> generateOrConfigureModel(renderer.block, clicked)
                CardControl.DRAG_HANDLE, null -> SemanticFoldingController.expandRegion(editor, clicked)
            }
        }
    }

    private fun generateOrConfigureModel(block: SemanticBlock, card: CustomFoldRegion) {
        if (SemanticUnderstandingSettings.getInstance().isModelConfigured()) {
            GenerateDescriptionActionHandler.generateAndInsert(editor, block, card)
        } else {
            ShowSettingsUtil.getInstance()
                .showSettingsDialog(editor.project, SemanticUnderstandingConfigurable::class.java)
        }
        // The configuration may have changed since the card was painted
        ModelAvailability.refresh()
    }

    override fun mouseReleased(e: EditorMouseEvent) {
        if (dragHandler?.isDragging == true) {
            consumeNextRelease = false
            dragHandler.onMouseReleased(e)
            return
        }
        if (consumeNextRelease) {
            consumeNextRelease = false
            e.consume()
        }
    }

    override fun mouseClicked(e: EditorMouseEvent) {
        if (consumeNextRelease) {
            e.consume()
        }
    }
}
