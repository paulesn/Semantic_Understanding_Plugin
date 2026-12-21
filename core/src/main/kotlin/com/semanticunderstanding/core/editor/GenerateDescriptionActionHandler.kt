package com.semanticunderstanding.core.editor

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.llm.BlockContextExtractor
import com.semanticunderstanding.core.llm.LlmClient
import com.semanticunderstanding.core.llm.LlmConfig
import com.semanticunderstanding.core.llm.LlmPromptBuilder
import com.semanticunderstanding.core.settings.LlmCredentialStore
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer

/**
 * Generates a semantic summary and hover description for an unannotated block using the
 * configured LLM connection, writes the resulting comments into the source file,
 * and keeps the block collapsed with the refreshed card.
 */
object GenerateDescriptionActionHandler {

    private const val NOTIFICATION_GROUP_ID = "SemanticUnderstanding.Notifications"

    /**
     * Triggers background LLM generation for [block] and updates [editor] while keeping
     * the block collapsed in place.
     */
    fun generateAndInsert(editor: Editor, block: SemanticBlock, region: CustomFoldRegion) {
        val project = editor.project ?: return
        val document = editor.document
        if (editor.isDisposed || document.lineCount == 0 || !region.isValid) return

        val renderer = region.renderer as? SemanticCardFoldRenderer ?: return
        if (renderer.isGenerating) return

        val settings = SemanticUnderstandingSettings.getInstance()
        val config = LlmConfig(
            providerType = settings.providerType,
            baseUrl = settings.baseUrl,
            modelName = settings.modelName,
            apiKey = LlmCredentialStore.getApiKey(),
        )

        val language = SemanticLanguageRegistry.forEditor(editor)
        val commentSyntax = language?.commentSyntax ?: CommentSyntax.C_STYLE
        val liveStartLine = document.getLineNumber(region.startOffset)
        val liveEndLine = document.getLineNumber((region.endOffset - 1).coerceAtLeast(region.startOffset))
        val context = BlockContextExtractor.extract(
            document = document,
            block = block,
            startLine = liveStartLine,
            endLine = liveEndLine,
            linesBefore = settings.contextLinesBefore,
            linesAfter = settings.contextLinesAfter,
            languageDisplayName = language?.displayName ?: "source",
            markdownFenceTag = language?.markdownFenceTag ?: "",
        )
        val prompt = LlmPromptBuilder.buildPrompt(context)

        renderer.isGenerating = true
        region.repaint()

        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, "Generating Semantic Description", true) {
                override fun run(indicator: ProgressIndicator) {
                    indicator.isIndeterminate = true
                    indicator.text = "Calling ${config.modelName}..."

                    val result = LlmClient.generate(config, prompt)
                    if (indicator.isCanceled) {
                        ApplicationManager.getApplication().invokeLater {
                            renderer.isGenerating = false
                            if (!editor.isDisposed && region.isValid) region.repaint()
                        }
                        return
                    }

                    ApplicationManager.getApplication().invokeLater {
                        renderer.isGenerating = false
                        if (editor.isDisposed || project.isDisposed) return@invokeLater

                        result.fold(
                            onSuccess = { rawResponse ->
                                val formatted = LlmPromptBuilder.formatGeneratedComments(
                                    rawResponse = rawResponse,
                                    indent = context.indent,
                                    template = block.commentTemplate,
                                    commentSyntax = commentSyntax,
                                )
                                if (formatted.isBlank()) {
                                    if (region.isValid) region.repaint()
                                    notify(project, "Model returned an empty description.", NotificationType.WARNING)
                                    return@invokeLater
                                }

                                val currentStartLine = if (region.isValid) {
                                    document.getLineNumber(region.startOffset)
                                } else {
                                    liveStartLine
                                }
                                val currentEndLine = if (region.isValid) {
                                    document.getLineNumber((region.endOffset - 1).coerceAtLeast(region.startOffset))
                                } else {
                                    liveEndLine
                                }
                                if (currentStartLine !in 0 until document.lineCount) return@invokeLater

                                // Temporarily remove the old card so line insertion keeps fold boundaries clean
                                if (region.isValid) {
                                    SemanticFoldingController.expandRegion(editor, region)
                                }

                                val targetOffset = document.getLineStartOffset(currentStartLine)
                                val insertedLines = formatted.count { it == '\n' }

                                WriteCommandAction.runWriteCommandAction(
                                    project,
                                    "Generate Semantic Description",
                                    null,
                                    {
                                        document.insertString(targetOffset, formatted)
                                    },
                                )

                                // Re-collapse immediately in place with the newly generated summary (marked fresh)
                                SemanticFoldingController.collapseRange(
                                    editor = editor,
                                    startLine = currentStartLine,
                                    endLine = currentEndLine + insertedLines,
                                    markFresh = true,
                                )
                            },
                            onFailure = { error ->
                                if (region.isValid) region.repaint()
                                val msg = error.message?.take(200) ?: "Failed to generate description."
                                notify(project, msg, NotificationType.WARNING)
                            },
                        )
                    }
                }
            }
        )
    }

    private fun notify(
        project: com.intellij.openapi.project.Project,
        message: String,
        type: NotificationType,
    ) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)
            .createNotification("Semantic Understanding", message, type)
            .notify(project)
    }
}
