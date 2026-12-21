package com.semanticunderstanding.core.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.ui.JBColor
import com.semanticunderstanding.core.editor.BlockReorderHelper
import com.semanticunderstanding.core.editor.CollapsedCardSpan
import com.semanticunderstanding.core.editor.SemanticFoldingController
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.KeyEvent
import javax.swing.Timer

/**
 * Manages interactive drag-and-drop reordering of collapsed [SemanticCardFoldRenderer] cards
 * on a single [Editor].
 *
 * Displays a 2px accent-colored drop-line indicator via a [RangeHighlighter] with
 * [CustomHighlighterRenderer], auto-scrolls near viewport edges, cancels cleanly on `Escape`,
 * and commits the move in a single undoable [WriteCommandAction].
 */
class SemanticCardDragHandler(private val editor: Editor) : Disposable {

    private var draggedRegion: CustomFoldRegion? = null
    private var draggedRenderer: SemanticCardFoldRenderer? = null
    private var currentTargetLine: Int = -1
    private var dropHighlighter: RangeHighlighter? = null
    private var lastMouseY: Int = -1
    private var autoScrollTimer: Timer? = null
    private var escapeDispatcher: KeyEventDispatcher? = null

    /** `true` while a collapsed semantic card is actively being dragged. */
    val isDragging: Boolean
        get() = draggedRegion != null

    /**
     * Begins dragging [region] when the user presses on its grip handle.
     */
    fun tryStartDrag(region: CustomFoldRegion, point: Point): Boolean {
        if (editor.isDisposed || !region.isValid) return false
        val renderer = region.renderer as? SemanticCardFoldRenderer ?: return false

        cancelDrag()
        draggedRegion = region
        draggedRenderer = renderer
        renderer.isDragging = true
        region.repaint()
        editor.contentComponent.cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)

