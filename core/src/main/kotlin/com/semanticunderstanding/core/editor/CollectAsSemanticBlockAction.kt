package com.semanticunderstanding.core.editor

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.ScrollType
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry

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
        val document = editor.document
        val selection = editor.selectionModel
        if (!selection.hasSelection()) return

        val (startLine, endLine) = CollectSemanticBlockHelper.computeSelectionLineRange(
            selection.selectionStart,
            selection.selectionEnd,
            document,
        ) ?: return

        val syntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
        val lines = List(document.lineCount) { idx ->
            document.charsSequence.subSequence(
                document.getLineStartOffset(idx),
                document.getLineEndOffset(idx),
            ).toString()
        }
        val indent = CollectSemanticBlockHelper.computeMinIndent(lines, startLine, endLine)
        val opening = CollectSemanticBlockHelper.buildManualOpening(indent, syntax)
        val closing = CollectSemanticBlockHelper.buildClosingLine(indent, syntax)

        val startOffset = document.getLineStartOffset(startLine)
        val endOffset = document.getLineEndOffset(endLine)
        val caretOffset = startOffset + opening.caretOffsetInText

        WriteCommandAction.runWriteCommandAction(project, "Collect as Semantic Block", null, {
            // Insert closing marker first so startOffset stays valid
            document.insertString(endOffset, closing)
            document.insertString(startOffset, opening.text)
            selection.removeSelection()
            editor.caretModel.moveToOffset(caretOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
        })
        editor.contentComponent.requestFocusInWindow()
    }
}
