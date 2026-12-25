package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.intellij.psi.PsiDocumentManager
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.editor.DescriptionPlacement.InsertionPoint
import com.semanticunderstanding.core.editor.DescriptionPlacement.aboveDirectives
import com.semanticunderstanding.core.editor.DescriptionPlacement.commentObstacle
import com.semanticunderstanding.core.editor.DescriptionPlacement.indentationOf
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.DescriptionCommentFormatter
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.llm.LlmPromptBuilder

/**
 * Formatting and line-range helpers for wrapping selected code in virtual
 * semantic blocks (`@step` / `@end`).
 */
object CollectSemanticBlockHelper {

    /**
     * Opening wrapper text together with the caret offset relative to the start of the text.
     */
    data class ManualOpening(
        val text: String,
        val caretOffsetInText: Int,
    )

    /**
     * Builds the opening `@step:` comment line (with trailing newline) and the caret offset
     * placed right after `@step: `.
     */
    fun buildManualOpening(indent: String, syntax: CommentSyntax): ManualOpening {
        val beforeCaret = "$indent${syntax.linePrefix} @step: "
        val suffixPart = if (syntax.lineSuffix.isNotEmpty()) " ${syntax.lineSuffix}" else ""
        return ManualOpening(
            text = "$beforeCaret$suffixPart\n",
            caretOffsetInText = beforeCaret.length,
        )
    }

    /**
     * Builds the closing `@end` comment line (with leading newline) matching [indent] and [syntax].
     */
    fun buildClosingLine(indent: String, syntax: CommentSyntax): String {
        val suffixPart = if (syntax.lineSuffix.isNotEmpty()) " ${syntax.lineSuffix}" else ""
        return "\n$indent${syntax.linePrefix} @end$suffixPart"
    }

    /**
     * Formats a raw LLM response into an `@step: <summary>` line followed by optional
     * detail comment lines, ending with `\n`. Returns an empty string if no usable text remains.
     */
    fun buildAiOpeningBlock(
        rawResponse: String,
        indent: String,
        syntax: CommentSyntax,
    ): String {
        val cleaned = LlmPromptBuilder.cleanResponse(rawResponse, syntax)
        if (cleaned.isEmpty()) return ""
        val stepLines = listOf("@step: ${cleaned.first()}") + cleaned.drop(1)
        return DescriptionCommentFormatter.format(stepLines, indent, CommentTemplate.LINE_COMMENT, syntax)
    }

    /**
     * Wraps lines [startLine]..[endLine] in [opening] and [closing] as one undoable command, placing the caret at
     * [caretOffsetInOpening] so the summary can be edited right away. Without it, caret and selection stay as they are.
     */
    fun wrapLines(
        project: Project,
        editor: Editor,
        startLine: Int,
        endLine: Int,
        opening: String,
        closing: String,
        caretOffsetInOpening: Int?,
        commandName: String,
    ) {
        val document = editor.document
        if (!ReadonlyStatusHandler.ensureDocumentWritable(project, document)) return
        val startOffset = document.getLineStartOffset(startLine)
        val endOffset = document.getLineEndOffset(endLine)
        WriteCommandAction.runWriteCommandAction(project, commandName, null, {
            // Insert the closing marker first so startOffset stays valid
            document.insertString(endOffset, closing)
            document.insertString(startOffset, opening)
            if (caretOffsetInOpening != null) {
                editor.selectionModel.removeSelection()
                editor.caretModel.moveToOffset(startOffset + caretOffsetInOpening)
                editor.scrollingModel.scrollToCaret(ScrollType.CENTER_UP)
            }
        })
        if (caretOffsetInOpening != null) editor.contentComponent.requestFocusInWindow()
    }

    /**
     * Returns the selected whole lines of [editor], or `null` without a selection. They include the directives directly
     * above, as these would apply to the marker otherwise.
     */
    fun selectedLines(editor: Editor): Pair<Int, Int>? {
        val selection = editor.selectionModel
        if (!selection.hasSelection()) return null
        val (startLine, endLine) =
            computeSelectionLineRange(selection.selectionStart, selection.selectionEnd, editor.document) ?: return null
        val isMarkup = commentSyntaxAtLine(editor, startLine) == CommentSyntax.JSX_STYLE
        val template = if (isMarkup) CommentTemplate.JSX_COMMENT else CommentTemplate.LINE_COMMENT
        val lines = SemanticBlockFactory.readLines(editor.document)
        val start = InsertionPoint(startLine, indentationOf(lines[startLine]))
        return aboveDirectives(start, template, lines, fileSyntax(editor)).line to endLine
    }

