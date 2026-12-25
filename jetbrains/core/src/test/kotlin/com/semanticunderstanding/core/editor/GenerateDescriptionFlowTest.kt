package com.semanticunderstanding.core.editor

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.impl.CoreProgressManager
import com.intellij.testFramework.PlatformTestUtil
import com.semanticunderstanding.core.editor.GenerateDescriptionActionHandler.GenerationTarget
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.testing.FakeLlmServer
import com.semanticunderstanding.core.testing.StallingServer
import com.semanticunderstanding.core.testing.recordWarnings
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs generations from the click on a card to the inserted text against a local server. */
class GenerateDescriptionFlowTest : FakeLanguageTestCase() {

    private val settings get() = SemanticUnderstandingSettings.getInstance()
    private val server = FakeLlmServer()
    private lateinit var warnings: MutableList<String>

    /** Holds back the answer so that the test can edit the document first. */
    private val canAnswer = CountDownLatch(1)

    @Volatile
    private var answer = 200 to """{"choices":[{"message":{"content":"Starts the engine"}}]}"""

    override fun setUp() {
        super.setUp()
        // Background tasks run synchronously in tests otherwise
        System.setProperty(ASYNCHRONOUS_TASKS, "true")
        warnings = recordWarnings(project, testRootDisposable)
        settings.modelName = "m"
        settings.baseUrl = "${server.url}/v1"
        server.handle("/v1/chat/completions") {
            canAnswer.await(10, TimeUnit.SECONDS)
            answer
        }
    }

