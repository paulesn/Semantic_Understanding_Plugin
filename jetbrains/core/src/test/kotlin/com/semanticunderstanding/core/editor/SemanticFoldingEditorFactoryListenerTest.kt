package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.exits.ExitPointController
import com.semanticunderstanding.core.fade.FadeUnrelatedController
import com.semanticunderstanding.core.split.SplitCommentController
import com.semanticunderstanding.core.testing.FakeLanguageSupport

/**
 * Tests the controller lifecycle with the listeners of several projects registered at the same time.
 */
class SemanticFoldingEditorFactoryListenerTest : BasePlatformTestCase() {

    private val factory get() = EditorFactory.getInstance()

    /** Stands in for a second open project. */
    private val otherProject: Project get() = ProjectManager.getInstance().defaultProject

    override fun setUp() {
        super.setUp()
        FakeLanguageSupport.register(testRootDisposable)
        myFixture.configureByText("sample.txt", "fn a() {\n    return b;\n}")
    }

    fun `test controllers are attached on creation and disposed on release`() {
        listenAs(otherProject)
        listenAs(project)

        withNewEditor(project) { editor ->
            assertNotNull(editor.getUserData(SemanticFoldingController.CONTROLLER_KEY))
            assertNotNull(editor.getUserData(ExitPointController.CONTROLLER_KEY))
            assertNotNull(editor.getUserData(FadeUnrelatedController.CONTROLLER_KEY))
        }
    }

    fun `test the listener of another project ignores foreign editors`() {
        listenAs(otherProject)
        withNewEditor(project) { editor -> assertNoControllers(editor) }
    }

    fun `test editors without a project are attached exactly once`() {
        val listener = listenAs(project)
        withNewEditor(project = null) { editor ->
            val controller = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)
            assertNotNull(controller)
            SemanticFoldingEditorFactoryListener(otherProject).attachIfSupported(editor)
            listener.attachIfSupported(editor)
            assertSame(controller, editor.getUserData(SemanticFoldingController.CONTROLLER_KEY))
        }
    }

    fun `test missing controllers are added to an editor that already folds`() {
        withNewEditor(project) { editor ->
            SemanticFoldingController.collapseAll(editor)
            val folding = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)
            assertNotNull(folding)

            val listener = SemanticFoldingEditorFactoryListener(project)
            listener.attachIfSupported(editor)
            assertSame(folding, editor.getUserData(SemanticFoldingController.CONTROLLER_KEY))
            assertNotNull(editor.getUserData(ExitPointController.CONTROLLER_KEY))
            listener.detach(editor)
            assertNoControllers(editor)
        }
    }

    fun `test cards and the comment pane are limited to editors for writing code`() {
        val fileEditor = myFixture.editor
        SplitCommentController.enable(fileEditor, persist = true)
        try {
            listenAs(project)
            for (kind in EditorKind.entries) {
                val isForWriting = kind == EditorKind.MAIN_EDITOR || kind == EditorKind.UNTYPED
                val editor = factory.createEditor(fileEditor.document, project, myFixture.file.virtualFile, false, kind)
                try {
                    SemanticFoldingController.collapseAll(editor)
                    assertEquals("$kind", isForWriting, editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) != null)
                    assertEquals("$kind", isForWriting, SemanticFoldingController.collapsedCards(editor).isNotEmpty())
                    assertEquals("$kind", isForWriting, SplitCommentController.isEnabled(editor))
                    SplitCommentController.disable(editor, persist = false)
                    SplitCommentController.enable(editor, persist = false)
                    assertEquals("$kind", isForWriting, SplitCommentController.isEnabled(editor))
                    assertNotNull("$kind", editor.getUserData(ExitPointController.CONTROLLER_KEY))
                    assertNotNull("$kind", editor.getUserData(FadeUnrelatedController.CONTROLLER_KEY))
                } finally {
                    factory.releaseEditor(editor)
                }
            }
        } finally {
            SplitCommentController.disable(fileEditor, true)
        }
    }

    private fun listenAs(project: Project): SemanticFoldingEditorFactoryListener =
        SemanticFoldingEditorFactoryListener(project).also {
            factory.addEditorFactoryListener(it, testRootDisposable)
        }

    /** Runs [check] on a new editor of the sample document and verifies that releasing it leaves nothing attached. */
    private fun withNewEditor(project: Project?, check: (Editor) -> Unit) {
        val editor = factory.createEditor(myFixture.editor.document, project)
        try {
            check(editor)
        } finally {
            factory.releaseEditor(editor)
        }
        assertNoControllers(editor)
    }

    private fun assertNoControllers(editor: Editor) {
        assertNull(editor.getUserData(SemanticFoldingController.CONTROLLER_KEY))
        assertNull(editor.getUserData(ExitPointController.CONTROLLER_KEY))
        assertNull(editor.getUserData(FadeUnrelatedController.CONTROLLER_KEY))
    }
}
