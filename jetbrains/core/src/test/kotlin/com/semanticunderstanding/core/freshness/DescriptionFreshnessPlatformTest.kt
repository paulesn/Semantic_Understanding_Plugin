package com.semanticunderstanding.core.freshness

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.PlatformTestUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.editor.AnalyzedBlocks
import com.semanticunderstanding.core.editor.BlocksListener
import com.semanticunderstanding.core.editor.GenerateDescriptionActionHandler
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.testing.FakeLanguageSupport
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Judges descriptions of files on disk, with and without a git history, through the cards showing the result. */
class DescriptionFreshnessPlatformTest : HeavyPlatformTestCase() {

    private val directory: Path get() = Path.of(project.basePath!!)
    private val hashFile: Path get() = directory.resolve(".idea/semantic-hashes.json")
    private val editors = mutableListOf<Editor>()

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

    fun testGitIsNotAskedInUntrustedProjects() {
        val marker = directory.resolve("executed")
        val file = commitOutdated()
        git("config", "core.fsmonitor", "touch '$marker'; false")
        TrustedProjects.setProjectTrusted(project, false)

        val editor = open(file)
        dispatchFor(1500)
        assertFalse("Opening a file must not run what the repository configures", marker.exists())
        assertEquals(FreshnessStatus.UNKNOWN, statusOf(editor))
        assertEquals("Nothing is known that could be recorded", emptySet<String>(), recordedKeys())

        TrustedProjects.setProjectTrusted(project, true)
        waitForStatus(FreshnessStatus.STALE, editor)
        assertTrue(marker.exists())
    }

    fun testEditsKeepTheStatusUntilGitHasAnswered() {
        val editor = open(commitOutdated())
        waitForStatus(FreshnessStatus.STALE, editor)
        repeat(3) { round ->
            edit(editor.document) { it.insertString(it.textLength, "// $round\n") }
            controllerOf(editor).syncFolding()
            assertEquals("right after edit $round", FreshnessStatus.STALE, statusOf(editor))
        }
    }

    fun testCommentsAddedToTheCodeDoNotOutdateItsDescription() {
        val file = directory.resolve("divided.txt")
        git("init", "-q")
        val versions = listOf("    go()\n    wait()", "    // @step: Leave\n    go()\n    // @end\n    wait()")
        versions.forEachIndexed { index, body ->
            file.writeText(described("Starts the engine", body))
            git("add", file.fileName.toString(), date = 1700000000L + index)
            git("commit", "-q", "-m", "Change", date = 1700000000L + index)
        }
        // Not committed yet
        file.writeText(file.readText().replace("    wait", "    // Until the light is green\n    wait"))
        waitForStatuses(open(file), "FRESH FRESH")
    }

    fun testChangedCodeNextToNewCommentsIsNoticed() {
        val file = directory.resolve("divided.txt")
        git("init", "-q")
        file.writeText(described("Starts the engine", "    // @step: Leave\n    go()\n    // @end\n    wait()"))
        git("add", file.fileName.toString())
        git("commit", "-q", "-m", "Add")
        file.writeText(file.readText().replace("    wait", "    // Until the light is green\n    // or not\n    keepWait"))
        waitForStatuses(open(file), "STALE FRESH")
    }

    fun testAllEditorsOfAFileLearnTheResult() {
        val file = commitOutdated()
        val editors = List(2) { open(file) }
        assertEquals(List(2) { FreshnessStatus.UNKNOWN }, editors.map(::statusOf))
        editors.forEach { waitForStatus(FreshnessStatus.STALE, it) }

        fun listed() = editors.map { editor -> AnalyzedBlocks.of(editor).map { it.block.freshness } }
        assertEquals(List(2) { listOf(FreshnessStatus.STALE) }, listed())
        val announced = mutableSetOf<Editor>()
        project.messageBus.connect(testRootDisposable).subscribe(BlocksListener.TOPIC, BlocksListener(announced::add))

        controllerOf(editors[0]).markBlockAccurate(cardOf(editors[0]))
        assertEquals(FreshnessStatus.FRESH, statusOf(editors[0]))
        waitForStatus(FreshnessStatus.FRESH, editors[1])
        waitUntil("both lists of blocks to be announced") { announced == editors.toSet() }
        assertEquals(List(2) { listOf(FreshnessStatus.FRESH) }, listed())
    }