    override fun tearDown() {
        try {
            canAnswer.countDown()
            server.close()
            System.clearProperty(ASYNCHRONOUS_TASKS)
            settings.loadState(SemanticUnderstandingSettings.State())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testInsertsTheAnswer() {
        startGenerating("if ready:\n    go()\n", 0..1)
        assertTrue(isGenerating())
        // Nothing may keep the user from editing while the model takes its time
        insert(0, "import os\n")
        finish()
        assertEquals("import os\n# Starts the engine\nif ready:\n    go()", myFixture.editor.document.text)
        assertEquals(listOf("1-3 Starts the engine"), cards())
        assertEquals(emptyList<String>(), warnings)
        assertNothingIsGenerating()
    }

    fun testCancellingReleasesTheCardAndTheConnection() {
        StallingServer().use { stalling ->
            settings.baseUrl = stalling.url
            startGenerating("if ready:\n    go()\n", 0..1) { stalling.hasRequest }
            assertTrue(isGenerating())
            requestsInProgress().forEach { it.cancel() }
            waitUntil(millis = 1000) { !isGenerating() && stalling.isDisconnected }
            assertNothingIsGenerating()
            assertEquals(emptyList<String>(), warnings)
        }
    }

    fun testFailureReleasesACardThatStartsOnAnotherLineByNow() {
        startGenerating("if ready:\n    go()\n", 0..1)
        insert(0, "# Written by the user\n")
        controller.syncFolding()
        assertEquals(listOf("0-2 Written by the user"), cards())
        answer = 500 to "{}"
        finish()
        assertEquals(listOf("HTTP 500: The server failed to handle the request. Try again later."), warnings)
        assertNothingIsGenerating()
    }

    fun testAMissingKeyIsReportedInsteadOfSendingTheCode() {
        settings.baseUrl = "https://llm.example.com/v1"
        startGenerating("if ready:\n    go()\n", 0..1) { warnings.isNotEmpty() }
        finish()
        assertEquals(listOf("There is no API key for https://llm.example.com. Set up the model connection first."), warnings)
        assertNothingIsGenerating()
    }

    fun testDescriptionWrittenInTheMeantimeIsKept() {
        startGenerating("if ready:\n    go()\n", 0..1)
        insert(0, "# Written by the user\n")
        finish()
        assertEquals("# Written by the user\nif ready:\n    go()", myFixture.editor.document.text)
        assertEquals(listOf("The block has been described in the meantime."), warnings)
        assertNothingIsGenerating()
    }

    fun testDescriptionWrittenIntoANestedBlockIsNotMistakenForThatOfTheOuterOne() {
        startGenerating("if ready:\n    if really:\n        go()\n", 0..2)
        insert(myFixture.editor.document.getLineStartOffset(1), "    # Written by the user\n")
        finish()
        assertEquals(
            "# Starts the engine\nif ready:\n    # Written by the user\n    if really:\n        go()",
            myFixture.editor.document.text,
        )
        assertEquals(emptyList<String>(), warnings)
    }

    fun testTheCardOfASurroundingBlockStaysCollapsed() {
        startGenerating("if ready:\n    if really:\n        go()\n", 1..2)
        controller.expandAll()
        controller.collapseRange(0, 2)
        assertFalse("Only the inner block is waiting", isGenerating())
        finish()
        assertEquals("if ready:\n    # Starts the engine\n    if really:\n        go()", myFixture.editor.document.text)
        assertEquals(listOf("0-3 if ready"), cards())
        assertNothingIsGenerating()
    }

    fun testNothingIsInsertedIfTheBlockIsGone() {
        val text = "if ready:\n    if really:\n        go()\n        and_go()\nstop()"
        val changes = mapOf<String, (Document) -> Unit>(
            "removed" to { it.deleteString(it.getLineStartOffset(1), it.getLineStartOffset(4)) },
            "rewritten" to { it.replaceString(it.getLineStartOffset(1), it.getLineEndOffset(3), "    if late:\n        halt()\n        wait()") },
            // The surrounding block ends on the same line and is of the same kind
            "unwrapped" to { it.replaceString(it.getLineStartOffset(1), it.getLineEndOffset(3), "    go()\n    and_go()") },
        )
        for ((name, change) in changes) {
            val target = targetIn(text, 1..3)
            WriteCommandAction.runWriteCommandAction(project) { change(myFixture.editor.document) }
            val changed = myFixture.editor.document.text
            assertEquals(
                name,
                "The block was removed or rewritten before its description was ready.",
                GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"),
            )
            assertEquals(name, changed, myFixture.editor.document.text)
            target.dispose()
        }
    }

    fun testFollowsCodeThatWasMovedOrAdjusted() {
        val moved = "if ready:\n    go()\n    and_go()\nstop()"
        val changes = mapOf<(Document) -> Unit, String>(
            // Cut and pasted, with another indentation
            { document: Document ->
                document.deleteString(0, document.getLineStartOffset(3))
                document.insertString(document.textLength, "\nfor i in x:\n    if ready:\n        go()\n        and_go()")
            } to "stop()\nfor i in x:\n    # Starts the engine\n    if ready:\n        go()\n        and_go()",
            { document: Document ->
                document.insertString(document.getLineEndOffset(2), "\n    done()")
                document.replaceString(0, document.getLineEndOffset(0), "if ready or not:")
            } to "# Starts the engine\nif ready or not:\n    go()\n    and_go()\n    done()\nstop()",
        )
        for ((change, expected) in changes) {
            val target = targetIn(moved, 0..2)
            WriteCommandAction.runWriteCommandAction(project) { change(myFixture.editor.document) }
            assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
            assertEquals(expected, myFixture.editor.document.text)
            target.dispose()
        }
    }

    fun testOnlyTheCodeTheModelHasSeenCountsAsDescribed() {
        val note = "    # Written by the user\n"
        val change = "    wait()\n"
        for ((edit, isCollapsed) in listOf(note to true, change to true, change to false)) {
            val target = targetIn("if ready:\n    go()\n    and_go()\nstop()", 0..2)
            val document = myFixture.editor.document
            if (isCollapsed) SemanticFoldingController.collapseRange(myFixture.editor, 0, 2)
            insert(document.getLineStartOffset(1), edit)
            assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Starts the engine"))
            assertEquals("$edit, collapsed: $isCollapsed", if (edit == note) FreshnessStatus.FRESH else FreshnessStatus.STALE, freshness())

            val start = document.text.indexOf(edit)
            WriteCommandAction.runWriteCommandAction(project) { document.deleteString(start, start + edit.length) }
            assertEquals("The change was taken back", FreshnessStatus.FRESH, freshness())
            target.dispose()
        }
    }

    fun testCodeThatCannotBeParsedForTheMomentIsDescribedAnyway() {
        val target = targetIn("import os\ndef load(path):\n    return 1\n", 1..2)
        insert(0, "import sys\n")
        // Hides the function from the fake language
        insert(myFixture.editor.document.getLineEndOffset(2), " ")
        assertEquals(emptyList<String>(), SemanticFoldingController.currentBlocks(myFixture.editor).map { it.summary })
        assertNull(GenerateDescriptionActionHandler.insertGeneratedDescription(project, myFixture.editor, target, "Loads data"))
        assertEquals("import sys\nimport os\ndef load(path): \n    \"\"\"Loads data\"\"\"\n    return 1", myFixture.editor.document.text)
        target.dispose()
    }

    fun testNothingIsRequestedIfThereIsNoPlaceForTheDescription() {
        val obstacles = mapOf(
            "sql = '''\nif ready:\n    go()\n'''\n" to CommentObstacle.LITERAL,
            "x = \\\nif ready:\n    go()\n" to CommentObstacle.BACKSLASH,
        )
        for ((text, obstacle) in obstacles) {
            warnings.clear()
            startGenerating(text, 1..2) { warnings.isNotEmpty() }
            assertEquals(listOf(obstacle.ofDescription), warnings)
            assertEquals(0, server.requests.size)
            assertEquals(text.trimEnd(), myFixture.editor.document.text)
            assertNothingIsGenerating()
        }
    }

    fun testNothingIsInsertedIfThereIsNoPlaceAnymore() {
        startGenerating("if ready:\n    go()\n", 0..1)
        insert(0, "x = \\\n")
        finish()
        assertEquals("x = \\\nif ready:\n    go()", myFixture.editor.document.text)
        assertEquals(listOf(CommentObstacle.BACKSLASH.ofDescription), warnings)
    }

    fun testClosingTheFileIsReported() {
        startGenerating("if ready:\n    go()\n", 0..1)
        val document = myFixture.editor.document
        FileEditorManager.getInstance(project).closeFile(myFixture.file.virtualFile)
        assertTrue(myFixture.editor.isDisposed)
        finish()
        assertEquals("if ready:\n    go()", document.text)
        assertEquals(listOf("sample.fakepy was closed before the description was ready."), warnings)
    }

    fun testReadOnlyFilesAreLeftAlone() {
        startGenerating("if ready:\n    go()\n", 0..1)
        val file = myFixture.file.virtualFile
        WriteAction.run<Throwable> { file.isWritable = false }
        try {
            finish()
            assertEquals("if ready:\n    go()", myFixture.editor.document.text)
            assertEquals(listOf("sample.fakepy is read-only, so the description was not inserted."), warnings)
            assertNothingIsGenerating()
        } finally {
            WriteAction.run<Throwable> { file.isWritable = true }
        }
    }

    fun testABlockIsOnlyDescribedOnce() {
        startGenerating("if ready:\n    go()\n", 0..1)
        controller.expandAll()
        controller.collapseRange(0, 1)
        generate()
        assertEquals(listOf("The description of this block is already being generated."), warnings)
        warnings.clear()
        finish()
        assertEquals(1, server.requests.size)
        assertEquals("# Starts the engine\nif ready:\n    go()", myFixture.editor.document.text)

        // The card is refreshed a moment after the text was changed
        val outdated = SemanticFoldingController.collapsedCards(myFixture.editor).single()
        val undescribed = (outdated.renderer as SemanticCardFoldRenderer).block.copy(hasExplicitDescription = false)
        GenerateDescriptionActionHandler.generateAndInsert(myFixture.editor, undescribed, outdated)
        assertEquals(listOf("This block already has a description."), warnings)
    }

    private lateinit var controller: SemanticFoldingController

    /** Clicks the AI button on the card of [lines] and waits for the request. */
    private fun startGenerating(
        text: String,
        lines: IntRange,
        hasRequest: () -> Boolean = { server.requests.isNotEmpty() },
    ) {
        controller = openWithController(text)
        controller.collapseRange(lines.first, lines.last)
        generate()
        waitUntil { hasRequest() }
    }

    private fun generate() {
        val card = SemanticFoldingController.collapsedCards(myFixture.editor).single()
        val renderer = card.renderer as SemanticCardFoldRenderer
        GenerateDescriptionActionHandler.generateAndInsert(myFixture.editor, renderer.block, card)
    }

    private fun targetIn(text: String, lines: IntRange): GenerationTarget {
        openWithController(text)
        val blocks = SemanticFoldingController.currentBlocks(myFixture.editor)
        val block = blocks.single { it.startLine == lines.first && it.endLine == lines.last }
        return GenerationTarget(myFixture.editor.document, block, lines.first, lines.last, blocks)
    }

    /** Lets the server answer and waits until the background task has ended. */
    private fun finish() {
        canAnswer.countDown()
        waitUntil { requestsInProgress().isEmpty() }
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }

    /** Freshness of the only block. */
    private fun freshness(): FreshnessStatus = SemanticFoldingController.currentBlocks(myFixture.editor).single().freshness

    private fun requestsInProgress(): List<ProgressIndicator> =
        CoreProgressManager.getCurrentIndicators().filter { it.text == "Calling m..." }

    private fun assertNothingIsGenerating() {
        // The state must not survive the next refresh either
        controller.syncFolding()
        assertTrue("There is no card", cards().isNotEmpty())
        assertFalse("A card is still generating", isGenerating())
    }

    private fun isGenerating(): Boolean =
        SemanticFoldingController.collapsedCards(myFixture.editor).any { (it.renderer as SemanticCardFoldRenderer).isGenerating }

    private fun insert(offset: Int, text: String) {
        WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(offset, text) }
    }

    private fun waitUntil(millis: Int = 10_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + millis
        while (!condition()) {
            assertTrue("Condition not met within $millis ms", System.currentTimeMillis() < end)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            Thread.sleep(10)
        }
    }

    private companion object {
        const val ASYNCHRONOUS_TASKS = "intellij.progress.task.ignoreHeadless"
    }
}
