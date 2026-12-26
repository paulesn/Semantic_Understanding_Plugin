package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.RangeMarker
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory

/**
 * Lines of code that are found again after the user has edited the file. A model may take a minute to answer, and
 * nobody wants to wait for it with their hands off the keyboard.
 */
internal class TrackedCode(document: Document, startLine: Int, endLine: Int) {

    private val range: RangeMarker =
        document.createRangeMarker(document.getLineStartOffset(startLine), document.getLineEndOffset(endLine))

    /** The lines as they were at the beginning. */
    val original: List<String> = SemanticBlockFactory.readLines(document).slice(startLine..endLine)

    /** Trimmed lines, because moving code often changes its indentation. */
    private val code = original.map { it.trim() }

    /** Whether the code in [range] of [lines] only differs from the [original] in its formatting and comments. */
    fun isUnchangedIn(lines: List<String>, range: IntRange, syntax: CommentSyntax): Boolean =
        BlockContentHasher.computeBodyHash(lines, range, syntax) == BlockContentHasher.computeBodyHash(original, original.indices, syntax)

    /** Returns where the code is in the current [lines] of the document, or `null` if it was deleted or rewritten. */
    fun locate(lines: List<String>): IntRange? = range.liveLines()?.takeIf { isIn(lines, it) } ?: findCopy(lines)

    /** Returns whether at least half of the code is still in [range] of [lines]. */
    fun isIn(lines: List<String>, range: IntRange): Boolean {
        val distinctive = distinctiveLines()
        val current = trimmedLines(lines, range).toSet()
        val kept = distinctive.count { it in current }
        return kept > 0 && kept * 2 >= distinctive.size
    }

    /** Stops tracking. */
    fun dispose() = range.dispose()

    /** Finds code that was moved, e.g. by cutting and pasting it, unless there are several copies of it now. */
    private fun findCopy(lines: List<String>): IntRange? {
        val trimmed = lines.map { it.trim() }
        val start = (0..trimmed.size - code.size)
            .filter { start -> code.indices.all { trimmed[start + it] == code[it] } }
            .singleOrNull() ?: return null
        return start until start + code.size
    }

    /** The lines that say more than a closing bracket, or all with any text if there are none. */
    private fun distinctiveLines(): List<String> =
        code.filter { line -> line.any { it.isLetterOrDigit() } }.ifEmpty { code.filter { it.isNotEmpty() } }

    private fun trimmedLines(lines: List<String>, range: IntRange): List<String> = lines.slice(range).map { it.trim() }
}

/** The lines this marker covers now, or `null` if its text was deleted. */
internal fun RangeMarker.liveLines(): IntRange? =
    if (!isValid || startOffset == endOffset) null else document.getLineNumber(startOffset)..document.getLineNumber(endOffset)

/** Tracks the text of [line]. */
internal fun Document.markLine(line: Int): RangeMarker = createRangeMarker(getLineStartOffset(line), getLineEndOffset(line))
