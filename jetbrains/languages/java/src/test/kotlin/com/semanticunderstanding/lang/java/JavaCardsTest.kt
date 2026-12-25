package com.semanticunderstanding.lang.java

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.editorActions.SmartBackspaceMode
import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.CommandProcessor
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.editor.actionSystem.EditorAction
import com.intellij.openapi.editor.actionSystem.EditorTextInsertHandler
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.extensions.ExtensionPoint
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.editor.FoldStatePersistenceService
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.ui.SemanticCardDragHandler
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import com.semanticunderstanding.testing.PluginDescriptor
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseEvent

/** Cards in an editor with a real parser and the platform's smart handling of keys. */
class JavaCardsTest : BasePlatformTestCase() {

    private val source = """
        class A {
            int field;

            void one() {
                two();
            }

            void two() {
                one();
            }

            void three() {
                one();
            }
        }
    """.trimIndent()

    private val methods = listOf("one", "two", "three")

    private val editor get() = myFixture.editor
    private val text get() = editor.document.text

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
        SemanticLanguageRegistry.EP_NAME.point.registerExtension(JavaSemanticLanguageSupport(), testRootDisposable)
        PluginDescriptor.registerEditorHandlers(testRootDisposable)
        FoldStatePersistenceService.getInstance(project).loadState(FoldStatePersistenceService.State())
    }

    fun testCardsOutliveAnUnfinishedCommentAboveThem() {
        openWithCollapsedMethods()
        editor.caretModel.moveToOffset(text.indexOf("\n    void one"))
        myFixture.type("    /**")
        waitForRefresh()
        assertEquals(methods, cards())
        assertEquals(3, savedKeys().size)

        myFixture.type("\nDoes")
        waitForRefresh()
        assertEquals(methods, cards())
        myFixture.type(" it.")
        waitForRefresh()
        assertTrue(text, "    /**\n     * Does it.\n     */\n    void one() {" in text)
        assertEquals(methods, cards())
        assertEquals("The comment being written is still visible", "    void one() {", firstLineOf(cardRegions().first()))

        editor.caretModel.moveToOffset(0)
        editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!.syncFolding()
        assertEquals(methods, cards())
        assertEquals("    /**", firstLineOf(cardRegions().first()))
        assertEquals(3, savedKeys().size)
    }

    fun testCardsOutliveAnUnfinishedCommentAtTheStartOfTheFile() {
        val controller = openWithCollapsedMethods()
        insert("/* TODO\n", 0)
        controller.syncFolding()
        assertEquals(methods, cards())

        insert("*/", text.indexOf("\nclass"))
        controller.syncFolding()
        assertEquals(methods, cards())
    }

    fun testCardsOutliveAnUnfinishedMethodAboveThem() {
        val controller = openWithCollapsedMethods()
        insert("\n    void zero() {\n", text.indexOf("\n    void one"))
        controller.syncFolding()
        assertEquals(methods, cards())
        assertEquals(3, savedKeys().size)

        insert("    }\n", text.indexOf("\n    void one"))
        controller.syncFolding()
        assertEquals(methods, cards())
    }

    fun testExpandingACardDuringASyntaxErrorIsRemembered() {
        val controller = openWithCollapsedMethods()
        insert("\n    /* TODO", text.indexOf("\n    void one"))
        controller.syncFolding()
        controller.expandRegion(cardRegions().last())
        insert(" */", text.indexOf("TODO") + 4)
        controller.syncFolding()
        assertEquals(methods.dropLast(1), cards())
        assertEquals(2, savedKeys().size)
    }

    fun testCardsReturnWithTheirCode() {
        val controller = open(source.replace("    void two()", "    /** Documented. */\n    void two()"))
        collapseMethods(controller)
        // Ends with the documentation of the next method, so there is no syntax error
        insert("/*", text.indexOf("\n    void one"))
        controller.syncFolding()
        assertEquals(methods.drop(1), cards())

        WriteCommandAction.runWriteCommandAction(project) { text.indexOf("/*").let { editor.document.deleteString(it, it + 2) } }
        controller.syncFolding()
        assertEquals(methods, cards())
        assertEquals(3, savedKeys().size)
    }

    fun testCollapsedStateIsRestoredOnceTheCodeIsComplete() {
        val reopened = reopenWithUnfinishedComment()
        assertEquals(emptyList<String>(), cards())
        reopened.collapseRange(0, editor.document.lineCount - 1)
        assertEquals(3, savedKeys().size)

        insert(" */", text.indexOf("TODO") + 4)
        reopened.syncFolding()
        assertEquals(methods, cards())
    }

    fun testAMethodEditedBeforeItsStateIsRestoredStaysExpanded() {
        val reopened = reopenWithUnfinishedComment()
        insert("three(); ", text.indexOf("one();"))
        reopened.syncFolding()
        insert(" */", text.indexOf("TODO") + 4)
        reopened.syncFolding()
        assertEquals(methods - "two", cards())
        assertEquals(2, savedKeys().size)
    }

    fun testMethodsAreNotAwaitedAnymoreOnceTheCodeIsComplete() {
        val reopened = reopenWithUnfinishedComment()
        val third = text.substring(text.indexOf("    void three"), text.lastIndexOf("}"))
        WriteCommandAction.runWriteCommandAction(project) { editor.document.setText(text.replace(third, "").replace("TODO", "TODO */")) }
        reopened.syncFolding()
        assertEquals(methods.dropLast(1), cards())
        insert(third, text.lastIndexOf("}"))
        reopened.syncFolding()
        assertEquals(methods.dropLast(1), cards())
    }

    private fun reopenWithUnfinishedComment(): SemanticFoldingController {
        Disposer.dispose(openWithCollapsedMethods())
        insert("\n    /* TODO", text.indexOf("\n    void one"))
        removeFolds()
        return attachController().also { it.syncFolding() }
    }

    fun testAMethodEditedDuringASyntaxErrorStaysExpanded() {
        val controller = openWithCollapsedMethods()
        val start = text.indexOf("void one")
        insert("/* ", start)
        controller.syncFolding()
        assertEquals(methods.drop(1), cards())
        assertEquals(3, savedKeys().size)

        WriteCommandAction.runWriteCommandAction(project) { editor.document.replaceString(start, start + 3, "final ") }
        controller.syncFolding()
        assertEquals(methods.drop(1), cards())
        insert("\n    /* TODO", text.lastIndexOf("\n}"))
        controller.syncFolding()
        assertEquals("Another error does not bring back its former state", 2, savedKeys().size)
        insert("/* ", start)
        controller.syncFolding()
        assertEquals("Nor does one that hides it again", 2, savedKeys().size)
    }

    fun testDeletedMethodsAreForgotten() {
        val controller = openWithCollapsedMethods()
        WriteCommandAction.runWriteCommandAction(project) {
            editor.document.deleteString(text.indexOf("    void three"), text.lastIndexOf("}"))
        }
        controller.syncFolding()
        assertEquals(methods.dropLast(1), cards())
        assertEquals(2, savedKeys().size)
    }

    fun testGoToDeclarationExpandsTheCard() {
        openWithCollapsedMethods()
        val controller = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!
        controller.expandRegion(cardRegions().first())
        editor.caretModel.moveToOffset(text.indexOf("two();"))
        myFixture.performEditorAction("GotoDeclaration")
        val target = text.indexOf("two() {")
        PlatformTestUtil.waitWithEventsDispatching("The caret did not move", { editor.caretModel.offset == target }, 10)
        assertEquals(listOf("three"), cards())
    }

    fun testGoToNextErrorExpandsTheCard() {
        val controller = open(source.replace("one();\n    }\n}", "unknown();\n    }\n}"))
        collapseMethods(controller)
        myFixture.doHighlighting()
        myFixture.performEditorAction("GotoNextError")
        assertEquals(text.indexOf("unknown"), editor.caretModel.offset)
        assertEquals(methods.dropLast(1), cards())
    }

    fun testNoKeyChangesHiddenCode() {
        val method = "    void one() {\n        two();\n    }"
        val statement = "        if (ready) {\n            one();\n        }"
        val cases = listOf(
            "class A {\n    int field;\n\n$method\n\n    void two() {\n    }\n}\n" to method,
            "class A {\n    int field;\n$method\n    void two() {\n    }\n}\n" to method,
            "class A {\n    void two() {\n        one();\n$statement\n        while (true) {\n            two();\n        }\n    }\n}\n" to statement,
        )
        val keys = PluginDescriptor.handledEditorActions() + listOf("q", "}", "/", "EditorDuplicate")
        val settings = CodeInsightSettings.getInstance()
        val mode = settings.backspaceMode
        try {
            for ((source, hidden) in cases) {
                val start = source.indexOf(hidden)
                val end = start + hidden.length
                val offsets = listOf(start - 1, start, end + 1, end + 2, end + 5, end + 9).distinct()
                for (key in keys) for (offset in offsets) {
                    val modes = if (key == "EditorBackSpace") SmartBackspaceMode.entries else listOf(mode)
                    for (backspaceMode in modes) {
                        settings.backspaceMode = backspaceMode
                        assertKeySparesHiddenCode(source, hidden, key, offset)
                    }
                }
            }
        } finally {
            settings.backspaceMode = mode
        }
    }

    fun testPastingAtACardExpandsItFirst() {
        CopyPasteManager.getInstance().setContents(StringSelection("xy"))
        for (key in listOf("EditorPaste", "EditorPasteSimple")) {
            openWithCollapsedMethods()
            editor.caretModel.moveToOffset(text.indexOf("    void two"))
            myFixture.performEditorAction(key)
            assertEquals(key, source, text)
            assertEquals(key, listOf("one", "three"), cards())
            myFixture.performEditorAction(key)
            assertTrue(text, "xy    void two() {" in text)
        }
    }

    /** Whoever moves text with the mouse removes it from its old place, even if nothing was inserted at the new one. */
    fun testTextDroppedOnACardIsNotLost() {
        CopyPasteManager.getInstance().setContents(StringSelection("xy"))
        openWithCollapsedMethods()
        editor.caretModel.moveToOffset(text.indexOf("    void two"))
        val action = ActionManager.getInstance().getAction("EditorPaste") as EditorAction
        val handler = action.getHandlerOfType(EditorTextInsertHandler::class.java)!!
        val drop = Runnable { handler.execute(editor, EditorUtil.getEditorDataContext(editor)) { StringSelection("xy") } }
        CommandProcessor.getInstance().executeCommand(project, drop, "Paste", Any())
        assertTrue(text, "xy    void two() {" in text)
        assertEquals(listOf("one", "three"), cards())
    }

    fun testChangingTheCaseOfAClassExpandsItsCardsFirst() {
        openWithCollapsedMethods()
        editor.caretModel.moveToOffset(text.length)
        myFixture.performEditorAction("EditorToggleCase")
        assertEquals(source, text)
        assertEquals(emptyList<String>(), cards())
        myFixture.performEditorAction("EditorToggleCase")
        assertEquals("class A " + source.removePrefix("class A ").uppercase(), text)
    }

    fun testChangingTheCaseOfAWordLeavesCardsAlone() {
        openWithCollapsedMethods()
        editor.caretModel.moveToOffset(text.indexOf("field"))
        myFixture.performEditorAction("EditorToggleCase")
        assertEquals(source.replace("field", "FIELD"), text)
        assertEquals(methods, cards())
    }

    /** Like for the folds of the IDE. */
    fun testCommentingOutACardCommentsOutTheCompleteMethod() {
        val controller = openWithCollapsedMethods()
        controller.syncFolding()
        editor.caretModel.moveToOffset(text.indexOf("    void two"))
        myFixture.performEditorAction("CommentByLineComment")
        val commented = "    void two() {\n        one();\n    }".lines().joinToString("\n") { "//$it" }
        assertTrue(text, commented in text)
        assertEquals(listOf("one", "three"), cards())
    }

    fun testCardsSurviveAChangeOfTheFileOnDisk() {
        val controller = open(source.dropLast(1) + "\n    int last;\n}")
        controller.syncFolding()
        collapseMethods(controller)
        FileDocumentManager.getInstance().saveAllDocuments()
        val changed = text.replace("field", "field2").replace("last", "last2")
        WriteCommandAction.runWriteCommandAction(project) { myFixture.file.virtualFile.setBinaryContent(changed.toByteArray()) }
        FileDocumentManager.getInstance().reloadFromDisk(editor.document)
        assertEquals(changed, text)
        controller.syncFolding()
        assertEquals(methods, cards())
        assertEquals(3, savedKeys().size)
    }

    fun testAnAnnotationWrittenAboveACardBelongsToIt() {
        val controller = openWithCollapsedMethods()
        insert("    @Deprecated\n", text.indexOf("    void two"))
        controller.syncFolding()
        assertEquals(methods, cards())
        assertEquals("    @Deprecated", firstLineOf(cardRegions()[1]))
    }

    fun testCollapsingAllBlocksOfATryStatement() {
        val controller = open(
            """
            class A {
                void one() {
                    try {
                        two();
                    } catch (Exception e) {
                        three();
                    } finally {
                        four();
                    }
                }
            }
            """.trimIndent(),
        )
        CodeFoldingManager.getInstance(project).updateFoldRegions(editor)
        controller.collapseAll()
        assertEquals(listOf(0, 1, 2, 4, 6), cardRegions().map { editor.document.getLineNumber(it.startOffset) })
    }

    /** The first caret takes the line past the empty one, the second one into the card. */
    fun testSeveralCaretsOnALineNextToACardExpandItFirst() {
        val loop = "        while (ready) {\n            two();\n        }"
        val source = "class A {\n    void one() {\n$loop\n\n        int count = 1;\n    }\n}\n"
        for (key in listOf("MoveStatementUp", "EditorBackSpace")) {
            open(source).collapseRange(2, 4)
            val offset = source.indexOf("  int count")
            editor.caretModel.moveToOffset(offset)
            editor.caretModel.addCaret(editor.offsetToVisualPosition(offset + 1))
            assertEquals(1, cards().size)
            myFixture.performEditorAction(key)
            assertEquals(key, source, text)
            assertEquals(key, emptyList<String>(), cards())
            myFixture.performEditorAction(key)
            assertFalse("$key made it $text", "\n$loop\n" in text)
        }
    }

    fun testMovingACardMovesTheCompleteMethod() {
        val controller = openWithCollapsedMethods()
        editor.caretModel.moveToOffset(text.indexOf("    void three"))
        myFixture.performEditorAction("MoveStatementUp")
        assertTrue(text, text.indexOf("void three") < text.indexOf("void two"))
        assertTrue(text, "    void three() {\n        one();\n    }\n" in text)
        controller.syncFolding()
        assertEquals(listOf("one", "three", "two"), cards())
    }

    /** What is around it cannot be told either. */
    fun testACardWhoseBlockCannotBeFoundAtTheMomentStaysWhereItIs() {
        val controller = openWithCollapsedMethods()
        controller.expandRegion(cardRegions().first())
        controller.expandRegion(cardRegions().first())
        insert("        run(() -> {\n            ({)        });\n", text.indexOf("    }\n\n    void three"))
        controller.syncFolding()
        assertEquals(listOf("three"), cards())
        val broken = text
        drag(cardRegions().single(), toLine = 4)
        assertEquals(broken, text)
        assertEquals(listOf("three"), cards())
    }

    fun testDraggingACardSparesThoseWhoseBlockCannotBeFoundAtTheMoment() {
        val controller = openWithCollapsedMethods()
        insert("\n    /* TODO", text.indexOf("\n    void three"))
        controller.syncFolding()
        assertEquals(methods, cards())
        drag(cardRegions()[1], toLine = 3)
        assertTrue(text, text.indexOf("void two") < text.indexOf("void one"))
        assertEquals(listOf("two", "one", "three"), cards())
    }

    /** Drops [card] in front of a visible line. */
    private fun drag(card: CustomFoldRegion, toLine: Int) {
        val handler = SemanticCardDragHandler(editor)
        Disposer.register(testRootDisposable, handler)
        assertTrue(handler.tryStartDrag(card, editor.logicalPositionToXY(LogicalPosition(toLine, 0))))
        val release = MouseEvent(editor.contentComponent, MouseEvent.MOUSE_RELEASED, 0, 0, 0, 0, 1, false)
        handler.onMouseReleased(EditorMouseEvent(editor, release, EditorMouseEventArea.EDITING_AREA))
    }

    private fun assertKeySparesHiddenCode(source: String, hidden: String, key: String, offset: Int) {
        val controller = open(source)
        val firstLine = editor.document.getLineNumber(source.indexOf(hidden))
        controller.collapseRange(firstLine, firstLine + 2)
        editor.caretModel.moveToOffset(offset)
        assertEquals(1, cards().size)
        if (key.length == 1) myFixture.type(key) else myFixture.performEditorAction(key)

        // Complete statements may move to another block, which changes their indentation
        val isMoved = key.startsWith("MoveStatement") && hidden.trimLines() in text.trimLines()
        val isUntouched = isMoved || text == source || "\n$hidden\n" in text
        assertTrue("$key at $offset of ${source.replace('\n', '|')} made it ${text.replace('\n', '|')}", isUntouched)
    }

    private fun openWithCollapsedMethods(): SemanticFoldingController = open(source).also(::collapseMethods)

    private fun collapseMethods(controller: SemanticFoldingController) {
        val lines = text.lines()
        for ((line, content) in lines.withIndex()) {
            if (!content.startsWith("    void ")) continue
            val start = if (lines[line - 1].contains("/**")) line - 1 else line
            controller.collapseRange(start, line + 2)
        }
        editor.caretModel.moveToOffset(0)
        assertEquals(methods, cards())
    }

    private fun open(source: String): SemanticFoldingController {
        myFixture.configureByText("A.java", source)
        removeFolds()
        editor.selectionModel.removeSelection()
        editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)?.let(Disposer::dispose)
        return attachController()
    }

    private fun attachController(): SemanticFoldingController {
        val controller = SemanticFoldingController(editor)
        Disposer.register(testRootDisposable, controller)
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
        controller.install()
        return controller
    }

    private fun removeFolds() = editor.foldingModel.runBatchFoldingOperation {
        editor.foldingModel.allFoldRegions.forEach { editor.foldingModel.removeFoldRegion(it) }
    }

    private fun String.trimLines() = lines().joinToString("\n") { it.trim() }

    /** Pauses for long enough that the cards follow the edits. */
    private fun waitForRefresh() = PlatformTestUtil.dispatchAllEventsInIdeEventQueue().also {
        val end = System.currentTimeMillis() + 600
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private fun firstLineOf(card: CustomFoldRegion): String = text.substring(card.startOffset).substringBefore('\n')

    private fun insert(characters: String, at: Int) =
        WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(at, characters) }

    private fun cardRegions(): List<CustomFoldRegion> =
        editor.foldingModel.allFoldRegions.filterIsInstance<CustomFoldRegion>().filter { it.isValid }

    /** Names of the methods shown as cards. */
    private fun cards(): List<String> = cardRegions().map { (it.renderer as SemanticCardFoldRenderer).block.symbolName.orEmpty() }

    private fun savedKeys(): Set<String> {
        val service = FoldStatePersistenceService.getInstance(project)
        return service.getCollapsedKeys(FoldStatePersistenceService.resolveFileKey(project, editor)!!)
    }
}
