package com.semanticunderstanding.core.fade

import com.intellij.openapi.util.TextRange
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.CommentSyntax
import java.awt.Color
import java.util.SortedSet

/**
 * Immutable analysis input for one version of a document.
 *
 * @property text Full source text with `\n` line separators.
 * @property blocks All semantic blocks (virtual and structural) of the file.
 * @property commentSyntax Comment and string delimiters of the language.
 * @property languageId Id of the language module, used to tell keywords from identifiers.
 */
class FadeSource(
    val text: CharSequence,
    val blocks: List<SemanticBlock>,
    val commentSyntax: CommentSyntax,
    val languageId: String? = null,
) {
    /** Source lines without separators. */
    val lines: List<String> = text.split('\n')

    /** Comment/string classification of [text]. */
    val lexicalMap: LexicalMap by lazy { LexicalMap.scan(text, commentSyntax) }

    private val lineStarts: IntArray = IntArray(lines.size).also { starts ->
        for (line in 1 until lines.size) starts[line] = starts[line - 1] + lines[line - 1].length + 1
    }

    /** Returns the 0-based line containing [offset]. */
    fun lineOf(offset: Int): Int {
        val index = lineStarts.binarySearch(offset)
        return if (index >= 0) index else -index - 2
    }

    /** Offset of the first character of [line]. */
    fun startOf(line: Int): Int = lineStarts[line]

    /** Offset just past the last character of [line], excluding its separator. */
    fun endOf(line: Int): Int = lineStarts[line] + lines[line].length

    /** Whether [line] holds nothing but a comment. */
    fun isCommentOnly(line: Int): Boolean {
        val trimmed = lines[line].trim()
        if (trimmed.isEmpty()) return false
        val firstCharacter = startOf(line) + lines[line].indexOf(trimmed[0])
        return lexicalMap.roleAt(firstCharacter) == LexicalRole.COMMENT ||
            commentSyntax.extractCommentBody(trimmed) != null
    }
}

/**
 * Pure computations behind "Fade Unrelated Code": which identifier or block has the focus, which lines are
 * related to it, and which line ranges are left to fade.
 */
object FadeRangeCalculator {

    private val DECLARATION_KINDS = setOf(SemanticBlockKind.FUNCTION, SemanticBlockKind.TYPE, SemanticBlockKind.IMPL)
    private val WHITESPACE = Regex("\\s+")

    /**
     * Returns the identifier touching [offset] (a caret right behind the last letter still counts), or `null` for
     * whitespace, operators, numbers, keywords, and any word inside a comment.
     */
    fun identifierAt(source: FadeSource, offset: Int): TextRange? {
        val word = wordAt(source.text, offset) ?: return null
        val role = source.lexicalMap.roleAt(word.startOffset)
        // The `$` of a Kotlin string template `"$name"` introduces the identifier without belonging to it.
        val isTemplate = role == LexicalRole.STRING && source.text[word.startOffset] == '$' && word.length > 1
        val identifier = if (isTemplate) TextRange(word.startOffset + 1, word.endOffset) else word
        return identifier.takeUnless {
            role == LexicalRole.COMMENT ||
                source.text[it.startOffset].isDigit() ||
                ReservedWords.isReserved(source.languageId, it.subSequence(source.text).toString())
        }
    }

    /** Returns the maximal run of identifier characters touching [offset], or `null` if there is none. */
    fun wordAt(text: CharSequence, offset: Int): TextRange? {
        if (offset !in 0..text.length) return null
        var start = offset
        while (start > 0 && isIdentifierPart(text[start - 1])) start--
        var end = offset
        while (end < text.length && isIdentifierPart(text[end])) end++
        return if (start < end) TextRange(start, end) else null
    }

    /**
     * Finds occurrences of [identifier] by name: whole-word matches outside comments and strings within the
     * innermost function around it. Outside functions, and for the name a block itself declares, the whole file
     * is searched. Returns an empty list when [identifier] lies inside a string.
     */
    fun occurrencesByName(source: FadeSource, identifier: TextRange): List<TextRange> {
        if (source.lexicalMap.roleAt(identifier.startOffset) != LexicalRole.CODE) return emptyList()
        val word = identifier.subSequence(source.text).toString()
        val line = source.lineOf(identifier.startOffset)

        val declaresBlock = source.blocks.any { block ->
            block.kind in DECLARATION_KINDS && block.symbolName == word && line in headerLines(source, block)
        }
        val function = source.blocks
            .filter { it.kind == SemanticBlockKind.FUNCTION && line in it.startLine..it.endLine }
            .minByOrNull { it.lineCount }
        val scope = if (declaresBlock || function == null) {
            TextRange(0, source.text.length)
        } else {
            TextRange(source.startOf(function.startLine), source.endOf(function.endLine))
        }

        return wordOccurrences(source.text, word, scope)
            .filter { source.lexicalMap.roleAt(it.startOffset) == LexicalRole.CODE }
            .toList()
    }

