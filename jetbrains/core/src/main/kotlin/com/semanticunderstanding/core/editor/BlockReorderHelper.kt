package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.editor.DescriptionPlacement.indentationOf
import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.ScannedLine

/** Puts [newLines] in place of the 0-based [lines] of a text. An empty range is the place before its first line. */
data class LineChange(val lines: IntRange, val newLines: List<String>)

/**
 * A block move expressed as one replacement of whole lines.
 *
 * @property replaced 0-based lines whose text is replaced.
 * @property text New text of these lines without a final line break.
 * @property moved Lines of the moved block afterwards.
 * @property passed Original lines the block is moved past.
 * @property origins Original line numbers of the lines in [text]; `null` for additional blank lines. Blank lines of the
 *   original text can be missing.
 */
data class BlockMovePlan(
    val replaced: IntRange,
    val text: String,
    val moved: IntRange,
    private val passed: IntRange,
    private val origins: List<Int?>,
) : MoveOutcome {

    /** Returns the lines of the whole file after the move, given its original [lines]. */
    fun applyTo(lines: List<String>): List<String> =
        lines.subList(0, replaced.first) + text.split('\n') + lines.subList(replaced.last + 1, lines.size)

    /**
     * Returns what has to be changed in the whole file, given its original [lines], from the bottom to the top. The code the
     * block is moved past is left alone, so that carets, breakpoints, and the like stay where they are.
     */
    fun changesOf(lines: List<String>): List<LineChange> {
        val changes = mutableListOf<LineChange>()
        val inserted = mutableListOf<String>()
        var next = replaced.first
        fun changeUntil(line: Int) {
            if (next < line || inserted.isNotEmpty()) changes += LineChange(next until line, inserted.toList())
            inserted.clear()
            next = line + 1
        }
        for ((newLine, origin) in text.split('\n').zip(origins)) {
            if (origin == null || origin !in passed) {
                inserted += newLine
                continue
            }
            changeUntil(origin)
            // Its separator may have been exchanged
            if (newLine != lines[origin]) changes += LineChange(origin..origin, listOf(newLine))
        }
        changeUntil(replaced.last + 1)
        return changes.asReversed()
    }

    /** Returns where the original [line] is after the move. */
    fun lineAfterMove(line: Int): Int = when {
        line < replaced.first -> line
        line > replaced.last -> line + origins.size - replaced.count()
        else -> replaced.first + origins.indexOf(line)
    }

    /**
     * Returns this move with an additional blank line in front of the line that is [line] afterwards: one of the
     * replaced lines or the one below them.
     */
    internal fun withBlankLineBefore(line: Int): BlockMovePlan {
        val index = line - replaced.first
        val shift = if (line <= moved.first) 1 else 0
        return copy(
            text = text.split('\n').toMutableList().apply { add(index, "") }.joinToString("\n"),
            moved = moved.first + shift..moved.last + shift,
            origins = origins.toMutableList().apply { add(index, null) },
        )
    }
}

/**
 * Visual vertical bounds and document line span of a collapsed semantic card,
 * used to snap drag-and-drop targets cleanly above or below other collapsed cards.
 */
data class CollapsedCardSpan(
    val startLine: Int,
    val endLine: Int,
    val topY: Int,
    val bottomY: Int,
)

/**
 * Where a dragged block is dropped.
 *
 * @property insertLine 0-based line the block is inserted before.
 * @property scopeLine Start line of the collapsed card it is dropped next to and thus becomes a sibling of, or
 *   `null` when dropped between lines of visible code.
 * @property keepsIndentation Set by callers that move a block within its scope and know that a statement ends above
 *   [insertLine]: the indentation stays the same whatever the code around the gap looks like.
 */
data class DropTarget(
    val insertLine: Int,
    val scopeLine: Int?,
    val keepsIndentation: Boolean = false,
)

/**
 * Pure, fixture-free planner for drag-and-drop reordering of semantic blocks.
 *
 * Computes a single minimal spanning replacement slice (for atomic single-step undo),
 * normalizes separating blank lines, adjusts leading indentation to match the drop scope,
 * and snaps drop targets around other collapsed cards.
 */
object BlockReorderHelper {

    private const val DEFAULT_INDENT_STEP = "    "

    /** Ends of a line of code that begins no scope. */
    private val STATEMENT_ENDS = setOf(";", ",", ")", "]", "}")