    fun testEntriesOfOthersSurvive() {
        val editor = open(write("a.txt", described("Starts the engine")))
        waitForStatus(FreshnessStatus.FRESH, editor)
        waitUntil("the baseline to be stored") { recordedKeys().size == 1 }

        val theirs = "b.txt::stop::112233445566#0" to StoredBlockHash("abcdef123456", 1L)
        hashFile.writeText(SemanticHashStore.serialize(SemanticHashStore.deserialize(hashFile.readText()).orEmpty() + theirs))
        val other = open(write("c.txt", described("Stops the engine")))
        waitForStatus(FreshnessStatus.FRESH, other)
        waitUntil("the second baseline to be stored") { recordedKeys().any { it.startsWith("c.txt::") } }
        assertTrue(theirs.first in recordedKeys())
        assertEquals(3, recordedKeys().size)
    }

    fun testAConflictedFileIsNotOverwritten() {
        val conflicted = "{\n  \"version\": 1,\n  \"entries\": {\n<<<<<<< HEAD\n=======\n>>>>>>> theirs\n  }\n}\n"
        hashFile.parent.createDirectories()
        hashFile.writeText(conflicted)
        waitForStatus(FreshnessStatus.FRESH, open(write("a.txt", described("Starts the engine"))))
        dispatchFor(1200)
        assertEquals(conflicted, hashFile.readText())
    }

    fun testNothingIsVerifiedWhileTheFileIsConflicted() {
        val file = write("a.txt", described("Starts the engine"))
        close(open(file).also { waitUntil("the baseline to be stored") { recordedKeys().size == 1 } })
        val stored = hashFile.readText()
        file.writeText(described("Starts the engine", body = "    wait()"))
        refresh(file)
        hashFile.writeText("<<<<<<< HEAD\n$stored")
        refresh(hashFile)
        val editor = open(file)
        waitForStatus(FreshnessStatus.FRESH, editor)

        hashFile.writeText(stored)
        refresh(hashFile)
        waitForStatus(FreshnessStatus.STALE, editor)
        dispatchFor(1000)
        assertEquals(stored, hashFile.readText())
    }

    fun testChangesOfOthersAreNoticed() {
        val editor = open(write("a.txt", described("Starts the engine")))
        waitUntil("the baseline to be stored") { recordedKeys().size == 1 }
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(hashFile)!!
        val content = hashFile.readText()
        val bodyHash = SemanticHashStore.deserialize(content).orEmpty().values.single().bodyHash

        hashFile.writeText(content.replace(bodyHash, "aaaaaaaaaaaa-"))
        refresh(hashFile)
        waitForStatus(FreshnessStatus.STALE, editor)
        hashFile.writeText(content)
        refresh(hashFile)
        waitForStatus(FreshnessStatus.FRESH, editor)
    }

    fun testOnlyTheSavedWordingIsRecorded() {
        val editor = open(write("a.txt", described("S")))
        val document = editor.document
        waitUntil("the first wording to be stored") { recordedKeys().size == 1 }
        for ((index, char) in "tarts".withIndex()) {
            edit(document) { it.insertString("// S".length + index, char.toString()) }
            waitForStatus(FreshnessStatus.FRESH, editor)
        }
        dispatchFor(1000)
        assertEquals("Nothing about unsaved text is stored", 1, recordedKeys().size)

        save(document)
        waitUntil("the final wording to be stored") { recordedKeys().size == 2 }
        dispatchFor(1000)
        assertEquals(2, recordedKeys().size)
        waitForStatus(FreshnessStatus.FRESH, editor)
        edit(document) { it.insertString(it.text.indexOf("    go()"), "    wait()\n") }
        waitForStatus(FreshnessStatus.STALE, editor)
    }

