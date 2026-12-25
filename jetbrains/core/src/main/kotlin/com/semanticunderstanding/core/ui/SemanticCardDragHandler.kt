package com.semanticunderstanding.core.ui

import com.intellij.codeInsight.hint.HintManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.markup.CustomHighlighterRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.ui.JBColor
import com.semanticunderstanding.core.editor.BlockMovePlan
import com.semanticunderstanding.core.editor.BlockReorderHelper
import com.semanticunderstanding.core.editor.CollapsedCardSpan
import com.semanticunderstanding.core.editor.DropTarget
import com.semanticunderstanding.core.editor.FileTrial
import com.semanticunderstanding.core.editor.LineChange
import com.semanticunderstanding.core.editor.MoveObstacle
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.editor.liveLines
import com.semanticunderstanding.core.lang.SemanticBlockFactory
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
    private var currentTarget: DropTarget? = null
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
        if (editor.isDisposed || !region.isValid || !editor.document.isWritable) return false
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
        val target = currentTarget
        cleanupDragVisuals()

        if (editor.isDisposed || region == null || !region.isValid || target == null) return
        moveBlock(region, target)?.let { showHint(it, target.insertLine) }
    }

    /**
     * Moves the block behind [region] to [target] in a single undoable command, keeping all cards collapsed.
     *
     * @return why the block cannot be moved there, or `null` if it is there now.
     */
    internal fun moveBlock(region: CustomFoldRegion, target: DropTarget): MoveObstacle? {
        val project = editor.project?.takeUnless { it.isDisposed } ?: return null
        val document = editor.document
        val blocks = SemanticFoldingController.currentBlocks(editor)
        val cards = SemanticFoldingController.collapsedCards(editor)
        val linesByCard = cards.associateWith { card ->
            SemanticFoldingController.blockOf(card, blocks)?.let { it.startLine..it.endLine }
        }
        // During a syntax error, code can stay collapsed although nothing is known about it and what is around it
        val lines = linesByCard[region] ?: return MoveObstacle.INSEPARABLE
        val text = SemanticBlockFactory.readLines(document)
        val outcome = FileTrial.of(editor)?.planDrop(text, blocks, lines, target)
        val plan = when (outcome) {
            is BlockMovePlan -> outcome
            is MoveObstacle -> return outcome
            null -> return null
        }
        if (!ReadonlyStatusHandler.ensureDocumentWritable(project, document)) return null

        val remappedCollapsed = linesByCard.values.filterNotNull().mapTo(mutableSetOf()) {
            plan.lineAfterMove(it.first) to plan.lineAfterMove(it.last)
        }

        val changes = plan.changesOf(text)
        // Remove custom fold regions overlapping the changed lines before editing the document
        // so IntelliJ's folding model stays clean during replaceString.
        val replaced = cards.filter { card ->
            val (first, last) = card.liveLines()
            changes.any { it.lines.first <= last && it.lines.last >= first }
        }
        val carets = editor.caretModel.allCarets.associateWith { it.offset }
        editor.foldingModel.runBatchFoldingOperation {
            replaced.forEach { editor.foldingModel.removeFoldRegion(it) }
        }
        // Those at a card have returned to where they were before it was collapsed
        carets.forEach { (caret, offset) -> if (caret.isValid) caret.moveToOffset(offset) }

        val caretLines = carets.mapValues { (_, offset) -> document.getLineNumber(offset) }
        val caretColumns = carets.mapValues { (caret, offset) -> offset - document.getLineStartOffset(caretLines.getValue(caret)) }
        WriteCommandAction.runWriteCommandAction(project, "Reorder Semantic Block", null, {
            changes.forEach { document.apply(it) }
            for ((caret, line) in caretLines) {
                val newLine = plan.lineAfterMove(line)
                val isLineGone = line in plan.replaced && newLine < plan.replaced.first
                // Carets at the same place become one
                if (isLineGone || !caret.isValid) continue
                val offset = document.getLineStartOffset(newLine) + caretColumns.getValue(caret)
                caret.moveToOffset(offset.coerceAtMost(document.getLineEndOffset(newLine)))
            }
        })

        SemanticFoldingController.applyCollapsedRanges(editor, remappedCollapsed)
        return null
    }

    private fun Document.apply(change: LineChange) {
        val (lines, newLines) = change
        // Insertions go behind the previous line, because markers at the start of the next one would not move along
        if (lines.first > 0) {
            val newText = newLines.joinToString("") { "\n$it" }
            replaceString(getLineEndOffset(lines.first - 1), getLineEndOffset(lines.last), newText)
        } else {
            replaceString(0, getLineStartOffset(lines.last + 1), newLines.joinToString("") { "$it\n" })
        }
    }

    /** Explains next to the line the block was dropped at why it was not moved. */
    private fun showHint(obstacle: MoveObstacle, line: Int) {
        val offset = editor.document.getLineStartOffset(line.coerceIn(0, editor.document.lineCount - 1))
        val flags = HintManager.HIDE_BY_ANY_KEY or HintManager.HIDE_BY_TEXT_CHANGE or HintManager.HIDE_BY_SCROLLING
        HintManager.getInstance()
            .showErrorHint(editor, obstacle.message, offset, offset, HintManager.ABOVE, flags, HINT_MILLIS)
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

        val collapsedSpans = SemanticFoldingController.collapsedCards(editor).mapNotNull { card ->
            val location = card.location ?: return@mapNotNull null
            val (startLine, endLine) = card.liveLines()
            CollapsedCardSpan(startLine, endLine, topY = location.y, bottomY = location.y + card.heightInPixels)
        }

        val target = BlockReorderHelper.resolveDropTarget(
            mouseY = point.y,
            rawLineAtY = editor.xyToLogicalPosition(point).line,
            lineCount = lineCount,
            collapsedCards = collapsedSpans,
        )
        if (target == currentTarget && dropHighlighter != null) return
        currentTarget = target
        showDropIndicator(target.insertLine)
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
        currentTarget = null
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
        private const val HINT_MILLIS = 8_000
        private val DROP_LINE_COLOR = JBColor(Color(47, 129, 247), Color(88, 166, 255))
    }
}
