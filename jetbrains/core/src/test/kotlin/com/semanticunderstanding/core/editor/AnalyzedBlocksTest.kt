package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.TestActionEvent
import com.semanticunderstanding.core.freshness.FreshnessStatus

class AnalyzedBlocksTest : FakeLanguageTestCase() {

    /** The blocks at each time a listener was told about them. */
    private val announced = mutableListOf<List<String>>()

    private lateinit var controller: SemanticFoldingController

    override fun setUp() {
        super.setUp()
        project.messageBus.connect(testRootDisposable).subscribe(
            BlocksListener.TOPIC,
            BlocksListener {
                assertSame(myFixture.editor, it)
                announced += blocks()
            },
        )
    }

    private fun open(text: String) {
        controller = openWithController(text)
        controller.syncFolding()
        announced.clear()
    }

    private fun blocks(): List<String> = AnalyzedBlocks.of(myFixture.editor).map {
        val lines = it.liveLines?.run { "$first-$last" } ?: "gone"
        "$lines ${it.block.summary}" + if (it.isCommentDelimited) " (comments)" else ""
    }

    private fun edit(change: Document.() -> Unit) =
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.change() }

    fun testListsTheBlocksOfTheLatestAnalysis() {
        controller = openWithController("def load():\n    # @step: Read\n    for a in b:\n        c()\n    # @end")
        assertEquals("not analyzed yet", emptyList<String>(), blocks())
        controller.syncFolding()
        val expected = listOf("0-4 def load()", "1-4 Read (comments)", "2-3 for a in b")
        assertEquals(expected, blocks())
        assertEquals(listOf(expected), announced)

        controller.syncFolding()
        controller.collapseAll()
        controller.syncFolding()
        assertEquals("Nothing has changed", listOf(expected), announced)
    }

    fun testBlocksFollowTheirCodeUntilTheNextAnalysis() {
        open("def one():\n    a()\ndef two():\n    b()\ndef three():\n    c()")
        edit { insertString(0, "x = 1\n") }
        val moved = listOf("1-2 def one()", "3-4 def two()", "5-6 def three()")
        assertEquals(moved, blocks())
        val former = AnalyzedBlocks.of(myFixture.editor)
        controller.syncFolding()
        assertEquals("They are where they were expected", emptyList<Any>(), announced)
        assertSame(former, AnalyzedBlocks.of(myFixture.editor))
        assertEquals("but know their lines", listOf(1, 3, 5), former.map { it.block.startLine })

        edit { deleteString(getLineStartOffset(3), getLineStartOffset(5)) }
        assertEquals(listOf("1-2 def one()", "gone def two()", "3-4 def three()"), blocks())
        controller.syncFolding()
        assertEquals(listOf(listOf("1-2 def one()", "3-4 def three()")), announced)
        assertEquals("Those of former analyses are not updated anymore", listOf(null, null, null), former.map { it.liveLines })
    }

    fun testRestsOfDeletedBlocksDoNotCount() {
        open("def one():\n    a()\ndef two():\n    if b:\n        c()\n    d()")
        // Neither the indentation nor the line breaks are deleted
        edit { deleteString(getLineStartOffset(3) + 4, getLineEndOffset(4)) }
        assertEquals(listOf("0-1 def one()", "2-4 def two()", "gone if b"), blocks())
        edit { deleteString(getLineStartOffset(0), getLineEndOffset(1)) }
        assertEquals(listOf("gone def one()", "1-3 def two()", "gone if b"), blocks())
    }

    fun testChangedDescriptionsAreAnnounced() {
        open("# Loads it\nif a:\n    b()\n    c()")
        edit { replaceString(0, "# Loads it".length, "# Loads all") }
        controller.syncFolding()
        assertEquals(listOf(listOf("0-3 Loads all")), announced)
        assertEquals(FreshnessStatus.UNKNOWN, AnalyzedBlocks.of(myFixture.editor).single().block.freshness)
    }

    fun testClosedEditorsHaveNoBlocks() {
        open("def one():\n    a()")
        val former = AnalyzedBlocks.of(myFixture.editor)
        assertEquals(1, former.size)
        Disposer.dispose(controller)
        assertEquals(emptyList<String>(), blocks())
        assertNull(former.single().liveLines)
    }

    fun testActionsCollapseAndExpandAllBlocks() {
        open("def one():\n    a()\ndef two():\n    b()")
        assertTrue(isAvailable(CollapseAllBlocksAction()))
        myFixture.testAction(CollapseAllBlocksAction())
        assertEquals(listOf("0-1 def one()", "2-3 def two()"), cards())
        myFixture.testAction(ExpandAllBlocksAction())
        assertEquals(emptyList<String>(), cards())

        myFixture.configureByText("sample.txt", "def one():\n    a()")
        assertFalse(isAvailable(CollapseAllBlocksAction()))
        assertFalse(isAvailable(ExpandAllBlocksAction()))
    }

    private fun isAvailable(action: AnAction): Boolean =
        TestActionEvent.createTestEvent(action).also(action::update).presentation.isEnabledAndVisible
}
