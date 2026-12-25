package com.semanticunderstanding.core.editor

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.semanticunderstanding.core.SemanticUnderstandingService
import com.semanticunderstanding.core.freshness.SemanticFreshnessService

/**
 * Registers a [SemanticFoldingEditorFactoryListener] for the opened project and attaches the per-editor
 * controllers to any of its supported editors already open, or open once their file is renamed.
 */
class SemanticUnderstandingStartupActivity : ProjectActivity {

    override suspend fun execute(project: Project) {
        val parentDisposable = project.service<SemanticUnderstandingService>()
        val listener = SemanticFoldingEditorFactoryListener(project)
        val editorFactory = EditorFactory.getInstance()
        fun ownEditors() = editorFactory.allEditors.filter { it.project === project }
        fun attachToOpenEditors() = ApplicationManager.getApplication().invokeLater {
            if (!project.isDisposed) ownEditors().forEach(listener::attachIfSupported)
        }

        // Has to know about renamed files from the start
        project.service<SemanticFreshnessService>()
        editorFactory.addEditorFactoryListener(listener, parentDisposable)
        // Unloading the plugin disposes the service while editors stay open.
        Disposer.register(parentDisposable) { ownEditors().forEach(listener::detach) }

        project.messageBus.connect(parentDisposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
            override fun after(events: List<VFileEvent>) {
                // The new name of an open file may be the first one that is supported
                if (events.any { it is VFilePropertyChangeEvent && it.isRename }) attachToOpenEditors()
            }
        })
        attachToOpenEditors()
    }
}
