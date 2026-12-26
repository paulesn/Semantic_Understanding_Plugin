package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.EditorHintFixture
import com.semanticunderstanding.core.ui.SemanticCardDragHandler
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import java.awt.event.MouseEvent
import java.util.concurrent.CopyOnWriteArrayList

/** Exercises [SemanticFoldingController] on real fold regions. */
class SemanticFoldingPlatformTest : FakeLanguageTestCase() {

    private val source = """
        import os

        def load(path):
            # @step(io): Read file
            data = open(path)
            # @end
            try:
                return data
            finally:
                data.close()

        def run():
            for x in load("a"):
                print(x)
    """

    fun testCollapseAllAndExpandAll() {
        val controller = openWithController(source)
        controller.collapseAll()
        assertEquals(
            listOf("2-9 def load(path)", "3-5 Read file", "6-7 try", "11-13 def run()", "12-13 for x in load(\"a\")"),
            cards(),
        )

        controller.expandAll()
        assertEquals(emptyList<String>(), cards())
        // No built-in folding exists for this file type, so every block gets an expanded handle
        assertEquals(listOf(2 to 9, 3 to 5, 6 to 7, 11 to 13, 12 to 13), standardFolds().map { it.liveLines() })
        assertTrue(standardFolds().all { it.isExpanded })
    }

    fun testCollapsingAFoldHandleTurnsItIntoACard() {
        val controller = openWithController(source)
        controller.syncFolding()
        collapse(standardFolds().single { it.liveLines() == 11 to 13 })
        assertEquals(listOf("11-13 def run()"), cards())

        val card = SemanticFoldingController.findCard(myFixture.editor, 11, 13)!!
        controller.expandRegion(card)
        assertEquals(emptyList<String>(), cards())
        assertTrue(standardFolds().any { it.liveLines() == 11 to 13 })
    }

