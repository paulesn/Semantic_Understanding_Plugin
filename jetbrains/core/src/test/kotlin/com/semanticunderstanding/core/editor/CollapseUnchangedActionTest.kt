package com.semanticunderstanding.core.editor

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.semanticunderstanding.core.git.runGit
import com.semanticunderstanding.core.testing.FakeLanguageSupport
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/** Compares files on disk with their history. */
class CollapseUnchangedActionTest : HeavyPlatformTestCase() {

    private val directory: Path get() = Path.of(project.basePath!!)
    private val editors = mutableListOf<Editor>()
    private val messages = mutableListOf<String>()

    private val text = "fn one() {\n    a()\n}\n\nfn two() {\n    b()\n}\n\nfn three() {\n    c()\n}\n"

    override fun isCreateDirectoryBasedProject(): Boolean = true

    override fun setUp() {
        super.setUp()
        FakeLanguageSupport.register(testRootDisposable)
        directory.createDirectories()
    }

    override fun tearDown() {
        try {
            for (editor in editors) {
                Disposer.dispose(editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!)
                EditorFactory.getInstance().releaseEditor(editor)
            }
        } finally {
            super.tearDown()
        }
    }

    fun testUnsavedChangesCount() {
        val editor = open(commit("a.txt", text))
        assertEquals("No code or comment has changed since the last commit.", perform(editor))
        assertEquals(emptyList<String>(), cards(editor))

        replace(editor, "b()", "b2()")
        assertEquals("1 block changed since the last commit. Run the command again to go back.", perform(editor))
        assertEquals(listOf("one", "three"), cards(editor))
        assertNull("Going back speaks for itself", perform(editor))
        assertEquals(emptyList<String>(), cards(editor))
    }

    fun testCommittedChangesAreComparedWithTheMainBranch() {
        val file = commit("a.txt", text)
        git("checkout", "-q", "-b", "feature")
        val editor = open(file)
        assertEquals("No code or comment has changed since the last commit shared with main.", perform(editor))
        file.writeText(text.replace("b()", "b2()"))
        git("commit", "-q", "-am", "Change")
        file.toFile().let { LocalFileSystem.getInstance().refreshAndFindFileByIoFile(it) }!!.refresh(false, false)
        assertEquals("1 block changed since the last commit shared with main. Run the command again to go back.", perform(editor))
        assertEquals(listOf("one", "three"), cards(editor))

        // What is not committed yet matters more
        replace(editor, "c()", "c2()")
        assertEquals("1 block changed since the last commit. Run the command again to go back.", perform(editor))
        assertEquals(listOf("one", "two"), cards(editor))

        val other = open(commit("b.txt", text))
        val isNew = "No code or comment has changed since the last commit, and all of this file is new since the last commit shared with main."
        assertEquals(isNew, perform(other))
        git("checkout", "-q", "--orphan", "alone")
        git("commit", "-q", "-m", "Start anew")
        assertEquals("No code or comment has changed since the last commit. No commit shared with main was found.", perform(other))
    }

    fun testTellsWhyNothingCanBeCompared() {
        val file = write("a.txt", text)
        val editor = open(file)
        assertEquals("This file is not in a Git repository.", perform(editor))
        git("init", "-q", "--initial-branch=main")
        assertEquals("There is no commit to compare with yet.", perform(editor))
        commit("b.txt", text)
        assertEquals("This file is new since the last commit, so there is nothing to collapse.", perform(editor))
        assertEquals("Code outside of blocks changed since the last commit.", perform(open(commit("c.txt", "a")).also { replace(it, "a", "b") }))
        assertEquals(emptyList<String>(), editors.flatMap(::cards))

        val outside = createTempDirectory().toPath().resolve("a.txt").apply { writeText(text) }
        assertEquals("Git is only used for files of trusted projects.", perform(open(outside)))
    }

    fun testGitIsNotAskedInUntrustedProjects() {
        val editor = open(commit("a.txt", text))
        // Whatever git was asked for, it would fail
        directory.resolve(".git/config").writeText("[core")
        TrustedProjects.setProjectTrusted(project, false)
        replace(editor, "b()", "b2()")
        assertEquals("Git is only used for files of trusted projects.", perform(editor))
        TrustedProjects.setProjectTrusted(project, true)
        assertTrue(perform(editor)!!.startsWith("Git could not read the last commit: bad config line"))
    }

    fun testEncodingAndLineBreaksAreNoChange() {
        val file = directory.resolve("a.txt")
        file.writeBytes(("\uFEFF" + text.replace("b()", "ü()").replace("\n", "\r\n")).toByteArray())
        git("init", "-q", "--initial-branch=main")
        git("add", "a.txt")
        git("commit", "-q", "-m", "Add")
        val editor = open(file)
        assertEquals("No code or comment has changed since the last commit.", perform(editor))
        replace(editor, "c()", "c2()")
        assertEquals("1 block changed since the last commit. Run the command again to go back.", perform(editor))
        assertEquals(listOf("one", "two"), cards(editor))
    }

    fun testFilesRenamedInTheIdeAreFound() {
        val file = commit("a.txt", text)
        val editor = open(file)
        WriteCommandAction.runWriteCommandAction(project) {
            FileDocumentManager.getInstance().getFile(editor.document)!!.rename(this, "renamed.txt")
        }
        replace(editor, "b()", "b2()")
        assertEquals("1 block changed since the last commit. Run the command again to go back.", perform(editor))
        assertEquals(listOf("one", "three"), cards(editor))
    }

    /** Performs the action in [editor] and returns the message shown, if any. */
    private fun perform(editor: Editor): String? {
        messages.clear()
        val action = CollapseUnchangedAction { target, message ->
            assertSame(editor, target)
            messages += message
        }
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.EDITOR, editor).build()
        val event = TestActionEvent.createTestEvent(action, context)
        action.update(event)
        assertTrue(event.presentation.isEnabledAndVisible)
        val before = cards(editor)
        action.actionPerformed(event)
        // Going back takes no time
        if (cards(editor) == before) {
            PlatformTestUtil.waitWithEventsDispatching("There was no message", { messages.isNotEmpty() }, 15)
        }
        return messages.singleOrNull()
    }

    private fun cards(editor: Editor): List<String> = SemanticFoldingController.collapsedCards(editor)
        .map { (it.renderer as SemanticCardFoldRenderer).block.symbolName.orEmpty() }

    private fun replace(editor: Editor, from: String, to: String) = WriteCommandAction.runWriteCommandAction(project) {
        val start = editor.document.text.indexOf(from)
        editor.document.replaceString(start, start + from.length, to)
    }

    private fun write(name: String, content: String): Path = directory.resolve(name).apply { writeText(content) }

    /** Commits a new file, creating the repository if there is none yet. */
    private fun commit(name: String, content: String): Path {
        val file = write(name, content)
        if (!directory.resolve(".git").exists()) git("init", "-q", "--initial-branch=main")
        git("add", name)
        git("commit", "-q", "-m", "Add $name")
        return file
    }

    private fun git(vararg arguments: String) {
        runGit(directory, *arguments)
    }

    private fun open(file: Path): Editor {
        val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
        val document = FileDocumentManager.getInstance().getDocument(virtualFile)!!
        val editor = EditorFactory.getInstance().createEditor(document, project, virtualFile, false, EditorKind.MAIN_EDITOR)
        editors += editor
        SemanticFoldingController.attachTo(editor)!!.syncFolding()
        return editor
    }
}
