package com.semanticunderstanding.core.split

import com.intellij.codeInsight.hint.HintManager
import com.intellij.notification.NotificationAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorModificationUtil
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.colors.EditorFontType
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.ui.PluginNotifications
import java.awt.Cursor
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import java.awt.event.HierarchyEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JComponent
import javax.swing.JViewport
import javax.swing.SwingUtilities

/**
 * Custom Swing canvas that renders extracted line comments pixel-aligned with their
 * corresponding lines in the main [editor], even across 2-line semantic fold cards,
 * soft wraps, and variable-height inlays.
 *
 * Supports click-to-edit on existing comments and double-click on empty rows to append
 * a new trailing comment, committing edits as undoable commands (see [CommentEdit]).
 */
class SplitCommentCanvas(
    private val editor: Editor,
    private val onCommentCommitted: () -> Unit,
) : JComponent() {

    private var entries: List<InlineCommentEntry> = emptyList()
    private var hoveredLine: Int = -1
    private var contentWidth: Int = MIN_CONTENT_WIDTH

    private val comments = EditorComments(editor)
    private var activeEdit: ActiveEdit? = null
    private var isCommitting: Boolean = false

    init {
        layout = null
        isOpaque = true
        background = PANE_BG

        val mouseHandler = object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val entry = findVisibleEntryAtY(e.y)
                val newHover = entry?.line ?: -1
                if (newHover != hoveredLine) {
                    hoveredLine = newHover
                    cursor = if (entry != null) Cursor.getPredefinedCursor(Cursor.TEXT_CURSOR) else Cursor.getDefaultCursor()
                    repaint()
                }
            }

            override fun mouseExited(e: MouseEvent) {
                if (hoveredLine != -1) {
                    hoveredLine = -1
                    cursor = Cursor.getDefaultCursor()
                    repaint()
                }
            }

            override fun mouseClicked(e: MouseEvent) {
                if (editor.isDisposed) return
                val entry = findVisibleEntryAtY(e.y)
                if (entry != null && e.clickCount == 1) {
                    WriteIntentReadAction.run { startInlineEdit(entry.line, entry) }
                } else if (entry == null && e.clickCount == 2) {
                    val line = resolveLineAtY(e.y) ?: return
                    if (!isLineHiddenByBlockFold(line)) {
                        WriteIntentReadAction.run { startInlineEdit(line, null) }
                    }
                }
            }
        }
        addMouseListener(mouseHandler)
        addMouseMotionListener(mouseHandler)

        // Opening another file from a popup hides the text field without taking the focus from it for good
        addHierarchyListener { e ->
            if (e.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && !isShowing) {
                ApplicationManager.getApplication().invokeLater { if (!isShowing) finishInlineEdit() }
            }
        }
    }

    /**
     * Updates the displayed [InlineCommentEntry] list, recomputes preferred horizontal width,
     * and repaints the canvas.
     */
    fun updateEntries(newEntries: List<InlineCommentEntry>) {
        entries = newEntries
        recomputeContentWidth()
        revalidate()
        repaint()
    }

    /**
     * Aligns the comments with the lines of the editor again after these have moved.
     */
    fun realign() {
        if (activeEdit != null) revalidate()
        repaint()
    }

    /** Keeps the text field on its line, or at the edge of the pane if that is out of view, so that it is not forgotten. */
    override fun doLayout() {
        val (edit, field) = activeEdit ?: return
        if (editor.isDisposed) return
        val fieldHeight = editor.lineHeight.coerceAtLeast(JBUI.scale(18))
        val fieldWidth = (visibleRect.width - HORIZONTAL_PADDING * 2).coerceAtLeast(JBUI.scale(200))
        val rowY = lineToCanvasY(edit.line, editor.scrollingModel.verticalScrollOffset, computeViewportAlignmentOffset())
        val lowestY = (height - fieldHeight).coerceAtLeast(0)
        field.setBounds(HORIZONTAL_PADDING - 2, rowY.coerceIn(0, lowestY), fieldWidth, fieldHeight)
    }

    override fun getPreferredSize(): Dimension {
        val viewportHeight = (parent as? JViewport)?.height ?: height.coerceAtLeast(100)
        return Dimension(contentWidth, viewportHeight)
    }

    override fun paintComponent(g: Graphics) {
        super.paintComponent(g)
        if (editor.isDisposed) return

        val g2 = g.create() as Graphics2D
        try {
            g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)

            // Fill background
            g2.color = PANE_BG
            g2.fillRect(0, 0, width, height)

            val font = editor.colorsScheme.getFont(EditorFontType.ITALIC)
            g2.font = font
            val fm = g2.fontMetrics
            val lineHeight = editor.lineHeight.coerceAtLeast(fm.height)
            val yOffset = computeViewportAlignmentOffset()
            val scrollY = editor.scrollingModel.verticalScrollOffset
            val document = editor.document
            val lineCount = document.lineCount

            if (entries.isEmpty()) {
                g2.color = EMPTY_HINT_FG
                val hint = "No inline comments  (double-click a line to add)"
                g2.drawString(hint, HORIZONTAL_PADDING, (yOffset + lineHeight).coerceAtLeast(lineHeight))
                return
            }

            val editedLine = activeEdit?.edit?.line
            val clipTop = g2.clipBounds?.y ?: 0
            val clipBottom = clipTop + (g2.clipBounds?.height ?: height)

            for (entry in entries) {
                if (entry.line !in 0 until lineCount) continue
                if (entry.line == editedLine) continue
                if (isLineHiddenByBlockFold(entry.line)) continue

                val rowY = lineToCanvasY(entry.line, scrollY, yOffset)
                if (rowY + lineHeight < clipTop || rowY > clipBottom) continue

                // Subtle hover highlight
                if (entry.line == hoveredLine) {
                    g2.color = HOVER_ROW_BG
                    g2.fillRoundRect(
                        HORIZONTAL_PADDING - 4,
                        rowY + 1,
                        (width - HORIZONTAL_PADDING * 2 + 8).coerceAtLeast(40),
                        lineHeight - 2,
                        6,
                        6,
                    )
                }

                // Subtle left accent tick aligning with the code line
                g2.color = if (entry.line == hoveredLine) ACCENT_TICK_HOVER else ACCENT_TICK
                g2.fillRect(4, rowY + 3, 2, (lineHeight - 6).coerceAtLeast(4))

                // Comment text
                g2.color = if (entry.line == hoveredLine) COMMENT_HOVER_FG else COMMENT_FG
                val baseline = rowY + (lineHeight - fm.height) / 2 + fm.ascent
                g2.drawString(entry.text, HORIZONTAL_PADDING, baseline)
            }
        } finally {
            g2.dispose()
        }
    }

    private fun startInlineEdit(line: Int, clicked: InlineCommentEntry?) {
        finishInlineEdit()
        val project = editor.project
        val document = editor.document
        if (activeEdit != null || project == null || line !in 0 until document.lineCount) return

        // The pane is refreshed a moment after an edit. Until then, the clicked comment may be on another line by now
        val includeStandalone = SemanticUnderstandingSettings.getInstance().splitViewIncludeStandaloneComments
        val entry = comments.find(includeStandalone).firstOrNull { it.line == line }
        if (entry?.text != clicked?.text) return
        val obstacle = if (entry == null) comments.obstacleTo(line) else null
        if (obstacle != null) {
            HintManager.getInstance().showInformationHint(editor, obstacle)
            return
        }
        val stamp = document.modificationStamp
        if (!EditorModificationUtil.checkModificationAllowed(editor) || !EditorModificationUtil.requestWriting(editor)) return
        // Checking out the file to unlock it may have replaced its text
        if (document.modificationStamp != stamp) return

        val edit = CommentEdit(project, editor, line, entry)
        val field = createField(edit)
        activeEdit = ActiveEdit(edit, field)
        add(field)
        doLayout()
        revalidate()
        repaint()
        field.requestFocusInWindow()
        field.selectAll()
    }

    private fun createField(edit: CommentEdit): JBTextField {
        val field = JBTextField(edit.initialText).apply {
            font = editor.colorsScheme.getFont(EditorFontType.PLAIN)
            border = JBUI.Borders.customLine(EDIT_BORDER, 1)
        }
        field.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_ENTER -> {
                        e.consume()
                        finishInlineEdit()
                        editor.contentComponent.requestFocusInWindow()
                    }
                    KeyEvent.VK_ESCAPE -> {
                        e.consume()
                        closeField()
                        editor.contentComponent.requestFocusInWindow()
                    }
                }
            }
        })
        field.addFocusListener(object : FocusListener {
            override fun focusGained(e: FocusEvent) {
                activeEdit?.takeIf { it.field === field }?.hadFocus = true
            }

            override fun focusLost(e: FocusEvent) {
                // The menu of the text field and other windows only borrow the focus. The event may also arrive late,
                // when another comment is being edited already
                if (!e.isTemporary && activeEdit?.field === field) finishInlineEdit()
            }
        })
        return field
    }

    /**
     * Saves the text of the open text field, if any, and closes it. Text that cannot be saved is offered for copying.
     */
    fun finishInlineEdit() {
        val (edit, field) = activeEdit ?: return
        // Asking the user to unlock the file takes the focus away
        if (isCommitting) return
        isCommitting = true
        // Swing dispatches events without the lock that reading the code requires
        WriteIntentReadAction.run {
            try {
                val text = field.text
                val problem = edit.commit(text)
                closeField()
                if (problem == null) onCommentCommitted() else reportUnsaved(text, problem)
            } finally {
                isCommitting = false
            }
        }
    }

    /**
     * Tells that the main editor has the focus now, which ends the edit. The text field only notices that by itself if
     * it had the focus right before, and not a popup that was used to get to the code.
     */
    fun onEditorFocused() {
        if (activeEdit?.hadFocus == true) finishInlineEdit()
    }

    private fun closeField() {
        val (edit, field) = activeEdit ?: return
        activeEdit = null
        edit.dispose()
        remove(field)
        revalidate()
        repaint()
    }

    private fun reportUnsaved(text: String, problem: String) {
        val project = editor.project?.takeUnless { it.isDisposed } ?: return
        if (text.isBlank()) {
            PluginNotifications.warn(project, problem)
        } else {
            val copy = NotificationAction.createSimpleExpiring("Copy Text") { CopyPasteManager.copyTextToClipboard(text) }
            PluginNotifications.warn(project, problem, copy)
        }
    }

    private fun recomputeContentWidth() {
        val font = editor.colorsScheme.getFont(EditorFontType.ITALIC)
        val fm = getFontMetrics(font)
        val maxTextWidth = entries.maxOfOrNull { fm.stringWidth(it.text) } ?: 0
        contentWidth = (maxTextWidth + HORIZONTAL_PADDING * 2 + 16).coerceAtLeast(MIN_CONTENT_WIDTH)
    }

    private fun computeViewportAlignmentOffset(): Int {
        val contentViewport = SwingUtilities.getAncestorOfClass(JViewport::class.java, editor.contentComponent) as? JComponent
            ?: return 0
        if (!contentViewport.isShowing || !isShowing) return 0
        return SwingUtilities.convertPoint(contentViewport, 0, 0, this).y
    }

    private fun lineToCanvasY(line: Int, scrollY: Int, yAlignmentOffset: Int): Int {
        val logicalY = editor.logicalPositionToXY(LogicalPosition(line, 0)).y
        return logicalY - scrollY + yAlignmentOffset
    }

    private fun findVisibleEntryAtY(y: Int): InlineCommentEntry? {
        if (editor.isDisposed) return null
        val scrollY = editor.scrollingModel.verticalScrollOffset
        val yOffset = computeViewportAlignmentOffset()
        val lineHeight = editor.lineHeight.coerceAtLeast(16)
        val lineCount = editor.document.lineCount

        return entries.firstOrNull { entry ->
            if (entry.line !in 0 until lineCount) return@firstOrNull false
            if (isLineHiddenByBlockFold(entry.line)) return@firstOrNull false
            val rowY = lineToCanvasY(entry.line, scrollY, yOffset)
            y in rowY until (rowY + lineHeight)
        }
    }

    private fun resolveLineAtY(y: Int): Int? {
        if (editor.isDisposed) return null
        val yOffset = computeViewportAlignmentOffset()
        val contentY = (y - yOffset) + editor.scrollingModel.verticalScrollOffset
        if (contentY < 0) return null
        val line = editor.xyToLogicalPosition(Point(0, contentY)).line
        return line.takeIf { it in 0 until editor.document.lineCount }
    }

    private fun isLineHiddenByBlockFold(line: Int): Boolean {
        val document = editor.document
        if (line !in 0 until document.lineCount) return true
        val lineStart = document.getLineStartOffset(line)
        val collapsed = editor.foldingModel.getCollapsedRegionAtOffset(lineStart) ?: return false
        return collapsed.getUserData(SplitCommentController.SPLIT_COMMENT_FOLD_KEY) != true
    }

    /** @property hadFocus Whether the text field has had the focus, which it only gets a moment after it was opened. */
    private data class ActiveEdit(val edit: CommentEdit, val field: JBTextField, var hadFocus: Boolean = false)

    companion object {
        private val HORIZONTAL_PADDING = JBUI.scale(12)
        private val MIN_CONTENT_WIDTH = JBUI.scale(180)

        private val PANE_BG = JBColor(0xF7F8FA, 0x24262A)
        private val HOVER_ROW_BG = JBColor(0xE8EEF7, 0x313640)
        private val COMMENT_FG = JBColor(0x4E5A68, 0x9AA5B4)
        private val COMMENT_HOVER_FG = JBColor(0x1F2937, 0xD8E0EA)
        private val EMPTY_HINT_FG = JBColor(0x8C96A4, 0x67707D)
        private val ACCENT_TICK = JBColor(0xCBD5E1, 0x3E4450)
        private val ACCENT_TICK_HOVER = JBColor(0x4A88C7, 0x6BA6E5)
        private val EDIT_BORDER = JBColor(0x4A88C7, 0x6BA6E5)
    }
}