    fun testTheWordingSavedWhileTypingIsRecorded() {
        val editor = open(write("a.txt", described("Start")))
        waitUntil("the first wording to be stored") { recordedKeys().size == 1 }
        edit(editor.document) { it.insertString("// Start".length, "s") }
        // Before the cards are refreshed, and git is asked about the new version
        save(editor.document)
        waitUntil("the second wording to be stored") { recordedKeys().size == 2 }
    }

    fun testUndoingAChangeUndoesWhatWasVerifiedAboutIt() {
        val editor = open(write("a.txt", described("Starts the engine")))
        waitForStatus(FreshnessStatus.FRESH, editor)
        waitUntil("the baseline to be stored") { recordedKeys().size == 1 }
        val stored = hashFile.readText()

        edit(editor.document) { it.insertString(it.text.indexOf("    go()"), "    wait()\n") }
        waitForStatus(FreshnessStatus.STALE, editor)
        controllerOf(editor).markBlockAccurate(cardOf(editor))
        controllerOf(editor).syncFolding()
        assertEquals(FreshnessStatus.FRESH, statusOf(editor))

        UndoManager.getInstance(project).undo(TextEditorProvider.getInstance().getTextEditor(editor))
        assertEquals(described("Starts the engine"), editor.document.text)
        waitForStatus(FreshnessStatus.FRESH, editor)
        dispatchFor(1000)
        assertEquals(stored, hashFile.readText())
    }

    fun testVerifiedCodeIsStoredOnSaveEvenIfTheEditorIsClosed() {
        val file = write("a.txt", described("Starts the engine"))
        val editor = open(file)
        waitUntil("the baseline to be stored") { recordedKeys().size == 1 }
        val before = hashFile.readText()
        edit(editor.document) { it.insertString(it.text.indexOf("    go()"), "    wait()\n") }
        waitForStatus(FreshnessStatus.STALE, editor)
        controllerOf(editor).markBlockAccurate(cardOf(editor))
        val document = editor.document
        close(editor)
        dispatchFor(1000)
        assertEquals(before, hashFile.readText())
        assertTracked(document)
        save(document)
        waitUntil("the verified code to be stored") { hashFile.readText() != before }
        assertTracked()

        waitForStatus(FreshnessStatus.FRESH, open(file))
    }

    fun testFilesOutsideOfTheProjectAreLeftAlone() {
        val outside = createTempDirectory().toPath()
        val marker = outside.resolve("executed")
        val file = commitOutdated(outside)
        git("config", "core.fsmonitor", "touch '$marker'; false", directory = outside)

        val editor = open(file)
        dispatchFor(1500)
        assertFalse("The user has not decided to trust this repository", marker.exists())
        assertEquals(FreshnessStatus.UNKNOWN, statusOf(editor))
        edit(editor.document) { it.insertString(it.textLength, "\n") }
        controllerOf(editor).markBlockAccurate(cardOf(editor))
        save(editor.document)
        dispatchFor(1000)
        assertEquals("What was verified stays known", FreshnessStatus.FRESH, statusOf(editor))
        assertFalse(hashFile.exists())
    }

    fun testUntrackedFilesAndWorktreesAreJudged() {
        val file = commitOutdated()
        val untracked = open(write("new.txt", described("Is new")))
        waitForStatus(FreshnessStatus.FRESH, untracked)

        git("worktree", "add", "-q", directory.resolve("tree").toString())
        waitForStatus(FreshnessStatus.STALE, open(directory.resolve("tree").resolve(file.fileName)))
    }

