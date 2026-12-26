package com.semanticunderstanding.core.editor

import com.intellij.diff.DiffDialogHints
import com.intellij.diff.DiffManager
import com.intellij.diff.editor.DiffEditorViewerFileEditor
import com.intellij.diff.impl.DiffRequestProcessor
import com.intellij.diff.tools.simple.SimpleDiffViewer
import com.intellij.diff.util.Side
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.testFramework.FileEditorManagerTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.util.ui.UIUtil
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.testing.FakeLanguageSupport

/** Shows a comparison in a tab of the IDE. */
class CodeComparisonTest : FileEditorManagerTestCase() {

    private val service get() = SemanticFreshnessService.getInstance(project)

    override fun setUp() {
        super.setUp()
        HeadlessDataManager.fallbackToProductionDataManager(testRootDisposable)
        FakeLanguageSupport.register(testRootDisposable)
    }

    fun testTheDescriptionIsMarkedInTheToolbar() {
        val text = "// Starts\nfn start() {\n    go()\n}\nend\n"
        val file = myFixture.addFileToProject("a.txt", text).virtualFile
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        val language = FakeLanguageSupport()
        fun block() = BlockExtraction.extractCurrent(project, document, language).blocks.single()
        block()
        service.markFresh(document, block())
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text.replace("go()", "go(2)")) }
        val outdated = block()
        assertEquals(FreshnessStatus.STALE, outdated.freshness)

        val key = "::start::${BlockContentHasher.computeSummaryHash("Starts", "")}#0"
        val description = ReviewedDescription(project, document, language, key, siblingCount = 1)
        val code = text.lines().slice(0..3)
        val comparison = CodeComparison.create(file, description, outdated.startLine..outdated.endLine, code, "a.txt: start", "Verified code")
        DiffManager.getInstance().showDiff(project, comparison, DiffDialogHints.DEFAULT)
        val tab = manager!!.selectedFiles.single()
        val processor = (manager!!.selectedEditors.single() as DiffEditorViewerFileEditor).editorViewer as DiffRequestProcessor
        waitUntil("the changes") { (processor.activeViewer as? SimpleDiffViewer)?.let { !it.hasPendingRediff() && it.diffChanges.isNotEmpty() } == true }
        val viewer = processor.activeViewer as SimpleDiffViewer
        assertEquals(listOf(2 to 3), viewer.diffChanges.map { it.getStartLine(Side.RIGHT) to it.getEndLine(Side.RIGHT) })
        assertEquals(2, viewer.getEditor(Side.RIGHT).caretModel.logicalPosition.line)
        assertSame(document, viewer.getEditor(Side.RIGHT).document)
        assertFalse(viewer.getEditor(Side.LEFT).document.isWritable)

        val toolbar = UIUtil.uiTraverser(processor.component).filter(ActionToolbar::class.java).first { bar -> bar.place == "DiffToolbar" }!!
        PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync(), 15_000)
        val mark = toolbar.actions.single { it.templateText == "Mark Description as Accurate" }
        assertTrue(isEnabled(mark))
        mark.actionPerformed(TestActionEvent.createTestEvent(mark))
        assertEquals(FreshnessStatus.FRESH, block().freshness)
        assertFalse(isEnabled(mark))
        assertTrue(document in service.trackedDocuments)

        FileDocumentManager.getInstance().saveAllDocuments()
        manager!!.closeFile(tab)
        waitUntil("the document to be forgotten") { document !in service.trackedDocuments }
    }

    private fun isEnabled(action: AnAction): Boolean = TestActionEvent.createTestEvent(action).also(action::update).presentation.isEnabled

    private fun waitUntil(expected: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Waited in vain for $expected" }, condition, 15)
}
