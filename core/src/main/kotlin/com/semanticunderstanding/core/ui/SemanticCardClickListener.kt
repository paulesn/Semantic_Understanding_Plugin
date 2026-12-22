package com.semanticunderstanding.core.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.options.ShowSettingsUtil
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

        val clicked = findCardAt(e, point) ?: return
        val renderer = clicked.renderer as? SemanticCardFoldRenderer ?: return

        e.consume()
        consumeNextRelease = true

        when {
            dragHandler != null && renderer.isDragHandleHit(clicked, point) -> {
                dragHandler.tryStartDrag(clicked, point)
            }
            renderer.isFreshnessDotHit(clicked, point) -> {
                ApplicationManager.getApplication().invokeLater {
                    if (!editor.isDisposed && clicked.isValid) {
                        SemanticFoldingController.markBlockAccurate(editor, clicked)
                    }
                }
            }
            renderer.isAddYourselfHit(clicked, point) -> {
                ApplicationManager.getApplication().invokeLater {
                    if (!editor.isDisposed) {
                        AddYourselfActionHandler.insertCommentAndFocus(editor, renderer.block, clicked)
                    }
                }
            }
            renderer.isGenerateHit(clicked, point) -> {
                ApplicationManager.getApplication().invokeLater {
                    if (editor.isDisposed) return@invokeLater
                    if (SemanticUnderstandingSettings.getInstance().isModelConfigured()) {
                        GenerateDescriptionActionHandler.generateAndInsert(editor, renderer.block, clicked)
                    } else {
                        ShowSettingsUtil.getInstance()
                            .showSettingsDialog(editor.project, SemanticUnderstandingConfigurable::class.java)
                    }
                }
            }
            else -> {
                ApplicationManager.getApplication().invokeLater {
                    if (!editor.isDisposed) {
                        SemanticFoldingController.expandRegion(editor, clicked)
                    }
                }
            }
        }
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
}
