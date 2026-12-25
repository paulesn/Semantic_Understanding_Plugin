package com.semanticunderstanding.core.split

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.event.CaretEvent
import com.intellij.openapi.editor.event.CaretListener
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FocusChangeListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectCloseListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.util.Alarm
import com.semanticunderstanding.core.editor.SemanticFoldingController
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import java.awt.BorderLayout
import java.awt.Component
import javax.swing.JPanel

/**
 * Per-editor controller managing Split-View Line Comments on a single [Editor].
 *
 * When enabled:
 * - Docks [SplitCommentPanel] to the right of `editor.component` without disturbing
 *   any existing `BorderLayout.EAST` component (such as the error stripe / scrollbar).
 * - Folds extracted trailing comments in the main editor using [SPLIT_COMMENT_FOLD_KEY]-tagged
 *   [FoldRegion]s with the configured placeholder (`" 💬"` by default, or `""`).
 * - Synchronizes row alignment in real time across vertical scrolling, folding/unfolding,
 *   inlay changes, and debounced document edits.
 */
class SplitCommentController(private val editor: Editor) : Disposable {

    private val alarm = Alarm(Alarm.ThreadToUse.SWING_THREAD, this)
    private var commentFolds = emptyList<CommentFold>()

    private var splitPanel: SplitCommentPanel? = null
    private var eastWrapper: JPanel? = null
    private var previousEastComponent: Component? = null
    private var installed = false

    private val visibleAreaListener = VisibleAreaListener { _: VisibleAreaEvent ->
        splitPanel?.repaintCanvas()
    }

    private val foldingListener = object : FoldingListener {
        override fun onFoldProcessingEnd() {
            splitPanel?.repaintCanvas()
        }
    }

    private val inlayListener = object : InlayModel.Listener {
        override fun onAdded(inlay: Inlay<*>) {
            splitPanel?.repaintCanvas()
        }

        override fun onUpdated(inlay: Inlay<*>, changeFlags: Int) {
            splitPanel?.repaintCanvas()
        }

        override fun onRemoved(inlay: Inlay<*>) {
            splitPanel?.repaintCanvas()
        }

        override fun onBatchModeFinish(editor: Editor) {
            splitPanel?.repaintCanvas()
        }
    }

    private val documentListener = object : DocumentListener {
        override fun documentChanged(event: DocumentEvent) {
            scheduleRefresh()
        }
    }

    private val caretListener = object : CaretListener {
        override fun caretPositionChanged(event: CaretEvent) {
            if (event.newPosition.line != event.oldPosition.line) onLineLeft(event.oldPosition.line)
        }

        override fun caretRemoved(event: CaretEvent) = onLineLeft(event.oldPosition.line)
    }

    private val focusListener = object : FocusChangeListener {
        override fun focusGained(editor: Editor) {
            splitPanel?.canvas?.onEditorFocused()
        }
    }

    private val projectListener = object : ProjectCloseListener {
        override fun projectClosingBeforeSave(project: Project) {
            if (project === editor.project) splitPanel?.canvas?.finishInlineEdit()
        }
    }

    /**
     * Installs the Split-View panel, listeners, and comment folds on [editor].
     */
    fun install() {
        if (installed || editor.isDisposed) return
        installed = true

        val project = editor.project
        val initialWidth = if (project != null && !project.isDisposed) {
            SplitViewStateService.getInstance(project).paneWidth
        } else {
            SplitViewStateService.DEFAULT_PANE_WIDTH
        }

        val panel = SplitCommentPanel(
            editor = editor,
            initialWidth = initialWidth,
            onWidthChanged = { newWidth ->
                if (project != null && !project.isDisposed) {
                    SplitViewStateService.getInstance(project).paneWidth = newWidth
                }
            },
            onCloseRequested = {
                disable(editor)
            },
            onCommentCommitted = ::refreshComments,
        )
        splitPanel = panel

        dockPanel(panel)

        editor.scrollingModel.addVisibleAreaListener(visibleAreaListener, this)
        (editor.foldingModel as? FoldingModelEx)?.addListener(foldingListener, this)
        editor.inlayModel.addListener(inlayListener, this)
        editor.document.addDocumentListener(documentListener, this)
        editor.caretModel.addCaretListener(caretListener, this)
        (editor as? EditorEx)?.addFocusListener(focusListener, this)
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(ProjectCloseListener.TOPIC, projectListener)

        refreshComments()
    }

    /**
     * Re-scans the document for inline comments, updates the companion pane, and refreshes
     * the collapsed comment folds in the main editor.
     */
    fun refreshComments() = refresh(isAfterEdit = false)

