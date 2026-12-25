package com.semanticunderstanding.core.exits

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import org.jetbrains.concurrency.CancellablePromise

/**
 * Per-editor controller showing gutter markers for early exits and suspension points.
 *
 * Exit points come from [SemanticLanguageSupport.findExitPoints], computed off the EDT and debounced after
 * edits. The controller stays attached while the feature is switched off in Settings; it then shows nothing.
 *
 * @param supportProvider Resolves the language support of the editor's file (replaceable in tests).
 */
class ExitPointController(
    private val editor: Editor,
    private val supportProvider: (Editor) -> SemanticLanguageSupport? = SemanticLanguageRegistry::forEditor,
) : Disposable {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private var highlighters: List<RangeHighlighter> = emptyList()
    private var pending: CancellablePromise<*>? = null

    /** Starts listening for edits and shows the initial markers. */
    fun install() {
        editor.document.addDocumentListener(
            object : DocumentListener {
                override fun documentChanged(event: DocumentEvent) = scheduleRefresh()
            },
            this,
        )
        refresh()
    }

    private fun scheduleRefresh() {
        alarm.cancelAllRequests()
        alarm.addRequest(::refresh, REFRESH_DELAY_MS)
    }

    /** Recomputes the markers in the background, or removes them when the feature is switched off. */
    fun refresh() {
        pending?.cancel()
        pending = null
        if (editor.isDisposed) return
        val project = editor.project?.takeUnless { it.isDisposed } ?: return
        val settings = SemanticUnderstandingSettings.getInstance()
        if (!settings.showExitPoints) {
            showMarkers(emptyList())
            return
        }

        val includeSuspensions = settings.showSuspensionPoints
        pending = ReadAction.nonBlocking<List<ExitMarker>> { computeMarkers(project, includeSuspensions) }
            .withDocumentsCommitted(project)
            .expireWith(this)
            .coalesceBy(this)
            .finishOnUiThread(ModalityState.defaultModalityState(), ::showMarkers)
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    private fun computeMarkers(project: Project, includeSuspensions: Boolean): List<ExitMarker> {
        val document = editor.document
        val support = supportProvider(editor) ?: return emptyList()
        val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(document) ?: return emptyList()
        return ExitPointGrouping.group(support.findExitPoints(psiFile, document), includeSuspensions)
    }

    /** Replaces only markers that changed, so typing does not repaint or resize the whole gutter. */
    private fun showMarkers(markers: List<ExitMarker>) {
        if (editor.isDisposed) return
        val document = editor.document
        val reusable = highlighters
            .filter { it.isValid }
            .associateByTo(mutableMapOf()) { document.getLineNumber(it.startOffset) to it.gutterIconRenderer }

        val current = markers
            .filter { it.primary.offset in 0 until document.textLength }
            .map { marker ->
                val renderer = ExitPointGutterIconRenderer(marker)
                reusable.remove(marker.line to renderer) ?: addHighlighter(marker.primary.offset, renderer)
            }

        (highlighters - current.toSet()).forEach(editor.markupModel::removeHighlighter)
        highlighters = current
    }

    /**
     * The platform hides gutter icons of highlighters lying entirely inside a collapsed region. A line-based
     * highlighter would reach past the end of a fold closing on that line and still show up at its placeholder.
     */
    private fun addHighlighter(offset: Int, renderer: ExitPointGutterIconRenderer): RangeHighlighter =
        editor.markupModel.addRangeHighlighter(
            offset,
            offset + 1,
            HighlighterLayer.ADDITIONAL_SYNTAX,
            null,
            HighlighterTargetArea.EXACT_RANGE,
        ).apply { gutterIconRenderer = renderer }

    override fun dispose() {
        pending?.cancel()
        showMarkers(emptyList())
    }

    companion object {
        private const val REFRESH_DELAY_MS = 300

        /** UserData key identifying the [ExitPointController] attached to an [Editor]. */
        val CONTROLLER_KEY: Key<ExitPointController> = Key.create("semantic.understanding.exit.point.controller")

        /** Attaches a controller to [editor] unless it already has one. */
        fun attach(editor: Editor) {
            if (editor.isDisposed || editor.getUserData(CONTROLLER_KEY) != null) return
            val controller = ExitPointController(editor)
            editor.putUserData(CONTROLLER_KEY, controller)
            controller.install()
        }

        /** Disposes the controller attached to [editor], if any. */
        fun detach(editor: Editor) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            editor.putUserData(CONTROLLER_KEY, null)
            Disposer.dispose(controller)
        }

        /** Refreshes the markers of [editor], if a controller is attached. */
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

        /** Whether exit-point markers are switched on. */
        fun isEnabled(): Boolean = SemanticUnderstandingSettings.getInstance().showExitPoints

        /** Switches exit-point markers on or off in all editors. */
        fun setEnabled(enabled: Boolean) {
            SemanticUnderstandingSettings.getInstance().showExitPoints = enabled
            refreshAllEditors()
        }
    }
}
