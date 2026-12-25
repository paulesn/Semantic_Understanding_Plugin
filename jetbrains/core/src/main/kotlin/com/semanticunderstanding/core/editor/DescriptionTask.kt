package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.semanticunderstanding.core.llm.LlmClient
import com.semanticunderstanding.core.llm.LlmConfig
import com.semanticunderstanding.core.llm.LlmRequestException
import com.semanticunderstanding.core.llm.PromptMessages
import com.semanticunderstanding.core.settings.LlmCredentialStore
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.ui.PluginNotifications

/**
 * Cancellable background task that lets the configured model describe code of [editor] and inserts the answer there.
 *
 * The connection is the one configured when the task is created. Its API key is read in the background, because the
 * credential store may keep the task waiting.
 */
internal abstract class DescriptionTask(
    project: Project,
    title: String,
    private val editor: Editor,
    private val prompt: PromptMessages,
) : Task.Backgroundable(project, title, true) {

    private val fileName = fileNameOf(editor.document)
    private val config = SemanticUnderstandingSettings.getInstance().let {
        LlmConfig(providerType = it.providerType, baseUrl = it.baseUrl, modelName = it.modelName, apiKey = null)
    }
    private var answer: Result<String>? = null

    /**
     * Inserts the description contained in [response] into [editor], which shows the document the task was started for.
     *
     * Runs on the UI thread. The user may have changed the text since the task was started.
     *
     * @return why nothing was inserted, or `null` if the description was inserted.
     */
    protected abstract fun insert(editor: Editor, response: String): String?

    final override fun run(indicator: ProgressIndicator) {
        indicator.isIndeterminate = true
        indicator.text = "Calling ${config.modelName}..."
        val apiKey = LlmCredentialStore.getApiKey(config.baseUrl)
        val server = LlmCredentialStore.originOf(config.baseUrl)
        answer = if (apiKey == null && server != null && !SemanticUnderstandingSettings.isLocalEndpoint(server)) {
            Result.failure(LlmRequestException("There is no API key for $server. Set up the model connection first."))
        } else {
            LlmClient.generate(config.copy(apiKey = apiKey), prompt)
        }
    }

    final override fun onSuccess() {
        if (project.isDisposed) return
        val problem = answer?.fold(
            onSuccess = { response ->
                val current = currentEditor()
                if (current == null) "$fileName was closed before the description was ready." else insert(current, response)
            },
            onFailure = { it.message ?: "The request failed." },
        )
        if (problem != null) PluginNotifications.warn(project, problem)
    }

    /** The editor or, as after closing one half of a split tab, another one of the same document. */
    private fun currentEditor(): Editor? =
        if (!editor.isDisposed) {
            editor
        } else {
            EditorFactory.getInstance().getEditors(editor.document, project)
                .firstOrNull { SemanticFoldingController.isSupportedEditor(it) }
        }

    companion object {
        const val EMPTY_ANSWER = "The model returned an empty description."

        /** Explains that [document] cannot be changed. */
        fun readOnly(document: Document): String =
            "${fileNameOf(document)} is read-only, so the description was not inserted."

        private fun fileNameOf(document: Document): String =
            FileDocumentManager.getInstance().getFile(document)?.name ?: "The file"
    }
}
