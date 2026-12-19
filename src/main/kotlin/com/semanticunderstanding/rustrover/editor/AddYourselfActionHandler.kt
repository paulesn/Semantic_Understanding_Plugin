package com.semanticunderstanding.rustrover.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.semanticunderstanding.rustrover.blocks.CommentTemplate
import com.semanticunderstanding.rustrover.blocks.SemanticBlock

/**
 * Handles the "Add yourself" action on unannotated semantic blocks by expanding the card,
 * inserting the appropriate comment template, and placing the caret for immediate editing.
 */
object AddYourselfActionHandler {

    /**
     * Expands [region] (removing the non-expandable [CustomFoldRegion]), inserts the comment
     * template for [block] above the block's live start line, and focuses the caret.
     */
    fun insertCommentAndFocus(editor: Editor, block: SemanticBlock, region: CustomFoldRegion? = null) {
        val project = editor.project ?: return
        val document = editor.document
        if (document.lineCount == 0) return

        val targetLine = if (region != null && region.isValid) {
            document.getLineNumber(region.startOffset)
        } else {
            block.annotationTargetLine
        }
        if (targetLine !in 0 until document.lineCount) return

        if (region != null && region.isValid) {
            SemanticFoldingController.expandRegion(editor, region)
        }

        val targetOffset = document.getLineStartOffset(targetLine)
        val lineEnd = document.getLineEndOffset(targetLine)
        val lineText = document.charsSequence.subSequence(targetOffset, lineEnd).toString()
        val insertion = buildCommentInsertion(lineText, block.commentTemplate)
        val caretOffset = targetOffset + insertion.length - 1 // just before '\n'

        WriteCommandAction.runWriteCommandAction(project, "Add Semantic Description", null, {
            document.insertString(targetOffset, insertion)
            editor.caretModel.moveToOffset(caretOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
        })
        editor.contentComponent.requestFocusInWindow()
    }

    /**
     * Builds the indented comment line (including trailing newline) to insert before [lineText].
     */
    fun buildCommentInsertion(lineText: String, template: CommentTemplate): String {
        val indent = lineText.takeWhile { it == ' ' || it == '\t' }
        return "$indent${template.prefix}\n"
    }
}
