package com.semanticunderstanding.core.exits

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.testing.FakeLanguageSupport

/**
 * Editor-level tests for [ExitPointController] on a small fake language.
 */
class ExitPointControllerTest : BasePlatformTestCase() {

    private val settings get() = SemanticUnderstandingSettings.getInstance()

    override fun setUp() {
        super.setUp()
        settings.loadState(SemanticUnderstandingSettings.State())
        FakeLanguageSupport.register(testRootDisposable)
        myFixture.configureByText(
            "sample.txt",
            """
            fn load(path) {
                let text = await read(path);
                if (!text) throw Missing(path);
                return parse(text) || await retry();
            }
            """.trimIndent(),
        )
    }

    override fun tearDown() {
        try {
            ExitPointController.detach(myFixture.editor)
            SemanticFoldingController.expandAll(myFixture.editor)
            settings.loadState(SemanticUnderstandingSettings.State())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test markers appear on the exit lines, one per line`() {
        attach()

        assertEquals(
            mapOf(1 to ExitPointKind.AWAIT, 2 to ExitPointKind.THROW, 3 to ExitPointKind.RETURN),
            markers(),
        )
        val tooltip = renderersAt(3).single().tooltipText
        assertTrue(tooltip, "Early return" in tooltip && "Suspends" in tooltip)
    }

    fun `test settings hide suspension points or all markers in open editors`() {
        attach()

        settings.showSuspensionPoints = false
        ExitPointController.refreshAllEditors()
        waitForBackgroundWork()
        assertEquals(mapOf(2 to ExitPointKind.THROW, 3 to ExitPointKind.RETURN), markers())

        ExitPointController.setEnabled(false)
        waitForBackgroundWork()
        assertEquals(emptyMap<Int, ExitPointKind>(), markers())

        ExitPointController.setEnabled(true)
        waitForBackgroundWork()
        assertEquals(setOf(2, 3), markers().keys)
    }

    fun `test switching off discards a computation still running`() {
        attach()
        ExitPointController.refresh(myFixture.editor)
        ExitPointController.setEnabled(false)
        waitForBackgroundWork()
        assertEquals(emptyMap<Int, ExitPointKind>(), markers())
    }

    fun `test edits update markers and keep unchanged ones`() {
        attach()
        val before = myFixture.editor.markupModel.allHighlighters.toSet()

        WriteCommandAction.runWriteCommandAction(project) {
            myFixture.editor.document.insertString(0, "// note\nreturn early;\n")
        }
        PlatformTestUtil.waitWithEventsDispatching(
            "Markers were not refreshed after an edit",
            { NonBlockingReadActionImpl.waitForAsyncTaskCompletion(); markers().containsKey(1) },
            10,
        )

        assertEquals(setOf(1, 3, 4, 5), markers().keys)
        assertTrue(myFixture.editor.markupModel.allHighlighters.toSet().containsAll(before))
    }

    fun `test markers inside a collapsed card are hidden behind the card's own icon`() {
        attach()
        val gutter = (myFixture.editor as EditorEx).gutterComponentEx
        assertEquals(1, gutter.getGutterRenderers(3).filterIsInstance<ExitPointGutterIconRenderer>().size)

        SemanticFoldingController.collapseAll(myFixture.editor)

        val visible = (0..4).flatMap { gutter.getGutterRenderers(it) }
        assertTrue(visible.toString(), visible.none { it is ExitPointGutterIconRenderer })

        SemanticFoldingController.expandAll(myFixture.editor)
        assertEquals(1, gutter.getGutterRenderers(3).filterIsInstance<ExitPointGutterIconRenderer>().size)
    }

    fun `test marker on the last line of an ordinary collapsed fold is hidden`() {
        myFixture.configureByText("tail.txt", "fn a() {\n    let b = 1;\n} return b;\nreturn c;")
        attach()
        val document = myFixture.editor.document
        val foldingModel = myFixture.editor.foldingModel
        foldingModel.runBatchFoldingOperation {
            val fold = foldingModel.addFoldRegion(document.text.indexOf('{'), document.getLineEndOffset(2), "{...}")
            fold!!.isExpanded = false
        }

        // Visual line 0 holds the placeholder, visual line 1 the last source line.
        val gutter = (myFixture.editor as EditorEx).gutterComponentEx
        val visualLinesWithMarkers = (0..1).filter { line ->
            gutter.getGutterRenderers(line).any { it is ExitPointGutterIconRenderer }
        }
        assertEquals(listOf(1), visualLinesWithMarkers)
        assertEquals(setOf(2, 3), markers().keys)
    }

    private fun attach() {
        ExitPointController.attach(myFixture.editor)
        waitForBackgroundWork()
    }

    private fun waitForBackgroundWork() {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    private fun renderersAt(line: Int): List<ExitPointGutterIconRenderer> =
        exitRenderers(myFixture.editor).filter { it.first == line }.map { it.second }

    private fun markers(): Map<Int, ExitPointKind> =
        exitRenderers(myFixture.editor).associate { (line, renderer) -> line to renderer.kind }

    private fun exitRenderers(editor: Editor): List<Pair<Int, ExitPointGutterIconRenderer>> =
        editor.markupModel.allHighlighters
            .mapNotNull { highlighter ->
                val renderer = highlighter.gutterIconRenderer as? ExitPointGutterIconRenderer ?: return@mapNotNull null
                editor.document.getLineNumber(highlighter.startOffset) to renderer
            }
            .sortedBy { it.first }
}