    /**
     * Returns why lines [startLine]..[endLine] of [lines] cannot be surrounded by markers, or `null` if they can. Inside
     * of a string or another comment, markers would not be comments, and they would interrupt a line continued by a
     * backslash, as in multi-line macros.
     */
    fun obstacleToMarkers(lines: List<String>, startLine: Int, endLine: Int, syntax: CommentSyntax): String? {
        val scanned = CommentScanner.scan(lines, syntax)
        val obstacle = commentObstacle(startLine, scanned) ?: commentObstacle(endLine + 1, scanned)
        return obstacle?.ofMarkers
    }

    /** Returns why the selected lines [startLine]..[endLine] of [editor] cannot be collected, or `null` if they can. */
    fun obstacleToMarkers(editor: Editor, startLine: Int, endLine: Int): String? =
        obstacleToMarkers(SemanticBlockFactory.readLines(editor.document), startLine, endLine, fileSyntax(editor))

    private fun fileSyntax(editor: Editor): CommentSyntax =
        SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE

    /**
     * Resolves the comment syntax for markers inserted above [line]: `//` in TypeScript code, but
     * `{/* ... */}` between JSX tags of the same file.
     */
    fun commentSyntaxAtLine(editor: Editor, line: Int): CommentSyntax {
        val document = editor.document
        val lineStart = document.getLineStartOffset(line)
        val lineText = document.charsSequence.subSequence(lineStart, document.getLineEndOffset(line))
        val firstCodeColumn = lineText.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
        return commentSyntaxAt(editor, lineStart + firstCodeColumn)
    }

    /**
     * Resolves the comment syntax to use at [offset], see [commentSyntaxAtLine].
     */
    fun commentSyntaxAt(editor: Editor, offset: Int): CommentSyntax = commentSyntaxResolver(editor)(offset)

    /**
     * Returns a function resolving the comment syntax at offsets of [editor]'s current text, for asking about many of
     * them. The document is only committed and parsed when the function is called.
     */
    fun commentSyntaxResolver(editor: Editor): (Int) -> CommentSyntax {
        val support = SemanticLanguageRegistry.forEditor(editor) ?: return { CommentSyntax.C_STYLE }
        val document = editor.document
        val psiFile by lazy(LazyThreadSafetyMode.NONE) {
            editor.project?.takeUnless { it.isDisposed }?.let { project ->
                val psiDocumentManager = PsiDocumentManager.getInstance(project)
                if (psiDocumentManager.isUncommited(document)) psiDocumentManager.commitDocument(document)
                psiDocumentManager.getPsiFile(document)
            }
        }
        return { offset -> support.commentSyntaxAt(psiFile, offset) }
    }

    /**
     * Computes the inclusive 0-based `(startLine, endLine)` for a selection `[selectionStart, selectionEnd)`.
     * If [selectionEnd] lands at column 0 of a following line, that trailing line is excluded.
     */
    fun computeSelectionLineRange(
        selectionStart: Int,
        selectionEnd: Int,
        document: Document,
    ): Pair<Int, Int>? {
        if (document.lineCount == 0 || selectionEnd <= selectionStart) return null
        val startLine = document.getLineNumber(selectionStart)
        val adjustedEnd = if (selectionEnd > selectionStart &&
            document.getLineStartOffset(document.getLineNumber(selectionEnd)) == selectionEnd
        ) {
            selectionEnd - 1
        } else {
            selectionEnd
        }
        val endLine = document.getLineNumber(adjustedEnd.coerceAtLeast(selectionStart))
        return startLine to endLine
    }

    /**
     * Computes the minimum leading whitespace indentation across non-blank lines in [lines]
     * within `[startLine]..[endLine]`, ignoring the contents of multi-line strings as delimited by [syntax].
     */
    fun computeMinIndent(
        lines: List<String>,
        startLine: Int,
        endLine: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String {
        if (lines.isEmpty()) return ""
        val from = startLine.coerceIn(0, lines.lastIndex)
        val to = endLine.coerceIn(from, lines.lastIndex)
        val scanned = CommentScanner.scan(lines.subList(from, to + 1), syntax)
        val indents = (from..to)
            .filter { scanned[it - from].start != LineContext.STRING }
            .map { lines[it] }
            .filter { it.isNotBlank() }
            .map { line -> line.takeWhile { it == ' ' || it == '\t' } }
        return indents.minByOrNull { it.length } ?: lines[from].takeWhile { it == ' ' || it == '\t' }
    }
}
