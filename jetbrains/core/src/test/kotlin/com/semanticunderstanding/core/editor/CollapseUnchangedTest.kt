package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.testFramework.PlatformTestUtil
import com.semanticunderstanding.core.changes.TextVersion
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry

/** Shows only the code that differs from another version of the text. Folds of the IDE are covered by the Java module. */
class CollapseUnchangedTest : FakeLanguageTestCase() {

    private lateinit var controller: SemanticFoldingController

    private val former = """
        def one():
            for a in b:
                c()
                d()

        def two():
            if a:
                b()
            # Several times
            for a in b:
                c()

        def three():
            a()
    """.trimIndent()

    private fun open(text: String) {
        controller = openWithController(text)
        controller.syncFolding()
    }

    private fun collapseUnchanged(former: String = this.former): String {
        val language = SemanticLanguageRegistry.forEditor(myFixture.editor)!!
        val version = BlockExtraction.Copy.of(myFixture.file, language, former)!!.version()
        return controller.collapseUnchanged(version, "yesterday")
    }

    private fun edit(change: Document.() -> Unit) {
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.change() }
        controller.syncFolding()
    }

    private val hint = "Run the command again to go back."

    fun testOnlyChangedBlocksAreOpen() {
        open(former.replace("b()", "b2()"))
        assertEquals("1 block changed since yesterday. $hint", collapseUnchanged())
        assertEquals(listOf("0-3 def one()", "8-10 Several times", "12-13 def three()"), cards())
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        controller.syncFolding()
        assertEquals("They stay", listOf("0-3 def one()", "8-10 Several times", "12-13 def three()"), cards())
        val saved = FoldStatePersistenceService.getInstance(project).state.collapsedKeysByFile.values.single()
        assertEquals(3, saved.size)
    }

    fun testCardsOfChangedBlocksAreOpened() {
        open(former.replace("        c()\n        d()", "        c()"))
        controller.collapseAll()
        assertEquals("1 block changed since yesterday. $hint", collapseUnchanged())
        assertEquals(listOf("4-9 def two()", "7-9 Several times", "11-12 def three()"), cards())
    }

    fun testTheCaretDoesNotKeepABlockOpen() {
        open(former.replace("a()", "a2()"))
        myFixture.editor.caretModel.moveToOffset(former.indexOf("c()"))
        collapseUnchanged()
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertEquals(listOf("0-3 def one()", "5-10 def two()", "8-10 Several times"), cards())
    }

    fun testRunningItAgainBringsTheFormerCardsBack() {
        open(former.replace("b()", "b2()"))
        controller.collapseRange(5, 10)
        controller.collapseRange(6, 7)
        val before = listOf("5-10 def two()", "6-7 if a")
        assertEquals(before, cards())
        assertFalse("There is nothing to go back to", controller.restoreFormerCards())

        collapseUnchanged()
        assertTrue(controller.restoreFormerCards())
        assertEquals(before, cards())
        assertFalse("Only once", controller.restoreFormerCards())
        collapseUnchanged()
        assertEquals(listOf("0-3 def one()", "8-10 Several times", "12-13 def three()"), cards())
    }

    fun testLookingIntoACardDoesNotLoseTheWayBack() {
        open(former.replace("b()", "b2()"))
        controller.collapseRange(5, 10)
        collapseUnchanged()
        controller.expandRegion(SemanticFoldingController.findCard(myFixture.editor, 12, 13)!!)
        assertFalse("The cards are others now", controller.restoreFormerCards())
        collapseUnchanged()
        assertTrue(controller.restoreFormerCards())
        assertEquals(listOf("5-10 def two()"), cards())
    }

    fun testEditsAreComparedAgainAndDoNotLoseTheWayBack() {
        open(former.replace("b()", "b2()"))
        controller.collapseRange(5, 10)
        collapseUnchanged()
        edit { insertString(text.indexOf("    a()"), "    z()\n") }
        assertFalse(controller.restoreFormerCards())
        assertEquals("2 blocks changed since yesterday. $hint", collapseUnchanged())
        assertEquals(listOf("0-3 def one()", "8-10 Several times"), cards())
        assertTrue(controller.restoreFormerCards())
        assertEquals(listOf("5-10 def two()"), cards())
    }

    fun testCollapsingOrExpandingEverythingEndsTheWayBack() {
        open(former.replace("b()", "b2()"))
        for (command in listOf(controller::collapseAll, controller::expandAll)) {
            collapseUnchanged()
            command()
            val cards = cards()
            assertFalse(controller.restoreFormerCards())
            assertEquals(cards, cards())
        }
    }

    fun testThereIsNoWayBackIfTheCardsAreTheSame() {
        open("def one():\n    a()\n    b()")
        assertEquals("1 block changed since yesterday.", collapseUnchanged("def one():\n    a()"))
        assertFalse("Comparing again tells it again", controller.restoreFormerCards())

        open(former.replace("b()", "b2()"))
        collapseUnchanged()
        controller.restoreFormerCards()
        for ((first, last) in listOf(0 to 3, 8 to 10, 12 to 13)) controller.collapseRange(first, last)
        assertEquals("1 block changed since yesterday.", collapseUnchanged())
        assertFalse(controller.restoreFormerCards())
    }

    fun testKnowsWhetherTheUserHasGoneOnToAnotherFile() {
        val first = myFixture.addFileToProject("first.fakepy", former).virtualFile
        val second = myFixture.addFileToProject("second.fakepy", former).virtualFile
        val manager = FileEditorManager.getInstance(project)
        val editors = listOf(first, second).map { (manager.openFile(it, true).single() as TextEditor).editor }
        assertEquals(listOf(true, false), editors.map { CollapseUnchangedAction.isInHiddenTab(project, it) })
        manager.openFile(first, true)
        assertEquals(listOf(false, true), editors.map { CollapseUnchangedAction.isInHiddenTab(project, it) })

        val factory = EditorFactory.getInstance()
        val embedded = factory.createEditor(factory.createDocument(former), project)
        assertFalse("It is in no tab at all", CollapseUnchangedAction.isInHiddenTab(project, embedded))
        factory.releaseEditor(embedded)
    }

    fun testFilesWithoutBlocks() {
        open("a = 1")
        assertEquals("Code outside of blocks changed since yesterday.", collapseUnchanged("a = 2"))
        assertEquals("Code outside of blocks changed since yesterday. Removed: one, two and three.", collapseUnchanged("a = 2\n$former"))
    }

    fun testCardsFromTheLastSessionAreWhatToGoBackTo() {
        open(former)
        controller.collapseRange(12, 13)
        val saved = FoldStatePersistenceService.getInstance(project).state.collapsedKeysByFile.toMutableMap()
        // The next session begins with the same editor
        controller.expandAll()
        FoldStatePersistenceService.getInstance(project).loadState(FoldStatePersistenceService.State(saved))
        controller = openWithController(former.replace("b()", "b2()"))
        assertEquals("Nothing was analyzed yet", emptyList<String>(), cards())
        collapseUnchanged()
        assertTrue(controller.restoreFormerCards())
        assertEquals(listOf("12-13 def three()"), cards())
    }
}
