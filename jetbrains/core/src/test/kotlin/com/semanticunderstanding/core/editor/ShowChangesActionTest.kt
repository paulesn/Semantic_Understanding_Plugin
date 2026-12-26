package com.semanticunderstanding.core.editor

import com.intellij.diff.DiffManager
import com.intellij.diff.chains.DiffRequestChain
import com.intellij.diff.chains.SimpleDiffRequestChain.DiffRequestProducerWrapper
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Computable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.util.LineSeparator
import com.intellij.util.concurrency.AppExecutorUtil
import com.semanticunderstanding.core.freshness.Baseline
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.freshness.OutdatedBlock
import com.semanticunderstanding.core.freshness.SearchOutcome
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.freshness.SemanticHashStore
import com.semanticunderstanding.core.freshness.StoredBlockHash
import com.semanticunderstanding.core.git.runGit
import com.semanticunderstanding.core.testing.FakeLanguageSupport
import com.semanticunderstanding.core.ui.EditorMessage
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import javax.swing.SwingUtilities
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Compares blocks of files on disk with the code their outdated descriptions were about. */
class ShowChangesActionTest : HeavyPlatformTestCase() {

    private val directory: Path get() = Path.of(project.basePath!!)
    private val hashFile: Path get() = directory.resolve(".idea/semantic-hashes.json")
    private val editors = mutableListOf<Editor>()
    private val messages = mutableListOf<String>()
    private val links = mutableListOf<EditorMessage.Link>()
    private val comparisons = mutableListOf<SimpleDiffRequest>()

    private val action = ShowChangesAction(object : ShowChangesAction.Output() {
        override fun show(editor: Editor, message: String, link: EditorMessage.Link?) {
            messages += message
            links += listOfNotNull(link)
        }

        override fun show(project: Project, comparison: DiffRequestChain) {
            comparisons += (comparison.requests.single() as DiffRequestProducerWrapper).request as SimpleDiffRequest
        }
    })

    override fun isCreateDirectoryBasedProject(): Boolean = true

    override fun setUp() {
        super.setUp()
        FakeLanguageSupport.register(testRootDisposable)
        directory.createDirectories()
    }

    override fun tearDown() {
        try {
            editors.toList().forEach(::close)
        } finally {
            super.tearDown()
        }
    }

    fun testCodeThatWasNeverCommitted() {
        val editor = open(write("a.txt", text("go()")))
        waitFor(editor, "FRESH")
        assertFalse("Nothing is outdated", isAvailable(editor))
        // While the user is typing, the block cannot be found for a moment
        replace(editor, "}", "")
        syncFolding(editor)
        assertEquals("", statuses(editor))
        replace(editor, "go()\n", "go(2)\n}")
        replace(editor, "import\n", "import 2\nimport 3\n")
        waitFor(editor, "STALE")

        val request = compare(editor)
        assertEquals("a.txt: start", request.title)
        assertEquals(listOf("Verified code (kept on this computer)", "Current code"), request.contentTitles)
        val (former, current) = request.contents.map { it as DocumentContent }
        assertEquals("import 2\nimport 3\n// Starts\nfn start() {\n    go()\n}\nend\n", former.document.text)
        assertFalse(former.document.isWritable)
        assertSame(editor.document, current.document)
        assertEquals(Side.RIGHT to 4, request.getUserData(DiffUserDataKeys.SCROLL_TO_LINE)!!.let { it.first to it.second })
    }

    fun testVerifiedCodeInTheHistory() {
        val file = commit("a.txt", text("first()"), time = 1000)
        commit("a.txt", text("verified()", import = "import 2"), time = 2000)
        commit("a.txt", text("third()"), time = 3000)
        file.writeText(text("fourth()"))
        verify("a.txt", "verified()", time = 2500)
        val editor = open(file)
        waitFor(editor, "STALE")
        assertEquals(text("verified()"), formerText(compare(editor)))
        val commit = runGit(directory, "rev-parse", "HEAD~1").take(7)
        assertEquals("Verified code ($commit, 1970-01-01)", comparisons.last().contentTitles.first())
    }

    fun testDescriptionsJudgedByTheirAge() {
        val file = commit("a.txt", text("go()"), time = 1772539200)
        commit("a.txt", text("go(2)"), time = 1772600000)
        val editor = open(file)
        waitFor(editor, "STALE")
        assertEquals(text("go()"), formerText(compare(editor)))
        val commit = runGit(directory, "rev-parse", "HEAD~1").take(7)
        assertEquals("Code when it was described ($commit, 2026-03-03)", comparisons.last().contentTitles.first())
    }

