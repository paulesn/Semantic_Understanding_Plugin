package com.semanticunderstanding.core.freshness.normalization

import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.ScannedLine

/** [CodeToken.code] of string literals. */
internal const val LITERAL = "\""

/**
 * A word, a symbol, or a string literal. The parts of a literal around interpolated code are separate tokens.
 *
 * @property code The word or symbol, or [LITERAL].
 * @property literal Source text of a string literal, which may span lines, or `null`.
 * @property indentation Width of the indentation in front of the first token of a line, unless the line continues the
 *   previous one.
 * @property isSpaced Whether white space or a comment precedes the token.
 * @property isBehindComment Whether there is a comment between the previous token and this one.
 * @property line Position of the line the token starts on.
 */
internal class CodeToken(
    val code: String,
    val isWord: Boolean,
    val literal: StringBuilder?,
    val indentation: Int?,
    val isSpaced: Boolean,
    val isBehindComment: Boolean,
    val line: Int,
) {
    /** Position of the line the token ends on, which only differs for string literals. */
    var lastLine: Int = line

    /** Innermost brackets around the token. For a bracket, these are the ones around the pair it belongs to. */
    var parent: BracketPair? = null

    /** The pair a bracket belongs to. */
    var pair: BracketPair? = null
}

/** Positions of matching brackets, and what there is between them apart from nested brackets. */
internal class BracketPair(val open: Int, val bracket: String) {
    /** `null` if the brackets are not closed. */
    var close: Int? = null

    /** Whether there is a comma other than a trailing one. */
    var isList = false
    var hasSemicolon = false
}

/** Splits lines of code into [CodeToken]s. */
internal object CodeTokenizer {

    /** Symbols that differ from the same characters separated by spaces (`a - -b`), or that the normalization looks for. */
    private val COMPOUND_SYMBOLS = setOf("++", "--", "&&", "!=", "!!", "->", "=>")

    private val OPENING_BRACKETS = setOf("(", "[", "{")
    private val CLOSING_BRACKETS = setOf(")", "]", "}")

    private const val TAB_WIDTH = 8

    /** Splits [lines] into tokens, leaving out comments and the backslashes that continue a line. */
    fun tokenize(lines: List<String>, syntax: CommentSyntax): List<CodeToken> {
        val tokens = mutableListOf<CodeToken>()
        var isContinued = false
        var isBehindComment = false
        // The braces of a JSX comment may as well be those of an empty function, so they count as code
        val scanned = CommentScanner.scan(lines, syntax) { _, _ -> syntax }
        for ((lineIndex, line) in lines.withIndex()) {
            val scannedLine = scanned[lineIndex]
            val kinds = scannedLine.kinds
            var indentation = if (isContinued) null else widthOfIndentation(line)
            var isSpaced = true
            var column = 0
            if (scannedLine.start == LineContext.STRING && tokens.isNotEmpty()) {
                column = kinds.indexOfFirst { it != ScannedLine.LITERAL }.let { if (it < 0) line.length else it }
                val text = "\n" + line.substring(0, column)
                val literal = tokens.last().literal
                // Behind interpolated code, the rest of the literal is a token of its own
                if (literal != null) {
                    literal.append(text)
                } else {
                    tokens += CodeToken(LITERAL, false, StringBuilder(text), null, isSpaced = false, isBehindComment = false, lineIndex)
                }
                tokens.last().lastLine = lineIndex
                indentation = null
                isSpaced = false
            }
            isContinued = line.endsWith('\\') && kinds.last() == ScannedLine.CODE
            val end = if (isContinued) line.lastIndex else line.length
            while (column < end) {
                val kind = kinds[column]
                val text = line.substring(column, endOfToken(line, kinds, column))
                column += text.length
                if (kind == ScannedLine.COMMENT || (kind == ScannedLine.CODE && text.isBlank())) {
                    isSpaced = true
                    isBehindComment = isBehindComment || kind == ScannedLine.COMMENT
                    continue
                }
                tokens += if (kind == ScannedLine.LITERAL) {
                    CodeToken(LITERAL, false, StringBuilder(text), indentation, isSpaced, isBehindComment, lineIndex)
                } else {
                    CodeToken(text, isWordPart(text[0]), null, indentation, isSpaced, isBehindComment, lineIndex)
                }
                indentation = null
                isSpaced = false
                isBehindComment = false
            }
        }
        matchBrackets(tokens)
        return tokens
    }

    /** Whether [char] belongs to a word. Characters beyond 16 bits, such as emoji in JSX, must not be torn apart. */
    private fun isWordPart(char: Char): Boolean =
        char.isLetterOrDigit() || char == '_' || char == '$' || char.isSurrogate()

    /** End of the word, symbol, white space, comment, or string literal that [line] has at [start]. */
    private fun endOfToken(line: String, kinds: String, start: Int): Int {
        val kind = kinds[start]
        val belongs: (Char) -> Boolean = when {
            kind != ScannedLine.CODE -> { _ -> true }
            isWordPart(line[start]) -> ::isWordPart
            line[start].isWhitespace() -> Char::isWhitespace
            else -> {
                val isCompound = kinds.getOrNull(start + 1) == kind && line.substring(start, start + 2) in COMPOUND_SYMBOLS
                return if (isCompound) start + 2 else start + 1
            }
        }
        var end = start + 1
        while (end < line.length && kinds[end] == kind && belongs(line[end])) end++
        return end
    }

    /** Tabs advance to the next multiple of eight columns, like in Python. */
    private fun widthOfIndentation(line: String): Int {
        var width = 0
        for (char in line) {
            width += when (char) {
                ' ' -> 1
                '\t' -> TAB_WIDTH - width % TAB_WIDTH
                else -> break
            }
        }
        return width
    }

    private fun matchBrackets(tokens: List<CodeToken>) {
        val open = ArrayDeque<BracketPair>()
        for ((index, token) in tokens.withIndex()) {
            if (token.code in CLOSING_BRACKETS) {
                token.pair = open.removeLastOrNull()?.apply { close = index }
            }
            val parent = open.lastOrNull()
            token.parent = parent
            if (token.code in OPENING_BRACKETS) {
                token.pair = BracketPair(index, token.code).also(open::addLast)
            } else if (token.code == ";") {
                parent?.hasSemicolon = true
            } else if (token.code == "," && tokens.getOrNull(index + 1)?.code !in CLOSING_BRACKETS) {
                parent?.isList = true
            }
        }
    }
}