    fun testVerifiedHashesFollowRenamedFiles() {
        val file = write("a.txt", described("Starts the engine"))
        val editor = open(file)
        waitUntil("the baseline to be stored") { recordedKeys().size == 1 }
        edit(editor.document) { it.insertString(it.text.indexOf("    go()"), "    wait()\n") }
        save(editor.document)
        waitForStatus(FreshnessStatus.STALE, editor)

        rename(file, "b.txt")
        controllerOf(editor).syncFolding()
        assertEquals(FreshnessStatus.STALE, statusOf(editor))
        val moved = move(directory.resolve("b.txt"), directory.resolve("sub"))
        rename(moved.parent, "sub2")
        waitForStatus(FreshnessStatus.STALE, editor)
        waitUntil("the hash to follow") { recordedKeys().map { it.substringBefore("::") } == listOf("sub2/b.txt") }

        // Another file with the same description
        waitForStatus(FreshnessStatus.FRESH, open(write("a.txt", described("Starts the engine", body = "    stop()"))))
    }

    fun testVerifiedUnsavedCodeSurvivesRenaming() {
        val file = write("a.txt", described("Starts the engine"))
        val editor = open(file)
        waitUntil("the baseline to be stored") { recordedKeys().size == 1 }
        edit(editor.document) { it.insertString(it.text.indexOf("    go()"), "    wait()\n") }
        waitForStatus(FreshnessStatus.STALE, editor)
        controllerOf(editor).markBlockAccurate(cardOf(editor))
        val before = hashFile.readText()

        rename(file, "b.txt")
        controllerOf(editor).syncFolding()
        assertEquals(FreshnessStatus.FRESH, statusOf(editor))
        save(editor.document)
        waitUntil("the verified code to be stored") {
            val entry = SemanticHashStore.deserialize(hashFile.readText()).orEmpty().entries.single()
            entry.key.startsWith("b.txt::") && entry.value.bodyHash !in before
        }
        assertEquals(FreshnessStatus.FRESH, statusOf(editor))
    }

    fun testTheHistoryOfRenamedFilesIsFound() {
        val file = commitOutdated()
        // Renamed before any file is open
        SemanticFreshnessService.getInstance(project)
        val renamed = rename(move(file, directory.resolve("sub")), "renamed.txt")
        val editor = open(renamed)
        waitForStatus(FreshnessStatus.STALE, editor)
        assertEquals("Nothing is verified", emptySet<String>(), recordedKeys())
        close(editor)

        // Another file with the same description
        edit { virtualFile(renamed).delete(this) }
        waitForStatus(FreshnessStatus.FRESH, open(write("sub/renamed.txt", described("Starts the engine"))))
    }

    fun testGitIsAskedAgainWhenTheFileIsRenamedMeanwhile() {
        val file = commitOutdated()
        val pidFile = hangGit()
        val editor = open(file)
        waitUntil("git to run") { isRunning(pidFile) }
        git("config", "--unset", "core.fsmonitor")
        rename(file, "renamed.txt")
        waitForStatus(FreshnessStatus.STALE, editor)
        assertFalse(isRunning(pidFile))
    }

    fun testFormattingAnOutdatedBlockDoesNotVerifyItsDescription() {
        val file = commitOutdated()
        val editor = open(file)
        waitForStatus(FreshnessStatus.STALE, editor)
        edit(editor.document) { it.setText(it.text.replace("\n", " \n")) }
        save(editor.document)
        controllerOf(editor).syncFolding()
        dispatchFor(1000)
        assertEquals(FreshnessStatus.STALE, statusOf(editor))
        assertEquals("Nothing is verified", emptySet<String>(), recordedKeys())
        close(editor)
        waitForStatus(FreshnessStatus.STALE, open(rename(file, "renamed.txt")))
    }

