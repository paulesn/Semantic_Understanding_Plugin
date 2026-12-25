package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.llm.BlockContextExtractor
import com.semanticunderstanding.core.llm.LlmPromptBuilder
import com.semanticunderstanding.core.settings.SemanticUnderstandingConfigurable
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.ui.PluginNotifications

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
        if (!editor.selectionModel.hasSelection()) return

        val (startLine, endLine) = CollectSemanticBlockHelper.selectedLines(editor) ?: return
        val obstacle = CollectSemanticBlockHelper.obstacleToMarkers(editor, startLine, endLine)
        if (obstacle != null) {
            PluginNotifications.warn(project, obstacle)
            return
        }

        val settings = SemanticUnderstandingSettings.getInstance()
        if (!settings.isModelConfigured()) {
            ShowSettingsUtil.getInstance()
                .showSettingsDialog(project, SemanticUnderstandingConfigurable::class.java)
            return
        }

        val language = SemanticLanguageRegistry.forEditor(editor)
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
            languageDisplayName = language?.displayName ?: "source",
            markdownFenceTag = language?.markdownFenceTag ?: "",
        )
        val code = TrackedCode(document, startLine, endLine)
        val selection = selectionOf(editor)
        ProgressManager.getInstance().run(
            object : DescriptionTask(project, TITLE, editor, LlmPromptBuilder.buildPrompt(context)) {
                override fun insert(editor: Editor, response: String): String? {
                    // Whoever has gone on working does not want the caret to jump
                    val hasWaited = editor.contentComponent.isFocusOwner && selectionOf(editor) == selection
                    return wrapSelectedCode(project, editor, code, response, movesCaret = hasWaited)
                }

                override fun onFinished() = code.dispose()
            },
        )
    }

    /**
     * Wraps the lines [selectedCode] is on now in markers built from [rawResponse].
     *
     * @param movesCaret Whether to place the caret behind the summary.
     * @return why nothing was inserted, or `null` if the markers were inserted.
     */
    internal fun wrapSelectedCode(
        project: Project,
        editor: Editor,
        selectedCode: TrackedCode,
        rawResponse: String,
        movesCaret: Boolean,
    ): String? {
        val document = editor.document
        // May reload the file, so the code has to be looked up afterwards
        if (!ReadonlyStatusHandler.ensureDocumentWritable(project, document)) return DescriptionTask.readOnly(document)

        val lines = SemanticBlockFactory.readLines(document)
        val range = selectedCode.locate(lines)
            ?: return "The selected code was removed or rewritten before its description was ready."
        CollectSemanticBlockHelper.obstacleToMarkers(editor, range.first, range.last)?.let { return it }

        val syntax = CollectSemanticBlockHelper.commentSyntaxAtLine(editor, range.first)
        val indent = CollectSemanticBlockHelper.computeMinIndent(lines, range.first, range.last, syntax)
        val opening = CollectSemanticBlockHelper.buildAiOpeningBlock(rawResponse, indent, syntax)
        if (opening.isBlank()) return DescriptionTask.EMPTY_ANSWER
        val fileSyntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
        val describedHash = selectedCode.originalHash(fileSyntax)
        val isUpToDate = BlockContentHasher.computeBodyHash(lines, range, fileSyntax) == describedHash

        val endOfSummary = opening.lineSequence().first().removeSuffix(" ${syntax.lineSuffix}").length
        CollectSemanticBlockHelper.wrapLines(
            project = project,
            editor = editor,
            startLine = range.first,
            endLine = range.last,
            opening = opening,
            closing = CollectSemanticBlockHelper.buildClosingLine(indent, syntax),
            caretOffsetInOpening = endOfSummary.takeIf { movesCaret },
            commandName = "Collect as Semantic Block with AI",
        )
        if (!isUpToDate) {
            val lastLine = range.last + opening.count { it == '\n' } + 1
            SemanticFoldingController.markDescribed(editor, range.first, lastLine, opening, describedHash, isUpToDate = false)
        }
        return null
    }

    private fun selectionOf(editor: Editor): Pair<Int, Int> =
        editor.selectionModel.selectionStart to editor.selectionModel.selectionEnd

    private companion object {
        const val TITLE = "Collecting Semantic Block with AI"
    }
}
