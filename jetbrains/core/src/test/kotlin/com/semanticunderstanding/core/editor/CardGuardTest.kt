package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.testFramework.PlatformTestUtil
import com.semanticunderstanding.testing.PluginDescriptor
import java.awt.datatransfer.StringSelection

/** Presses keys next to cards, with the handlers registered in `plugin.xml`. */
class CardGuardTest : FakeLanguageTestCase() {

    private val function = "def load(path):\n    x = 1\n    return x"
    private val betweenBlankLines = "a = 0\n\n$function\n\nz = 3\n"
    private val betweenCode = "a = 0\n$function\nz = 3\n"
    private val indentedFunction = function.prependIndent("    ")
    private val inBlock = "if a:\n\n$indentedFunction\n\n    z = 3\n"

    private val editor get() = myFixture.editor
    private val text get() = editor.document.text

    override fun setUp() {
        super.setUp()
        PluginDescriptor.registerEditorHandlers(testRootDisposable)
    }

    fun testAllGuardedActionsExist() {
        val actions = PluginDescriptor.handledEditorActions()
        assertTrue(actions.isNotEmpty())
        for (id in actions) {
            assertTrue(id, ActionManager.getInstance().getAction(id) is EditorAction)
        }
    }

    fun testNoKeyChangesHiddenCode() {
        val keys = PluginDescriptor.handledEditorActions() + listOf("q", "}", " ", IdeActions.ACTION_EDITOR_DUPLICATE, "EditorDuplicateLines")
        for ((source, code) in listOf(betweenBlankLines to function, betweenCode to function, inBlock to indentedFunction)) {
            val start = source.indexOf(code)
            val end = start + code.length
            for (key in keys) for (offset in listOf(start - 2, start - 1, start, end, end + 1, end + 2)) {
                open(source, offset)
                press(key)
                val case = "$key at $offset of ${source.replace('\n', '|')}"
                val isExpanded = cards().isEmpty()
                assertTrue("$case made it ${text.replace('\n', '|')}", if (isExpanded) text == source else "\n$code\n" in "\n$text")
            }
        }
    }

    fun testDeletingExpandsACardFirst() {
        val belowCard = betweenBlankLines.indexOf(function) + function.length + 1
        for (key in listOf("EditorBackSpace", "EditorKillToWordStart", "EditorCutLineBackward")) assertExpandsFirst(key, betweenBlankLines, belowCard)
        val belowTightCard = betweenCode.indexOf("z = 3")
        for (key in listOf("EditorBackSpace", "EditorHungryBackSpace", "EditorDeleteToWordStart", "EditorDeleteToLineStart")) {
            assertExpandsFirst(key, betweenCode, belowTightCard)
        }
        val aboveTightCard = betweenCode.indexOf("\ndef")
        for (key in listOf("EditorDelete", "EditorDeleteToWordEnd", "EditorDeleteToLineEnd", "EditorCutLineEnd", "EditorJoinLines")) {
            assertExpandsFirst(key, betweenCode, aboveTightCard)
        }
    }

    fun testChangingTheLineOfACardExpandsItFirst() {
        val keys = listOf(
            "EditorDelete", "EditorDeleteToWordEnd", "EditorDeleteToLineEnd", "EditorDeleteLine", "EditorCut", "EditorJoinLines",
            "MoveLineUp", "MoveLineDown", "q", "EditorTab", "EditorToggleCase", "EditorStartNewLine",
        )
        for (key in keys) assertExpandsFirst(key, betweenBlankLines, betweenBlankLines.indexOf(function))
    }

    fun testMovingALineIntoACardExpandsItFirst() {
        assertExpandsFirst("MoveLineUp", betweenCode, betweenCode.indexOf("z = 3"))
        assertExpandsFirst("MoveLineDown", betweenCode, 0)
    }

    fun testDeletingRightAfterCollapsing() {
        val controller = openWithController(betweenBlankLines)
        val source = text
        val caret = text.indexOf("x = 1") + 2
        editor.caretModel.moveToOffset(caret)
        controller.collapseAll()
        press("EditorDelete")
        assertEquals(source, text)
        assertEquals(emptyList<String>(), cards())
        assertEquals("The caret returns to where it was", caret, editor.caretModel.offset)
    }

