package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.DocMarkup
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.ScannedLine
import com.semanticunderstanding.core.lang.ToolDirectives

/** Where a description can be inserted: a [DescriptionPlacement.InsertionPoint] or, if nowhere, a [CommentObstacle]. */
sealed interface DescriptionPlace

/**
 * Reasons why a comment cannot be inserted on a line of its own.
 *
 * @property ofDescription Explanation shown to the user if a block cannot be described.
 * @property ofMarkers Explanation shown to the user if selected lines cannot be surrounded by markers.
 */
enum class CommentObstacle(val ofDescription: String, val ofMarkers: String = "") : DescriptionPlace {
    /** The comment would describe other code; does not concern markers. */
    SHARED_LINE("No description can be added here because the block shares its first line with other code."),

    /** The comment would become part of a string or of another comment. */
    LITERAL(
        "No description can be added here because the block begins inside of a string or comment.",
        "The selection begins or ends inside of a string or comment.",
    ),

    /** The comment would interrupt a continued line, as in multi-line macros. */
    BACKSLASH(
        "No description can be added here because a backslash joins the block with the line above it.",
        "The selection begins or ends between lines that are joined by a backslash.",
    ),
}

/**
 * Pure helper locating a block's description in the current document text: either where a new one has to be
 * inserted or where the existing one can be edited.
 *
 * Blocks remember the lines they were extracted from. When code above them changes, all of these are off by the
 * distance between [SemanticBlock.startLine] and the line the block's card starts on now.
 */
object DescriptionPlacement {

    /** A new description goes before [line], indented by [indent]. */
    data class InsertionPoint(
        val line: Int,
        val indent: String,
    ) : DescriptionPlace

    /** A 0-based caret position. */
    data class CaretPosition(
        val line: Int,
        val column: Int,
    )

    /**
     * Returns where a new description of [block] is inserted, given that the block now starts on [liveStartLine]
     * of [lines]: above the block unless it is documented from the inside ([SemanticBlock.insertionLine]).
     */
    fun insertionPoint(block: SemanticBlock, liveStartLine: Int, lines: List<String>): InsertionPoint {
        val shift = liveStartLine - block.startLine
        val line = ((block.insertionLine ?: block.annotationTargetLine) + shift).coerceIn(lines.indices)
        return InsertionPoint(line, block.insertionIndent ?: indentationOf(lines[line]))
    }

    /**
     * Returns [preferred] or, if no comment is possible there, the nearest place above it where one is, which is in
     * front of the string, comment, or statement [preferred] is in the middle of. The latter only counts if
     * [isDescription], asked whether a comment there is still read as the description of the block, confirms it.
     *
     * @param syntax Comment delimiters and strings of the language.
     */
    fun nearestPossible(
        preferred: InsertionPoint,
        lines: List<String>,
        syntax: CommentSyntax,
        isDescription: (InsertionPoint) -> Boolean,
    ): DescriptionPlace {
        val scanned = CommentScanner.scan(lines, syntax)
        val obstacle = commentObstacle(preferred.line, scanned) ?: return preferred
        val line = (preferred.line - 1 downTo 0).first { commentObstacle(it, scanned) == null }
        return InsertionPoint(line, indentationOf(lines[line])).takeIf(isDescription) ?: obstacle
    }

    /**
     * Returns [point], where a description written with [template] is to be inserted, or the place above the
     * [directives][ToolDirectives.isForCodeBelow] directly above it, as they would apply to the description otherwise.
     *
     * @param syntax Comment delimiters and strings of the language.
     */
    fun aboveDirectives(
        point: InsertionPoint,
        template: CommentTemplate,
        lines: List<String>,
        syntax: CommentSyntax,
    ): InsertionPoint {
        val scanned = CommentScanner.scan(lines, syntax)
        fun isDirective(line: Int): Boolean {
            val text = lines[line]
            return ToolDirectives.isForCodeBelow(text) && scanned[line].start == LineContext.CODE &&
                text.trimStart().startsWith("{") == (template == CommentTemplate.JSX_COMMENT) &&
                // In Python, comments with another indentation do not belong to the code below them
                (template != CommentTemplate.HASH_COMMENT || indentationOf(text) == point.indent)
        }
        return point.copy(line = (point.line downTo 1).firstOrNull { !isDirective(it - 1) } ?: 0)
    }