    private fun refresh(isAfterEdit: Boolean) {
        if (!installed || editor.isDisposed) return
        val settings = SemanticUnderstandingSettings.getInstance()
        val entries = EditorComments(editor).find(settings.splitViewIncludeStandaloneComments)
        syncCommentFolds(entries, settings.splitViewFoldPlaceholder(), isAfterEdit)
        splitPanel?.updateEntries(entries)
    }

    private fun scheduleRefresh() {
        alarm.cancelAllRequests()
        alarm.addRequest({ refresh(isAfterEdit = true) }, REFRESH_DELAY_MS)
    }

    /**
     * Folds the comments in [entries]. Folds that are still right are left alone, and what the user has unfolded stays so:
     * folding a comment with the caret inside would move the caret, and what is typed next, into the code.
     */
    private fun syncCommentFolds(entries: List<InlineCommentEntry>, placeholder: String, isAfterEdit: Boolean) {
        val foldingModel = editor.foldingModel
        val previous = commentFolds.filter { it.region.isValid }.associateBy { it.line }
        val wanted = entries.map { wantedFold(it, previous[it.line], isAfterEdit) }
        val reusable = wanted.map { fold ->
            previous[fold.entry.line]?.region?.takeIf {
                it.startOffset == fold.start && it.endOffset == fold.entry.commentEndOffset && it.placeholderText == placeholder
            }
        }

        foldingModel.runBatchFoldingOperation {
            foldingModel.allFoldRegions.filter { isCommentFold(it) && it !in reusable }.forEach(foldingModel::removeFoldRegion)
            commentFolds = wanted.zip(reusable).mapNotNull { (fold, existing) ->
                val region = existing ?: foldingModel.addFoldRegion(fold.start, fold.entry.commentEndOffset, placeholder)
                region?.putUserData(SPLIT_COMMENT_FOLD_KEY, true)
                region?.isExpanded = fold.isExpanded
                region?.let { CommentFold(it, fold.entry.text) }
            }
        }
    }

    private fun wantedFold(entry: InlineCommentEntry, previous: CommentFold?, isAfterEdit: Boolean): WantedFold {
        val carets = editor.caretModel.allCarets.map { it.offset }
        // Spaces the user has just typed behind the code are not a part of the comment
        val start = carets.filter { it in entry.foldStartOffset..entry.commentStartOffset }.maxOrNull() ?: entry.foldStartOffset
        val isBeingTyped = isAfterEdit && previous?.text != entry.text &&
            carets.any { it > entry.commentStartOffset && it <= entry.commentEndOffset }
        val isUnfolded = previous != null && previous.region.isExpanded && (!previous.wasLeft || isInUse(entry.line))
        return WantedFold(entry, start, isExpanded = isBeingTyped || isUnfolded)
    }

    /** Whoever has unfolded a comment to change it is done with that when leaving its line, so it can be folded again. */
    private fun onLineLeft(line: Int) {
        val fold = commentFolds.firstOrNull { it.region.isValid && it.region.isExpanded && it.line == line } ?: return
        fold.wasLeft = true
        scheduleRefresh()
    }

    private fun isInUse(line: Int): Boolean = editor.caretModel.allCarets.any {
        line in editor.document.getLineNumber(it.selectionStart)..editor.document.getLineNumber(it.selectionEnd)
    }

    private fun isCommentFold(region: FoldRegion): Boolean = region.getUserData(SPLIT_COMMENT_FOLD_KEY) == true

    private fun dockPanel(panel: SplitCommentPanel) {
        val editorComp = editor.component
        val borderLayout = editorComp.layout as? BorderLayout
        if (borderLayout != null) {
            val existingEast = borderLayout.getLayoutComponent(BorderLayout.EAST)
            if (existingEast != null && existingEast !== panel) {
                previousEastComponent = existingEast
                editorComp.remove(existingEast)
                val wrapper = JPanel(BorderLayout()).apply {
                    isOpaque = false
                    add(existingEast, BorderLayout.WEST)
                    add(panel, BorderLayout.EAST)
                }
                eastWrapper = wrapper
                editorComp.add(wrapper, BorderLayout.EAST)
            } else {
                editorComp.add(panel, BorderLayout.EAST)
            }
        } else {
            editorComp.add(panel)
        }
        editorComp.revalidate()
        editorComp.repaint()
    }

