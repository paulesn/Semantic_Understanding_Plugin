package com.semanticunderstanding.core.editor

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.llm.BlockContextExtractor
import com.semanticunderstanding.core.llm.LlmClient
import com.semanticunderstanding.core.llm.LlmConfig
import com.semanticunderstanding.core.llm.LlmPromptBuilder
import com.semanticunderstanding.core.settings.LlmCredentialStore
import com.semanticunderstanding.core.settings.SemanticUnderstandingConfigurable
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings

/**
 * Context-menu action that wraps the currently selected lines in a virtual semantic block
 * (`@step` / `@end`) pre-filled with an AI-generated summary and description.
 *
 * Opens the plugin Settings dialog if no LLM model is configured yet.
 */
class CollectAsSemanticBlockWithAiAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        val enabled = editor != null &&
            editor.selectionModel.hasSelection() &&
            SemanticLanguageRegistry.isSupportedEditor(editor)
        e.presentation.isEnabledAndVisible = enabled
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val document = editor.document
        val selection = editor.selectionModel
        if (!selection.hasSelection()) return

        val settings = SemanticUnderstandingSettings.getInstance()
        if (!settings.isModelConfigured()) {
            ShowSettingsUtil.getInstance()
                .showSettingsDialog(project, SemanticUnderstandingConfigurable::class.java)
            return
        }

        val (startLine, endLine) = CollectSemanticBlockHelper.computeSelectionLineRange(
            selection.selectionStart,
            selection.selectionEnd,
            document,
        ) ?: return

        val langSupport = SemanticLanguageRegistry.forEditor(editor)
        val syntax = langSupport?.commentSyntax ?: CommentSyntax.C_STYLE
        val languageDisplayName = langSupport?.displayName ?: "Rust"
        val markdownFenceTag = langSupport?.markdownFenceTag ?: "rust"
        val lines = List(document.lineCount) { idx ->
            document.charsSequence.subSequence(
                document.getLineStartOffset(idx),
                document.getLineEndOffset(idx),
            ).toString()
        }
        val indent = CollectSemanticBlockHelper.computeMinIndent(lines, startLine, endLine)
        val syntheticBlock = SemanticBlock(
            startLine = startLine,
            endLine = endLine,
            summary = "",
            description = "",
            kind = SemanticBlockKind.STEP,
            depth = 0,
            hasExplicitDescription = false,
            annotationTargetLine = startLine,
            commentTemplate = CommentTemplate.LINE_COMMENT,
        )

        val context = BlockContextExtractor.extract(
            document = document,
            block = syntheticBlock,
            startLine = startLine,
            endLine = endLine,
            linesBefore = settings.contextLinesBefore,
            linesAfter = settings.contextLinesAfter,
            languageDisplayName = languageDisplayName,
            markdownFenceTag = markdownFenceTag,
        )
        val prompt = LlmPromptBuilder.buildPrompt(context)
        val config = LlmConfig(
            providerType = settings.providerType,
            baseUrl = settings.baseUrl,
            modelName = settings.modelName,
            apiKey = LlmCredentialStore.getApiKey(),
        )

        ProgressManager.getInstance().run(
            object : Task.Backgroundable(project, "Collecting Semantic Block with AI", true) {
                override fun run(indicator: ProgressIndicator) {
                    indicator.isIndeterminate = true
                    indicator.text = "Calling ${config.modelName}..."

                    val result = LlmClient.generate(config, prompt)
                    if (indicator.isCanceled) return

                    ApplicationManager.getApplication().invokeLater {
                        if (editor.isDisposed || project.isDisposed) return@invokeLater
                        if (startLine !in 0 until document.lineCount || endLine !in startLine until document.lineCount) {
                            return@invokeLater
                        }

                        result.fold(
                            onSuccess = { rawResponse ->
                                val opening = CollectSemanticBlockHelper.buildAiOpeningBlock(rawResponse, indent, syntax)
                                if (opening.isBlank()) {
                                    notify(project, "Model returned an empty description.", NotificationType.WARNING)
                                    return@invokeLater
                                }
                                val closing = CollectSemanticBlockHelper.buildClosingLine(indent, syntax)
                                val startOffset = document.getLineStartOffset(startLine)
                                val endOffset = document.getLineEndOffset(endLine)
                                val firstLineEnd = startOffset + opening.indexOf('\n').coerceAtLeast(0)

                                WriteCommandAction.runWriteCommandAction(
                                    project,
                                    "Collect as Semantic Block with AI",
                                    null,
                                    {
                                        document.insertString(endOffset, closing)
                                        document.insertString(startOffset, opening)
                                        editor.selectionModel.removeSelection()
                                        editor.caretModel.moveToOffset(firstLineEnd)
                                        editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
                                    },
                                )
                                editor.contentComponent.requestFocusInWindow()
                            },
                            onFailure = { err ->
                                val msg = err.message?.take(200) ?: "Failed to generate semantic block."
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

    companion object {
        private const val NOTIFICATION_GROUP_ID = "SemanticUnderstanding.Notifications"
    }
}