    fun testDescriptionsSharedByFunctionsOfTheSameNameKeepTheirStatus() {
        val file = write("a.txt", constructors("a", "b"))
        val editor = open(file)
        fun change(vararg bodies: String) = edit(editor.document) { it.setText(constructors(*bodies)) }
        waitUntil("the baselines to be stored") { recordedKeys().size == 2 }

        change("c", "a", "b")
        waitForStatuses(editor, "FRESH FRESH FRESH")
        change("c", "a2", "b")
        waitForStatuses(editor, "FRESH STALE FRESH")
        change("d", "c", "a2", "b")
        waitForStatuses(editor, "FRESH FRESH STALE FRESH")
        save(editor.document)
        waitUntil("all of them to be stored") { recordedKeys().size == 4 }
        change("a2", "b", "c", "d")
        waitForStatuses(editor, "STALE FRESH FRESH FRESH")
        // Cut and pasted, with time to analyze the text in between
        change("b", "c", "d")
        waitForStatuses(editor, "FRESH FRESH FRESH")
        save(editor.document)
        change("b", "c", "d", "a2")
        waitForStatuses(editor, "FRESH FRESH FRESH STALE")
        change("b", "c", "d", "a")
        waitForStatuses(editor, "FRESH FRESH FRESH FRESH")
        change("b", "c", "d", "a2")
        save(editor.document)
        waitForStatuses(editor, "FRESH FRESH FRESH STALE")
        dispatchFor(1000)
        assertEquals(4, recordedKeys().size)

        // Saved right after a removal was taken back, before the text is analyzed again
        val stored = hashFile.readText()
        change("c", "d", "a2")
        waitForStatuses(editor, "FRESH FRESH STALE")
        change("b", "c", "d", "a2")
        save(editor.document)
        waitForStatuses(editor, "FRESH FRESH FRESH STALE")
        dispatchFor(1000)
        assertEquals(stored, hashFile.readText())
    }

    fun testChangesOfCodeThatIsIncompleteForAMomentAreNoticed() {
        val editor = open(write("a.txt", constructors("a", "b")))
        waitUntil("the baselines to be stored") { recordedKeys().size == 2 }
        edit(editor.document) { it.setText(constructors("a2", "b").replaceFirst("fn new", "fn ")) }
        waitForStatuses(editor, "FRESH")
        save(editor.document)
        edit(editor.document) { it.setText(constructors("a2", "b")) }
        waitForStatuses(editor, "STALE FRESH")
        edit(editor.document) { it.setText(constructors("a", "b")) }
        waitForStatuses(editor, "FRESH FRESH")
    }

    fun testChangesOfCodeThatIsIncompleteWhileItsFileIsRenamedAreNoticed() {
        val file = write("a.txt", constructors("a", "b"))
        val editor = open(file)
        waitUntil("the baselines to be stored") { recordedKeys().size == 2 }
        edit(editor.document) { it.setText(constructors("a2", "b").replaceFirst("fn new", "fn ")) }
        waitForStatuses(editor, "FRESH")
        save(editor.document)
        rename(file, "b.txt")
        edit(editor.document) { it.setText(constructors("a2", "b")) }
        waitForStatuses(editor, "STALE FRESH")
    }

    fun testChangesOfCodeThatIsIncompleteWhenItsDescriptionArrivesAreNoticed() {
        val editor = open(write("a.txt", "fn start() {\n    go()\n    stop()\n}\n"))
        val document = editor.document
        val blocks = SemanticFoldingController.currentBlocks(editor)
        for ((added, status) in listOf("    wait()\n" to "STALE", "" to "FRESH")) {
            val target = GenerateDescriptionActionHandler.GenerationTarget(document, blocks.single(), 0, 3, blocks)
            edit(document) {
                it.insertString(it.text.indexOf("    stop()"), added)
                it.deleteString(it.text.indexOf("}"), it.textLength)
            }
            assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, editor, target, "Is $status"))
            target.dispose()
            assertEquals("// Is $status\nfn start() {\n    go()\n$added    stop()\n", document.text)
            assertEquals("The function must not be found", emptyList<SemanticBlock>(), SemanticFoldingController.currentBlocks(editor))