    fun testOnlyTheFormattingHasChanged() {
        val file = commit("a.txt", text("go(1, 2)"), time = 1000)
        commit("a.txt", text("go(\n        1,\n        2\n    ) // Now"), time = 2000)
        val editor = open(file)
        waitFor(editor, "STALE")
        assertEquals("Only the formatting or the comments of this block have changed since it was described.", explain(editor))
        // Swing dispatches clicks without any lock
        val clicked = CompletableFuture<Unit>()
        clicked.completeAsync({ links.single().onClicked() }, SwingUtilities::invokeLater)
        PlatformTestUtil.waitForFuture(clicked, 15_000)
        waitFor(editor, "FRESH")
        assertFalse(isAvailable(editor))
    }

    fun testBlocksWithTheSameCodeKeepTheirOwnComments() {
        val steps = "// @step: First\ngo()\n// @end\n// @step: Second\n  go()\n// @end\n"
        val editor = open(write("a.txt", "// @step: Outer\n${steps}// @end\n"))
        waitFor(editor, "FRESH FRESH FRESH")
        val start = editor.document.text.indexOf("go()")
        WriteCommandAction.runWriteCommandAction(project) { editor.document.replaceString(start, start + 4, "go(2)") }
        waitFor(editor, "STALE STALE FRESH")
        assertEquals("// @step: Outer\n${steps}// @end\n", formerText(compare(editor, "go(2)")))
        assertEquals("a.txt: First", comparisons.last().title)
        assertEquals("// @step: Outer\n${steps}// @end\n", formerText(compare(editor, "// @step: Outer")))
        assertEquals("a.txt: Outer", comparisons.last().title)
    }

    fun testOnlyTheComparedBlockIsMarked() {
        fun twin(value: String) = "// Runs\nfn run() {\n    go($value)\n}\n"
        val editor = open(write("a.txt", twin("1") + twin("2") + twin("3")))
        waitFor(editor, "FRESH FRESH FRESH")
        listOf("1", "2", "3").forEach {
            replace(editor, "go($it)", "go(${it}0)")
            syncFolding(editor)
        }
        waitFor(editor, "STALE STALE STALE")
        val request = compare(editor, "go(20)")
        assertEquals(twin("10") + twin("2") + twin("30"), formerText(request))
        val mark = request.getUserData(DiffUserDataKeys.CONTEXT_ACTIONS)!!.single()
        replace(editor, twin("10"), "")
        waitFor(editor, "STALE STALE")
        mark.actionPerformed(event(mark, null))
        syncFolding(editor)
        assertEquals("Nobody has looked at the other one", "STALE STALE", statuses(editor))
    }

    fun testCodeShownToAModel() {
        val editor = open(write("a.txt", "fn start() {\n    go()\n}\n"))
        syncFolding(editor)
        replace(editor, "go()", "go(2)")
        val description = "// Starts\n"
        WriteCommandAction.runWriteCommandAction(project) { editor.document.insertString(0, description) }
        val code = listOf("fn start() {", "    go()", "}")
        SemanticFoldingController.markDescribed(editor, 0, 3, description, code, isUpToDate = false)
        waitFor(editor, "STALE")
        assertEquals("The model saw no description", "fn start() {\n    go()\n}\n", formerText(compare(editor)))

        // The code is incomplete when the answer arrives
        val other = open(write("b.txt", "fn stop() {\n    halt()\n}\n"))
        syncFolding(other)
        replace(other, "halt()\n}", "halt(2)\n")
        WriteCommandAction.runWriteCommandAction(project) { other.document.insertString(0, description) }
        SemanticFoldingController.markDescribed(other, 0, 3, description, listOf("fn stop() {", "    halt()", "}"), isUpToDate = false)
        replace(other, "halt(2)\n", "halt(2)\n}")
        waitFor(other, "STALE")
        assertEquals("fn stop() {\n    halt()\n}\n", formerText(compare(other, "halt")))
    }

