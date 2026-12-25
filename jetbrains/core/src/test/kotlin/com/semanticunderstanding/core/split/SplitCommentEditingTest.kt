package com.semanticunderstanding.core.split

import com.intellij.notification.Notification
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.FocusChangeListener
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.ProjectCloseListener
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.editor.SemanticFoldingEditorFactoryListener
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import java.awt.datatransfer.DataFlavor
import java.awt.event.HierarchyEvent
import java.awt.event.KeyEvent

/** Follows text typed into the comment pane until it is in the right place of the document, or the user is told why not. */
class SplitCommentEditingTest : SplitCommentTestCase() {

    fun testEditingRemovingAndAddingComments() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3")
        startEditing(0, "first").press(KeyEvent.VK_ENTER)
        assertNull(field)
        startEditing(1, " ").press(KeyEvent.VK_ENTER)
        startAdding(2, "third").press(KeyEvent.VK_ENTER)
        assertLines("a = 1  # first", "b = 2", "c = 3  # third")
        assertWarnings()
    }

    fun testEscapeDiscardsTheText() {
        openWithPane("a = 1  # one")
        startEditing(0, "changed").press(KeyEvent.VK_ESCAPE)
        assertNull(field)
        assertLines("a = 1  # one")
    }

    fun testAnEditIsAppliedOnceAndUndoneAtOnce() {
        openWithPane("a = 1", "b = 2")
        startAdding(0, "one").apply {
            press(KeyEvent.VK_ENTER)
            // Removing the field takes the focus away from it
            loseFocus()
        }
        assertLines("a = 1  # one", "b = 2")
        undo()
        assertLines("a = 1", "b = 2")
        redo()
        assertLines("a = 1  # one", "b = 2")
    }

    fun testFollowsTheLineWhenTextIsInsertedAbove() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3  # three", "d = 4")
        val edited = startEditing(2, "three (fixed)")
        change { it.insertString(0, "# Generated\n") }
        waitForRefresh()
        assertSame(edited, field)
        edited.press(KeyEvent.VK_ENTER)
        val added = startAdding(4, "four")
        change { it.insertString(0, "# Generated, too\n") }
        added.loseFocus()
        assertLines(
            "# Generated, too", "# Generated", "a = 1  # one", "b = 2  # two", "c = 3  # three (fixed)", "d = 4  # four",
        )
        assertWarnings()
    }

    fun testFollowsTheLineWhenTheFileIsReloaded() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3  # three", "d = 4")
        for (rename in listOf("x", "y")) {
            startEditing(2, "three ($rename)")
            reload("import $rename\nif a:\n    ${text.replace("a = 1", "$rename = 1").replace("\n", "\n    ")}")
            checkNotNull(field).press(KeyEvent.VK_ENTER)
            assertTrue(text, "c = 3  # three ($rename)" in text)
            reload("a = 1  # one\nb = 2  # two\nc = 3  # three\nd = 4")
        }
        startAdding(3, "four")
        reload("b = 2  # two\nd = 4\nc = 3  # three")
        checkNotNull(field).press(KeyEvent.VK_ENTER)
        assertLines("b = 2  # two", "d = 4  # four", "c = 3  # three")
        assertWarnings()
    }

    fun testFollowsALineMovedByCuttingAndPasting() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3  # three")
        val field = startEditing(0, "first")
        change {
            it.deleteString(0, it.getLineStartOffset(1))
            it.insertString(it.textLength, "\na = 1  # one")
        }
        field.press(KeyEvent.VK_ENTER)
        assertLines("b = 2  # two", "c = 3  # three", "a = 1  # first")
    }

    fun testCodeMayChangeInFrontOfAComment() {
        openWithPane("a = 1  # one", "b = 2")
        val field = startEditing(0, "first")
        change { it.replaceString(0, 5, "renamed = 1") }
        field.press(KeyEvent.VK_ENTER)
        assertLines("renamed = 1  # first", "b = 2")
    }

    fun testACommentChangedBySomebodyElseIsNotOverwritten() {
        openWithPane("a = 1  # one", "b = 2")
        val field = startEditing(0, "my text")
        change { it.replaceString(text.indexOf("one"), text.indexOf("one") + 3, "their text") }
        field.press(KeyEvent.VK_ENTER)
        assertNull(this.field)
        assertLines("a = 1  # their text", "b = 2")
        assertWarnings(LINE_CHANGED)
        copyFromWarning()
        assertEquals("my text", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
    }

    fun testTextForALineThatIsGoneCanBeCopied() {
        openWithPane("a = 1  # same", "b = 2", "a = 1  # same", "c = 3")
        startEditing(0, "my text")
        // The other line looks the same but is not the one that was edited
        change { it.deleteString(0, it.getLineStartOffset(1)) }
        checkNotNull(field).loseFocus()
        assertLines("b = 2", "a = 1  # same", "c = 3")
        assertWarnings(LINE_CHANGED)
        copyFromWarning()
        assertEquals("my text", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
    }

    fun testAFileThatWasEmptied() {
        openWithPane("a = 1  # one")
        startEditing(0, "my text")
        change { it.deleteString(0, it.textLength) }
        checkNotNull(field).loseFocus()
        assertLines("")
        assertWarnings(LINE_CHANGED)
    }

    fun testANewCommentIsOnlyAddedToTheCodeItWasWrittenFor() {
        for (code in listOf("b = 3", "b = 2  # added by somebody else", "\"\"\"b = 2")) {
            warnings.clear()
            openWithPane("a = 1", "b = 2", "c = 3")
            val field = startAdding(1, "two")
            change { it.replaceString(it.getLineStartOffset(1), it.getLineEndOffset(1), code) }
            field.press(KeyEvent.VK_ENTER)
            assertLines("a = 1", code, "c = 3")
            assertWarnings(LINE_CHANGED)
            SplitCommentController.disable(editor, persist = false)
        }
    }

    fun testSomebodyElseMadeTheSameChange() {
        openWithPane("a = 1  # one", "b = 2  # two")
        var field = startEditing(0, "first")
        change { it.replaceString(text.indexOf("one"), text.indexOf("one") + 3, "first") }
        field.press(KeyEvent.VK_ENTER)
        waitForRefresh()
        field = startEditing(1, "")
        change { it.deleteString(it.getLineStartOffset(1) + 5, it.textLength) }
        field.press(KeyEvent.VK_ENTER)
        assertLines("a = 1  # first", "b = 2")
        assertWarnings()
    }

    fun testUndoAndRedoWhileEditing() {
        openWithPane("a = 1  # one", "b = 2  # two")
        change { it.insertString(0, "import os\n") }
        waitForRefresh()
        val field = startEditing(2, "second")
        undo()
        redo()
        undo()
        field.press(KeyEvent.VK_ENTER)
        assertLines("a = 1  # one", "b = 2  # second")
        assertWarnings()
    }

    fun testUndoRemovingTheCommentWhileEditing() {
        openWithPane("a = 1", "b = 2  # two")
        change { it.insertString(5, "  # one") }
        waitForRefresh()
        var field = startEditing(0, "first")
        undo()
        redo()
        field.press(KeyEvent.VK_ENTER)
        assertLines("a = 1  # first", "b = 2  # two")
        undo()
        waitForRefresh()
        field = startEditing(0, "first")
        undo()
        field.press(KeyEvent.VK_ENTER)
        assertLines("a = 1", "b = 2  # two")
        assertWarnings(LINE_CHANGED)
    }

    fun testLeavingTheFieldUntouchedChangesNothing() {
        openWithPane("a = 1  #one")
        clickInPane(0)
        checkNotNull(field).press(KeyEvent.VK_ENTER)
        assertLines("a = 1  #one")
        clickInPane(0)
        change { it.replaceString(8, 11, "two") }
        checkNotNull(field).press(KeyEvent.VK_ENTER)
        assertLines("a = 1  #two")
        assertWarnings()
    }

    fun testClickingAnotherCommentSavesTheFirst() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3")
        val first = startEditing(0, "first")
        val second = startEditing(1, "second")
        // Reported only after the next field was opened
        first.loseFocus()
        assertSame(second, field)
        startAdding(2, "third")
        clickInPane(0)
        assertEquals("first", checkNotNull(field).text)
        assertLines("a = 1  # first", "b = 2  # second", "c = 3  # third")
    }

    fun testAClickOnAPaneThatIsNotUpToDateEditsNoOtherComment() {
        openWithPane("a = 1  # one", "b = 2  # two")
        change { it.insertString(0, "z = 0  # zero\n") }
        clickInPane(1)
        assertNull("The pane still shows `two` on this line", field)
        waitForRefresh()
        clickInPane(1)
        assertEquals("one", checkNotNull(field).text)
    }

    fun testFocusLeavingForAMenuOrAnotherWindowKeepsTheField() {
        openWithPane("a = 1  # one")
        val field = startEditing(0, "first")
        // The focus is on its way from the editor to the field
        (editor as EditorImpl).fireFocusGained()
        field.gainFocus()
        field.loseFocus(isTemporary = true)
        assertSame(field, this.field)
        assertLines("a = 1  # one")
        // It need not return to the field before it moves on to the code
        (editor as EditorImpl).fireFocusGained()
        assertNull(this.field)
        assertLines("a = 1  # first")
    }

    fun testClosingThePaneSavesTheText() {
        openWithPane("a = 1  # one", "b = 2")
        startEditing(0, "first")
        SplitCommentController.disable(editor, persist = false)
        assertLines("a = 1  # first", "b = 2")
        assertEquals("a = 1  # first", displayed(0))
    }

    fun testClosingTheFileSavesTheText() {
        EditorFactory.getInstance().addEditorFactoryListener(SemanticFoldingEditorFactoryListener(project), testRootDisposable)
        openWithPane("a = 1  # one", "b = 2")
        startEditing(0, "first")
        val document = document
        FileEditorManager.getInstance(project).closeFile(myFixture.file.virtualFile)
        assertTrue(editor.isDisposed)
        assertEquals("a = 1  # first\nb = 2", document.text)
        assertWarnings()
    }

    fun testClosingTheProjectSavesTheTextBeforeFilesAreSaved() {
        openWithPane("a = 1  # one", "b = 2")
        startEditing(0, "first")
        ApplicationManager.getApplication().messageBus.syncPublisher(ProjectCloseListener.TOPIC).projectClosingBeforeSave(project)
        assertLines("a = 1  # first", "b = 2")
    }

    fun testTheFileIsDeletedWhileEditing() {
        openWithPane("a = 1  # one")
        val field = startEditing(0, "first")
        WriteAction.run<Throwable> { myFixture.file.virtualFile.delete(this) }
        field.press(KeyEvent.VK_ENTER)
        assertWarnings(NOT_WRITABLE)
    }

    fun testReadOnlyFilesCannotBeEdited() {
        openWithPane("a = 1  # one", "b = 2")
        whileReadOnly {
            clickInPane(0)
            assertNull(field)
            clickInPane(1, count = 2)
            assertNull(field)
        }
        clickInPane(0)
        assertNotNull(field)
    }

    fun testAFileThatBecomesReadOnlyWhileEditing() {
        openWithPane("a = 1  # one")
        val field = startEditing(0, "first")
        whileReadOnly { field.press(KeyEvent.VK_ENTER) }
        assertLines("a = 1  # one")
        assertWarnings(NOT_WRITABLE)
        copyFromWarning()
        assertEquals("first", CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor))
    }

    fun testADocumentThatBecomesReadOnlyWhileEditing() {
        openWithPane("a = 1  # one")
        val field = startEditing(0, "first")
        document.setReadOnly(true)
        try {
            field.loseFocus()
            assertWarnings(NOT_WRITABLE)
            clickInPane(0)
            assertNull(this.field)
        } finally {
            document.setReadOnly(false)
        }
        assertLines("a = 1  # one")
    }

    fun testProtectedPartsOfADocumentAreLeftAlone() {
        openWithPane("a = 1  # one", "b = 2")
        val field = startEditing(0, "first")
        val guard = document.createGuardedBlock(0, text.indexOf("\n"))
        try {
            field.press(KeyEvent.VK_ENTER)
        } finally {
            document.removeGuardedBlock(guard)
        }
        assertLines("a = 1  # one", "b = 2")
        assertWarnings(NOT_WRITABLE)
    }

    fun testFoldingTheLineWhileEditing() {
        openWithPane("if ready:", "    go()  # one", "    stop()  # two", "wait()")
        val field = startEditing(1, "first")
        checkNotNull(editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)).collapseAll()
        assertEquals(1, cards().size)
        waitForRefresh()
        assertSame(field, this.field)
        field.press(KeyEvent.VK_ENTER)
        assertLines("if ready:", "    go()  # first", "    stop()  # two", "wait()")
    }

    fun testLinesWithACommentThatIsNotInThePaneDoNotGetASecondOne() {
        openWithPane("a = 1  # noqa", "# standalone", "b = 2")
        for (line in 0..1) {
            clickInPane(line, count = 2)
            assertNull(field)
            assertEquals(List(line + 1) { "This line already has a comment, which stays in the code." }, hints)
        }
        clickInPane(2, count = 2)
        assertNotNull(field)
    }

    fun testTheFieldStaysNextToItsLineAndInsideThePane() {
        openWithPane("a = 1  # one", "b = 2  # two", "c = 3")
        canvas.setSize(400, editor.lineHeight * 5)
        val field = startEditing(1, "second")
        assertEquals(editor.lineHeight, field.y)
        for ((inserted, row) in listOf("x\n" to 2, "x\n".repeat(20) to 4)) {
            change { it.insertString(0, inserted) }
            canvas.doLayout()
            assertEquals(editor.lineHeight * row, field.y)
        }
    }

    fun testHidingThePaneSavesTheText() {
        openWithPane("a = 1  # one")
        startEditing(0, "first")
        // Components are never showing in tests
        val event = HierarchyEvent(canvas, HierarchyEvent.HIERARCHY_CHANGED, canvas, canvas.parent, HierarchyEvent.SHOWING_CHANGED.toLong())
        canvas.hierarchyListeners.forEach { it.hierarchyChanged(event) }
        waitForRefresh()
        assertNull(field)
        assertLines("a = 1  # first")
    }

    fun testStandaloneComments() {
        SemanticUnderstandingSettings.getInstance().splitViewIncludeStandaloneComments = true
        try {
            openWithPane("if a:", "    # one", "    go()")
            val field = startEditing(1, "first")
            change { it.insertString(0, "\n") }
            field.press(KeyEvent.VK_ENTER)
            assertLines("", "if a:", "    # first", "    go()")
        } finally {
            SemanticUnderstandingSettings.getInstance().splitViewIncludeStandaloneComments = false
        }
    }

    private fun undo() = UndoManager.getInstance(project).undo(TextEditorProvider.getInstance().getTextEditor(editor))

    private fun redo() = UndoManager.getInstance(project).redo(TextEditorProvider.getInstance().getTextEditor(editor))

    /** Replaces the file behind the back of the IDE, as `git checkout` does. */
    private fun reload(text: String) {
        FileDocumentManager.getInstance().saveAllDocuments()
        WriteAction.run<Throwable> { myFixture.file.virtualFile.setBinaryContent(text.toByteArray()) }
        assertEquals(text, this.text)
        waitForRefresh()
    }

    private fun whileReadOnly(action: () -> Unit) {
        val file = myFixture.file.virtualFile
        WriteAction.run<Throwable> { file.isWritable = false }
        try {
            action()
        } finally {
            WriteAction.run<Throwable> { file.isWritable = true }
        }
    }

    private fun copyFromWarning() {
        val action = warnings.single().actions.single()
        assertEquals("Copy Text", action.templateText)
        Notification.fire(warnings.single(), action, null)
    }

    /** What the platform reports when the editor gets the focus, which no component has in tests. */
    private fun EditorImpl.fireFocusGained() {
        val listeners = EditorImpl::class.java.getDeclaredField("myFocusListeners").apply { isAccessible = true }.get(this) as List<*>
        listeners.forEach { (it as FocusChangeListener).focusGained(this as Editor) }
    }

    private companion object {
        const val LINE_CHANGED = "The comment was not saved because its line in sample.fakepy has been changed in the meantime."
        const val NOT_WRITABLE = "The comment could not be saved because sample.fakepy cannot be changed."
    }
}
