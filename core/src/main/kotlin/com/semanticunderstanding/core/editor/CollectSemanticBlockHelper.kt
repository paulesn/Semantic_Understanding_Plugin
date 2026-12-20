package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Document
import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * Pure formatting and line-range helpers for wrapping selected code in virtual
 * semantic blocks (`@step` / `@end`).
 */
object CollectSemanticBlockHelper {

    private const val MAX_AI_LINES = 4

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
        val cleaned = rawResponse
            .replace("\r\n", "\n")
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("```") }
            .map { line -> stripCommentPrefixes(line, syntax.stripPrefixes) }
            .filter { it.isNotEmpty() }
            .take(MAX_AI_LINES)

        if (cleaned.isEmpty()) return ""
        val suffixPart = if (syntax.lineSuffix.isNotEmpty()) " ${syntax.lineSuffix}" else ""
        return buildString {
            append("$indent${syntax.linePrefix} @step: ${cleaned.first()}$suffixPart\n")
            for (detail in cleaned.drop(1)) {
                append("$indent${syntax.linePrefix} $detail$suffixPart\n")
            }
        }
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
     * within `[startLine]..[endLine]`.
     */
    fun computeMinIndent(lines: List<String>, startLine: Int, endLine: Int): String {
        if (lines.isEmpty()) return ""
        val from = startLine.coerceIn(0, lines.lastIndex)
        val to = endLine.coerceIn(from, lines.lastIndex)
        val indents = (from..to)
            .map { lines[it] }
            .filter { it.isNotBlank() }
            .map { line -> line.takeWhile { it == ' ' || it == '\t' } }
        return indents.minByOrNull { it.length } ?: lines[from].takeWhile { it == ' ' || it == '\t' }
    }

    private fun stripCommentPrefixes(line: String, extraPrefixes: List<String>): String {
        var current = line
        for (prefix in extraPrefixes) {
            if (current.startsWith(prefix)) {
                current = current.removePrefix(prefix).trimStart()
            }
        }
        return current
            .removePrefix("@step:")
            .removePrefix("- ")
            .removePrefix("* ")
            .trim()
    }
}
