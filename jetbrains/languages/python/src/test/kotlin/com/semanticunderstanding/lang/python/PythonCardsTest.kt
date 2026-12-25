package com.semanticunderstanding.lang.python

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.editor.FoldStatePersistenceService
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.testing.PluginDescriptor
import java.awt.datatransfer.StringSelection

class PythonCardsTest : BasePlatformTestCase() {

    override fun setUp() {
        super.setUp()
        val area = ApplicationManager.getApplication().extensionArea
        if (!area.hasExtensionPoint(SemanticLanguageRegistry.EP_NAME)) {
            area.registerExtensionPoint(
                SemanticLanguageRegistry.EP_NAME.name,
                SemanticLanguageSupport::class.java.name,
                ExtensionPoint.Kind.INTERFACE,
                true,
            )
        }
        SemanticLanguageRegistry.EP_NAME.point.registerExtension(PythonSemanticLanguageSupport(), testRootDisposable)
        // Tests share one light project and file name, so collapsed blocks of a previous test would be restored
        FoldStatePersistenceService.getInstance(project).loadState(FoldStatePersistenceService.State())
    }

    fun testCardsOutliveAnUnfinishedStringAboveThem() {
        myFixture.configureByText("a.py", "a = 1\n\ndef one():\n    x = 1\n    return x\n")
        val editor = myFixture.editor
        val controller = SemanticFoldingController(editor)
        Disposer.register(testRootDisposable, controller)
        controller.collapseRange(2, 4)
        val card = editor.foldingModel.allFoldRegions.filterIsInstance<CustomFoldRegion>().single()

        for (quotes in listOf("\"\"\"Starts ", "the engine\"\"\"")) {
            WriteCommandAction.runWriteCommandAction(project) {
                editor.document.insertString(editor.document.getLineEndOffset(1), quotes)
            }
            controller.syncFolding()
            assertEquals("def one():\n    x = 1\n    return x", cards().single())
        }
        assertFalse("The card is refreshed as soon as the code is complete", card.isValid)
    }

    fun testACardOutlivesAnUnfinishedStringInItsCode() {
        val functions = listOf("one", "two", "three").map { "def $it():\n    x = 1\n    x = 2\n    x = 3\n    return x" }
        myFixture.configureByText("a.py", functions.joinToString("\n\n\n", postfix = "\n"))
        val document = myFixture.editor.document
        val controller = SemanticFoldingController(myFixture.editor)
        Disposer.register(testRootDisposable, controller)
        controller.collapseRange(7, 11)
        val offset = document.getLineStartOffset(9)
        val string = "text = \"\"\"\n"
        WriteCommandAction.runWriteCommandAction(project) { document.insertString(offset, string) }
        controller.syncFolding()
        WriteCommandAction.runWriteCommandAction(project) { document.deleteString(offset, offset + string.length) }
        controller.syncFolding()
        assertEquals(functions[1], cards().single())
    }

    fun testBlocksEndingTogetherAreCollapsedOneByOne() {
        val source = """
            class A:
                def one(self, rows):
                    for row in rows:
                        for cell in row:
                            go(cell)
                            stop(cell)

            end = 1
        """.trimIndent() + "\n"
        myFixture.configureByText("a.py", source)
        val editor = myFixture.editor
        val manager = CodeFoldingManager.getInstance(project)
        manager.updateFoldRegions(editor)
        val controller = SemanticFoldingController(editor)
        Disposer.register(testRootDisposable, controller)
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
        controller.install()
        controller.syncFolding()

        val lines = listOf(3, 2, 1, 0)
        for ((count, line) in lines.withIndex()) {
            assertEquals("The IDE has no room for folds around a card", if (count == 0) lines.size else 1, foldsOfTheIde())
            val fold = editor.foldingModel.allFoldRegions.first {
                it !is CustomFoldRegion && editor.document.getLineNumber(it.startOffset) == line
            }
            editor.foldingModel.runBatchFoldingOperation { fold.isExpanded = false }
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            manager.updateFoldRegions(editor)
            controller.syncFolding()
            assertEquals(lines.take(count + 1).sorted(), cardLines())
        }

        controller.expandAll()
        editor.document.let { WriteCommandAction.runWriteCommandAction(project) { it.insertString(it.textLength, "last = 2\n") } }
        manager.updateFoldRegions(editor)
        controller.syncFolding()
        assertEquals(lines.size, foldsOfTheIde())
        assertEquals("No additional handles", lines.size, editor.foldingModel.allFoldRegions.size)

        controller.collapseAll()
        assertEquals(lines.sorted(), cardLines())
    }

