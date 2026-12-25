package com.semanticunderstanding.core.fade

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.testing.FakeLanguageSupport
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import java.awt.event.MouseEvent

/**
 * Editor-level tests for [FadeUnrelatedController] on a small fake language.
 */
class FadeUnrelatedControllerTest : BasePlatformTestCase() {

    private val settings get() = SemanticUnderstandingSettings.getInstance()
    private val editor get() = myFixture.editor as EditorEx

    override fun setUp() {
        super.setUp()
        settings.loadState(SemanticUnderstandingSettings.State())
        FakeLanguageSupport.register(testRootDisposable)
        myFixture.configureByText(
            "sample.txt",
            """
            // Loads an order.
            fn load(id) {
                let raw = read(id);
                trace();
                return parse(raw);
            }

            fn other() {
                let raw = 1;
                trace();
            }
            """.trimIndent(),
        )
    }

    override fun tearDown() {
        try {
            FadeUnrelatedController.detach(editor)
            SemanticFoldingController.expandAll(editor)
            settings.loadState(SemanticUnderstandingSettings.State())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun `test caret on a symbol fades exactly the unrelated lines`() {
        enableWithCaretAt("raw = read")

        // Related: header (1), declaration (2), usage (4). Everything else, including the namesake in `other`, fades.
        assertEquals(listOf(0..0, 3..3, 5..10), fadedLines())
        val color = highlighters().first().getTextAttributes(editor.colorsScheme)!!.foregroundColor
        assertEquals(
            FadeRangeCalculator.fadedColor(
                editor.colorsScheme.defaultForeground,
                editor.colorsScheme.defaultBackground,
                settings.fadeOpacityPercent,
            ),
            color,
        )
    }

    fun `test occurrences supplied by the language take precedence`() {
        val support = FakeLanguageSupport { text, _ -> listOf(TextRange.from(text.indexOf("trace"), 5)) }
        enableWithCaretAt("raw = read", support)
        assertEquals(listOf(0..0, 2..2, 4..10), fadedLines())
    }

    fun `test caret on a block head fades everything outside the block`() {
        enableWithCaretAt("// Loads")
        assertEquals(listOf(6..10), fadedLines())
    }

    fun `test caret on neither symbol nor block head fades nothing`() {
        enableWithCaretAt("\n\nfn other", shift = 1)
        assertEquals(emptyList<IntRange>(), fadedLines())
    }

    fun `test moving the caret updates and then clears the fading`() {
        enableWithCaretAt("raw = read")

        moveCaretTo("id) {")
        waitUntil { fadedLines() == listOf(0..0, 3..10) }
        moveCaretTo("}\n\nfn other")
        waitUntil { fadedLines().isEmpty() }
    }

    fun `test edits keep the focus on the symbol at the caret`() {
        enableWithCaretAt("raw = read")
        WriteCommandAction.runWriteCommandAction(project) {
            editor.document.insertString(editor.document.text.indexOf("    trace"), "    raw = clean(raw);\n")
        }
        waitUntil { fadedLines() == listOf(0..0, 4..4, 6..11) }
    }

    fun `test switching the mode off or detaching removes everything`() {
        enableWithCaretAt("raw = read")

        FadeUnrelatedController.setEnabled(false)
        assertEquals(emptyList<IntRange>(), fadedLines())

        FadeUnrelatedController.setEnabled(true)
        waitForBackgroundWork()
        assertEquals(3, fadedLines().size)

        FadeUnrelatedController.detach(editor)
        assertEquals(emptyList<IntRange>(), fadedLines())
    }

    fun `test opacity changes recolor open editors`() {
        enableWithCaretAt("raw = read")
        val before = highlighters().first().getTextAttributes(editor.colorsScheme)!!.foregroundColor
        settings.fadeOpacityPercent = 80
        FadeUnrelatedController.refreshAllEditors()
        waitForBackgroundWork()

        assertEquals(listOf(0..0, 3..3, 5..10), fadedLines())
        assertFalse(before == highlighters().first().getTextAttributes(editor.colorsScheme)!!.foregroundColor)
    }

    fun `test unrelated cards are dimmed, also after being re-created, and reset afterwards`() {
        enableWithCaretAt("raw = read")
        SemanticFoldingController.collapseRange(folding(), 7, 10)
        assertEquals(mapOf(7 to true), cardDimming())

        SemanticFoldingController.refreshCollapsedCards(editor)
        assertEquals(mapOf(7 to true), cardDimming())

        FadeUnrelatedController.setEnabled(false)
        assertEquals(mapOf(7 to false), cardDimming())
    }

    fun `test caret on a collapsed card focuses the card's block`() {
        enableWithCaretAt("raw = read")
        SemanticFoldingController.collapseAll(editor)
        editor.caretModel.moveToOffset(editor.document.getLineStartOffset(7))

        waitUntil { fadedLines() == listOf(0..6) }
        assertEquals(mapOf(0 to true, 7 to false), cardDimming())
    }

    fun `test hovering takes the focus until the mouse leaves`() {
        enableWithCaretAt("raw = read")

        hover("trace")
        waitUntil { fadedLines() == listOf(0..0, 2..2, 4..10) }
        val leaving = mouseEvent(MouseEvent.MOUSE_EXITED, "trace")
        editor.contentComponent.mouseListeners.forEach { it.mouseExited(leaving) }
        waitUntil { fadedLines() == listOf(0..0, 3..3, 5..10) }
    }

    fun `test hovering is ignored when switched off in settings`() {
        settings.fadeOnHover = false
        enableWithCaretAt("raw = read")
        hover("trace")
        PlatformTestUtil.waitForAlarm(500)
        waitForBackgroundWork()
        assertEquals(listOf(0..0, 3..3, 5..10), fadedLines())
    }

    fun `test an idle editor settles instead of refreshing forever`() {
        enableWithCaretAt("raw = read")
        SemanticFoldingController.collapseRange(folding(), 7, 10)
        PlatformTestUtil.waitForAlarm(400)
        waitForBackgroundWork()
        val settled = highlighters()
        PlatformTestUtil.waitForAlarm(400)
        waitForBackgroundWork()
        assertEquals(settled, highlighters())
    }

    /** Attaches a [SemanticFoldingController], needed to collapse single blocks, and returns the editor. */
    private fun folding() = editor.also {
        SemanticFoldingController.collapseAll(it)
        SemanticFoldingController.expandAll(it)
    }

    private fun enableWithCaretAt(anchor: String, support: SemanticLanguageSupport? = null, shift: Int = 0) {
        editor.caretModel.moveToOffset(editor.document.text.indexOf(anchor) + shift)
        settings.fadeUnrelatedEnabled = true
        if (support == null) {
            FadeUnrelatedController.attach(editor)
        } else {
            val controller = FadeUnrelatedController(editor) { support }
            editor.putUserData(FadeUnrelatedController.CONTROLLER_KEY, controller)
            controller.install()
        }
        waitForBackgroundWork()
    }

    private fun moveCaretTo(anchor: String) = editor.caretModel.moveToOffset(editor.document.text.indexOf(anchor))

    private fun hover(anchor: String) {
        val event = mouseEvent(MouseEvent.MOUSE_MOVED, anchor)
        editor.contentComponent.mouseMotionListeners.forEach { it.mouseMoved(event) }
    }

    private fun mouseEvent(id: Int, anchor: String): MouseEvent {
        val point = editor.offsetToXY(editor.document.text.indexOf(anchor) + 1)
        return MouseEvent(editor.contentComponent, id, System.currentTimeMillis(), 0, point.x + 1, point.y + 2, 0, false)
    }

    private fun waitForBackgroundWork() {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    private fun waitUntil(condition: () -> Boolean) {
        PlatformTestUtil.waitWithEventsDispatching({ "Faded lines are ${fadedLines()}" }, condition, 10)
    }

    private fun highlighters(): List<RangeHighlighter> =
        editor.markupModel.allHighlighters
            .filter { it.layer == FadeUnrelatedController.FADE_LAYER }
            .sortedBy { it.startOffset }

    private fun fadedLines(): List<IntRange> = highlighters().map {
        editor.document.getLineNumber(it.startOffset)..editor.document.getLineNumber(it.endOffset)
    }

    private fun cardDimming(): Map<Int, Boolean> =
        editor.foldingModel.allFoldRegions
            .filterIsInstance<CustomFoldRegion>()
            .associate { region ->
                editor.document.getLineNumber(region.startOffset) to (region.renderer as SemanticCardFoldRenderer).isDimmed
            }
}