    /** Label of a branch, which does not end the scope of other branches. */
    private val caseLabelRegex = Regex("""^(?:case|default)\b""")

    /** Lines ending a scope, or a section of it such as a `case` label or a C++ access specifier. */
    private val closingLineRegex = Regex(
        """^(?:[})\]]|</|/>|end\s*(?:[;,)\]}]|$)|(?:case\b.*|default|public|protected|private)\s*:\s*\{?$).*""",
    )

    /** Preprocessor directives are conventionally not indented along with the code around them. */
    private val preprocessorRegex =
        Regex("""^#\s*(?:if|ifdef|ifndef|elif|else|endif|define|undef|include|pragma|error)\b.*""")

    private val openingDirectiveRegex = Regex("""^#\s*(?:if|ifdef|ifndef|elif|else)\b""")
    private val closingDirectiveRegex = Regex("""^#\s*(?:elif|else|endif)\b""")

    /** Python clauses continuing the statement above them: nothing can be inserted in between. */
    private val continuationClauseRegex = Regex("""^(?:elif\b|else\s*:|except\b|finally\s*:).*""")

    /** Label of a branch in a Python `match`. */
    private val caseRegex = Regex("""^case\b.*:""")

    private val docstringStartRegex = Regex("""^[rRuU]?(?:\"{3}|'{3}).*""")

    /**
     * Plans moving the lines [source] to [target], adjusting their indentation to the scope there. The blank lines
     * separating the block from what is next to it go along, and those at the beginning or end of a scope stay there.
     *
     * This does not check whether the block can be separated from the code around it, see [BlockMovement.planDrop].
     *
     * @param syntax Tells apart code from string contents, and indentation-based languages from others.
     * @return `null` if the move is a no-op, out of bounds, or would tear a literal or statement apart.
     */
    fun planMove(lines: List<String>, source: IntRange, target: DropTarget, syntax: CommentSyntax): BlockMovePlan? {
        if (source.isEmpty() || source.first !in lines.indices || source.last !in lines.indices) return null
        val insertLine = target.insertLine.coerceIn(0, lines.size)
        // Dropping inside or immediately adjacent to the block's own range is a no-op
        if (insertLine in source.first..source.last + 1) return null

        val gap = DropGap(lines, insertLine, source, syntax)
        if (gap.splitsLiteral || (target.scopeLine != null && gap.splitsStatement)) return null
        val block = lines.slice(source)
        val oldIndent = indentationOfCode(block, gap.scanned.slice(source))
        val newIndent = when {
            target.keepsIndentation -> null
            target.scopeLine != null -> indentationOf(lines[target.scopeLine])
            else -> gap.inferIndentation()
        } ?: oldIndent
        val movedTexts = reindentBlock(block, newIndent, gap.scanned.slice(source))

        val isDownwards = insertLine > source.last
        val above = gap.neighbourAbove(source.first, oldIndent)
        val below = gap.neighbourBelow(source.last + 1, oldIndent)
        val (near, far) = if (isDownwards) below to above else above to below
        val separating = if (near.isEdge && !far.isEdge) far else near
        val isAlone = near.isEdge && far.isEdge

        val next = gap.neighbourBelow(insertLine, newIndent)
        // The line break at the end of the file stays there
        val line = if (next.line == null) insertLine - gap.neighbourAbove(insertLine, newIndent).distance else insertLine
        val previous = gap.neighbourAbove(line, newIndent)
        val isBetweenItems = !previous.isEdge && !next.isEdge
        val existing = if (isBetweenItems && !target.keepsIndentation) previous.distance + next.distance else 0
        val count = if ((separating.distance > 0 || isAlone) && existing > 0) existing else separating.distance
        val fitsAbove = !previous.isEdge && previous.distance == 0
        val fitsBelow = !next.isEdge && next.distance == 0
        val isAbove = fitsAbove && (isDownwards || !fitsBelow)

        val removed = if (separating === above) {
            source.first - above.distance..source.last
        } else {
            source.first..source.last + below.distance
        }
        val separators = removed - source
        val blank = List(count) { separators.getOrNull(it) to "" }
        val moved = (if (isAbove) blank else emptyList()) +
            source.zip(movedTexts) +
            (if (!isAbove && fitsBelow) blank else emptyList())
        val passed = if (isDownwards) removed.last + 1 until line else line until removed.first
        val unchanged = passed.map { it to lines[it] }
        return if (isDownwards) {
            planOf(removed.first until line, unchanged + moved, source, passed)
        } else {
            planOf(line..removed.last, moved + unchanged, source, passed)
        }
    }

