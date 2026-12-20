package com.semanticunderstanding.core.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.semanticunderstanding.core.SemanticUnderstandingService

/**
 * Registers [SemanticFoldingEditorFactoryListener] on project startup and attaches
 * folding controllers to any supported editors already open.
 */
class SemanticUnderstandingStartupActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        val parentDisposable = project.service<SemanticUnderstandingService>()
        val listener = SemanticFoldingEditorFactoryListener()
        val editorFactory = EditorFactory.getInstance()
        editorFactory.addEditorFactoryListener(listener, parentDisposable)

        ApplicationManager.getApplication().invokeLater {
            if (project.isDisposed) return@invokeLater
            editorFactory.allEditors
                .filter { it.project == project }
                .forEach { listener.attachIfSupported(it) }
        }
    }
}
