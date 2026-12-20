package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.util.Disposer

/**
 * Installs [SemanticFoldingController] on newly created editors for supported languages
 * and disposes it on release.
 */
class SemanticFoldingEditorFactoryListener : EditorFactoryListener {

    override fun editorCreated(event: EditorFactoryEvent) {
        attachIfSupported(event.editor)
    }

    /**
     * Attaches a [SemanticFoldingController] to [editor] if a registered language module
     * supports it and no controller is already attached.
     */
    fun attachIfSupported(editor: Editor) {
        if (editor.isDisposed) return
        if (editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) != null) return
        if (!SemanticFoldingController.isSupportedEditor(editor)) return

        val controller = SemanticFoldingController(editor)
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, controller)
        controller.install()
    }

    override fun editorReleased(event: EditorFactoryEvent) {
        val editor = event.editor
        val controller = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) ?: return
        editor.putUserData(SemanticFoldingController.CONTROLLER_KEY, null)
        Disposer.dispose(controller)
    }
}