    /** Creates the plan replacing the lines [replaced] by [reordered] pairs of original line numbers and texts. */
    private fun planOf(
        replaced: IntRange,
        reordered: List<Pair<Int?, String>>,
        source: IntRange,
        passed: IntRange,
    ): BlockMovePlan {
        val newStart = replaced.first + reordered.indexOfFirst { (line, _) -> line == source.first }
        return BlockMovePlan(
            replaced = replaced,
            text = reordered.joinToString("\n") { (_, text) -> text },
            moved = newStart until newStart + source.count(),
            passed = passed,
            origins = reordered.map { (line, _) -> line },
        )
    }

    /**
     * Snaps a raw drop line [rawLineAtY] cleanly above or below any collapsed card whose
     * visual Y-band contains [mouseY], preventing drops from splitting a collapsed card.
     */
    fun resolveDropTarget(
        mouseY: Int,
        rawLineAtY: Int,
        lineCount: Int,
        collapsedCards: List<CollapsedCardSpan>,
    ): DropTarget {
        val card = collapsedCards.firstOrNull { mouseY in it.topY..it.bottomY }
            ?: return DropTarget(rawLineAtY.coerceIn(0, lineCount), scopeLine = null)
        val isUpperHalf = mouseY <= (card.topY + card.bottomY) / 2
        val insertLine = if (isUpperHalf) card.startLine else card.endLine + 1
        return DropTarget(insertLine.coerceIn(0, lineCount), card.startLine)
    }

