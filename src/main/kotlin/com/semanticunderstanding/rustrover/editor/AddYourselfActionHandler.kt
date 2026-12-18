package com.semanticunderstanding.rustrover.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.semanticunderstanding.rustrover.blocks.CommentTemplate
import com.semanticunderstanding.rustrover.blocks.SemanticBlock

/**
 * Handles the "Add yourself" action on unannotated semantic blocks by inserting the
 * appropriate comment template and placing the caret for immediate editing.
 */
object AddYourselfActionHandler {

    /**
     * Expands [region] if collapsed, inserts the comment template for [block] above
     * [SemanticBlock.annotationTargetLine], and moves the caret to the end of the inserted prefix.
     */
    fun insertCommentAndFocus(editor: Editor, block: SemanticBlock, region: CustomFoldRegion? = null) {
        val project = editor.project ?: return
        val document = editor.document
        if (block.annotationTargetLine !in 0 until document.lineCount) return

        if (region != null && !region.isExpanded) {
            editor.foldingModel.runBatchFoldingOperation {
                region.isExpanded = true
            }
        }

        val targetOffset = document.getLineStartOffset(block.annotationTargetLine)
        val lineEnd = document.getLineEndOffset(block.annotationTargetLine)
        val lineText = document.charsSequence.subSequence(targetOffset, lineEnd).toString()
        val insertion = buildCommentInsertion(lineText, block.commentTemplate)
        val caretOffset = targetOffset + insertion.length - 1 // just before '\n'

        WriteCommandAction.runWriteCommandAction(project, "Add Semantic Description", null, {
            document.insertString(targetOffset, insertion)
            editor.caretModel.moveToOffset(caretOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
        })
    }

    /**
     * Builds the indented comment line (including trailing newline) to insert before [lineText].
     */
    fun buildCommentInsertion(lineText: String, template: CommentTemplate): String {
        val indent = lineText.takeWhile { it == ' ' || it == '\t' }
        return "$indent${template.prefix}\n"
    }
}
