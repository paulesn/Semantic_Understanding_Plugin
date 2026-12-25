package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.util.ui.UIUtil
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.split.SplitCommentController
import com.semanticunderstanding.core.split.SplitCommentPanel
import com.semanticunderstanding.core.split.SplitViewStateService
import com.semanticunderstanding.core.testing.FakeLanguageSupport
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeText

/** Renames and moves files on disk, whose cards and comment pane have to follow them. */
class RenamedFilesPlatformTest : HeavyPlatformTestCase() {

    private val directory: Path get() = Path.of(project.basePath!!)
    private val listener by lazy { SemanticFoldingEditorFactoryListener(project) }
    private val editors = mutableListOf<Editor>()

    override fun setUp() {
        super.setUp()
        FakeLanguageSupport.register(testRootDisposable)
        SemanticFreshnessService.getInstance(project)
    }

    override fun tearDown() {
        try {
            editors.toList().forEach(::close)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testClosedFilesKeepTheirCardsAndPane() {
        val file = write("old/a.txt")
        val other = write("other.txt")
        for (each in listOf(file, other)) close(open(each).also(::collapseStopAndShowPane))

        edit { file.rename(this, "b.txt") }
        edit { file.move(this, other.parent) }
        edit { file.move(this, virtualFile(directory.resolve("old"))) }
        edit { file.parent.rename(this, "new") }
        assertEquals(setOf("new/b.txt", "other.txt"), FoldStatePersistenceService.getInstance(project).state.collapsedKeysByFile.keys)
        assertEquals(setOf("new/b.txt", "other.txt"), SplitViewStateService.getInstance(project).state.enabledFiles.toSet())
        for (each in listOf(file, other)) {
            val editor = open(each)
            waitForCards(editor, "Stops")
            assertTrue(each.path, hasPane(editor))
        }
    }

    fun testNothingIsLeftOfAnOverwrittenFile() {
        val overwritten = write("b.txt")
        close(open(overwritten).also(::collapseStopAndShowPane))
        val file = write("a.txt")
        edit {
            overwritten.delete(this)
            file.rename(this, "b.txt")
        }
        val editor = open(file)
        waitForBlocks(editor)
        assertEquals(emptyList<String>(), cards(editor))
        assertFalse(hasPane(editor))
    }

    fun testOpenEditorsKeepTheirCardsAndPane() {
        val file = write("a.txt")
        val editor = open(file)
        collapseStopAndShowPane(editor)
        edit { file.rename(this, "b.txt") }
        controllerOf(editor).syncFolding()
        assertEquals(listOf("Stops"), cards(editor))
        assertTrue(hasPane(editor))
        close(editor)

        val reopened = open(file)
        waitForCards(reopened, "Stops")
        assertTrue(hasPane(reopened))
    }

    fun testCardsOfCodeThatIsIncompleteWhileRenamingReturn() {
        val file = write("a.txt")
        val editor = open(file)
        collapseStopAndShowPane(editor)
        val document = editor.document
        edit { document.setText(CODE.replace("fn stop", "fn ")) }
        controllerOf(editor).syncFolding()
        assertEquals(emptyList<String>(), cards(editor))

        edit { file.rename(this, "b.txt") }
        edit { document.insertString(document.text.indexOf("fn ()") + 3, "stop") }
        assertEquals(CODE, document.text)
        controllerOf(editor).syncFolding()
        assertEquals(listOf("Stops"), cards(editor))
    }

    fun testCardsAreRememberedWhileTheNameIsNotSupported() {
        val file = write("a.txt")
        val editor = open(file)
        collapseStopAndShowPane(editor)
        edit { file.rename(this, "a.bak") }
        edit { editor.document.insertString(0, "\n") }
        controllerOf(editor).syncFolding()
        edit { file.rename(this, "a.txt") }
        assertEquals(listOf("Stops"), cards(editor))
        close(editor)
        waitForCards(open(file), "Stops")
    }

    fun testOpenEditorsAreEquippedOnceTheNameIsSupported() {
        runBlocking { SemanticUnderstandingStartupActivity().execute(project) }
        val file = write("a.txt")
        close(open(file).also(::collapseStopAndShowPane))
        edit { file.rename(this, "a.bak") }
        val editor = open(file)
        assertNull(editor.getUserData(SemanticFoldingController.CONTROLLER_KEY))

        edit { file.rename(this, "a.txt") }
        waitForCards(editor, "Stops")
        assertTrue(hasPane(editor))
    }

    private fun collapseStopAndShowPane(editor: Editor) {
        waitForBlocks(editor)
        controllerOf(editor).collapseRange(5, 8)
        SplitCommentController.enable(editor)
        assertEquals(listOf("Stops"), cards(editor))
        assertTrue(hasPane(editor))
    }

    private fun write(path: String): VirtualFile =
        virtualFile(directory.resolve(path).createParentDirectories().apply { writeText(CODE) })

    private fun virtualFile(path: Path): VirtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!

    private fun edit(change: () -> Unit) = WriteCommandAction.runWriteCommandAction(project, change)

    /** Opens [file] in a new editor with everything that is attached to editors by the plugin. */
    private fun open(file: VirtualFile): Editor {
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        val editor = EditorFactory.getInstance().createEditor(document, project, file, false, EditorKind.MAIN_EDITOR)
        editors += editor
        listener.attachIfSupported(editor)
        return editor
    }

    private fun close(editor: Editor) {
        editors -= editor
        listener.detach(editor)
        EditorFactory.getInstance().releaseEditor(editor)
    }

    private fun controllerOf(editor: Editor) = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!

    private fun cards(editor: Editor): List<String> =
        SemanticFoldingController.collapsedCards(editor).map { (it.renderer as SemanticCardFoldRenderer).block.summary }

    private fun hasPane(editor: Editor): Boolean =
        UIUtil.findComponentOfType(editor.component, SplitCommentPanel::class.java) != null

    /** Waits until the text was analyzed for the first time, which is when remembered cards appear. */
    private fun waitForBlocks(editor: Editor) =
        waitUntil("the handles of the blocks") { editor.foldingModel.allFoldRegions.isNotEmpty() }

    private fun waitForCards(editor: Editor, vararg expected: String) =
        waitUntil("the cards ${expected.toList()}") { cards(editor) == expected.toList() }

    private fun waitUntil(expected: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Waited in vain for $expected" }, condition, 15)

    private companion object {
        val CODE = """
            // Starts
            fn start() {
                go() // now
            }

            // Stops
            fn stop() {
                halt() // at once
            }
        """.trimIndent() + "\n"
    }
}