    /**
     * Infers the destination leading indentation string for a block dropped before [targetInsertLine], or `null`
     * when there is no code to align with.
     */
    internal fun inferTargetIndentation(
        lines: List<String>,
        targetInsertLine: Int,
        sourceStartLine: Int,
        sourceEndLine: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String? = DropGap(lines, targetInsertLine, sourceStartLine..sourceEndLine, syntax).inferIndentation()

    /**
     * Infers one level of indentation from lines following an opened scope, so blocks moved in a file indented
     * by two spaces or tabs stay consistent with it.
     */
    internal fun inferIndentStep(lines: List<String>): String? {
        val occurrences = LinkedHashMap<String, Int>()
        lines.filter { it.isNotBlank() }.zipWithNext { opener, inner ->
            val openerIndent = indentationOf(opener)
            val innerIndent = indentationOf(inner)
            if (opener.trimEnd().last() in "{:([" &&
                innerIndent.length > openerIndent.length &&
                innerIndent.startsWith(openerIndent)
            ) {
                occurrences.merge(innerIndent.removePrefix(openerIndent), 1, Int::plus)
            }
        }
        return occurrences.maxByOrNull { it.value }?.key
    }

    /** Whether [text] begins with a Python clause continuing the statement above it, such as `else:`. */
    internal fun isClause(text: String): Boolean = continuationClauseRegex.matches(text)

    /**
     * The closest line above or below a block that is not blank.
     *
     * @property line `null` at the beginning or end of the file.
     * @property distance Number of blank lines in between.
     * @property isEdge Whether the scope begins or ends there, so that blank lines in between do not separate anything.
     */
    private class Neighbour(val line: Int?, val distance: Int, val isEdge: Boolean)

    /** The gap between two lines of code a block is dropped into, looking past the moved lines themselves. */
    private class DropGap(
        private val lines: List<String>,
        private val targetLine: Int,
        private val source: IntRange,
        private val syntax: CommentSyntax,
    ) {
        val scanned: List<ScannedLine> = CommentScanner.scan(lines, syntax)

        /** Number of open brackets before each line. */
        private val openBrackets: List<Int> by lazy {
            scanned.runningFold(0) { open, line -> open + line.code.count { it in "([{" } - line.code.count { it in ")]}" } }
        }
        private val isIndentationBased = syntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE
        private val next: Int? = (targetLine..lines.lastIndex).firstOrNull(::isAligned)
        private val previous: Int? = (targetLine - 1 downTo 0).firstOrNull(::isAligned)
        private val nextIndent = next?.let { indentationOf(lines[it]) }.orEmpty()
        private val previousIndent = previous?.let { indentationOf(lines[it]) }.orEmpty()

        /** Whether the gap lies inside a multi-line string or comment. */
        val splitsLiteral: Boolean = targetLine in lines.indices && scanned[targetLine].start != LineContext.CODE

        /** Whether the gap lies between a Python statement and its `else`, `except`, ... clause. */
        val splitsStatement: Boolean =
            isIndentationBased && next != null && isClause(lines[next].trim())

        fun inferIndentation(): String? =
            if (isIndentationBased) inferForIndentedSuites() else inferForDelimitedScopes()

        /** What is above the gap in front of [line], seen from a block with the indentation [indent] there. */
        fun neighbourAbove(line: Int, indent: String): Neighbour {
            val closest = (line - 1 downTo 0).firstOrNull { lines[it].isNotBlank() }
            // Between brackets, code can be indented untidily
            val isStatement = closest != null &&
                !isIndentationBased &&
                scanned[closest].code.trimEnd().takeLast(1) in STATEMENT_ENDS
            val opensScope = closest != null && (opensScope(closest) || isDirective(closest, openingDirectiveRegex))
            val isEdge = closest == null || opensScope || (!isStatement && isOutside(closest, indent))
            return Neighbour(closest, line - 1 - (closest ?: -1), isEdge)
        }

        /** What is below the gap in front of [line], seen from a block with the indentation [indent] there. */
        fun neighbourBelow(line: Int, indent: String): Neighbour {
            val closest = (line..lines.lastIndex).firstOrNull { lines[it].isNotBlank() }
            val isEdge = closest == null ||
                endsScope(lines[closest].trim()) ||
                isDirective(closest, closingDirectiveRegex) ||
                (isIndentationBased && isOutside(closest, indent))
            return Neighbour(closest, (closest ?: lines.size) - line, isEdge)
        }

        private fun isDirective(line: Int, regex: Regex): Boolean =
            !isIndentationBased && regex.containsMatchIn(lines[line].trim())

        private fun isOutside(line: Int, indent: String): Boolean =
            scanned[line].start == LineContext.CODE && indentationOf(lines[line]).length < indent.length

        /** Whether the scope or section of the block ends in front of a line with [text]. */
        private fun endsScope(text: String): Boolean {
            if (isIndentationBased) return isClause(text)
            val isNextBranch =
                caseLabelRegex.containsMatchIn(text) && caseLabelRegex.containsMatchIn(lines[source.first].trim())
            return closingLineRegex.matches(text) && !isNextBranch
        }

        /** Whether [line] tells something about the indentation of its surroundings. */
        private fun isAligned(line: Int): Boolean =
            line !in source &&
                lines[line].isNotBlank() &&
                scanned[line].start == LineContext.CODE &&
                (isIndentationBased || !preprocessorRegex.matches(lines[line].trim()))

        /** Without closing braces, several scopes may end at the gap, and the block could belong to any of them. */
        private fun inferForIndentedSuites(): String? {
            if (previous == null) return next?.let { nextIndent }
            // Comments can be indented at will
            val nextStatement = (targetLine..lines.lastIndex).firstOrNull { isAligned(it) && !isComment(it) }
            val statementIndent = nextStatement?.let { indentationOf(lines[it]) }.orEmpty()
            if (scanned[previous].code.trimEnd().endsWith(":")) {
                val headerIndent = indentationOf(lines[startOfStatement(previous)])
                return if (statementIndent.length > headerIndent.length) statementIndent else headerIndent + indentStep()
            }
            val levels = enclosingIndents(previous)
            val isOdd = next != null &&
                isComment(next) &&
                (nextIndent !in levels || nextIndent.length < statementIndent.length)
            // Dropped right onto a line: become its sibling
            if (next == targetLine && !splitsStatement && !isOdd) return nextIndent

            val lowest = if (isOdd) statementIndent.length else nextIndent.length
            // A comment above the gap can end the suites it is indented less than
            val highest = if (isComment(previous) && previousIndent in levels) previousIndent.length else Int.MAX_VALUE
            val open = levels.filter { if (splitsStatement) it.length > lowest else it.length >= lowest }
            val possible = open.filter { it.length <= highest }.ifEmpty { open }

            // Prefer the block's own level so that it neither sinks into nor escapes the scope above the gap
            val ownIndent = indentationOf(lines[source.first])
            return possible.firstOrNull { it.length <= ownIndent.length } ?: possible.lastOrNull() ?: nextIndent
        }

        /**
         * Indentations of [line] and all scopes around it, deepest first. Only branches can be next to the branches of a
         * `match`.
         */
        private fun enclosingIndents(line: Int): List<String> {
            val isCase = caseRegex.containsMatchIn(lines[source.first].trim())
            val indents = mutableListOf<String>()
            var end = line
            while (end >= 0) {
                val start = startOfStatement(end)
                val indent = indentationOf(lines[start])
                val isInner = indents.isEmpty() || indent.length < indents.last().length
                val isOtherScope = !isCase && caseRegex.containsMatchIn(lines[start].trim())
                if (isInner && isAligned(start) && !isComment(start) && !isOtherScope) indents.add(indent)
                end = start - 1
            }
            return indents
        }

        /** First line of the statement ending on [line], which may be wrapped in brackets or by a backslash. */
        private fun startOfStatement(line: Int): Int = (line downTo 1).firstOrNull { start ->
            val isWrapped = openBrackets[start] > 0 || lines[start - 1].trimEnd().endsWith('\\')
            !isWrapped && scanned[start].start == LineContext.CODE
        } ?: 0

        private fun isComment(line: Int): Boolean = scanned[line].code.isBlank() && scanned[line].commentColumn != null

        private fun inferForDelimitedScopes(): String? {
            val closesScope = next != null && closingLineRegex.matches(lines[next].trim())
            if (next != null && !closesScope) return nextIndent
            if (previous == null) return null
            if (opensScope(previous)) return previousIndent + indentStep()
            if (!closesScope) return previousIndent

            val innerIndent = nextIndent + indentStep()
            return when {
                // The line above may be a wrapped expression or, in JSX, the opening tag itself
                previousIndent.length > innerIndent.length -> innerIndent
                previousIndent == nextIndent && lines[next].trim().startsWith("</") -> innerIndent
                else -> previousIndent
            }
        }

        private fun opensScope(line: Int): Boolean {
            val code = scanned[line].code.trimEnd()
            return code.isNotEmpty() && (code.last() in "{([:" || code.endsWith("->") || code.endsWith("=>"))
        }

        private fun indentStep(): String =
            inferIndentStep(lines) ?: if ('\t' in previousIndent) "\t" else DEFAULT_INDENT_STEP
    }

    /** The smallest indentation of the code in a block. */
    private fun indentationOfCode(blockLines: List<String>, scanned: List<ScannedLine>): String {
        val visible = blockLines.indices.filter { blockLines[it].isNotBlank() && scanned[it].start != LineContext.STRING }
        // Commented-out code and directives often begin in the first column, wherever they are
        val code = visible.filter { scanned[it].code.isNotBlank() && !preprocessorRegex.matches(blockLines[it].trim()) }
        val indents = code.ifEmpty { visible }.map { indentationOf(blockLines[it]) }
        return indents.firstOrNull()?.take(indents.minOf { it.length }).orEmpty()
    }

    /**
     * Re-indents [blockLines] so that the smallest indentation of its code becomes [targetIndent], preserving relative inner
     * indentation and leaving blank lines empty.
     *
     * The contents of multi-line strings are left alone because their whitespace is data, except for docstrings.
     */
    private fun reindentBlock(
        blockLines: List<String>,
        targetIndent: String,
        scanned: List<ScannedLine>,
    ): List<String> {
        val indent = indentationOfCode(blockLines, scanned)
        if (indent == targetIndent) return blockLines

        val isStringContent = findStringContent(blockLines, scanned)
        return blockLines.mapIndexed { index, line ->
            when {
                isStringContent[index] -> line
                line.isBlank() -> ""
                indentationOf(line).length < indent.length -> line
                else -> targetIndent + line.substring(indent.length)
            }
        }
    }

    /** Marks the lines that begin inside a multi-line string other than a docstring. */
    private fun findStringContent(blockLines: List<String>, scanned: List<ScannedLine>): List<Boolean> {
        var isDocstring = false
        return blockLines.indices.map { index ->
            if (scanned[index].start != LineContext.STRING) return@map false
            val opener = index - 1
            if (opener >= 0 && scanned[opener].start != LineContext.STRING) {
                val codeAbove = (opener - 1 downTo 0).map { scanned[it].code.trimEnd() }.firstOrNull { it.isNotEmpty() }
                isDocstring = docstringStartRegex.matches(blockLines[opener].trim()) && codeAbove?.endsWith(":") == true
            }
            !isDocstring
        }
    }
}
