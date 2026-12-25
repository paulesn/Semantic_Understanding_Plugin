package com.semanticunderstanding.core.editor

import com.intellij.find.FindManager
import com.intellij.find.FindModel
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.EditorMouseFixture
import com.intellij.openapi.editor.impl.EditorImpl

/** Moves the caret to and past collapsed cards. */
class CardNavigationTest : FakeLanguageTestCase() {

    private val source = """
        import os and more

        def load(path):
            data = open(path)
            for x in data:
                print(x)
            return x

        load("a") and more
    """

    private val editor get() = myFixture.editor
    private val text get() = editor.document.text

    fun testNavigatingIntoACardExpandsIt() {
        val controller = openWithController(source)
        for (target in listOf("path", "open(", "return")) {
            controller.collapseRange(2, 6)
            editor.caretModel.moveToOffset(0)
            navigateTo(text.indexOf(target))
            assertCaretAt(text.indexOf(target), emptyList())
        }
    }

    fun testNavigatingExpandsNestedCardsAroundTheTargetOnly() {
        val controller = openWithController(source)
        controller.collapseAll()
        navigateTo(text.indexOf("open("))
        assertCaretAt(text.indexOf("open("), listOf("4-5 for x in data"))

        controller.collapseAll()
        navigateTo(text.indexOf("print("))
        assertCaretAt(text.indexOf("print("), emptyList())

        // Links in stack traces lead to the start of a line
        controller.collapseAll()
        OpenFileDescriptor(project, myFixture.file.virtualFile, 4, 0).navigateIn(editor)
        assertCaretAt(editor.document.getLineStartOffset(4), emptyList())
    }

    fun testNavigatingToTheVeryEndOfHiddenCodeExpandsTheCard() {
        openWithController(source).collapseRange(2, 6)
        val end = text.indexOf("return x") + "return x".length
        navigateTo(end)
        assertCaretAt(end, emptyList())
    }

    fun testFoundTextIsSelectedRatherThanTheWholeCard() {
        openWithController(source).collapseRange(2, 6)
        val query = FindModel().apply { stringToFind = "return x" }
        FindManager.getInstance(project).setFindNextModel(query)
        myFixture.performEditorAction(IdeActions.ACTION_FIND_NEXT)
        assertEquals("return x", editor.selectionModel.selectedText)
        assertEquals(emptyList<String>(), cards())
    }

    fun testSelectingTheNextOccurrenceExpandsTheCard() {
        openWithController("def b():\n    return a\n\nload(a)\ndef load(path):\n    return 1\n\n").collapseRange(4, 5)
        val offset = text.indexOf("load(a)")
        editor.selectionModel.setSelection(offset, offset + "load".length)
        editor.caretModel.moveToOffset(offset + "load".length)
        myFixture.performEditorAction("SelectNextOccurrence")
        assertEquals(emptyList<String>(), cards())
        assertEquals(listOf("load", "load"), editor.caretModel.allCarets.map { it.selectedText })
    }

    fun testSelectingAllOccurrencesExpandsTheirCardsAtOnce() {
        val functions = (1..30).joinToString("\n\n") { "def f$it(path):\n    x = 1\n    return token" }
        val controller = openWithController("$functions\n\ntoken = 2\n")
        waitForScheduledRefresh()
        controller.collapseAll()
        val offset = text.indexOf("token = 2")
        editor.caretModel.moveToOffset(offset)
        editor.selectionModel.setSelection(offset, offset + "token".length)
        val analyses = countAnalyses {
            myFixture.performEditorAction("SelectAllOccurrences")
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        }
        assertEquals(List(31) { "token" }, editor.caretModel.allCarets.map { it.selectedText })
        assertEquals(emptyList<String>(), cards())
        assertTrue("$analyses analyses for 30 cards", analyses <= 1)
        assertEquals("Every block has a handle again", 30, editor.foldingModel.allFoldRegions.size)
        controller.syncFolding()
        assertEquals(emptyList<String>(), cards())
        assertEquals(emptySet<String>(), FoldStatePersistenceService.getInstance(project).run { state.collapsedKeysByFile.keys })
    }

    fun testCollapsingDoesNotExpand() {
        val controller = openWithController(source)
        editor.caretModel.moveToOffset(text.indexOf("print("))
        controller.collapseAll()
        controller.syncFolding()
        assertCaretAt(text.indexOf("def load"), listOf("2-6 def load(path)", "4-5 for x in data"))

        controller.expandAll()
        assertCaretAt(text.indexOf("print("), emptyList())
        val handle = editor.foldingModel.allFoldRegions.single { it !is CustomFoldRegion && it.liveLines() == 2 to 6 }
        editor.foldingModel.runBatchFoldingOperation { handle.isExpanded = false }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertCaretAt(text.indexOf("def load"), listOf("2-6 def load(path)"))
    }

    fun testKeysMovePastACard() {
        openWithController(source).collapseRange(2, 6)
        val below = text.indexOf("load(\"a\")")
        val moves = mapOf(
            "EditorDown" to 10, "EditorRight" to 18, "EditorNextWord" to 19, "EditorPageDown" to 10,
            "EditorUp" to below + 12, "EditorLeft" to below, "EditorPreviousWord" to below, "EditorPageUp" to below + 12,
            "EditorDownWithSelection" to 10, "EditorUpWithSelection" to below + 12, "EditorCloneCaretBelow" to 10,
        )
        for ((action, offset) in moves) {
            editor.caretModel.removeSecondaryCarets()
            editor.caretModel.moveToOffset(offset)
            repeat(4) {
                myFixture.performEditorAction(action)
                assertEquals("$action, ${it + 1} times", listOf("2-6 def load(path)"), cards())
            }
        }
    }

    fun testClickingNextToACardDoesNotExpandIt() {
        openWithController(source).collapseRange(2, 6)
        EditorTestUtil.setEditorVisibleSize(editor, 1000, 100)
        val card = SemanticFoldingController.collapsedCards(editor).single() as CustomFoldRegion
        val location = card.location!!
        val mouse = EditorMouseFixture(editor as EditorImpl)
        mouse.clickAtXY(location.x + card.widthInPixels + 20, location.y + card.heightInPixels / 2)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertCaretAt(card.startOffset, listOf("2-6 def load(path)"))
    }

    fun testOpeningAFileInsideOfABlockThatWasCollapsed() {
        val controller = openWithController(source)
        controller.collapseAll()
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions.forEach { editor.foldingModel.removeFoldRegion(it) }
        }
        Disposer.dispose(controller)

        val target = text.indexOf("open(")
        navigateTo(target)
        attachController().syncFolding()
        assertCaretAt(target, listOf("4-5 for x in data"))
    }

    private fun navigateTo(offset: Int) = OpenFileDescriptor(project, myFixture.file.virtualFile, offset).navigateIn(editor)

    /** Also after the refresh triggered by expanding, when the platform has finished as well. */
    private fun assertCaretAt(offset: Int, cards: List<String>) {
        assertEquals(cards, cards())
        editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!.syncFolding()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(offset, editor.caretModel.offset)
        assertEquals(cards, cards())
    }
}
