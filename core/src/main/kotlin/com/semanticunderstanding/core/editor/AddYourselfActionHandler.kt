package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock

/**
 * Handles the "Add yourself" action on unannotated semantic blocks by expanding the card,
 * inserting the appropriate comment template, and placing the caret for immediate editing.
 */
object AddYourselfActionHandler {

    /**
     * Expands [region] (removing the non-expandable [CustomFoldRegion]).
     *
     * If [block] already has a description, moves the caret to the end of its existing comment line
     * for immediate editing; otherwise inserts a new indented comment template above the block.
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

        if (block.hasExplicitDescription) {
            val lineEndOffset = document.getLineEndOffset(targetLine)
            editor.caretModel.moveToOffset(lineEndOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
            editor.contentComponent.requestFocusInWindow()
            return
        }

        val targetOffset = document.getLineStartOffset(targetLine)
        val lineEnd = document.getLineEndOffset(targetLine)
        val lineText = document.charsSequence.subSequence(targetOffset, lineEnd).toString()
        val insertion = buildCommentInsertion(lineText, block.commentTemplate)
        val caretOffset = targetOffset + computeCaretOffsetInInsertion(lineText, block.commentTemplate, insertion)

        WriteCommandAction.runWriteCommandAction(project, "Add Semantic Description", null, {
            document.insertString(targetOffset, insertion)
            editor.caretModel.moveToOffset(caretOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
        })
        editor.contentComponent.requestFocusInWindow()
    }

    /**
     * Builds the indented comment line or block (including trailing newline) to insert before [lineText].
     */
    fun buildCommentInsertion(lineText: String, template: CommentTemplate): String {
        val indent = lineText.takeWhile { it == ' ' || it == '\t' }
        if (template == CommentTemplate.BLOCK_DOC_LINE) {
            return "$indent/**\n$indent${template.prefix}\n$indent */\n"
        }
        return "$indent${template.prefix}\n"
    }

    /**
     * Computes the relative caret offset within the string returned by [buildCommentInsertion].
     */
    fun computeCaretOffsetInInsertion(
        lineText: String,
        template: CommentTemplate,
        insertion: String,
    ): Int {
        if (template == CommentTemplate.BLOCK_DOC_LINE) {
            val indent = lineText.takeWhile { it == ' ' || it == '\t' }
            return indent.length + "/**\n".length + indent.length + template.prefix.length
        }
        return (insertion.length - 1).coerceAtLeast(0)
    }
}