    fun testDescriptionsVerifiedSinceTheyWereWritten() {
        val file = commit("a.txt", text("go()"), time = 1772539200)
        commit("a.txt", text("go(2)"), time = 1772600000)
        val editor = open(file)
        waitFor(editor, "STALE")
        val service = SemanticFreshnessService.getInstance(project)
        service.markFresh(editor.document, SemanticFoldingController.currentBlocks(editor).single())
        waitFor(editor, "FRESH")
        // Neither saving nor the name of the function matters
        replace(editor, "go(2)", "go(3)")
        waitFor(editor, "STALE")
        assertEquals(text("go(2)"), formerText(compare(editor)))
        listOf("begin", "launch").forEach { name ->
            replace(editor, "fn ${if (name == "begin") "start" else "begin"}", "fn $name")
            syncFolding(editor)
            waitFor(editor, "STALE")
            FileDocumentManager.getInstance().saveAllDocuments()
            assertEquals("$name: the last code that was verified", text("go(2)"), formerText(compare(editor)))
        }
    }

    fun testAnotherFunctionWithTheSameDescriptionDoesNotMatter() {
        fun file(first: String, second: String) = "// Runs\nfn first() {\n    $first\n}\n// Runs\nfn second() {\n    $second\n}\n"
        val file = commit("a.txt", file("one()", "two()"), time = 1772539200)
        commit("a.txt", file("one()", "two(2)"), time = 1772600000)
        val editor = open(file)
        waitFor(editor, "FRESH STALE")
        replace(editor, file("one()", "").substringBefore("// Runs\nfn second"), "")
        syncFolding(editor)
        waitFor(editor, "STALE")
        assertEquals("// Runs\nfn second() {\n    two()\n}\n", formerText(compare(editor, "two")))
        assertTrue(comparisons.last().contentTitles.first().startsWith("Code when it was described"))
    }

    fun testTheIconStaysIfTheBlockIsRenamed() {
        val file = commit("a.txt", text("go()"), time = 1772539200)
        commit("a.txt", text("go(2)"), time = 1772600000)
        val editor = open(file)
        waitFor(editor, "STALE")
        val mark = compare(editor).getUserData(DiffUserDataKeys.CONTEXT_ACTIONS)!!.single()
        replace(editor, "fn start", "fn begin")
        syncFolding(editor)
        waitFor(editor, "STALE")
        assertTrue("A click tells what to do", isEnabled(mark))
        mark.actionPerformed(event(mark, null))
        assertEquals("STALE", statuses(editor))
    }

    fun testTheComparisonShowsNothingButTheChange() {
        val file = write("a.txt", text("go()").replace("\n", "\r\n"))
        val editor = open(file)
        waitFor(editor, "FRESH")
        replace(editor, "    go()\n}", "    go()\n    wait()\n}")
        waitFor(editor, "STALE")
        val request = compare(editor)
        assertEquals(listOf(LineSeparator.CRLF, LineSeparator.CRLF), request.contents.map { (it as DocumentContent).lineSeparator })
        assertEquals(text("go()"), formerText(request))
        assertEquals(4, request.getUserData(DiffUserDataKeys.SCROLL_TO_LINE)!!.second)
    }

    fun testFilesThatWereRenamed() {
        commit("old.txt", text("go()"), time = 1000)
        directory.resolve("old.txt").moveTo(directory.resolve("new.txt"))
        runGit(directory, "add", "-A")
        commit("new.txt", text("go(2)"), time = 2000)
        verify("new.txt", "go()", time = 1500)
        val editor = open(directory.resolve("new.txt"))
        waitFor(editor, "STALE")
        // Not known to git yet
        WriteCommandAction.runWriteCommandAction(project) {
            FileDocumentManager.getInstance().getFile(editor.document)!!.rename(this, "newer.txt")
        }
        waitFor(editor, "STALE")
        assertEquals(text("go()"), formerText(compare(editor)))
        assertEquals("newer.txt: start", comparisons.last().title)
    }

    fun testTellsWhyThereIsNothingToCompare() {
        val file = write("a.txt", text("go(2)"))
        verify("a.txt", "go()", time = 1000)
        val editor = open(file)
        waitFor(editor, "STALE")
        val nowhere = "The code that this description was verified against was not found. " +
            "It is neither in the Git history of a.txt nor kept on this computer."
        assertEquals("no repository", nowhere, explain(editor))
        commit("a.txt", text("go(2)"), time = 2000)
        assertEquals(nowhere, explain(editor))
        directory.resolve(".git/config").writeText("[core")
        assertTrue(explain(editor), explain(editor).startsWith("The code that this description was verified against was not found, as Git could not read the history of a.txt: bad config line"))
        TrustedProjects.setProjectTrusted(project, false)
        assertEquals("The code that this description was verified against was not found, as Git is only used for files of trusted projects.", explain(editor))
    }