            edit(document) { it.insertString(it.textLength, "}\n") }
            waitForStatuses(editor, status)
            edit(document) { it.setText("fn start() {\n    go()\n    stop()\n}\n") }
        }
    }

    fun testLineSeparatorsAreNoChange() {
        val file = commitOutdated(lineSeparator = "\r\n")
        waitForStatus(FreshnessStatus.STALE, open(file))
    }

    fun testAByteOrderMarkIsNoChange() {
        val file = commitOutdated(byteOrderMark = "\uFEFF")
        waitForStatus(FreshnessStatus.STALE, open(file))
    }

    fun testManyDescriptionsAreWrittenOnce() {
        val count = 300
        val text = (1..count).joinToString("\n") { "// Does step $it\nfn step$it() {\n    go()\n}\n" }
        val editor = open(write("big.txt", text))
        var writers = 0
        waitUntil("all baselines to be stored") {
            writers = maxOf(writers, threadsWritingHashes())
            recordedKeys().size == count
        }
        assertTrue("$writers threads wrote the file at the same time", writers <= 1)
        waitForStatus(FreshnessStatus.FRESH, editor)
    }

    fun testClosingTheLastEditorEndsGit() {
        val file = commitOutdated()
        val pidFile = hangGit()
        val editors = List(2) { open(file) }
        waitUntil("git to run") { isRunning(pidFile) }
        close(editors[0])
        dispatchFor(300)
        assertTrue("The other editor still needs the result", isRunning(pidFile))
        close(editors[1])
        waitUntil("git to end") { !isRunning(pidFile) }
        assertTracked()
    }

    fun testClosingTheProjectEndsGitAndWritesWhatWasRecorded() {
        val service = SemanticFreshnessService(project)
        try {
            val described = documentOf(write("a.txt", described("Starts the engine")))
            service.subscribe(described, testRootDisposable) {}
            service.annotate(described)
            waitUntil("the baseline to be recorded") {
                service.annotate(described).single().freshness == FreshnessStatus.FRESH
            }
            val outdated = documentOf(commitOutdated())
            service.subscribe(outdated, testRootDisposable) {}
            val pidFile = hangGit()
            service.annotate(outdated)
            waitUntil("git to run") { isRunning(pidFile) }
            service.annotate(described)
            edit(described) { it.insertString(it.text.indexOf("    go()"), "    wait()\n") }
            save(described)
            service.markFresh(described, service.annotate(described).single())

            val before = if (hashFile.exists()) hashFile.readText() else ""
            Disposer.dispose(service)
            assertTrue("The IDE may exit right after closing the project", hashFile.readText() != before)
            waitUntil("git to end") { !isRunning(pidFile) }
        } finally {
            Disposer.dispose(service)
        }
    }

    private fun assertTracked(vararg documents: Document) =
        assertEquals(documents.toSet(), SemanticFreshnessService.getInstance(project).trackedDocuments)

    private fun SemanticFreshnessService.annotate(document: Document) =
        annotate(document, FakeLanguageSupport.functionBlocks(document.text.lines()), CommentSyntax.C_STYLE)

    /** Makes git wait for a command writing its process ID to the returned file. */
    private fun hangGit(): Path {
        val pidFile = directory.resolve("pid")
        git("config", "core.fsmonitor", "echo $$ > '$pidFile'; exec sleep 60 #")
        return pidFile
    }

    private fun isRunning(pidFile: Path): Boolean =
        pidFile.exists() && pidFile.readText().trim().toLongOrNull()?.let { ProcessHandle.of(it).isPresent } == true

    private fun threadsWritingHashes(): Int = Thread.getAllStackTraces().values.count { stack ->
        stack.any { it.className.startsWith(SemanticHashStore::class.java.name) }
    }

    /** A function with [summary] as its description. */
    private fun described(summary: String, body: String = "    go()"): String = "// $summary\nfn start() {\n$body\n}\n"

    /** Functions of the same name with the same description, one for each of [bodies]. */
    private fun constructors(vararg bodies: String): String =
        bodies.joinToString("\n") { "// Creates a new instance.\nfn new() {\n    $it()\n}\n" }

    /** Commits a function to the repository in [directory] that was changed after it had been described. */
    private fun commitOutdated(directory: Path = this.directory, lineSeparator: String = "\n", byteOrderMark: String = ""): Path {
        val file = directory.resolve("outdated.txt")
        fun commit(date: Long, content: String) {
            file.writeText(byteOrderMark + content.replace("\n", lineSeparator))
            git("add", file.fileName.toString(), date = date, directory = directory)
            git("commit", "-q", "-m", "Change", date = date, directory = directory)
        }
        git("init", "-q", directory = directory)
        git("config", "core.autocrlf", "false", directory = directory)
        commit(1700000000, described("Starts the engine"))
        commit(1700005000, described("Starts the engine", body = "    go()\n    wait()"))
        return file
    }

    private fun git(vararg arguments: String, date: Long = 1700000000, directory: Path = this.directory) {
        val identity = listOf("-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false")
        val process = ProcessBuilder(listOf("git") + identity + arguments)
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .apply {
                environment()["GIT_AUTHOR_DATE"] = "$date +0000"
                environment()["GIT_COMMITTER_DATE"] = "$date +0000"
            }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
    }

    private fun write(name: String, content: String): Path = directory.resolve(name).apply { writeText(content) }

    private fun virtualFile(file: Path) = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!

    private fun rename(file: Path, name: String): Path {
        edit { virtualFile(file).rename(this, name) }
        return file.resolveSibling(name)
    }

    private fun move(file: Path, target: Path): Path {
        edit { virtualFile(file).move(this, virtualFile(target.createDirectories())) }
        return target.resolve(file.fileName)
    }

    /** Opens [file] in another editor with all cards collapsed. */
    private fun open(file: Path): Editor {
        val document = documentOf(file)
        val virtualFile = FileDocumentManager.getInstance().getFile(document)!!
        val editor = EditorFactory.getInstance().createEditor(document, project, virtualFile, false, EditorKind.MAIN_EDITOR)
        editors += editor
        val controller = SemanticFoldingController(editor)
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
        controller.install()
        controller.collapseAll()
        return editor
    }

    private fun documentOf(file: Path): Document =
        FileDocumentManager.getInstance().getDocument(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!)!!

    private fun close(editor: Editor) {
        editors -= editor
        Disposer.dispose(controllerOf(editor))
        EditorFactory.getInstance().releaseEditor(editor)
    }

    private fun edit(document: Document, change: (Document) -> Unit) =
        WriteCommandAction.runWriteCommandAction(project) { change(document) }

    private fun edit(change: () -> Unit) = WriteCommandAction.runWriteCommandAction(project, change)

    private fun save(document: Document) = FileDocumentManager.getInstance().saveDocument(document)

    private fun refresh(file: Path) =
        VfsUtil.markDirtyAndRefresh(false, false, false, LocalFileSystem.getInstance().findFileByNioFile(file))

    private fun controllerOf(editor: Editor) = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY)!!

    private fun cardOf(editor: Editor) = SemanticFoldingController.collapsedCards(editor).first()

    private fun statusOf(editor: Editor): FreshnessStatus =
        (cardOf(editor).renderer as SemanticCardFoldRenderer).effectiveFreshness

    /** Waits until the blocks in [editor] have [expected] statuses, which must not change anymore when git has answered. */
    private fun waitForStatuses(editor: Editor, expected: String) {
        fun current() = SemanticFoldingController.currentBlocks(editor).joinToString(" ") { it.freshness.name }
        PlatformTestUtil.waitWithEventsDispatching({ "$expected expected, but was ${current()}" }, { current() == expected }, 15)
        dispatchFor(300)
        assertEquals(expected, current())
    }

    private fun recordedKeys(): Set<String> =
        if (hashFile.exists()) SemanticHashStore.deserialize(hashFile.readText()).orEmpty().keys else emptySet()

    private fun waitForStatus(status: FreshnessStatus, editor: Editor) =
        waitUntil("the description to be $status") { statusOf(editor) == status }

    private fun waitUntil(expected: String, condition: () -> Boolean) =
        PlatformTestUtil.waitWithEventsDispatching({ "Waited in vain for $expected" }, condition, 15)

    /** Gives background work the chance to do something it should not. */
    private fun dispatchFor(millis: Long) {
        val end = System.currentTimeMillis() + millis
        while (System.currentTimeMillis() < end) {
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }
}