        installEscapeHandler()
        updateDropTarget(point)
        return true
    }

    /**
     * Updates the snapped drop-line indicator and triggers edge auto-scrolling during a drag.
     */
    fun onMouseDragged(e: EditorMouseEvent) {
        if (!isDragging || editor.isDisposed) return
        e.consume()
        val point = e.mouseEvent.point
        lastMouseY = point.y
        updateDropTarget(point)
        updateAutoScroll(point.y)
    }

    /**
     * Completes the drag on mouse release, applying the atomic block move if the drop
     * target is valid and preserving collapsed card state.
     */
    fun onMouseReleased(e: EditorMouseEvent) {
        if (!isDragging) return
        e.consume()

        val region = draggedRegion
        val targetLine = currentTargetLine
        cleanupDragVisuals()

        if (editor.isDisposed || region == null || !region.isValid || targetLine < 0) return
        val project = editor.project ?: return
        if (project.isDisposed) return

        val document = editor.document
        val lineCount = document.lineCount
        if (lineCount == 0) return

        val sourceStart = document.getLineNumber(region.startOffset)
        val sourceEnd = document.getLineNumber((region.endOffset - 1).coerceAtLeast(region.startOffset))

        val lines = List(lineCount) { idx ->
            document.charsSequence.subSequence(
                document.getLineStartOffset(idx),
                document.getLineEndOffset(idx),
            ).toString()
        }
        val lineStarts = IntArray(lineCount) { idx -> document.getLineStartOffset(idx) }
        val lineEnds = IntArray(lineCount) { idx -> document.getLineEndOffset(idx) }

        val plan = BlockReorderHelper.computeMovePlan(
            lines = lines,
            lineStartOffsets = lineStarts,
            lineEndOffsets = lineEnds,
            sourceStartLine = sourceStart,
            sourceEndLine = sourceEnd,
            targetInsertLine = targetLine,
            adjustIndentation = true,
        ) ?: return

        val existingCollapsed = editor.foldingModel.allFoldRegions
            .filterIsInstance<CustomFoldRegion>()
            .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }
            .mapTo(mutableSetOf()) { r ->
                val s = document.getLineNumber(r.startOffset)
                val end = document.getLineNumber((r.endOffset - 1).coerceAtLeast(r.startOffset))
                s to end
            }

        val remappedCollapsed = BlockReorderHelper.remapCollapsedRangesAfterMove(
            existingRanges = existingCollapsed,
            sourceStart = sourceStart,
            sourceEnd = sourceEnd,
            newStart = plan.newStartLine,
            newEnd = plan.newEndLine,
        )

        // Remove custom fold regions overlapping the replacement slice before editing the document
        // so IntelliJ's folding model stays clean during replaceString.
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions
                .filterIsInstance<CustomFoldRegion>()
                .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }
                .forEach { editor.foldingModel.removeFoldRegion(it) }
        }

        WriteCommandAction.runWriteCommandAction(project, "Reorder Semantic Block", null, {
            document.replaceString(plan.replaceStartOffset, plan.replaceEndOffset, plan.replacementText)
        })

        SemanticFoldingController.applyCollapsedRanges(editor, remappedCollapsed)
    }

    /**
     * Cancels any in-progress drag and removes visual indicators without editing the document.
     */
    fun cancelDrag() {
        cleanupDragVisuals()
    }

    private fun updateDropTarget(point: Point) {
        if (editor.isDisposed) return
        val document = editor.document
        val lineCount = document.lineCount
        if (lineCount == 0) return

        val collapsedSpans = editor.foldingModel.allFoldRegions
            .asSequence()
            .filterIsInstance<CustomFoldRegion>()
            .filter { it.isValid && it.renderer is SemanticCardFoldRenderer }
            .mapNotNull { r ->
                val loc = r.location ?: return@mapNotNull null
                val start = document.getLineNumber(r.startOffset)
                val end = document.getLineNumber((r.endOffset - 1).coerceAtLeast(r.startOffset))
                CollapsedCardSpan(
                    startLine = start,
                    endLine = end,
                    topY = loc.y,
                    bottomY = loc.y + r.heightInPixels,
                )
            }
            .toList()

        val rawLine = editor.xyToLogicalPosition(point).line
        val snapped = BlockReorderHelper.resolveSnapTargetLine(
            mouseY = point.y,
            rawLineAtY = rawLine,
            lineCount = lineCount,
            collapsedCards = collapsedSpans,
        )
        if (snapped == currentTargetLine && dropHighlighter != null) return
        currentTargetLine = snapped
        showDropIndicator(snapped)
    }

    private fun showDropIndicator(insertBeforeLine: Int) {
        clearDropHighlighter()
        if (editor.isDisposed) return
        val document = editor.document
        val lineCount = document.lineCount
        if (lineCount == 0) return

        val isAtBottom = insertBeforeLine >= lineCount
        val anchorLine = if (isAtBottom) lineCount - 1 else insertBeforeLine.coerceIn(0, lineCount - 1)
        val startOffset = document.getLineStartOffset(anchorLine)
        val endOffset = document.getLineEndOffset(anchorLine)

        val highlighter = editor.markupModel.addRangeHighlighter(
            startOffset,
            endOffset,
            HighlighterLayer.LAST,
            null,
            HighlighterTargetArea.LINES_IN_RANGE,
        )
        highlighter.customRenderer = DropLineRenderer(insertBeforeLine, isAtBottom)
        dropHighlighter = highlighter
        editor.contentComponent.repaint()
    }

    private fun clearDropHighlighter() {
        val h = dropHighlighter ?: return
        dropHighlighter = null
        if (!editor.isDisposed && h.isValid) {
            editor.markupModel.removeHighlighter(h)
        }
        if (!editor.isDisposed) {
            editor.contentComponent.repaint()
        }
    }

    private fun updateAutoScroll(mouseY: Int) {
        val visible = editor.scrollingModel.visibleArea
        val margin = 32
        val delta = when {
            mouseY < visible.y + margin -> -editor.lineHeight
            mouseY > visible.y + visible.height - margin -> editor.lineHeight
            else -> 0
        }
        if (delta == 0) {
            stopAutoScroll()
            return
        }
        if (autoScrollTimer == null) {
            val timer = Timer(45) {
                if (!isDragging || editor.isDisposed) {
                    stopAutoScroll()
                    return@Timer
                }
                val vis = editor.scrollingModel.visibleArea
                val step = when {
                    lastMouseY < vis.y + margin -> -editor.lineHeight
                    lastMouseY > vis.y + vis.height - margin -> editor.lineHeight
                    else -> 0
                }
                if (step != 0) {
                    val newScrollY = (editor.scrollingModel.verticalScrollOffset + step).coerceAtLeast(0)
                    editor.scrollingModel.scrollVertically(newScrollY)
                    lastMouseY = (lastMouseY + step).coerceAtLeast(0)
                    updateDropTarget(Point(vis.x + 20, lastMouseY))
                } else {
                    stopAutoScroll()
                }
            }
            timer.isRepeats = true
            autoScrollTimer = timer
            timer.start()
        }
    }

    private fun stopAutoScroll() {
        autoScrollTimer?.stop()
        autoScrollTimer = null
    }

    private fun installEscapeHandler() {
        removeEscapeHandler()
        val dispatcher = KeyEventDispatcher { event ->
            if (isDragging && event.id == KeyEvent.KEY_PRESSED && event.keyCode == KeyEvent.VK_ESCAPE) {
                cancelDrag()
                true
            } else {
                false
            }
        }
        escapeDispatcher = dispatcher
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
    }

    private fun removeEscapeHandler() {
        val d = escapeDispatcher ?: return
        escapeDispatcher = null
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(d)
    }

    private fun cleanupDragVisuals() {
        stopAutoScroll()
        removeEscapeHandler()
        clearDropHighlighter()
        draggedRenderer?.isDragging = false
        val region = draggedRegion
        draggedRegion = null
        draggedRenderer = null
        currentTargetLine = -1
        if (!editor.isDisposed) {
            if (region != null && region.isValid) {
                region.repaint()
            }
            editor.contentComponent.cursor = Cursor.getDefaultCursor()
        }
    }

    override fun dispose() {
        cleanupDragVisuals()
    }

    private class DropLineRenderer(
        private val insertBeforeLine: Int,
        private val atBottomOfLine: Boolean,
    ) : CustomHighlighterRenderer {
        override fun paint(editor: Editor, highlighter: RangeHighlighter, g: Graphics) {
            if (editor.isDisposed) return
            val lineCount = editor.document.lineCount
            if (lineCount == 0) return

            val y = if (atBottomOfLine) {
                editor.logicalPositionToXY(LogicalPosition(lineCount - 1, 0)).y + editor.lineHeight
            } else {
                editor.logicalPositionToXY(LogicalPosition(insertBeforeLine.coerceIn(0, lineCount - 1), 0)).y
            }

            val visible = editor.scrollingModel.visibleArea
            val x1 = visible.x + 6
            val x2 = visible.x + visible.width - 16
            if (x2 <= x1) return

            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = DROP_LINE_COLOR
                g2.stroke = BasicStroke(2.0f)
                g2.drawLine(x1 + 4, y, x2, y)
                // Small circular end-cap on the left for clear insertion affordance
                g2.fillOval(x1, y - 3, 6, 6)
            } finally {
                g2.dispose()
            }
        }
    }

    companion object {
        private val DROP_LINE_COLOR = JBColor(Color(47, 129, 247), Color(88, 166, 255))
    }
}
