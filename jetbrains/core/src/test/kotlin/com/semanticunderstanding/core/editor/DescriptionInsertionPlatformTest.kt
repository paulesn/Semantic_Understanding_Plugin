package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.editor.GenerateDescriptionActionHandler.GenerationTarget
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.testing.recordWarnings
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer

/** Verifies where descriptions and `@step` markers end up in the document. */
class DescriptionInsertionPlatformTest : FakeLanguageTestCase() {

    fun testAddYourselfInsertsADocstringIntoTheBodyOfAMovedFunction() {
        val controller = openWithController("import os\n\ndef load(path):\n    return 1\n")
        controller.collapseRange(2, 3)
        val card = SemanticFoldingController.collapsedCards(myFixture.editor).single()
        // The card is not refreshed yet when the pencil is clicked right after an edit above it
        insert(0, "import sys\n")

        addDescription(card)
        assertDocument("import sys\nimport os\n\ndef load(path):\n    \"\"\"<caret>\"\"\"\n    return 1\n")
        assertEquals(emptyList<String>(), cards())
    }

    fun testAddYourselfUsesTheLineCommentsOfTheLanguage() {
        val controller = openWithController("def f():\n    if ready:\n        go()\n")
        controller.collapseRange(1, 2)
        addDescription(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertDocument("def f():\n    # <caret>\n    if ready:\n        go()\n")
    }

    fun testAddYourselfLeavesStringsAndContinuedLinesAlone() {
        val warnings = recordWarnings(project, testRootDisposable)
        val problems = mapOf(
            "sql = '''\nif ready:\n    go()\n'''\n" to
                "No description can be added here because the block begins inside of a string or comment.",
            "x = \\\nif ready:\n    go()\n" to
                "No description can be added here because a backslash joins the block with the line above it.",
        )
        for ((source, problem) in problems) {
            warnings.clear()
            val controller = openWithController(source)
            controller.collapseRange(1, 2)
            addDescription(SemanticFoldingController.collapsedCards(myFixture.editor).single())
            assertDocument(source)
            assertEquals(listOf(problem), warnings)
            assertEquals("The card stays collapsed", listOf("1-2 if ready"), cards())
        }
    }

    fun testDescriptionBelowAStepIsSeparatedAndUndoneAtOnce() {
        val source = "# @step: Start\nif ready:\n    go()\n# @end\n"
        val controller = openWithController(source)
        controller.collapseRange(1, 2)
        addDescription(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertDocument("# @step: Start\n\n# <caret>\nif ready:\n    go()\n# @end\n")

        val fileEditor = TextEditorProvider.getInstance().getTextEditor(myFixture.editor)
        UndoManager.getInstance(project).undo(fileEditor)
        assertDocument(source)
    }

    fun testGeneratedDescriptionBelowAStepDescribesTheBlock() {
        val controller = openWithController("# @step: Start\nif ready:\n    go()\n# @end\n")
        controller.collapseRange(1, 2)
        val target = target(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
        assertDocument("# @step: Start\n\n# Starts the engine\nif ready:\n    go()\n# @end\n")
        assertEquals(listOf("2-4 Starts the engine"), cards())
        target.dispose()
    }

    fun testDescriptionsLeaveDirectivesNextToTheirCode() {
        val source = "a()\n# noinspection A\n# pylint: disable-next=b\nif ready:\n    go()\n"
        openWithController(source).collapseRange(3, 4)
        addDescription(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertDocument(source.replace("# noinspection", "# <caret>\n# noinspection"))

        openWithController(source).collapseRange(3, 4)
        val target = target(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
        assertDocument(source.replace("# noinspection", "# Starts the engine\n# noinspection"))
        assertEquals(listOf("1-5 Starts the engine"), cards())
        target.dispose()
    }

    fun testEditJumpsToTheEndOfAnExistingDocstringSummary() {
        val source = "def f():\n    \"\"\"Starts the engine.\n\n    Slowly.\n    \"\"\"\n    go()\n"
        val controller = openWithController(source)
        controller.collapseRange(0, 5)
        assertEquals(listOf("0-5 Starts the engine."), cards())
        addDescription(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertDocument(source.replace("engine.", "engine.<caret>"))
    }

    fun testGeneratedDocstringGrowsTheBlockAndKeepsItCollapsed() {
        val controller = openWithController("import os\n\ndef load(path):\n    return 1\n\ndef other():\n    pass\n")
        controller.collapseRange(2, 3)
        val target = target(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        // The user keeps typing while the model responds
        insert(0, "import sys\n")
        controller.syncFolding()

        assertNull(
            GenerateDescriptionActionHandler.insertGeneratedDescription(
                project, myFixture.editor, target, "Loads \"\"\"raw\"\"\" data.\nReturns 1.",
            ),
        )
        assertDocument(
            "import sys\nimport os\n\ndef load(path):\n" +
                "    \"\"\"Loads \\\"\\\"\\\"raw\\\"\\\"\\\" data.\n\n    Returns 1.\n    \"\"\"\n    return 1\n\ndef other():\n    pass\n",
        )
        assertEquals(listOf("3-8 Loads \\\"\\\"\\\"raw\\\"\\\"\\\" data."), cards())
        target.dispose()
    }

    fun testGeneratedCommentAboveABlockKeepsItCollapsed() {
        val controller = openWithController("if ready:\n    go()\n")
        controller.collapseRange(0, 1)
        val target = target(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
        assertDocument("# Starts the engine\nif ready:\n    go()\n")
        assertEquals(listOf("0-2 Starts the engine"), cards())
        target.dispose()
    }

    fun testDescriptionOfAClauseIsSeparatedFromTheBlockBelowIt() {
        val source = "try:\n    a()\nexcept E:\n    if ready:\n        go()\n"
        val controller = openWithController(source)
        controller.collapseRange(2, 4)
        addDescription(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertDocument(source.replace("    if", "    # <caret>\n\n    if"))

        openWithController(source).collapseRange(2, 4)
        val target = target(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
        assertDocument(source.replace("    if", "    # Starts the engine\n\n    if"))
        assertEquals(listOf("2-6 Starts the engine"), cards())
        val described = SemanticFoldingController.currentBlocks(myFixture.editor).filter { it.hasExplicitDescription }
        assertEquals("The nested block has no part in it", listOf(SemanticBlockKind.ERROR), described.map { it.kind })
        target.dispose()
    }

    fun testGeneratedDescriptionLeavesACardExpandedInTheMeantimeAlone() {
        val controller = openWithController("if ready:\n    go()\n")
        controller.collapseRange(0, 1)
        val card = SemanticFoldingController.collapsedCards(myFixture.editor).single()
        val target = target(card)
        controller.expandRegion(card)
        assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
        assertDocument("# Starts the engine\nif ready:\n    go()\n")
        assertEquals(emptyList<String>(), cards())
        target.dispose()
    }

    fun testEmptyResponseChangesNothing() {
        val controller = openWithController("if ready:\n    go()\n")
        controller.collapseRange(0, 1)
        val target = target(SemanticFoldingController.collapsedCards(myFixture.editor).single())
        assertEquals(
            "The model returned an empty description.",
            GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "```\n```"),
        )
        assertEquals(listOf("0-1 if ready"), cards())
        target.dispose()
    }

    fun testCollectWithAiFollowsTheSelectedCodeThroughEdits() {
        openWithController("a()\n    b()\n    c()\nd()\n")
        val document = myFixture.editor.document
        val selected = TrackedCode(document, 1, 2)
        insert(0, "first()\n")
        insert(document.getLineEndOffset(2), "\n    between()")

        assertNull(collect(selected, "Do things\nCarefully."))
        assertDocument(
            "first()\na()\n    # @step: Do things<caret>\n    # Carefully.\n    b()\n    between()\n    c()\n    # @end\nd()\n",
        )
        val step = SemanticFoldingController.currentBlocks(myFixture.editor).single()
        assertEquals("The model has not seen all of the code", FreshnessStatus.STALE, step.freshness)
    }

    fun testCollectWithAiInsertsNothingIfTheCodeWasRewritten() {
        openWithController("a()\n    b()\n    c()\nd()\n")
        val document = myFixture.editor.document
        val selected = TrackedCode(document, 1, 2)
        WriteCommandAction.runWriteCommandAction(project) {
            document.replaceString(document.getLineStartOffset(1), document.getLineEndOffset(2), "    x()\n    y()")
        }
        assertEquals("The selected code was removed or rewritten before its description was ready.", collect(selected, "Do things"))
        assertDocument("a()\n    x()\n    y()\nd()\n")
    }

    fun testCollectWithAiDoesNotWriteIntoStrings() {
        val source = "a()\ntext = '''\nb\n'''\nd()\n"
        openWithController(source)
        assertEquals(
            "The selection begins or ends inside of a string or comment.",
            collect(TrackedCode(myFixture.editor.document, 0, 2), "Do things"),
        )
        assertDocument(source)
        assertNull(collect(TrackedCode(myFixture.editor.document, 0, 3), "Do things"))
        assertDocument("# @step: Do things\na()\ntext = '''\nb\n'''\n# @end\nd()\n")
    }

    fun testCollectWithAiLeavesCaretAndSelectionOfABusyUserAlone() {
        openWithController("a()\n    b()\n    c()\nd()\n")
        val editor = myFixture.editor
        editor.caretModel.moveToOffset(1)
        editor.selectionModel.setSelection(0, 3)
        assertNull(collect(TrackedCode(editor.document, 1, 2), "Do things", movesCaret = false))
        assertDocument("a<caret>()\n    # @step: Do things\n    b()\n    c()\n    # @end\nd()\n")
        assertEquals("a()", editor.selectionModel.selectedText)
    }

    fun testCollectWithAiUsesTheSyntaxInEffectAtTheCode() {
        openWithController("return (\n  <A />\n  <B />\n)\n")
        assertNull(collect(TrackedCode(myFixture.editor.document, 1, 2), "Do things"))
        assertDocument("return (\n  {/* @step: Do things<caret> */}\n  <A />\n  <B />\n  {/* @end */}\n)\n")
    }

    fun testCollectWritesMarkersInTheSyntaxOfTheSelectedCode() {
        openWithController("return (\n  <A />\n  <B />\n)\n")
        assertEquals(CommentSyntax.JSX_STYLE, CollectSemanticBlockHelper.commentSyntaxAtLine(myFixture.editor, 1))
        assertEquals(CommentSyntax.HASH_STYLE, CollectSemanticBlockHelper.commentSyntaxAtLine(myFixture.editor, 0))

        select(1..2)
        myFixture.testAction(CollectAsSemanticBlockAction())
        assertDocument("return (\n  {/* @step: <caret> */}\n  <A />\n  <B />\n  {/* @end */}\n)\n")
    }

    fun testCollectIncludesTheDirectivesForTheSelectedCode() {
        openWithController("a()\n# noinspection A\n# pylint: disable-next=b\nb()\nc()\n")
        select(3..3)
        myFixture.testAction(CollectAsSemanticBlockAction())
        assertDocument("a()\n# @step: <caret>\n# noinspection A\n# pylint: disable-next=b\nb()\n# @end\nc()\n")

        val markup = "return (\n  {/* prettier-ignore */}\n  <A />\n)\n"
        openWithController(markup)
        select(2..2)
        assertEquals(1 to 2, CollectSemanticBlockHelper.selectedLines(myFixture.editor))
    }

    fun testCollectLeavesStringsAndContinuedLinesAlone() {
        val warnings = recordWarnings(project, testRootDisposable)
        val inString = "The selection begins or ends inside of a string or comment."
        val isJoined = "The selection begins or ends between lines that are joined by a backslash."
        val cases = listOf(
            Triple("sql = '''\nselect a\nfrom b\nwhere c\n'''", 1..2, inString),
            Triple("a()\nsql = '''\nselect a\n'''", 0..1, inString),
            Triple("a()\nx = 1 + \\\n    2\nb()", 0..1, isJoined),
            Triple("a()\nx = 1 + \\\n    2\nb()", 2..3, isJoined),
        )
        for ((source, lines, problem) in cases) {
            warnings.clear()
            openWithController(source)
            select(lines)
            myFixture.testAction(CollectAsSemanticBlockAction())
            assertDocument(source)
            assertEquals(listOf(problem), warnings)
        }
        warnings.clear()
        select(1..2)
        myFixture.testAction(CollectAsSemanticBlockAction())
        assertDocument("a()\n# @step: <caret>\nx = 1 + \\\n    2\n# @end\nb()")
        assertEquals(emptyList<String>(), warnings)
    }

    /** Compares the document, with the caret shown as `<caret>` if [expected] mentions it. */
    private fun assertDocument(expected: String) {
        val text = StringBuilder(myFixture.editor.document.text)
        if ("<caret>" in expected) text.insert(myFixture.editor.caretModel.offset, "<caret>")
        assertEquals(expected.trimEnd('\n'), text.toString())
    }

    /** Selects [lines], except for the first character. */
    private fun select(lines: IntRange) {
        val document = myFixture.editor.document
        myFixture.editor.selectionModel
            .setSelection(document.getLineStartOffset(lines.first) + 1, document.getLineEndOffset(lines.last))
    }

    private fun addDescription(card: CustomFoldRegion) {
        val renderer = card.renderer as SemanticCardFoldRenderer
        AddYourselfActionHandler.insertCommentAndFocus(myFixture.editor, renderer.block, card)
    }

    private fun target(card: CustomFoldRegion): GenerationTarget {
        val (startLine, endLine) = card.liveLines()
        val block = (card.renderer as SemanticCardFoldRenderer).block
        val blocks = SemanticFoldingController.currentBlocks(myFixture.editor)
        return GenerationTarget(myFixture.editor.document, block, startLine, endLine, blocks)
    }

    private fun collect(selected: TrackedCode, response: String, movesCaret: Boolean = true): String? =
        CollectAsSemanticBlockWithAiAction().wrapSelectedCode(project, myFixture.editor, selected, response, movesCaret)

    private fun insert(offset: Int, text: String) {
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(offset, text) }
    }
}