    fun testEditsThatSpareHiddenCodeLeaveTheCardAlone() {
        val start = betweenBlankLines.indexOf(function)
        assertKeepsCard("EditorDelete", start - 1, "a = 0\n$function\n\nz = 3\n")
        assertKeepsCard("EditorBackSpace", start, "a = 0\n$function\n\nz = 3\n")
        assertKeepsCard("EditorBackSpace", betweenBlankLines.indexOf("z = 3"), "a = 0\n\n$function\nz = 3\n")
        assertKeepsCard("EditorDeleteLine", start - 1, "a = 0\n$function\n\nz = 3\n")
        assertKeepsCard("EditorEnter", start, "a = 0\n\n\n$function\n\nz = 3\n")
        assertKeepsCard("q", start - 1, "a = 0\nq\n$function\n\nz = 3\n")
        assertKeepsCard(IdeActions.ACTION_EDITOR_DUPLICATE, start, "a = 0\n\n$function\n$function\n\nz = 3\n")
    }

    fun testCompleteLinesArePastedAboveACard() {
        CopyPasteManager.getInstance().setContents(StringSelection("b = 1\n"))
        assertKeepsCard("EditorPaste", betweenBlankLines.indexOf(function), "a = 0\n\nb = 1\n$function\n\nz = 3\n")
        CopyPasteManager.getInstance().setContents(StringSelection("b"))
        assertExpandsFirst("EditorPaste", betweenBlankLines, betweenBlankLines.indexOf(function))
    }

    fun testALinePastedOverTheLineBreakBehindACardExpandsItFirst() {
        CopyPasteManager.getInstance().setContents(StringSelection("b = 1\n"))
        val end = betweenBlankLines.indexOf(function) + function.length
        open(betweenBlankLines, end + 1)
        editor.selectionModel.setSelection(end, end + 1)
        press("EditorPaste")
        assertEquals(betweenBlankLines, text)
        assertEquals(emptyList<String>(), cards())
    }

    fun testALinePastedAtSeveralCaretsExpandsACardFirst() {
        CopyPasteManager.getInstance().setContents(StringSelection("b = 1\n"))
        open(betweenBlankLines, 0)
        editor.caretModel.addCaret(editor.offsetToVisualPosition(betweenBlankLines.indexOf(function)))
        SemanticFoldingController.collapseRange(editor, 2, 4)
        assertEquals(2, editor.caretModel.caretCount)
        press("EditorPaste")
        assertEquals(betweenBlankLines, text)
        assertEquals(emptyList<String>(), cards())
    }

    fun testReplacingASelectionInFrontOfACardExpandsItFirst() {
        val start = betweenBlankLines.indexOf(function)
        for (key in listOf("EditorCutLineEnd", "EditorTab", "EditorEnter", "q")) for (selectionStart in listOf(0, 2, start - 1)) {
            open(betweenBlankLines, start)
            editor.selectionModel.setSelection(selectionStart, start)
            press(key)
            assertEquals("$key over $selectionStart-$start", betweenBlankLines, text)
            assertEquals("$key over $selectionStart-$start", emptyList<String>(), cards())
        }
    }

    fun testOverwritingExpandsACardFirst() {
        open(betweenBlankLines, betweenBlankLines.indexOf(function))
        val editor = editor as EditorEx
        editor.isInsertMode = false
        try {
            press("q")
            assertEquals(betweenBlankLines, text)
            assertEquals(emptyList<String>(), cards())
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            assertFalse("Still overwriting", editor.isInsertMode)
            press("q")
            assertEquals(betweenBlankLines.replace("def", "qef"), text)
        } finally {
            editor.isInsertMode = true
        }
    }

    fun testSelectedCardsAreDeleted() {
        val start = betweenBlankLines.indexOf(function)
        val end = start + function.length
        for (key in listOf("EditorDelete", "EditorBackSpace", "EditorCut", "EditorDeleteToWordStart", "q")) {
            for (selection in listOf(start to end, start to end + 1, 2 to end + 3)) {
                open(betweenBlankLines, start)
                editor.selectionModel.setSelection(selection.first, selection.second)
                press(key)
                val expected = betweenBlankLines.replaceRange(selection.first, selection.second, if (key == "q") "q" else "")
                assertEquals("$key with $selection selected", expected, text)
            }
        }
    }

    fun testDeletingASelectionNextToACardDoesNotJoinItsLines() {
        val start = betweenBlankLines.indexOf(function)
        open(betweenBlankLines, 2)
        editor.selectionModel.setSelection(2, start)
        press("EditorDelete")
        assertEquals(betweenBlankLines, text)
        assertEquals(emptyList<String>(), cards())

        open(betweenBlankLines, 0)
        editor.selectionModel.setSelection(0, start)
        press("EditorDelete")
        assertEquals("$function\n\nz = 3\n", text)
        assertEquals(listOf("0-2 def load(path)"), cards())
    }

