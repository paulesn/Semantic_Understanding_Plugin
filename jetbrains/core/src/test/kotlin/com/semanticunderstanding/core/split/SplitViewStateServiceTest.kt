package com.semanticunderstanding.core.split

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.psi.PsiFile
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import com.semanticunderstanding.core.editor.SemanticFoldingEditorFactoryListener
import java.awt.Cursor
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JPanel

/** Closes and opens files with a comment pane like restarting the IDE does. */
class SplitViewStateServiceTest : SplitCommentTestCase() {

    private val service get() = SplitViewStateService.getInstance(project)
    private val listener get() = SemanticFoldingEditorFactoryListener(project)

    override fun setUp() {
        super.setUp()
        service.loadState(SplitViewStateService.State())
    }

    override fun tearDown() {
        try {
            service.loadState(SplitViewStateService.State())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testAFileRemembersItsPaneAndTheWidthOfThePane() {
        val other = myFixture.addFileToProject("other.fakepy", "b = 2  # two")
        val file = myFixture.configureByText("sample.fakepy", "a = 1  # one")
        withReopened(file) { editor ->
            assertNull("Nobody has asked for a pane yet", paneIn(editor))
            SplitCommentController.toggle(editor)
            assertEquals(SplitViewStateService.DEFAULT_PANE_WIDTH, paneIn(editor)?.preferredSize?.width)
            dragDivider(checkNotNull(paneIn(editor)), by = -100)
        }
        restart()
        withReopened(other) { assertNull("Only the file with the pane remembers it", paneIn(it)) }
        withReopened(file) { editor ->
            assertEquals(SplitViewStateService.DEFAULT_PANE_WIDTH + 100, paneIn(editor)?.preferredSize?.width)
            closePane(checkNotNull(paneIn(editor)))
            assertNull(paneIn(editor))
        }
        restart()
        withReopened(file) { editor ->
            assertNull("The pane was closed by the user", paneIn(editor))
            SplitCommentController.toggle(editor)
            assertEquals("The width is that of the last pane", SplitViewStateService.DEFAULT_PANE_WIDTH + 100, paneIn(editor)?.preferredSize?.width)
        }
    }

    fun testAWidthThatMakesNoSenseIsCorrected() {
        val file = myFixture.configureByText("sample.fakepy", "a = 1  # one")
        for ((stored, expected) in mapOf(-5 to SplitViewStateService.MIN_PANE_WIDTH, 99_999 to SplitViewStateService.MAX_PANE_WIDTH)) {
            val key = checkNotNull(SplitViewStateService.resolveFileKey(project, myFixture.editor))
            service.loadState(SplitViewStateService.State(mutableListOf(key), stored))
            withReopened(file) { assertEquals(expected, paneIn(it)?.preferredSize?.width) }
        }
    }

    /** Runs [action] with a new editor of [file], to which the controllers are attached like to any other. */
    private fun withReopened(file: PsiFile, action: (Editor) -> Unit) {
        val document = file.viewProvider.document
        val editor = EditorFactory.getInstance().createEditor(document, project, file.virtualFile, false, EditorKind.MAIN_EDITOR)
        try {
            listener.attachIfSupported(editor)
            action(editor)
        } finally {
            listener.detach(editor)
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    /** Replaces the state by what is read from the file it was saved to. */
    private fun restart() {
        val saved = XmlSerializer.serialize(service.state)
        service.loadState(SplitViewStateService.State())
        service.loadState(XmlSerializer.deserialize(saved, SplitViewStateService.State::class.java))
    }

    private fun paneIn(editor: Editor): SplitCommentPanel? =
        UIUtil.findComponentOfType(editor.component, SplitCommentPanel::class.java)

    private fun dragDivider(pane: SplitCommentPanel, by: Int) {
        val divider = UIUtil.findComponentsOfType(pane, JPanel::class.java).single { it.cursor.type == Cursor.W_RESIZE_CURSOR }
        fun event(id: Int, x: Int) = MouseEvent(divider, id, 0L, 0, x, 0, x, 0, 1, false, MouseEvent.BUTTON1)
        divider.mouseListeners.forEach { it.mousePressed(event(MouseEvent.MOUSE_PRESSED, 500)) }
        divider.mouseMotionListeners.forEach { it.mouseDragged(event(MouseEvent.MOUSE_DRAGGED, 500 + by)) }
        divider.mouseListeners.forEach { it.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 500 + by)) }
    }

    private fun closePane(pane: SplitCommentPanel) = UIUtil.findComponentsOfType(pane, JButton::class.java).single().doClick()
}
