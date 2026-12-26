package com.semanticunderstanding.core.changes

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.LineContext

/**
 * One version of a file, prepared for being compared with another one.
 *
 * @property keys What each line is compared by, `null` for those that do not count because they are blank.
 * @property blocks All blocks, ordered by start line, then larger blocks first.
 */
class TextVersion private constructor(val keys: List<String?>, val blocks: List<SemanticBlock>) {

    /** The keys of the lines that count. */
    internal val lines: List<String> = keys.filterNotNull()

    /** The number of each of the [lines] in the text. */
    internal val lineNumbers: List<Int> = keys.indices.filter { keys[it] != null }

    /** Whether both versions have the same lines in the same order. */
    fun hasSameLinesAs(other: TextVersion): Boolean = lines == other.lines

    /** All lines of [block] that count, with its comments and annotations. */
    internal fun codeOf(block: SemanticBlock): String =
        keys.subList(block.startLine, block.endLine + 1).filterNotNull().joinToString("\n")

    companion object {
        /**
         * Prepares the [lines] of a file with its [blocks].
         *
         * Blank lines and white space around the code do not count, so that code merely wrapped in an `if` is not taken for
         * changed. They do inside of strings, and indentation does where it delimits scopes.
         */
        fun of(lines: List<String>, blocks: List<SemanticBlock>, syntax: CommentSyntax): TextVersion {
            val isIndentationBased = syntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE
            val keys = CommentScanner.scan(lines, syntax).mapIndexed { index, scanned ->
                val line = lines[index]
                val startsInString = scanned.start == LineContext.STRING
                val endsInString = scanned.end == LineContext.STRING
                if (line.isBlank() && !startsInString && !endsInString) return@mapIndexed null
                val indented = if (isIndentationBased || startsInString) line else line.trimStart()
                if (endsInString) indented else indented.trimEnd()
            }
            return TextVersion(keys, blocks)
        }
    }
}