    fun testOneEndangeredCaretStopsAllOfThem() {
        for (key in listOf("EditorDelete", "q")) {
            open(betweenCode, 0)
            press("EditorCloneCaretBelow")
            assertEquals(listOf(0, betweenCode.indexOf(function)), editor.caretModel.allCarets.map { it.offset })
            press(key)
            assertEquals(betweenCode, text)
            assertEquals(emptyList<String>(), cards())
        }
    }

    fun testCaretsThatTogetherReachACardExpandItFirst() {
        val start = betweenBlankLines.indexOf(function)
        val cases = listOf(
            // The first caret empties the line, the second one joins it with the next
            Triple("EditorDeleteToLineEnd", betweenCode, listOf(0, 2)),
            Triple("EditorDeleteToWordEnd", "abc\n$function\n", listOf(0, 2)),
            Triple("EditorJoinLines", betweenBlankLines, listOf(0, 2)),
            // Each of the line breaks could be removed without joining other lines
            Triple("EditorDelete", betweenBlankLines, listOf(start - 2, start - 1)),
            Triple("EditorBackSpace", betweenBlankLines, listOf(start - 1, start)),
        )
        for ((key, source, offsets) in cases) {
            openWithCarets(source, offsets)
            press(key)
            assertEquals("$key at $offsets", source, text)
            assertEquals("$key at $offsets", emptyList<String>(), cards())
            press(key)
            assertFalse("$key at $offsets does nothing the second time either", "\n$function\n" in text)
        }
    }

    fun testCaretsThatTogetherSpareACardLeaveItAlone() {
        val source = "a = 0\n\n\n$function\n"
        for ((key, offsets) in mapOf("EditorDeleteToLineEnd" to listOf(0, 2), "EditorJoinLines" to listOf(0, 2), "EditorDelete" to listOf(6, 7))) {
            openWithCarets(source, offsets)
            press(key)
            assertTrue("$key at $offsets made it $text", text != source && text.endsWith("\n$function\n"))
            assertEquals("$key at $offsets", 1, cards().size)
        }
    }

    private fun assertExpandsFirst(key: String, source: String, offset: Int) {
        open(source, offset)
        press(key)
        val case = "$key at $offset of ${source.replace('\n', '|')}"
        assertEquals(case, source, text)
        assertEquals(case, emptyList<String>(), cards())
        press(key)
        assertFalse("$case does nothing the second time either", source == text)
    }

    private fun assertKeepsCard(key: String, offset: Int, expected: String) {
        open(betweenBlankLines, offset)
        press(key)
        assertEquals("$key at $offset", expected, text)
        val line = expected.substringBefore(function).count { it == '\n' }
        assertEquals("$key at $offset", listOf("$line-${line + 2} def load(path)"), cards())
    }

    /** Opens [source] with its function collapsed and the caret at [offset]. */
    private fun open(source: String, offset: Int) {
        myFixture.configureByText("sample.fakepy", source)
        editor.foldingModel.runBatchFoldingOperation {
            editor.foldingModel.allFoldRegions.forEach { editor.foldingModel.removeFoldRegion(it) }
        }
        editor.caretModel.removeSecondaryCarets()
        editor.selectionModel.removeSelection()
        val controller = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) ?: attachController()
        val firstLine = source.substringBefore("def load").count { it == '\n' }
        controller.collapseRange(firstLine, firstLine + 2)
        editor.caretModel.moveToOffset(offset)
        if (cards().isEmpty()) controller.collapseRange(firstLine, firstLine + 2)
        assertEquals(1, cards().size)
    }

    /** Like [open]. A caret at the card itself does not expand it. */
    private fun openWithCarets(source: String, offsets: List<Int>) {
        open(source, offsets.first())
        for (offset in offsets.drop(1)) editor.caretModel.addCaret(editor.offsetToVisualPosition(offset))
        val firstLine = source.substringBefore(function).count { it == '\n' }
        if (cards().isEmpty()) SemanticFoldingController.collapseRange(editor, firstLine, firstLine + 2)
        assertEquals(offsets, editor.caretModel.allCarets.map { it.offset })
        assertEquals(1, cards().size)
    }

    /** Presses the key of an editor action, or types a character. */
    private fun press(key: String) = if (key.length == 1) myFixture.type(key) else myFixture.performEditorAction(key)
}