    fun testBlocksEndingTogetherAreCollapsedOneByOne() {
        for (end in listOf("\n", "")) {
            val controller = openWithController(source)
            WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.setText(source.trimIndent() + end) }
            controller.syncFolding()
            collapse(standardFolds().single { it.liveLines() == 12 to 13 })
            val inner = "12-13 for x in load(\"a\")"
            assertEquals(listOf(inner), cards())
            // Without a line below, there is no room for a fold that ends behind the card
            val handles = listOf(2 to 9, 3 to 5, 6 to 7) + if (end.isEmpty()) emptyList() else listOf(11 to 13)
            assertEquals(handles, standardFolds().map { it.liveLines() })
            if (end.isNotEmpty()) {
                collapse(standardFolds().single { it.liveLines() == 11 to 13 })
                assertEquals(listOf("11-13 def run()", inner), cards())
                controller.expandRegion(SemanticFoldingController.findCard(myFixture.editor, 11, 13)!!)
                assertEquals(listOf(inner), cards())
                assertEquals(handles, standardFolds().map { it.liveLines() })
            }
            controller.expandRegion(SemanticFoldingController.findCard(myFixture.editor, 12, 13)!!)
            assertEquals(listOf(2 to 9, 3 to 5, 6 to 7, 11 to 13, 12 to 13), standardFolds().map { it.liveLines() })
            controller.expandAll()
        }
    }

    fun testBlocksEndingTogetherAreCollapsedAtOnce() {
        val controller = openWithController(source)
        controller.syncFolding()
        val folds = standardFolds().filter { it.liveLines().second == 13 }.sortedByDescending { it.startOffset }
        myFixture.editor.foldingModel.runBatchFoldingOperation { folds.forEach { it.isExpanded = false } }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(listOf("11-13 def run()", "12-13 for x in load(\"a\")"), cards())
    }

    fun testABlockRightBelowAnotherOneCanBeCollapsed() {
        val controller = openWithController("for a in b:\n    if a:\n        go()\nfor c in d:\n    stop()\n")
        controller.syncFolding()
        collapse(standardFolds().single { it.liveLines() == 1 to 2 })
        collapse(standardFolds().single { it.liveLines() == 3 to 4 })
        assertEquals(listOf("1-2 if a", "3-4 for c in d"), cards())
    }

    fun testRefreshBetweenCollapsingAHandleAndItsConversionKeepsTheCard() {
        val controller = openWithController(source)
        controller.syncFolding()
        val handle = standardFolds().single { it.liveLines() == 11 to 13 }
        myFixture.editor.foldingModel.runBatchFoldingOperation { handle.isExpanded = false }

        // A background refresh runs before the queued conversion
        controller.syncFolding()
        assertEquals(listOf("11-13 def run()"), cards())

        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(listOf("11-13 def run()"), cards())
    }

    fun testLanguagePreparesInTheBackgroundBeforeFoldsAreRefreshed() {
        val onUiThread = CopyOnWriteArrayList<Boolean>()
        onPrepare = { onUiThread.add(ApplicationManager.getApplication().isDispatchThread) }
        openWithController(source)

        PlatformTestUtil.waitWithEventsDispatching("folds were not refreshed", { standardFolds().isNotEmpty() }, 10)
        assertTrue("prepare() was not called", onUiThread.isNotEmpty())
        assertFalse("prepare() ran on the UI thread", true in onUiThread)
    }

    fun testOnlyBodyFoldsOfABlockCountAsItsHandle() {
        val controller = openWithController(
            """
            def defaults():
                x = 1
                return {
                    "a": x,
                }

            try:
                pass
            """,
        )
        // Folds an IDE would create: a dict literal ending with the function, and the body of `try`
        val document = myFixture.editor.document
        myFixture.editor.foldingModel.runBatchFoldingOperation {
            for ((startLine, endLine) in listOf(2 to 4, 6 to 7)) {
                myFixture.editor.foldingModel.addFoldRegion(
                    document.getLineEndOffset(startLine) - 1,
                    document.getLineEndOffset(endLine),
                    "...",
                )
            }
        }
        controller.syncFolding()
        // The function needs a handle of its own; the ERROR block does not although `@step(error)` would
        assertEquals(listOf(0 to 4, 2 to 4, 6 to 7), standardFolds().map { it.liveLines() })

        collapse(standardFolds().single { it.liveLines() == 2 to 4 })
        assertEquals("Folding the dict must not collapse the function", emptyList<String>(), cards())
        collapse(standardFolds().single { it.liveLines() == 6 to 7 })
        assertEquals(listOf("6-7 try"), cards())
    }

    fun testAFoldOfTheFirstBranchStandsForTheWholeStatement() {
        val controller = openWithController("start()\ntry:\n    prepare()\n    go()\nexcept Error:\n    stop()\nfinally:\n    end()\n")
        val statement = SemanticFoldingController.currentBlocks(myFixture.editor).single { it.startLine == 1 }
        addFold(1, statement.endLine - 1)
        controller.syncFolding()
        collapse(standardFolds().single { it.liveLines() == 1 to statement.endLine - 1 })
        assertEquals(listOf("1-${statement.endLine} ${statement.summary}"), cards())
    }

    fun testFoldsTheIdeCollapsesOnItsOwnAreNoCards() {
        openWithController("def run():\n    go()\n    stop()\n").syncFolding()
        val editor = myFixture.editor
        editor.foldingModel.runBatchFoldingOperation { newFold(0, 1).isExpanded = false }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(emptyList<String>(), cards())

        val fold = standardFolds().single { it.liveLines() == 0 to 1 }
        assertFalse(fold.isExpanded)
        editor.foldingModel.runBatchFoldingOperation { fold.isExpanded = true }
        collapse(fold)
        assertEquals(listOf("0-2 def run()"), cards())
    }

    fun testAFoldOfCommentsBetweenTwoStepsDoesNotKeepThemFromBeingCollapsed() {
        val controller = openWithController(
            """
            # @step: First
            # Goes
            go()
            # @end

            # @step: Second
            # Stops
            stop()
            # @end
            """,
        )
        myFixture.editor.foldingModel.runBatchFoldingOperation {
            myFixture.editor.foldingModel.allFoldRegions.forEach { myFixture.editor.foldingModel.removeFoldRegion(it) }
        }
        addFold(0, 1)
        addFold(3, 6)
        controller.syncFolding()
        assertEquals(listOf(0 to 3, 0 to 1, 5 to 8), standardFolds().map { it.liveLines() })

        // The arrow is that of the shorter fold
        collapse(standardFolds().single { it.liveLines() == 0 to 1 })
        collapse(standardFolds().single { it.liveLines() == 5 to 8 })
        assertEquals(listOf("0-3 First", "5-8 Second"), cards())
    }

    fun testAHandleBelowAFoldedCommentBecomesACard() {
        val controller = openWithController("# Loads\n# everything\ndef load():\n    go()\n    stop()\n")
        val block = SemanticFoldingController.currentBlocks(myFixture.editor).single()
        addFold(0, 1)
        controller.syncFolding()
        val handle = standardFolds().single { it.liveLines() == 2 to 4 }

        // A refresh that runs before the queued conversion must not lose the click
        myFixture.editor.foldingModel.runBatchFoldingOperation { handle.isExpanded = false }
        controller.syncFolding()
        assertEquals(listOf("${block.startLine}-4 ${block.summary}"), cards())
    }

    /** Adds a fold like the IDE does for code between brackets or for comments. */
    private fun addFold(startLine: Int, endLine: Int) =
        myFixture.editor.foldingModel.runBatchFoldingOperation { newFold(startLine, endLine) }

    private fun newFold(startLine: Int, endLine: Int): FoldRegion {
        val document = myFixture.editor.document
        val start = document.getLineEndOffset(startLine) - 1
        return myFixture.editor.foldingModel.addFoldRegion(start, document.getLineEndOffset(endLine), "...")!!
    }

    fun testCollapsedStateIsPersisted() {
        val controller = openWithController(source)
        controller.collapseRange(6, 7)
        controller.collapseRange(3, 5)
        assertEquals(listOf("3-5 Read file", "6-7 try"), cards())

        // Reopen the editor
        myFixture.editor.foldingModel.runBatchFoldingOperation {
            myFixture.editor.foldingModel.allFoldRegions.forEach { myFixture.editor.foldingModel.removeFoldRegion(it) }
        }
        Disposer.dispose(controller)
        insertLine(0, "import sys")
        val reopened = attachController()
        reopened.syncFolding()
        assertEquals(listOf("4-6 Read file", "7-8 try"), cards())

        reopened.expandAll()
        Disposer.dispose(reopened)
        attachController().syncFolding()
        assertEquals(emptyList<String>(), cards())
    }

    fun testCardsStayCollapsedWhileCodeAboveThemChanges() {
        val controller = openWithController(source)
        controller.collapseRange(11, 13)
        val renderer = SemanticFoldingController.collapsedCards(myFixture.editor).single().renderer as SemanticCardFoldRenderer
        renderer.isGenerating = true

        insertLine(0, "import sys")
        controller.syncFolding()
        assertEquals(listOf("12-14 def run()"), cards())
        val refreshed = SemanticFoldingController.collapsedCards(myFixture.editor).single().renderer as SemanticCardFoldRenderer
        assertTrue("A running generation must stay visible", refreshed.isGenerating)
    }

    fun testCardStaysCollapsedWhenALeadingCommentAppears() {
        val controller = openWithController("if ready:\n    go()\n    stop()")
        controller.collapseRange(0, 2)
        insertLine(0, "# Starts the engine")
        controller.syncFolding()
        assertEquals(listOf("0-3 Starts the engine"), cards())
    }

    fun testACommentBeingWrittenAboveACardStaysVisible() {
        openWithController("a = 1\n\nif ready:\n    go()\n    stop()").collapseRange(2, 4)
        val editor = myFixture.editor
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(1))
        for (word in listOf("# Starts", " the", " engine")) {
            myFixture.type(word)
            waitForRefresh()
            assertEquals(listOf("2-4 if ready"), cards())
        }
        assertEquals("a = 1\n# Starts the engine\nif ready:\n    go()\n    stop()", editor.document.text)

        editor.caretModel.moveToOffset(0)
        waitForRefresh()
        assertEquals(listOf("1-4 Starts the engine"), cards())
    }

    fun testACommentBeingWrittenStaysVisibleIfAnotherCaretIsInTheCard() {
        val controller = openWithController("a = 1\n\nif ready:\n    go()\n    stop()")
        controller.collapseRange(2, 4)
        val editor = myFixture.editor
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(1))
        myFixture.type("# Starts")
        myFixture.performEditorAction("EditorCloneCaretBelow")
        val carets = editor.caretModel.allCarets.map { it.offset }
        assertEquals(2, carets.size)
        controller.syncFolding()
        assertEquals(listOf("2-4 if ready"), cards())
        assertEquals(carets, editor.caretModel.allCarets.map { it.offset })
    }

    fun testACommentAboveACardDoesNotCollapseTheBlockAroundIt() {
        val controller = openWithController("start()\nif a:\n    go()\n    if b:\n        stop()\nend()\n")
        controller.collapseRange(3, 4)
        val editor = myFixture.editor
        editor.caretModel.moveToOffset(editor.document.getLineEndOffset(2))
        myFixture.type("\n    # Second")
        waitForRefresh()
        assertEquals(listOf("4-5 if b"), cards())
        editor.caretModel.moveToOffset(0)
        waitForRefresh()
        assertEquals(listOf("3-5 Second"), cards())
    }

    fun testACardThatWasCutReturnsWhereItIsPasted() {
        val controller = openWithController(source)
        controller.collapseRange(6, 7)
        controller.collapseRange(11, 13)
        val document = myFixture.editor.document
        val code = document.text.substring(document.getLineStartOffset(11))
        WriteCommandAction.runWriteCommandAction(project) { document.deleteString(document.textLength - code.length, document.textLength) }
        controller.syncFolding()
        assertEquals(listOf("6-7 try"), cards())

        insertLine(2, code + "\n")
        controller.syncFolding()
        assertEquals(listOf("2-4 def run()", "10-11 try"), cards())
    }

    fun testCardsReturnWhenTheWholeTextIsReplaced() {
        val controller = openWithController(source)
        controller.syncFolding()
        controller.collapseRange(2, 9)
        controller.collapseRange(6, 7)
        controller.collapseRange(11, 13)
        val document = myFixture.editor.document
        val changed = document.text.replace("import os", "import sys").replace("print(x)", "show(x)")
        WriteCommandAction.runWriteCommandAction(project) { document.setText(changed) }
        assertEquals(emptyList<String>(), cards())
        controller.syncFolding()
        assertEquals("Code that was changed is shown", listOf("2-9 def load(path)", "6-7 try"), cards())
    }

    fun testACardThatIsDeletedAndRestoredBeforeTheRefreshReturns() {
        val controller = openWithController(source)
        controller.syncFolding()
        controller.collapseRange(6, 7)
        val card = SemanticFoldingController.collapsedCards(myFixture.editor).single()
        val (offset, code) = card.startOffset to card.document.getText(card.textRange)
        WriteCommandAction.runWriteCommandAction(project) { card.document.deleteString(offset, offset + code.length) }
        assertEquals(emptyList<String>(), cards())
        WriteCommandAction.runWriteCommandAction(project) { card.document.insertString(offset, code) }
        controller.syncFolding()
        assertEquals(listOf("6-7 try"), cards())
    }

    fun testCardsReturnEvenIfAnotherOneIsExpandedOrCollapsedBeforeTheRefresh() {
        val functions = listOf("one", "two", "three", "four").map { "def $it():\n    return $it\n" }
        val source = functions.joinToString("\n") { "${it}x = 1\n" }
        for (action in listOf("expand", "navigate", "collapse", "fold")) {
            val controller = openWithController(source)
            controller.syncFolding()
            for (line in listOf(0, 4, 8)) controller.collapseRange(line, line + 1)
            val editor = myFixture.editor
            // The text between the first and the last change is replaced
            val changed = editor.document.text.replaceFirst("x = 1", "x = 2").replace("three\nx = 1", "three\nx = 3")
            WriteCommandAction.runWriteCommandAction(project) { editor.document.setText(changed) }
            assertEquals(listOf("0-1 def one()"), cards())
            when (action) {
                "expand" -> controller.expandRegion(SemanticFoldingController.collapsedCards(editor).single())
                "navigate" -> editor.caretModel.moveToOffset(changed.indexOf("return"))
                "collapse" -> controller.collapseRange(12, 13)
                "fold" -> collapse(standardFolds().single { it.liveLines() == 12 to 13 })
            }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            controller.syncFolding()
            val isCollapsing = action == "collapse" || action == "fold"
            val expected = listOf("4-5 def two()", "8-9 def three()")
            assertEquals(action, if (isCollapsing) listOf("0-1 def one()") + expected + "12-13 def four()" else expected, cards())
            controller.expandAll()
        }
    }

    fun testDeletingACardSparesOthersWithTheSameLabel() {
        for (code in listOf("go()", "stop()")) for (collapsed in listOf(1, 4, 7)) {
            val block = "try:\n    go()\n"
            val controller = openWithController("a = 1\n${block}b = 1\n${block}c = 1\n${block}d = 1")
            controller.syncFolding()
            val editor = myFixture.editor
            controller.collapseRange(collapsed, collapsed + 1)
            val card = SemanticFoldingController.collapsedCards(editor).single()
            editor.selectionModel.setSelection(card.startOffset, card.endOffset + 1)
            myFixture.performEditorAction(IdeActions.ACTION_EDITOR_DELETE)
            controller.syncFolding()
            assertEquals("deleted $collapsed", emptyList<String>(), cards())

            insertLine(0, "try:\n    $code")
            controller.syncFolding()
            assertEquals("deleted $collapsed, added $code", emptyList<String>(), cards())
            controller.expandAll()
        }
    }

    fun testCodeExpandedByTheUserStaysExpandedWhenItReturns() {
        val controller = openWithController(source)
        controller.collapseRange(11, 13)
        controller.expandAll()
        val document = myFixture.editor.document
        val code = document.text.substring(document.getLineStartOffset(11))
        WriteCommandAction.runWriteCommandAction(project) { document.deleteString(document.textLength - code.length, document.textLength) }
        controller.syncFolding()
        insertLine(2, code + "\n")
        controller.syncFolding()
        assertEquals(emptyList<String>(), cards())
    }

    fun testDraggingACardBelowAnotherOneMakesItASibling() {
        val controller = openWithController(
            """
            class A:
                size = 0

                def one(self):
                    return 1

            def top():
                return 2

            def last():
                return 3
            """,
        )
        controller.collapseRange(3, 4)
        controller.collapseRange(6, 7)
        val handler = SemanticCardDragHandler(myFixture.editor)
        Disposer.register(testRootDisposable, handler)
        assertNull(handler.moveBlock(SemanticFoldingController.findCard(myFixture.editor, 3, 4)!!, DropTarget(8, scopeLine = 6)))

        assertEquals(
            """
            class A:
                size = 0

            def top():
                return 2

            def one(self):
                return 1

            def last():
                return 3
            """.trimIndent(),
            myFixture.editor.document.text,
        )
        assertEquals(listOf("3-4 def top()", "6-7 def one(self)"), cards())
    }

    fun testDraggingACardTakesTheCommentAlongThatWasJustWrittenAboveIt() {
        val controller = openWithController("start()\n\nif a:\n    go()\n\nif b:\n    stop()")
        controller.collapseRange(5, 6)
        val editor = myFixture.editor
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(4))
        myFixture.type("\n# Second")
        controller.syncFolding()
        assertEquals(listOf("6-7 if b"), cards())
        val handler = SemanticCardDragHandler(editor)
        Disposer.register(testRootDisposable, handler)
        assertNull(handler.moveBlock(SemanticFoldingController.collapsedCards(editor).single(), DropTarget(2, scopeLine = null)))
        assertEquals("start()\n\n# Second\nif b:\n    stop()\n\nif a:\n    go()", editor.document.text)
        assertEquals(listOf("2-4 Second"), cards())
    }

    fun testDraggingACardLeavesCaretsAndMarkersInOtherCode() {
        val (first, between, last) = listOf("if a:\n    go()\n    stop()", "x = 10\n\ny = 20", "if b:\n    wait()")
        for ((collapsed, target) in listOf(0 to 10, 8 to 0)) {
            val controller = openWithController("$first\n\n$between\n\n$last\n\nend = 1")
            controller.collapseRange(collapsed, if (collapsed == 0) 2 else 9)
            val editor = myFixture.editor
            val document = editor.document
            val (ten, twenty) = document.text.indexOf("10") to document.text.indexOf("20")
            val marker = document.createRangeMarker(ten, twenty + 2)
            editor.caretModel.moveToOffset(ten)
            editor.caretModel.addCaret(editor.offsetToVisualPosition(twenty + 2))
            editor.caretModel.primaryCaret.setSelection(twenty, twenty + 2)
            val handler = SemanticCardDragHandler(editor)
            Disposer.register(testRootDisposable, handler)
            assertNull(handler.moveBlock(SemanticFoldingController.collapsedCards(editor).single(), DropTarget(target, scopeLine = null)))

            val moved = if (collapsed == 0) "$between\n\n$last\n\n$first" else "$last\n\n$first\n\n$between"
            assertEquals("$moved\n\nend = 1", document.text)
            assertEquals("x = 10\n\ny = 20".substring(4), document.getText(marker.textRange))
            assertEquals(listOf("10", "20"), listOf(document.text.substring(editor.caretModel.allCarets.first().offset).take(2), editor.selectionModel.selectedText))
            assertEquals(1, cards().size)
            controller.expandAll()
        }
    }

    fun testACaretAtACardIsDraggedAlong() {
        val source = "if a:\n    go()\n\nx = 1\n\nif b:\n    wait()"
        val controller = openWithController(source)
        val editor = myFixture.editor
        editor.caretModel.moveToOffset(source.indexOf("go"))
        controller.collapseRange(0, 1)
        val handler = SemanticCardDragHandler(editor)
        Disposer.register(testRootDisposable, handler)
        assertNull(handler.moveBlock(SemanticFoldingController.collapsedCards(editor).single(), DropTarget(5, scopeLine = null)))
        assertEquals("x = 1\n\nif a:\n    go()\n\nif b:\n    wait()", editor.document.text)
        assertEquals(listOf("2-3 if a"), cards())
        assertEquals(editor.document.text.indexOf("if a"), editor.caretModel.offset)

        // The platform first returns to the caret of the change if that was moved since
        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals(source, editor.document.text)
        controller.syncFolding()
        assertEquals(listOf("0-1 if a"), cards())
        assertEquals(0, editor.caretModel.offset)
    }

    fun testDroppingACardIntoAStatementExplainsWhyItStays() {
        val source = "if ready:\n    go()\n# Not yet\nelse:\n    wait()\nfor item in queue:\n    run(item)"
        openWithController(source).collapseRange(5, 6)
        val editor = myFixture.editor
        val handler = SemanticCardDragHandler(editor)
        Disposer.register(testRootDisposable, handler)
        val hints = EditorHintFixture(testRootDisposable)

        val card = SemanticFoldingController.collapsedCards(editor).single()
        assertTrue(handler.tryStartDrag(card, editor.logicalPositionToXY(LogicalPosition(2, 0))))
        val release = MouseEvent(editor.contentComponent, MouseEvent.MOUSE_RELEASED, 0, 0, 0, 0, 1, false)
        handler.onMouseReleased(EditorMouseEvent(editor, release, EditorMouseEventArea.EDITING_AREA))

        assertEquals(source, editor.document.text)
        assertEquals(listOf("5-6 for item in queue"), cards())
        val hint = hints.currentHintText.orEmpty()
        assertTrue(hint, "A block cannot be placed there because it would split a statement." in hint)
    }

    /** Pauses for long enough that the cards follow the edits. */
    private fun waitForRefresh() {
        val end = System.currentTimeMillis() + 500
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private fun standardFolds(): List<FoldRegion> =
        myFixture.editor.foldingModel.allFoldRegions.filter { it !is CustomFoldRegion }

    private fun collapse(region: FoldRegion) {
        myFixture.editor.foldingModel.runBatchFoldingOperation { region.isExpanded = false }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    private fun insertLine(line: Int, text: String) {
        val document = myFixture.editor.document
        WriteCommandAction.runWriteCommandAction(project) {
            document.insertString(document.getLineStartOffset(line), "$text\n")
        }
    }
}