    fun testNothingIsRecordedAboutFilesElsewhere() {
        val editor = open(createTempDirectory().toPath().resolve("a.txt").apply { writeText(text("go()")) })
        SemanticFreshnessService.getInstance(project).markFresh(editor.document, SemanticFoldingController.currentBlocks(editor).single())
        replace(editor, "go()", "go(2)")
        waitFor(editor, "STALE")
        assertEquals("The code that this description was verified against was not found, as nothing is recorded about files outside of the project.", explain(editor))
    }

    fun testVersionsThatCannotBeRead() {
        val file = commit("a.txt", text("go()"), time = 1000)
        val blob = runGit(directory, "rev-parse", "HEAD:a.txt").trim()
        commit("a.txt", text("go(2)"), time = 2000)
        verify("a.txt", "go()", time = 1500)
        directory.resolve(".git/objects/${blob.take(2)}/${blob.drop(2)}").toFile().delete()
        val editor = open(file)
        waitFor(editor, "STALE")
        assertTrue(explain(editor), messages.single().endsWith("nor kept on this computer. 1 version is not available on this computer."))
    }

    fun testTheSearchEndsEarlyIfItTakesTooLongOrIsCancelled() {
        repeat(3) { commit("a.txt", text("go($it)"), time = 1000L + it) }
        val editor = open(directory.resolve("a.txt"))
        val file = FileDocumentManager.getInstance().getFile(editor.document)!!
        val paths = SemanticFreshnessService.getInstance(project).gitPathsOf(file)
        val baseline = Baseline.Verified("aaaaaaaaaaaa", time = null)
        fun search(maxSeconds: Int, isCancelled: Boolean = false): SearchOutcome {
            val search = FormerCodeSearch(project, file, FakeLanguageSupport(), paths, maxSeconds)
            val indicator = EmptyProgressIndicator()
            val find = Computable {
                if (isCancelled) indicator.cancel()
                search.find(baseline, OutdatedBlock("", emptyList()), indicator)
            }
            val task = Callable { ProgressManager.getInstance().runProcess(find, indicator) }
            return PlatformTestUtil.waitForFuture(AppExecutorUtil.getAppExecutorService().submit(task), 15_000)
        }
        assertEquals(SearchOutcome.Missing(searched = 3), search(maxSeconds = 10))
        assertEquals(SearchOutcome.Missing(unfinished = 3), search(maxSeconds = -1))
        val cancelled = runCatching { search(maxSeconds = 10, isCancelled = true) }.exceptionOrNull()
        assertTrue("$cancelled", generateSequence(cancelled) { it.cause }.any { it is ProcessCanceledException })
    }

    fun testCopiesAreOfUseWithoutGit() {
        TrustedProjects.setProjectTrusted(project, false)
        val editor = open(write("a.txt", text("go()")))
        waitFor(editor, "UNKNOWN")
        SemanticFreshnessService.getInstance(project).markFresh(editor.document, SemanticFoldingController.currentBlocks(editor).single())
        // An editor that is closed has not seen the change
        FileDocumentManager.getInstance().saveAllDocuments()
        waitUntil("the hash to be stored") { hashFile.exists() }
        close(editor)
        val document = editor.document
        WriteCommandAction.runWriteCommandAction(project) { document.setText(text("go(2)")) }
        FileDocumentManager.getInstance().saveAllDocuments()
        val another = open(directory.resolve("a.txt"))
        waitFor(another, "STALE")
        assertEquals(text("go()"), formerText(compare(another)))
    }