    fun testPastingAMethodDoesNotChangeTheIndentationOfAHiddenOne() {
        PluginDescriptor.registerEditorHandlers(testRootDisposable)
        val method = "    def one(self):\n        two()\n        three()"
        val source = "class A:\n    x = 1\n    \n\n$method\n\nend = 1\n"
        CopyPasteManager.getInstance().setContents(StringSelection("    def zero(self):\n        return 0\n"))
        val editor = myFixture.configureByText("a.py", source).let { myFixture.editor }
        val controller = SemanticFoldingController(editor)
        Disposer.register(testRootDisposable, controller)
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)

        // On a line that was indented by Enter
        editor.caretModel.moveToOffset(source.indexOf("    \n") + 4)
        controller.collapseRange(4, 6)
        myFixture.performEditorAction("EditorPaste")
        assertEquals(source, editor.document.text)
        assertEquals(emptyList<String>(), cards())

        // At the start of a line, the next one stays as it is
        editor.caretModel.moveToOffset(source.indexOf("\n\n") + 1)
        controller.collapseRange(4, 6)
        myFixture.performEditorAction("EditorPaste")
        assertEquals(source.replace("    \n\n", "\n    def zero(self):\n        return 0\n\n"), editor.document.text)
        assertEquals(listOf(method), cards())
    }

    fun testMovingACollapsedFunctionKeepsItCollapsed() {
        PluginDescriptor.registerEditorHandlers(testRootDisposable)
        for (indent in listOf("", "    ")) {
            val (one, two) = listOf("one", "two").map { "def $it(self):\n    $it.go()\n    $it.stop()".prependIndent(indent) }
            for ((key, collapsed) in listOf("MoveStatementUp" to two, "MoveStatementDown" to one)) {
                val source = (if (indent.isEmpty()) "" else "class A:\n") + "$one\n\n\n$two\n\n\nend = 1\n"
                myFixture.configureByText("a.py", source)
                val editor = myFixture.editor
                val controller = SemanticFoldingController(editor)
                Disposer.register(testRootDisposable, controller)
                editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
                controller.install()
                controller.syncFolding()
                val line = editor.document.getLineNumber(source.indexOf(collapsed))
                controller.collapseRange(line, line + 2)
                editor.caretModel.moveToOffset(source.indexOf(collapsed))
                myFixture.performEditorAction(key)
                controller.syncFolding()
                val text = editor.document.text
                assertTrue("$key made it $text", text.indexOf(two) in 0 until text.indexOf(one))
                assertEquals("$key in $text", listOf(collapsed), cards())
                controller.expandAll()
                Disposer.dispose(controller)
            }
        }
    }

    /** The first line of each card. */
    private fun cardLines(): List<Int> = myFixture.editor.foldingModel.allFoldRegions
        .filter { it is CustomFoldRegion && it.isValid }
        .map { myFixture.editor.document.getLineNumber(it.startOffset) }

    /** Unlike the plugin's, they start behind the colon. */
    private fun foldsOfTheIde(): Int = myFixture.editor.foldingModel.allFoldRegions
        .count { it !is CustomFoldRegion && myFixture.editor.document.text.getOrNull(it.startOffset - 1) == ':' }

    /** The code hidden by each card. */
    private fun cards(): List<String> = myFixture.editor.foldingModel.allFoldRegions
        .filter { it is CustomFoldRegion && it.isValid }
        .map { myFixture.editor.document.getText(it.textRange) }
}