    /** Finds every whole-word match of [word] within [scope] of [text], in comments and strings as well. */
    fun wordOccurrences(
        text: CharSequence,
        word: String,
        scope: TextRange = TextRange(0, text.length),
    ): Sequence<TextRange> =
        generateSequence(text.indexOf(word, scope.startOffset)) { previous -> text.indexOf(word, previous + word.length) }
            .takeWhile { it >= 0 && it + word.length <= scope.endOffset }
            .map { TextRange(it, it + word.length) }
            .filter { wordAt(text, it.startOffset) == it }

    /**
     * Returns the lines related to a symbol: every line of its [occurrences] plus the declaration headers of the
     * functions and types around them, so readers keep their orientation.
     */
    fun linesRelatedToOccurrences(source: FadeSource, occurrences: List<TextRange>): SortedSet<Int> {
        val related = sortedSetOf<Int>()
        for (occurrence in occurrences) {
            val last = (occurrence.endOffset - 1).coerceAtLeast(occurrence.startOffset)
            related.addAll(source.lineOf(occurrence.startOffset)..source.lineOf(last))
        }
        val enclosing = source.blocks.filter { block ->
            block.kind in DECLARATION_KINDS && related.any { it in block.startLine..block.endLine }
        }
        enclosing.forEach { related.addAll(headerLines(source, it)) }
        return related
    }

    /**
     * Returns the block whose head (leading comments, first line, declaration header, inner docstring, or closing
     * marker comment) contains [line]. When several match, the one starting last wins, then the longest.
     */
    fun blockWithHeadAt(source: FadeSource, line: Int): SemanticBlock? =
        source.blocks
            .filter { line in it.startLine..it.endLine && isHeadLine(source, it, line) }
            .maxWithOrNull(compareBy({ it.startLine }, { it.endLine }))

    private fun isHeadLine(source: FadeSource, block: SemanticBlock, line: Int): Boolean {
        val headEnd = maxOf(block.annotationTargetLine, headerLines(source, block).last)
        return line <= headEnd ||
            block.docLineRange?.contains(line) == true ||
            (line == block.endLine && source.isCommentOnly(line)) ||
            // The comment lines following a `@step` marker describe the step.
            (block.startLine == headEnd && (block.startLine..line).all(source::isCommentOnly))
    }

    /**
     * Returns the lines holding [block]'s declaration header, or its first code line when it has none. Leading
     * comments and annotations are not part of the header.
     */
    fun headerLines(source: FadeSource, block: SemanticBlock): IntRange {
        val fallback = block.annotationTargetLine..block.annotationTargetLine
        val header = block.header?.replace(WHITESPACE, "")?.ifEmpty { null } ?: return fallback
        fun compact(line: Int) = source.lines[line].replace(WHITESPACE, "")

        val lastLine = block.endLine.coerceAtMost(source.lines.lastIndex)
        val first = (block.annotationTargetLine..lastLine).firstOrNull { line ->
            val text = compact(line)
            !source.isCommentOnly(line) && (header in text || (text.isNotEmpty() && header.startsWith(text)))
        } ?: return fallback

        var last = first
        var covered = compact(first)
        while (last < lastLine && covered.length < header.length && header.startsWith(covered)) {
            last++
            covered += compact(last)
        }
        return first..last
    }

    /** Returns the contiguous line ranges of a file with [lineCount] lines that contain no [related] line. */
    fun fadedLineRanges(related: SortedSet<Int>, lineCount: Int): List<IntRange> {
        if (related.isEmpty()) return emptyList()
        val boundaries = listOf(-1) + related + lineCount
        return boundaries.zipWithNext { before, after -> before + 1 until after }.filterNot { it.isEmpty() }
    }

    /** Blends [foreground] towards [background], keeping [opacityPercent] percent of the original contrast. */
    fun fadedColor(foreground: Color, background: Color, opacityPercent: Int): Color {
        fun blend(from: Int, to: Int) = to + (from - to) * opacityPercent / 100
        return Color(
            blend(foreground.red, background.red),
            blend(foreground.green, background.green),
            blend(foreground.blue, background.blue),
        )
    }
}
