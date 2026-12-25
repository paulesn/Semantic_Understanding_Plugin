package com.semanticunderstanding.core.split

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.EditorFactory
import java.awt.event.KeyEvent

/** Edits next to and inside of comments that the split view folds in the main editor. */
class SplitCommentFoldingTest : SplitCommentTestCase() {

    fun testTypingIntoAnUnfoldedCommentStaysThere() {
        openWithPane("a = 1  # one two", "b = 2")
        assertEquals("a = 1 💬", displayed(0))
        unfoldComment(0)
        editor.caretModel.moveToOffset(text.indexOf("two"))
        for (char in "XYZ") {
            myFixture.type(char)
            waitForRefresh()
        }
        assertLines("a = 1  # one XYZtwo", "b = 2")
        assertEquals("a = 1  # one XYZtwo", displayed(0))
    }

    fun testTypingIntoSeveralUnfoldedComments() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3  # three")
        unfoldComment(0)
        unfoldComment(1)
        editor.caretModel.moveToOffset(text.indexOf("one"))
        editor.caretModel.addCaret(editor.offsetToVisualPosition(text.indexOf("two")))
        for (char in "XY") {
            myFixture.type(char)
            waitForRefresh()
        }
        assertLines("a = 1  # XYone", "b = 2  # XYtwo", "c = 3  # three")
        assertEquals("c = 3 💬", displayed(2))
    }

    fun testASpaceTypedBehindTheCodeStaysInFrontOfTheCaret() {
        openWithPane("a = 1  # one")
        editor.caretModel.moveToOffset(5)
        myFixture.type(' ')
        waitForRefresh()
        assertEquals("a = 1  💬", displayed(0))
        myFixture.type("+ 2")
        waitForRefresh()
        assertLines("a = 1 + 2  # one")
        assertEquals("a = 1 + 2 💬", displayed(0))
    }

    fun testACommentIsFoldedAgainWhenItsLineIsLeft() {
        openWithPane("a = 1  # one", "b = 2", "c = 3")
        unfoldComment(0)
        editor.caretModel.moveToOffset(text.indexOf("one"))
        myFixture.type('X')
        waitForRefresh()
        editor.caretModel.moveToOffset(0)
        waitForRefresh()
        assertEquals("a = 1  # Xone", displayed(0))
        editor.caretModel.moveToOffset(text.indexOf("b"))
        waitForRefresh()
        assertEquals("a = 1 💬", displayed(0))
        assertLines("a = 1  # Xone", "b = 2", "c = 3")
    }

    fun testACommentStaysUnfoldedWhileItIsSelected() {
        openWithPane("a = 1  # one", "b = 2")
        unfoldComment(0)
        val start = text.indexOf("one")
        editor.caretModel.moveToOffset(start)
        editor.caretModel.moveCaretRelatively(0, 1, true, false, false)
        waitForRefresh()
        assertEquals(start, editor.selectionModel.selectionStart)
        assertEquals("a = 1  # one", displayed(0))
    }

    fun testCommentsUnfoldedElsewhereStayUnfolded() {
        openWithPane("a = 1  # one", "b = 2", "c = 3  # three")
        editor.caretModel.moveToOffset(text.indexOf("b"))
        unfoldComment(0)
        myFixture.type("x\n")
        waitForRefresh()
        assertEquals("a = 1  # one", displayed(0))
        assertEquals("c = 3 💬", displayed(3))
    }

    fun testANewCommentIsNotFoldedWhileItIsTyped() {
        openWithPane("a = 1", "b = 2")
        editor.caretModel.moveToOffset(5)
        myFixture.type("  # o")
        waitForRefresh()
        assertEquals("a = 1  # o", displayed(0))
        myFixture.type("ne")
        waitForRefresh()
        assertEquals("a = 1  # one", displayed(0))
        editor.caretModel.moveToOffset(text.indexOf("b"))
        waitForRefresh()
        assertEquals("a = 1 💬", displayed(0))
    }

    fun testWhatIsTypedBehindAFoldedCommentStaysVisible() {
        openWithPane("a = 1  # one", "b = 2")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
        assertEquals("a = 1 💬", displayed(0))
        myFixture.type('X')
        waitForRefresh()
        assertEquals("a = 1  # oneX", displayed(0))
        myFixture.type('Y')
        assertLines("a = 1  # oneXY", "b = 2")
    }

    fun testCommentsAreFoldedWhereverTheCaretIsWhenThePaneIsOpened() {
        openWithController("a = 1  # one")
        editor.caretModel.moveToOffset(text.length)
        SplitCommentController.enable(editor, persist = false)
        assertEquals("a = 1 💬", displayed(0))
    }

    fun testAnEditInThePaneDoesNotUnfoldTheComment() {
        openWithPane("a = 1  # one", "b = 2")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
        startEditing(0, "one two").press(KeyEvent.VK_ENTER)
        waitForRefresh()
        assertLines("a = 1  # one two", "b = 2")
        assertEquals("a = 1 💬", displayed(0))
        // The caret is still at the end of the line, and what is typed there is still visible
        myFixture.type(", three")
        waitForRefresh()
        assertEquals("a = 1  # one two, three", displayed(0))
    }

    fun testDeletingFromTheEndOfAFoldedCommentUnfoldsIt() {
        openWithPane("a = 1  # one", "b = 2")
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_MOVE_LINE_END)
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_BACKSPACE)
        waitForRefresh()
        assertEquals("a = 1  # on", displayed(0))
    }

    fun testUndoAndRedoWhileTypingIntoAComment() {
        openWithPane("a = 1  # one", "b = 2")
        unfoldComment(0)
        editor.caretModel.moveToOffset(text.length - "\nb = 2".length)
        myFixture.type(" two")
        waitForRefresh()
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        waitForRefresh()
        assertEquals("a = 1  # one", displayed(0))
        myFixture.performEditorAction(IdeActions.ACTION_REDO)
        waitForRefresh()
        myFixture.type('!')
        assertLines("a = 1  # one two!", "b = 2")
    }

    fun testEachEditorOfAFileKeepsItsOwnFolds() {
        openWithPane("a = 1  # one", "b = 2  # two")
        val other = EditorFactory.getInstance().createEditor(document, project, myFixture.file.virtualFile, false)
        try {
            SplitCommentController.enable(other, persist = false)
            unfoldComment(0)
            editor.caretModel.moveToOffset(text.indexOf("one"))
            for (char in "XY") {
                myFixture.type(char)
                waitForRefresh()
            }
            assertLines("a = 1  # XYone", "b = 2  # two")
            assertEquals("a = 1  # XYone", displayed(0))
            assertEquals(2, other.foldingModel.allFoldRegions.count { !it.isExpanded })
        } finally {
            SplitCommentController.disable(other, persist = false)
            EditorFactory.getInstance().releaseEditor(other)
        }
    }
}
