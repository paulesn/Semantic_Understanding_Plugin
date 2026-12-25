package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.DescriptionCommentFormatter
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.ui.PluginNotifications

/**
 * Handles the "Add yourself" / "Edit" action on semantic blocks by expanding the card, inserting the appropriate
 * comment template when there is no description yet, and placing the caret for immediate editing.
 */
object AddYourselfActionHandler {

    /**
     * Expands [region] (removing the non-expandable [CustomFoldRegion]).
     *
     * If [block] already has a description, moves the caret to the end of its summary; otherwise inserts an empty
     * comment above the block, or inside its body for languages documenting blocks with docstrings. Blocks merely
     * inheriting a description from another file get their own local one. If no comment is possible there, as inside of
     * a string, the user is told so and the card stays as it is.
     */
    fun insertCommentAndFocus(editor: Editor, block: SemanticBlock, region: CustomFoldRegion? = null) {
        val project = editor.project ?: return
        val document = editor.document
        if (document.lineCount == 0) return

        val liveStartLine = if (region != null && region.isValid) {
            document.getLineNumber(region.startOffset)
        } else {
            block.startLine
        }
        val lines = SemanticBlockFactory.readLines(document)
        if (liveStartLine !in lines.indices) return

        if (block.hasExplicitDescription) {
            if (region != null) SemanticFoldingController.expandRegion(editor, region)
            val caret = DescriptionPlacement.summaryCaret(block, liveStartLine, lines)
            editor.caretModel.moveToOffset(document.getLineStartOffset(caret.line) + caret.column)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
            editor.contentComponent.requestFocusInWindow()
            return
        }

        val preferred = DescriptionPlacement.insertionPoint(block, liveStartLine, lines)
        val target = when (val place = FileTrial.findDescriptionPlace(editor, block, liveStartLine, preferred)) {
            is DescriptionPlacement.InsertionPoint -> place
            is CommentObstacle -> return PluginNotifications.warn(project, place.ofDescription)
        }
        if (region != null) SemanticFoldingController.expandRegion(editor, region)

        if (!ReadonlyStatusHandler.ensureDocumentWritable(project, document)) return
        val syntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
        val separator = DescriptionPlacement.separatorBefore(target.line, block.commentTemplate, lines, syntax)
        val comment = DescriptionCommentFormatter.emptyComment(target.indent, block.commentTemplate, syntax)
        val targetOffset = document.getLineStartOffset(target.line)

        WriteCommandAction.runWriteCommandAction(project, "Add Semantic Description", null, {
            document.insertString(targetOffset, separator + comment.text + block.insertionSuffix)
            editor.caretModel.moveToOffset(targetOffset + separator.length + comment.caretOffset)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
        })
        editor.contentComponent.requestFocusInWindow()
    }
}
