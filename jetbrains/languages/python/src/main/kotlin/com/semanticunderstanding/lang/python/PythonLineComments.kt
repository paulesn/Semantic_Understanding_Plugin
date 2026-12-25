package com.semanticunderstanding.lang.python

import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * The comment-only lines of one file. Assigns them to the statements they describe or trail, relying on
 * indentation alone.
 *
 * Lines have to be registered with [add] because a line starting with `#` may as well be part of a string.
 */
internal class PythonLineComments(private val lines: List<String>) {

    private val columns = HashMap<Int, Int>()

    /** Registers the comment starting at [column] of [line]. Comments following code are ignored. */
    fun add(line: Int, column: Int) {
        if (lines[line].substring(0, column).isBlank()) columns[line] = column
    }

    /**
     * Returns the comment describing the statement on [statementLine]: the contiguous comment lines directly above
     * it with the same indentation (a deeper comment belongs to the suite above).
     *
     * Tool directives, separators, and the shebang and encoding lines are skipped. The search ends at a block
     * marker, and comments directly below a `@step` marker already describe that step.
     */
    fun describing(statementLine: Int): ExtractedComments {
        val column = indentationOf(lines[statementLine]).length
        val prose = ArrayDeque<String>()
        var firstProseLine: Int? = null
        var line = statementLine - 1
        while (columns[line] == column) {
            val comment = lines[line].trim()
            val body = comment.removePrefix("#").trim()
            if (SemanticBlockParser.isMarker(body)) {
                if (SemanticBlockParser.opensDescription(body)) return NONE
                break
            }
            if (body.any(Char::isLetterOrDigit) && !ToolDirectives.matches(body) && !isFileHeader(comment, line)) {
                prose.addFirst(comment.trimStart('#').removePrefix(":").trim())
                firstProseLine = line
            }
            line--
        }
        return ExtractedComments(prose, firstProseLine)
    }

    /**
     * Returns the last line of a suite whose code ends on [codeEndLine], including the comments that follow it
     * and are indented deeper than the [headerIndentation] of the statement owning the suite.
     */
    fun endOfSuite(codeEndLine: Int, headerIndentation: Int): Int {
        var end = codeEndLine
        for (line in codeEndLine + 1..lines.lastIndex) {
            if (lines[line].isBlank()) continue
            val column = columns[line]
            if (column == null || column <= headerIndentation) break
            end = line
        }
        return end
    }

    /** The shebang and PEP 263 encoding declaration. */
    private fun isFileHeader(comment: String, line: Int): Boolean =
        (line == 0 && comment.startsWith("#!")) || (line <= 1 && encodingRegex.containsMatchIn(comment))

    companion object {

        val NONE = ExtractedComments(emptyList(), null)

        private val encodingRegex = Regex("""coding[:=][ \t]*[-_.a-zA-Z0-9]+""")

        /** Leading spaces and tabs of [line]. */
        fun indentationOf(line: String): String = line.takeWhile { it == ' ' || it == '\t' }
    }
}
