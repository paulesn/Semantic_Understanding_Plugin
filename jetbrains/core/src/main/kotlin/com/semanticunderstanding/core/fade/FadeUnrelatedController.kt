package com.semanticunderstanding.core.fade

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseEventArea
import com.intellij.openapi.editor.event.EditorMouseListener
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.exits.ComprehensionAidsListener
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import org.jetbrains.concurrency.CancellablePromise
import java.awt.Color
import java.util.SortedSet

/**
 * Per-editor controller of "Fade Unrelated Code" mode.
 *
 * While the mode is on, the symbol or semantic block at the mouse pointer (if enabled in Settings) or else at the
 * caret has the focus. Lines unrelated to it are dimmed with range highlighters, and collapsed cards lying entirely
 * within them are painted translucently. Without a focus nothing is dimmed. Relations are computed off the EDT.
 *
 * @param supportProvider Resolves the language support of the editor's file (replaceable in tests).
 */
class FadeUnrelatedController(
    private val editor: Editor,
    private val supportProvider: (Editor) -> SemanticLanguageSupport? = SemanticLanguageRegistry::forEditor,
) : Disposable {

    /**
     * A place the reader may be looking at.
     *
     * @property cardLines Lines hidden behind the collapsed card at this place, or `null` when it shows code.
     */
    private data class Focus(val offset: Int, val cardLines: IntRange?)

    private class CachedSource(val documentStamp: Long, val includeRegions: Boolean, val source: FadeSource)

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private var hoverFocus: Focus? = null
    private var pending: CancellablePromise<*>? = null
    private var highlighters: List<RangeHighlighter> = emptyList()

    @Volatile
    private var cachedSource: CachedSource? = null

    private val settings: SemanticUnderstandingSettings
        get() = SemanticUnderstandingSettings.getInstance()

    private val caretListener = object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) {
            // Reading by keyboard: a mouse resting somewhere in the text must not keep the focus.
            hoverFocus = null
            scheduleRefresh(CARET_DELAY_MS)
        }
    }

    private val documentListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            hoverFocus = null
            scheduleRefresh(EDIT_DELAY_MS)
        }
    }

    private val mouseMotionListener = object : EditorMouseMotionListener {
        override fun mouseMoved(e: EditorMouseEvent) {
            if (settings.fadeUnrelatedEnabled && settings.fadeOnHover) updateHoverFocus(focusAt(e))
        }
    }

    private val mouseListener = object : EditorMouseListener {
        override fun mouseExited(event: EditorMouseEvent) = updateHoverFocus(null)
    }

    private val foldingListener = object : FoldingListener {
        override fun onFoldProcessingEnd() {
            // Folding replaces card renderers, and expanding a card can take away the focused block.
            dimCards()
            scheduleRefresh(CARET_DELAY_MS)
        }
    }

    /** Attaches listeners and applies the mode if it is switched on. */
    fun install() {
        editor.caretModel.addCaretListener(caretListener, this)
        editor.document.addDocumentListener(documentListener, this)
        editor.addEditorMouseMotionListener(mouseMotionListener, this)
        editor.addEditorMouseListener(mouseListener, this)
        (editor.foldingModel as? FoldingModelEx)?.addListener(foldingListener, this)
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(EditorColorsManager.TOPIC, EditorColorsListener { refresh() })
        refresh()
    }

    private fun focusAt(event: EditorMouseEvent): Focus? {
        if (event.area != EditorMouseEventArea.EDITING_AREA) return null
        val card = (event.collapsedFoldRegion as? CustomFoldRegion)?.takeIf { it.isSemanticCard() }
        return when {
            card != null -> Focus(card.startOffset, linesOf(card))
            event.isOverText -> Focus(event.offset, cardLines = null)
            else -> null
        }
    }

    private fun caretFocus(): Focus {
        val offset = editor.caretModel.primaryCaret.offset
        val card = semanticCards()
            .filter { offset in it.startOffset..it.endOffset }
            .maxByOrNull { it.endOffset - it.startOffset }
        return Focus(offset, card?.let(::linesOf))
    }

    private fun updateHoverFocus(focus: Focus?) {
        if (isSameTarget(focus, hoverFocus)) return
        hoverFocus = focus
        scheduleRefresh(HOVER_DELAY_MS)
    }

    private fun isSameTarget(first: Focus?, second: Focus?): Boolean {
        if (first == null || second == null) return first == second
        if (first.cardLines != null || second.cardLines != null) return first.cardLines == second.cardLines
        val text = editor.document.immutableCharSequence
        val word = FadeRangeCalculator.wordAt(text, first.offset)
        return if (word != null) word == FadeRangeCalculator.wordAt(text, second.offset) else first == second
    }

    private fun scheduleRefresh(delayMs: Int) {
        if (!settings.fadeUnrelatedEnabled) return
        alarm.cancelAllRequests()
        alarm.addRequest(::refresh, delayMs)
    }

    /** Recomputes the faded lines in the background, or clears them when the mode is switched off. */
    fun refresh() {
        alarm.cancelAllRequests()
        pending?.cancel()
        pending = null
        if (editor.isDisposed) return
        val project = editor.project?.takeUnless { it.isDisposed }
        if (project == null || !settings.fadeUnrelatedEnabled) {
            hoverFocus = null
            cachedSource = null
            fade(emptyList())
            return
        }

        if (!settings.fadeOnHover) hoverFocus = null
        val candidates = listOfNotNull(hoverFocus, caretFocus())
        val includeRegions = settings.includeRegions
        pending = ReadAction.nonBlocking<List<IntRange>> { computeFadedLines(project, candidates, includeRegions) }
            .withDocumentsCommitted(project)
            .expireWith(this)
            .coalesceBy(this)
            .finishOnUiThread(ModalityState.defaultModalityState(), ::fade)
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun computeFadedLines(
        project: Project,
        candidates: List<Focus>,
        includeRegions: Boolean,
    ): List<IntRange> {
        val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
        val support = supportProvider(editor)
        val source = sourceOf(psiFile, support, includeRegions)
        val related = candidates.firstNotNullOfOrNull { focus ->
            relatedLines(source, psiFile, support, focus).ifEmpty { null }
        } ?: return emptyList()
        return FadeRangeCalculator.fadedLineRanges(related, source.lines.size)
    }

    private fun relatedLines(
        source: FadeSource,
        psiFile: PsiFile?,
        support: SemanticLanguageSupport?,
        focus: Focus,
    ): SortedSet<Int> {
        if (focus.cardLines != null) return focus.cardLines.toSortedSet()

        val identifier = FadeRangeCalculator.identifierAt(source, focus.offset)
        if (identifier != null) {
            val occurrences = psiFile?.let { support?.findRelatedOccurrences(it, editor.document, identifier.startOffset) }
                ?: psiFile?.let { SymbolOccurrenceResolver.findOccurrences(editor, it, identifier) }
                ?: FadeRangeCalculator.occurrencesByName(source, identifier)
            if (occurrences.isNotEmpty()) return FadeRangeCalculator.linesRelatedToOccurrences(source, occurrences)
        }

        val block = FadeRangeCalculator.blockWithHeadAt(source, source.lineOf(focus.offset))
        return if (block != null) (block.startLine..block.endLine).toSortedSet() else sortedSetOf()
    }

    /** Caret moves are far more frequent than edits, so blocks are extracted once per document version. */
    private fun sourceOf(psiFile: PsiFile?, support: SemanticLanguageSupport?, includeRegions: Boolean): FadeSource {
        val document = editor.document
        val stamp = document.modificationStamp
        cachedSource?.takeIf { it.documentStamp == stamp && it.includeRegions == includeRegions }?.let { return it.source }

        val text = document.immutableCharSequence
        val syntax = support?.commentSyntax ?: CommentSyntax.C_STYLE
        val blocks = SemanticBlockMerger.mergeBlocks(
            virtualBlocks = SemanticBlockParser.parse(text, includeRegions, syntax),
            psiBlocks = if (psiFile != null && support != null) support.extractPsiBlocks(psiFile, document) else emptyList(),
        ).filter { it.startLine >= 0 && it.endLine in it.startLine until document.lineCount }

        return FadeSource(text, blocks, syntax, support?.id)
            .also { cachedSource = CachedSource(stamp, includeRegions, it) }
    }

    private fun fade(lineRanges: List<IntRange>) {
        if (editor.isDisposed) return
        val document = editor.document
        val ranges = lineRanges
            .filter { it.last < document.lineCount }
            .map { TextRange(document.getLineStartOffset(it.first), document.getLineEndOffset(it.last)) }
            .filterNot { it.isEmpty }
        val color = FadeRangeCalculator.fadedColor(
            foreground = editor.colorsScheme.defaultForeground,
            background = editor.colorsScheme.defaultBackground,
            opacityPercent = settings.fadeOpacityPercent,
        )
        if (!isShowing(ranges, color)) {
            highlighters.forEach(editor.markupModel::removeHighlighter)
            highlighters = ranges.map { addHighlighter(it, color) }
        }
        dimCards()
    }

    private fun isShowing(ranges: List<TextRange>, color: Color): Boolean =
        highlighters.all { it.isValid && it.getTextAttributes(editor.colorsScheme)?.foregroundColor == color } &&
            highlighters.map { it.textRange } == ranges

    private fun addHighlighter(range: TextRange, color: Color): RangeHighlighter =
        editor.markupModel.addRangeHighlighter(
            range.startOffset,
            range.endOffset,
            FADE_LAYER,
            TextAttributes().apply { foregroundColor = color },
            HighlighterTargetArea.EXACT_RANGE,
        )

    /** Dims exactly those cards that hide no related line. */
    private fun dimCards() {
        for (card in semanticCards()) {
            val renderer = card.renderer as SemanticCardFoldRenderer
            val isUnrelated = highlighters.any {
                it.isValid && it.startOffset <= card.startOffset && card.endOffset <= it.endOffset
            }
            if (renderer.isDimmed != isUnrelated) {
                renderer.isDimmed = isUnrelated
                card.repaint()
            }
        }
    }

    private fun semanticCards(): List<CustomFoldRegion> =
        editor.foldingModel.allFoldRegions
            .filterIsInstance<CustomFoldRegion>()
            .filter { it.isValid && it.isSemanticCard() }

    private fun CustomFoldRegion.isSemanticCard(): Boolean = renderer is SemanticCardFoldRenderer

    private fun linesOf(card: CustomFoldRegion): IntRange =
        editor.document.getLineNumber(card.startOffset)..editor.document.getLineNumber(card.endOffset)

    override fun dispose() {
        pending?.cancel()
        fade(emptyList())
    }

    companion object {
        private const val CARET_DELAY_MS = 150
        private const val HOVER_DELAY_MS = 250
        private const val EDIT_DELAY_MS = 300

        /** Above syntax colors, warnings, and links, but below the selection so selected text stays readable. */
        const val FADE_LAYER: Int = HighlighterLayer.SELECTION - 1

        /** UserData key identifying the [FadeUnrelatedController] attached to an [Editor]. */
        val CONTROLLER_KEY: Key<FadeUnrelatedController> = Key.create("semantic.understanding.fade.controller")

        /** Attaches a controller to [editor] unless it already has one. */
        fun attach(editor: Editor) {
            if (editor.isDisposed || editor.getUserData(CONTROLLER_KEY) != null) return
            val controller = FadeUnrelatedController(editor)
            editor.putUserData(CONTROLLER_KEY, controller)
            controller.install()
        }

        /** Disposes the controller attached to [editor], if any. */
        fun detach(editor: Editor) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            editor.putUserData(CONTROLLER_KEY, null)
            Disposer.dispose(controller)
        }

        /** Refreshes the faded lines of [editor], if a controller is attached. */
        fun refresh(editor: Editor) {
            editor.getUserData(CONTROLLER_KEY)?.refresh()
        }

        /** Applies the current settings to every open editor and to UI showing the toggle state. Call on the EDT. */
        fun refreshAllEditors() {
            EditorFactory.getInstance().allEditors.forEach(::refresh)
            ApplicationManager.getApplication().messageBus
                .syncPublisher(ComprehensionAidsListener.TOPIC)
                .comprehensionAidsChanged()
        }

        /** Whether "Fade Unrelated Code" mode is switched on. */
        fun isEnabled(): Boolean = SemanticUnderstandingSettings.getInstance().fadeUnrelatedEnabled

        /** Switches "Fade Unrelated Code" mode on or off in all editors. */
        fun setEnabled(enabled: Boolean) {
            SemanticUnderstandingSettings.getInstance().fadeUnrelatedEnabled = enabled
            refreshAllEditors()
        }
    }
}