    /**
     * Returns why a comment line cannot be inserted before [line] of the [scanned] file, whose number of lines stands for
     * its end, or `null` if it can.
     */
    fun commentObstacle(line: Int, scanned: List<ScannedLine>): CommentObstacle? {
        val above = scanned.getOrNull(line - 1) ?: return null
        return when {
            above.end != LineContext.CODE -> CommentObstacle.LITERAL
            above.code.trimEnd().endsWith('\\') -> CommentObstacle.BACKSLASH
            else -> null
        }
    }

    /**
     * Returns the text separating a description written with [template] before [line] of [lines] from the comments
     * directly above it: a line break if they already say something about other code, such as a `@step` description or a
     * "fall through" remark, because consecutive comment lines are read as one.
     *
     * @param syntax Comment delimiters of the language, including its alternates.
     */
    fun separatorBefore(line: Int, template: CommentTemplate, lines: List<String>, syntax: CommentSyntax): String {
        if (template !in LINE_TEMPLATES) return ""
        for (above in line - 1 downTo 0) {
            val comment = syntax.extractCommentBody(lines[above].trim())?.trim() ?: return ""
            if (ToolDirectives.matches(comment) || comment.none { it.isLetterOrDigit() }) continue
            val closesOther = SemanticBlockParser.isMarker(comment) && !SemanticBlockParser.opensDescription(comment)
            return if (closesOther) "" else "\n"
        }
        return ""
    }

    /**
     * Returns the end of the existing summary of [block] (before any closing comment delimiter or docstring
     * quotes), given that the block now starts on [liveStartLine] of [lines].
     */
    fun summaryCaret(block: SemanticBlock, liveStartLine: Int, lines: List<String>): CaretPosition {
        val shift = liveStartLine - block.startLine
        val docLines = block.docLineRange ?: block.startLine..block.endLine
        val searched = (docLines.first + shift..docLines.last + shift).filter { it in lines.indices }

        val summaryLine = searched.firstOrNull { block.summary.isNotEmpty() && block.summary in lines[it] }
        if (summaryLine != null) {
            return CaretPosition(summaryLine, lines[summaryLine].indexOf(block.summary) + block.summary.length)
        }
        val markedUpLine =
            searched.firstOrNull { block.summary.isNotEmpty() && block.summary in DocMarkup.toPlainText(lines[it]) }
        if (markedUpLine != null) return CaretPosition(markedUpLine, endOfText(lines[markedUpLine]))

        // The summary was changed or is a placeholder for an empty one
        val firstLine = searched.firstOrNull() ?: liveStartLine.coerceIn(lines.indices)
        return CaretPosition(firstLine, endOfText(lines[firstLine]))
    }

    /** Column behind the last character of [line] that is not part of a closing delimiter. */
    private fun endOfText(line: String): Int {
        val text = line.trimEnd()
        val closing = COMMENT_CLOSERS.firstOrNull { text.endsWith(it) && text.trim() != it }.orEmpty()
        return text.removeSuffix(closing).trimEnd().length
    }

    /** Leading spaces and tabs of [line]. */
    fun indentationOf(line: String): String = line.takeWhile { it == ' ' || it == '\t' }

    private val COMMENT_CLOSERS = listOf("*/}", "*/", "\"\"\"", "'''")

    /** Doc comments and docstrings are told apart from a `@step` description by their delimiters. */
    private val LINE_TEMPLATES =
        setOf(CommentTemplate.LINE_COMMENT, CommentTemplate.HASH_COMMENT, CommentTemplate.JSX_COMMENT)
}
