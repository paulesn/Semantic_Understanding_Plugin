package com.semanticunderstanding.core.split

import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.openapi.editor.event.DocumentEvent
import com.intellij.openapi.editor.event.DocumentListener
import com.intellij.openapi.editor.event.VisibleAreaEvent
import com.intellij.openapi.editor.event.VisibleAreaListener
import com.intellij.openapi.editor.ex.FoldingListener
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.util.Alarm
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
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
    private val managedFolds = mutableListOf<FoldRegion>()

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
            onCommentCommitted = {
                scheduleRefresh(delayMs = 50)
            },
        )
        splitPanel = panel

        dockPanel(panel)

        editor.scrollingModel.addVisibleAreaListener(visibleAreaListener, this)
        (editor.foldingModel as? FoldingModelEx)?.addListener(foldingListener, this)
        editor.inlayModel.addListener(inlayListener, this)
        editor.document.addDocumentListener(documentListener, this)

        refreshComments()
    }

    /**
     * Re-scans the document for inline comments, updates the companion pane, and refreshes
     * the collapsed comment folds in the main editor.
     */
    fun refreshComments() {
        if (!installed || editor.isDisposed) return
        val settings = SemanticUnderstandingSettings.getInstance()
        val syntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
        val entries = InlineCommentExtractor.extract(
            text = editor.document.charsSequence,
            syntax = syntax,
            includeStandaloneComments = settings.splitViewIncludeStandaloneComments,
        )

        syncCommentFolds(entries, placeholder = settings.splitViewFoldPlaceholder())
        splitPanel?.updateEntries(entries)
    }

    private fun scheduleRefresh(delayMs: Int = 180) {
        alarm.cancelAllRequests()
        alarm.addRequest({
            if (!editor.isDisposed && installed) {
                refreshComments()
            }
        }, delayMs)
    }

    private fun syncCommentFolds(entries: List<InlineCommentEntry>, placeholder: String) {
        if (editor.isDisposed) return
        val foldingModel = editor.foldingModel
        val docLength = editor.document.textLength

        foldingModel.runBatchFoldingOperation {
            clearCommentFoldsInBatch()

            for (entry in entries) {
                if (entry.foldStartOffset < 0 || entry.commentEndOffset > docLength) continue
                if (entry.foldStartOffset >= entry.commentEndOffset) continue

                val region = foldingModel.addFoldRegion(
                    entry.foldStartOffset,
                    entry.commentEndOffset,
                    placeholder,
                ) ?: continue
                region.putUserData(SPLIT_COMMENT_FOLD_KEY, true)
                region.isExpanded = false
                managedFolds.add(region)
            }
        }
    }

    private fun clearCommentFoldsInBatch() {
        val foldingModel = editor.foldingModel
        for (region in managedFolds) {
            if (region.isValid) {
                foldingModel.removeFoldRegion(region)
            }
        }
        managedFolds.clear()

        // Defensive cleanup for any orphaned split-comment folds
        foldingModel.allFoldRegions
            .filter { it.isValid && it.getUserData(SPLIT_COMMENT_FOLD_KEY) == true }
            .forEach { foldingModel.removeFoldRegion(it) }
    }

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
        splitPanel?.cancelInlineEdit()

        if (!editor.isDisposed) {
            editor.foldingModel.runBatchFoldingOperation {
                clearCommentFoldsInBatch()
            }
            undockPanel()
        }
    }

    companion object {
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
         * Enables Split-View Line Comments on [editor].
         */
        fun enable(editor: Editor, persist: Boolean = true) {
            if (editor.isDisposed || isEnabled(editor)) return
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
