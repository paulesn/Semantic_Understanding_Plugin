package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.semanticunderstanding.core.exits.ExitPointController
import com.semanticunderstanding.core.fade.FadeUnrelatedController
import com.semanticunderstanding.core.split.SplitCommentController

/**
 * Installs the per-editor controllers ([SemanticFoldingController], [ExitPointController],
 * [FadeUnrelatedController], and remembered [SplitCommentController] state) on newly created editors for supported
 * languages and disposes them on release.
 *
 * Every open project registers its own instance, yet the platform notifies all of them about the editors of *every*
 * project. Each instance therefore attaches only to editors of its own [project] (or of no project at all), and
 * attaching is idempotent. Releasing is not restricted: controllers are cleaned up by whichever listener is told
 * first, even if the owning project's listener is already gone.
 */
class SemanticFoldingEditorFactoryListener(private val project: Project) : EditorFactoryListener {

    override fun editorCreated(event: EditorFactoryEvent) {
        attachIfSupported(event.editor)
    }

    /**
     * Attaches all controllers to [editor] if it belongs to [project], a registered language module supports it, and
     * they are not attached already. Cards and the comment pane are left out where they would be in the way, see
     * [SemanticFoldingController.canHaveCards].
     */
    fun attachIfSupported(editor: Editor) {
        if (editor.isDisposed) return
        val owner = editor.project
        if (owner != null && owner !== project) return
        if (!SemanticFoldingController.isSupportedEditor(editor)) return

        if (SemanticFoldingController.canHaveCards(editor) && editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) == null) {
            val controller = SemanticFoldingController(editor)
            editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
            controller.install()
            SplitCommentController.restoreIfRemembered(editor)
        }
        ExitPointController.attach(editor)
        FadeUnrelatedController.attach(editor)
    }

    override fun editorReleased(event: EditorFactoryEvent) {
        detach(event.editor)
    }

    /** Disposes every controller attached to [editor]. */
    fun detach(editor: Editor) {
        FadeUnrelatedController.detach(editor)
        ExitPointController.detach(editor)
        SplitCommentController.disposeOnRelease(editor)

        val controller = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) ?: return
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, null)
        Disposer.dispose(controller)
    }
}