    fun testMarkingAsAccurateInTheComparison() {
        val twoBlocks = "${text("go()")}// Stops\nfn stop() {\n    halt()\n}\n"
        val editor = open(write("a.txt", twoBlocks))
        waitFor(editor, "FRESH FRESH")
        replace(editor, "go()", "go(2)")
        replace(editor, "halt()", "halt(2)")
        waitFor(editor, "STALE STALE")
        val request = compare(editor)

        val shown = Disposer.newDisposable(testRootDisposable)
        DiffManager.getInstance().createRequestPanel(project, shown, null).setRequest(request)
        val mark = request.getUserData(DiffUserDataKeys.CONTEXT_ACTIONS)!!.single()
        assertTrue(isEnabled(mark))
        // Neither where the caret is nor whether the file has an editor of its own matters
        close(editor)
        replace(editor, "import\n", "import 2\n\n")
        mark.actionPerformed(event(mark, null))
        assertFalse(isEnabled(mark))
        val tracked = SemanticFreshnessService.getInstance(project).trackedDocuments
        assertTrue(editor.document in tracked)

        FileDocumentManager.getInstance().saveAllDocuments()
        val another = open(directory.resolve("a.txt"))
        waitFor(another, "FRESH STALE")
        replace(another, "go(2)", "go(3)")
        waitFor(another, "STALE STALE")
        assertTrue(isEnabled(mark))
        replace(another, "// Starts", "// Starts it")
        waitFor(another, "FRESH STALE")
        assertFalse("There is nothing to be marked anymore", isEnabled(mark))
        mark.actionPerformed(event(mark, null))
        waitFor(another, "FRESH STALE")

        close(another)
        FileDocumentManager.getInstance().saveAllDocuments()
        Disposer.dispose(shown)
        waitUntil("the document to be forgotten") { editor.document !in tracked }
    }

    fun testEditsInTheComparisonAreNoticedWithoutAnEditorOfTheFile() {
        val editor = open(write("a.txt", "${text("go()")}// Stops\nfn stop() {\n    halt()\n}\n"))
        waitFor(editor, "FRESH FRESH")
        replace(editor, "go()", "go(2)")
        waitFor(editor, "STALE FRESH")
        val request = compare(editor)
        val shown = Disposer.newDisposable(testRootDisposable)
        val panel = DiffManager.getInstance().createRequestPanel(project, shown, null).apply { setRequest(request) }
        val mark = request.getUserData(DiffUserDataKeys.CONTEXT_ACTIONS)!!.single()
        close(editor)
        mark.actionPerformed(event(mark, null))
        FileDocumentManager.getInstance().saveAllDocuments()
        // Like choosing another kind of viewer
        panel.setRequest(null)
        panel.setRequest(request)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        assertFalse(isEnabled(mark))

        replace(editor, "halt()", "halt(2)")
        mark.actionPerformed(event(mark, null))
        replace(editor, "go(2)", "go(3)")
        mark.actionPerformed(event(mark, null))
        // What was marked is stored although the text was edited again before it was saved
        val marked = listOf("// Starts", "fn start() {", "    go(3)", "}").let { BlockContentHasher.computeBodyHash(it, it.indices) }
        replace(editor, "go(3)", "go(4)")
        FileDocumentManager.getInstance().saveAllDocuments()
        waitUntil("the marked code to be recorded") { hashFile.exists() && marked in hashFile.readText() }
        replace(editor, "go(4)", "go(3)")
        FileDocumentManager.getInstance().saveAllDocuments()
        Disposer.dispose(shown)
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
        val another = open(directory.resolve("a.txt"))
        waitFor(another, "FRESH STALE")
        assertTrue(formerText(compare(another, "halt")).endsWith("    halt()\n}\n"))
    }

    fun testTheBlockIsTheOneTheUserMeans() {
        val nested = "// Outer\nfn outer() {\n    // @step: Inner\n    go()\n    // @end\n    wait()\n}\nend\n"
        val editor = open(write("a.txt", nested))
        waitFor(editor, "FRESH FRESH")
        replace(editor, "go()", "go(2)")
        waitFor(editor, "STALE STALE")
        assertEquals("a.txt: Inner", compare(editor, "go(2)").title)
        assertEquals("a.txt: outer", compare(editor, "wait()").title)
        editor.caretModel.moveToOffset(editor.document.textLength - 1)
        assertFalse(isAvailable(editor))

        // The start of a card, where a click leads to
        val steps = open(write("b.txt", "// @step: Outer\n// @step: Inner\ngo()\n// @end\nwait()\n// @end\n"))
        waitFor(steps, "FRESH FRESH")
        replace(steps, "go()", "go(2)")
        waitFor(steps, "STALE STALE")
        SemanticFoldingController.collapseAll(steps)
        steps.caretModel.moveToOffset(0)
        assertEquals("b.txt: Outer", compare(steps, null).title)
        assertTrue(SemanticFoldingController.collapsedCards(steps).isNotEmpty())
    }

    fun testTheTextWasEditedSinceItWasAnalyzed() {
        val file = commit("a.txt", text("go()"), time = 1772539200)
        commit("a.txt", text("go(2)"), time = 1772600000)
        val editor = open(file)
        waitFor(editor, "STALE")
        replace(editor, "import\n", "import 2\nimport 3\n")
        replace(editor, "go(2)", "go(3)")
        assertEquals("import 2\nimport 3\n// Starts\nfn start() {\n    go()\n}\nend\n", formerText(compare(editor)))
        replace(editor, "// Starts\nfn start() {\n    go(3)\n}\n", "")
        editor.caretModel.moveToOffset(0)
        assertFalse(isAvailable(editor))
    }

