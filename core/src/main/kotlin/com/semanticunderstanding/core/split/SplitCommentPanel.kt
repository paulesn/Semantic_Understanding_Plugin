package com.semanticunderstanding.core.split

import com.intellij.icons.AllIcons
import com.intellij.openapi.editor.Editor
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants

/**
 * Resizable right-docked companion panel for Split-View Line Comments.
 *
 * Hosts a draggable left resize handle, a compact header with a close button,
 * and a horizontal-only [JBScrollPane] wrapping [SplitCommentCanvas] so long
 * comments can be scrolled independently without scrolling the main code editor.
 */
class SplitCommentPanel(
    editor: Editor,
    initialWidth: Int,
    private val onWidthChanged: (Int) -> Unit,
    private val onCloseRequested: () -> Unit,
    onCommentCommitted: () -> Unit,
) : JPanel(BorderLayout()) {

    val canvas: SplitCommentCanvas = SplitCommentCanvas(editor, onCommentCommitted)

    private var currentWidth: Int = initialWidth.coerceIn(
        SplitViewStateService.MIN_PANE_WIDTH,
        SplitViewStateService.MAX_PANE_WIDTH,
    )

    init {
        isOpaque = true
        background = HEADER_BG
        preferredSize = Dimension(currentWidth, 0)
        minimumSize = Dimension(SplitViewStateService.MIN_PANE_WIDTH, 0)

        val resizeHandle = createResizeHandle()
        val header = createHeader()
        val scrollPane = JBScrollPane(
            canvas,
            ScrollPaneConstants.VERTICAL_SCROLLBAR_NEVER,
            ScrollPaneConstants.HORIZONTAL_SCROLLBAR_AS_NEEDED,
        ).apply {
            border = JBUI.Borders.empty()
            viewportBorder = JBUI.Borders.empty()
            horizontalScrollBar.unitIncrement = JBUI.scale(16)
        }

        val contentWrapper = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.NORTH)
            add(scrollPane, BorderLayout.CENTER)
        }

        add(resizeHandle, BorderLayout.WEST)
        add(contentWrapper, BorderLayout.CENTER)
    }

    /**
     * Updates the rendered [InlineCommentEntry] items in the canvas.
     */
    fun updateEntries(entries: List<InlineCommentEntry>) {
        canvas.updateEntries(entries)
    }

    /**
     * Repaints the canvas to reflect scroll, fold, or inlay position changes in the main editor.
     */
    fun repaintCanvas() {
        canvas.repaint()
    }

    /**
     * Cancels any active inline comment edit field.
     */
    fun cancelInlineEdit() {
        canvas.cancelInlineEdit()
    }

    private fun createHeader(): JPanel {
        val titleLabel = JBLabel("Comments").apply {
            font = JBUI.Fonts.smallFont().asBold()
            foreground = HEADER_FG
            border = JBUI.Borders.emptyLeft(10)
        }

        val closeButton = JButton(AllIcons.Actions.Close).apply {
            toolTipText = "Close Split-View Comments"
            isBorderPainted = false
            isContentAreaFilled = false
            isFocusPainted = false
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            preferredSize = Dimension(JBUI.scale(22), JBUI.scale(22))
            addActionListener { onCloseRequested() }
        }

        return JPanel(BorderLayout()).apply {
            isOpaque = true
            background = HEADER_BG
            border = JBUI.Borders.customLineBottom(DIVIDER_COLOR)
            preferredSize = Dimension(0, JBUI.scale(24))
            add(titleLabel, BorderLayout.WEST)
            add(closeButton, BorderLayout.EAST)
        }
    }

    private fun createResizeHandle(): JPanel {
        val handle = JPanel().apply {
            isOpaque = true
            background = DIVIDER_COLOR
            preferredSize = Dimension(JBUI.scale(4), 0)
            cursor = Cursor.getPredefinedCursor(Cursor.W_RESIZE_CURSOR)
            toolTipText = "Drag to resize comment pane"
        }

        var dragStartScreenX = 0
        var dragStartWidth = currentWidth

        val dragListener = object : MouseAdapter() {
            override fun mousePressed(e: MouseEvent) {
                dragStartScreenX = e.xOnScreen
                dragStartWidth = currentWidth
            }

            override fun mouseDragged(e: MouseEvent) {
                val deltaX = dragStartScreenX - e.xOnScreen
                val newWidth = (dragStartWidth + deltaX).coerceIn(
                    SplitViewStateService.MIN_PANE_WIDTH,
                    SplitViewStateService.MAX_PANE_WIDTH,
                )
                if (newWidth != currentWidth) {
                    currentWidth = newWidth
                    preferredSize = Dimension(currentWidth, 0)
                    parent?.revalidate()
                    parent?.repaint()
                }
            }

            override fun mouseReleased(e: MouseEvent) {
                onWidthChanged(currentWidth)
            }
        }
        handle.addMouseListener(dragListener)
        handle.addMouseMotionListener(dragListener)
        return handle
    }

    companion object {
        private val HEADER_BG = JBColor(0xF0F2F5, 0x2B2D30)
        private val HEADER_FG = JBColor(0x4E5A68, 0x9AA5B4)
        private val DIVIDER_COLOR = JBColor(0xD1D5DB, 0x3C3F41)
    }
}
