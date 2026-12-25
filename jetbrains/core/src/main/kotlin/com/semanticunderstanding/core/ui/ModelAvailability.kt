package com.semanticunderstanding.core.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.EditorFactory
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings

/**
 * Remembers whether a model connection is configured, which decides between the "Generate" and "Add model here"
 * buttons on cards.
 *
 * The answer depends on the password store, which may be far too slow to query while painting.
 */
object ModelAvailability {

    /** Result of the latest [refresh]; assumed `true` until the first one completes. */
    @Volatile
    var isModelConfigured: Boolean = true
        private set

    /** Re-reads the settings in the background and repaints open editors if the answer changed. */
    fun refresh() {
        val application = ApplicationManager.getApplication()
        application.executeOnPooledThread {
            val configured = SemanticUnderstandingSettings.getInstance().isModelConfigured()
            if (configured == isModelConfigured) return@executeOnPooledThread
            isModelConfigured = configured
            application.invokeLater {
                EditorFactory.getInstance().allEditors.forEach { it.contentComponent.repaint() }
            }
        }
    }
}