    /** A function with a description, and lines around it. */
    private fun text(body: String, import: String = "import"): String = "$import\n// Starts\nfn start() {\n    $body\n}\nend\n"

    private fun formerText(request: SimpleDiffRequest): String = (request.contents.first() as DocumentContent).document.text

    /** Performs the action at the text [place], or at the caret, and returns what it opens. */
    private fun compare(editor: Editor, place: String? = "go"): SimpleDiffRequest {
        comparisons.clear()
        perform(editor, place)
        waitUntil("the comparison") { comparisons.isNotEmpty() || messages.isNotEmpty() }
        assertEquals(emptyList<String>(), messages)
        return comparisons.single()
    }

    /** Performs the action and returns what it says. */
    private fun explain(editor: Editor): String {
        perform(editor, "go")
        waitUntil("a message") { messages.isNotEmpty() }
        return messages.single()
    }

    private fun perform(editor: Editor, place: String?) {
        messages.clear()
        if (place != null) editor.caretModel.moveToOffset(editor.document.text.indexOf(if (place in editor.document.text) place else "fn"))
        assertTrue(isAvailable(editor))
        action.actionPerformed(event(action, editor))
    }

    private fun isAvailable(editor: Editor): Boolean = event(action, editor).also(action::update).presentation.isEnabledAndVisible

    private fun isEnabled(action: AnAction): Boolean = event(action, null).also(action::update).presentation.isEnabled

    private fun event(action: AnAction, editor: Editor?): AnActionEvent {
        val context = SimpleDataContext.builder().add(CommonDataKeys.PROJECT, project).add(CommonDataKeys.EDITOR, editor).build()
        return TestActionEvent.createTestEvent(action, context)
    }

    /** Records that the description in the file called [name] was verified against the function with [body]. */
    private fun verify(name: String, body: String, time: Long) {
        val lines = text(body).split("\n")
        val block = FakeLanguageSupport.functionBlocks(lines).single()
        val key = BlockContentHasher.computeIdentityKeys(name, listOf(block)).single().toStorageKey()
        val entry = StoredBlockHash(BlockContentHasher.computeBlockBodyHash(block, lines), time)
        hashFile.apply { parent.createDirectories() }.writeText(SemanticHashStore.serialize(mapOf(key to entry)))
    }

    private fun write(name: String, content: String): Path = directory.resolve(name).apply { writeText(content) }

    private fun commit(name: String, content: String, time: Long): Path {
        if (!directory.resolve(".git").exists()) runGit(directory, "init", "-q")
        val file = write(name, content)
        runGit(directory, "add", name)
        runGit(directory, "commit", "-q", "-m", "Change", "--date=@$time +0000")
        return file
    }

    private fun open(file: Path): Editor {
        val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
        val document = FileDocumentManager.getInstance().getDocument(virtualFile)!!
        val editor = EditorFactory.getInstance().createEditor(document, project, virtualFile, false, EditorKind.MAIN_EDITOR)
        editors += editor
        SemanticFoldingController.attachTo(editor)
        syncFolding(editor)
        return editor
    }

    private fun close(editor: Editor) {
        if (!editors.remove(editor)) return
        Disposer.dispose(editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!)
        EditorFactory.getInstance().releaseEditor(editor)
    }

    private fun replace(editor: Editor, from: String, to: String) = WriteCommandAction.runWriteCommandAction(project) {
        val start = editor.document.text.lastIndexOf(from)
        editor.document.replaceString(start, start + from.length, to)
    }

    private fun syncFolding(editor: Editor) = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!.syncFolding()

    private fun statuses(editor: Editor): String = AnalyzedBlocks.of(editor).joinToString(" ") { it.block.freshness.name }

    /** Waits until the blocks have one of the [expected] statuses. */
    private fun waitFor(editor: Editor, vararg expected: String) {
        val message = { "${expected.asList()} expected, but was ${statuses(editor)}" }
        PlatformTestUtil.waitWithEventsDispatching(message, { statuses(editor) in expected }, 15)
    }

    private fun waitUntil(expected: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Waited in vain for $expected" }, condition, 15)
}
