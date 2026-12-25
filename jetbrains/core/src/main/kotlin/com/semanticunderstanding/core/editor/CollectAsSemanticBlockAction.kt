package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.ui.PluginNotifications

/**
 * Context-menu action that wraps the currently selected lines in a virtual semantic block
 * (`// @step: ` ... `// @end`) and places the caret right where the summary can be typed.
 */
class CollectAsSemanticBlockAction : AnAction() {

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
        val (startLine, endLine) = CollectSemanticBlockHelper.selectedLines(editor) ?: return
        val obstacle = CollectSemanticBlockHelper.obstacleToMarkers(editor, startLine, endLine)
        if (obstacle != null) {
            PluginNotifications.warn(project, obstacle)
            return
        }

        val syntax = CollectSemanticBlockHelper.commentSyntaxAtLine(editor, startLine)
        val lines = SemanticBlockFactory.readLines(editor.document)
        val indent = CollectSemanticBlockHelper.computeMinIndent(lines, startLine, endLine, syntax)
        val opening = CollectSemanticBlockHelper.buildManualOpening(indent, syntax)

        CollectSemanticBlockHelper.wrapLines(
            project = project,
            editor = editor,
            startLine = startLine,
            endLine = endLine,
            opening = opening.text,
            closing = CollectSemanticBlockHelper.buildClosingLine(indent, syntax),
            caretOffsetInOpening = opening.caretOffsetInText,
            commandName = "Collect as Semantic Block",
        )
    }
}
