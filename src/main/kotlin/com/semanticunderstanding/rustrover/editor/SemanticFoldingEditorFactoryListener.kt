package com.semanticunderstanding.rustrover.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key

/**
 * Installs [SemanticFoldingController] on newly created Rust editors and disposes it on release.
 */
class SemanticFoldingEditorFactoryListener : EditorFactoryListener {

    private val controllerKey = Key.create<SemanticFoldingController>("semantic.understanding.folding.controller")

    override fun editorCreated(event: EditorFactoryEvent) {
        attachIfRust(event.editor)
    }

    /**
     * Attaches a [SemanticFoldingController] to [editor] if it is a Rust editor and
     * does not already have one attached.
     */
    fun attachIfRust(editor: Editor) {
        if (editor.isDisposed) return
        if (editor.getUserData(controllerKey) != null) return
        if (!SemanticFoldingController.isRustEditor(editor)) return

        val controller = SemanticFoldingController(editor)
        editor.putUserData(controllerKey, controller)
        controller.install()
    }

    override fun editorReleased(event: EditorFactoryEvent) {
        val editor = event.editor
        val controller = editor.getUserData(controllerKey) ?: return
        editor.putUserData(controllerKey, null)
        Disposer.dispose(controller)
    }
}