    private fun undockPanel() {
        val editorComp = editor.component
        val wrapper = eastWrapper
        val prevEast = previousEastComponent
        val panel = splitPanel

        if (wrapper != null) {
            editorComp.remove(wrapper)
            wrapper.removeAll()
            if (prevEast != null) {
                editorComp.add(prevEast, BorderLayout.EAST)
            }
        } else if (panel != null) {
            editorComp.remove(panel)
        }

        eastWrapper = null
        previousEastComponent = null
        splitPanel = null
        editorComp.revalidate()
        editorComp.repaint()
    }

    override fun dispose() {
        if (!installed) return
        installed = false
        Disposer.dispose(alarm)
        val canvas = splitPanel?.canvas

        if (!editor.isDisposed) {
            editor.foldingModel.runBatchFoldingOperation {
                editor.foldingModel.allFoldRegions.filter(::isCommentFold).forEach(editor.foldingModel::removeFoldRegion)
            }
            undockPanel()
        }
        canvas?.finishInlineEdit()
    }

    private class WantedFold(val entry: InlineCommentEntry, val start: Int, val isExpanded: Boolean)

    /** A fold for the comment [text], which is hidden unless the user has unfolded it. */
    private class CommentFold(val region: FoldRegion, val text: String) {

        /** Whether a caret has left its line since the last refresh. */
        var wasLeft = false

        val line: Int get() = region.document.getLineNumber(region.startOffset)
    }

    companion object {
        private const val REFRESH_DELAY_MS = 180

        /**
         * UserData key identifying [SplitCommentController] attached to an [Editor].
         */
        val CONTROLLER_KEY: Key<SplitCommentController> =
            Key.create("semantic.understanding.split.comment.controller")

        /**
         * UserData key tagging [FoldRegion]s created by Split-View to hide trailing line comments.
         * [com.semanticunderstanding.core.editor.SemanticFoldingController] ignores regions with this key.
         */
        val SPLIT_COMMENT_FOLD_KEY: Key<Boolean> =
            Key.create("semantic.understanding.split.comment.fold")

        /**
         * Returns `true` if Split-View Line Comments is currently active on [editor].
         */
        fun isEnabled(editor: Editor): Boolean = editor.getUserData(CONTROLLER_KEY) != null

        /**
         * Toggles Split-View Line Comments on [editor] and persists the new per-file state.
         */
        fun toggle(editor: Editor) {
            if (isEnabled(editor)) {
                disable(editor)
            } else {
                enable(editor, persist = true)
            }
        }

        /**
         * Enables Split-View Line Comments on [editor] unless it is not one for writing code, such as a diff.
         */
        fun enable(editor: Editor, persist: Boolean = true) {
            if (editor.isDisposed || isEnabled(editor) || !SemanticFoldingController.canHaveCards(editor)) return
            val controller = SplitCommentController(editor)
            editor.putUserData(CONTROLLER_KEY, controller)
            controller.install()

            if (persist) {
                persistState(editor, enabled = true)
            }
        }

        /**
         * Disables Split-View Line Comments on [editor] and persists the disabled state.
         */
        fun disable(editor: Editor, persist: Boolean = true) {
            val controller = editor.getUserData(CONTROLLER_KEY)
            if (controller != null) {
                editor.putUserData(CONTROLLER_KEY, null)
                Disposer.dispose(controller)
            }
            if (persist) {
                persistState(editor, enabled = false)
            }
        }

        /**
         * Restores Split-View on [editor] if the file had Split-View enabled in a previous session.
         */
        fun restoreIfRemembered(editor: Editor) {
            if (editor.isDisposed || isEnabled(editor)) return
            val project = editor.project ?: return
            if (project.isDisposed) return
            val fileKey = SplitViewStateService.resolveFileKey(project, editor) ?: return
            if (SplitViewStateService.getInstance(project).isEnabledForFile(fileKey)) {
                enable(editor, persist = false)
            }
        }

        /**
         * Disposes any active [SplitCommentController] attached to [editor] without altering
         * persisted per-file preferences (used when an editor tab is closed).
         */
        fun disposeOnRelease(editor: Editor) {
            val controller = editor.getUserData(CONTROLLER_KEY) ?: return
            editor.putUserData(CONTROLLER_KEY, null)
            Disposer.dispose(controller)
        }

        /**
         * Refreshes an active Split-View pane (e.g., after Settings are changed).
         */
        fun refreshIfActive(editor: Editor) {
            editor.getUserData(CONTROLLER_KEY)?.refreshComments()
        }

        private fun persistState(editor: Editor, enabled: Boolean) {
            val project = editor.project ?: return
            if (project.isDisposed) return
            val fileKey = SplitViewStateService.resolveFileKey(project, editor) ?: return
            SplitViewStateService.getInstance(project).setEnabledForFile(fileKey, enabled)
        }
    }
}
