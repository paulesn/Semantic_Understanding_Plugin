package com.semanticunderstanding.lang.cpp

/**
 * Splits C and C++ source into tokens, comments, and preprocessor directives.
 *
 * Handles raw strings (`R"x(...)x"`), literal prefixes and suffixes, digit separators (`1'000`), and line
 * continuations. Never fails: unterminated literals end at the end of their line, and unknown characters become
 * single-character punctuators.
 */
internal object CppLexer {

    /** Tokenizes a whole file. */
    fun tokenize(text: String): CppTokenStream =
        Scanner(text, position = 0, end = text.length, line = 0, readsDirectives = true).run()

    /** Tokenizes the inside of [directive], e.g. to find the identifiers used by a macro. */
    fun tokenizeDirective(text: String, directive: CppDirective): List<CppToken> =
        Scanner(text, directive.start, directive.end, directive.line, readsDirectives = false).run().tokens

    /** Whether [char] can start an identifier. */
    fun isIdentifierStart(char: Char): Boolean = char.isLetter() || char == '_' || char == '$'

    /** Whether [char] can continue an identifier. */
    fun isIdentifierPart(char: Char): Boolean = isIdentifierStart(char) || char.isDigit()

    /** `>>` is left out on purpose: two `>` tokens close nested template argument lists. */
    private val punctuators = listOf(
        "...", "<=>", "<<=", "->*",
        "::", "->", "++", "--", "<<", "<=", ">=", "==", "!=", "&&", "||",
        "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "##",
    )
    private val rawStringPrefixes = setOf("R", "LR", "uR", "UR", "u8R")
    private val literalPrefixes = setOf("L", "u", "U", "u8")
    private const val MAX_RAW_DELIMITER_LENGTH = 16
    private val whitespace = Regex("\\s+")

    private class Scanner(
        private val text: String,
        private var position: Int,
        private val end: Int,
        private var line: Int,
        private val readsDirectives: Boolean,
    ) {
        private val tokens = ArrayList<CppToken>()
        private val comments = ArrayList<CppComment>()
        private val directives = ArrayList<CppDirective>()
        private var isAtLineStart = true

        fun run(): CppTokenStream {
            while (position < end) {
                val char = text[position]
                when {
                    char == '\n' -> {
                        line++
                        position++
                        isAtLineStart = true
                    }
                    isSpace(char) -> position++
                    char == '\\' && spliceLength(position) > 0 -> skipSplice()
                    char == '/' && charAt(position + 1) == '/' -> lineComment()
                    char == '/' && charAt(position + 1) == '*' -> blockComment()
                    char == '#' && isAtLineStart && readsDirectives -> directive()
                    else -> {
                        isAtLineStart = false
                        token(char)
                    }
                }
            }
            return CppTokenStream(tokens, comments, directives)
        }

        private fun charAt(index: Int): Char = if (index < end) text[index] else '\u0000'

        private fun isSpace(char: Char): Boolean = char <= ' ' || char == '\u00a0' || char == '\ufeff'

        /** Length of the backslash-newline sequence at [index], or 0. */
        private fun spliceLength(index: Int): Int = when {
            charAt(index) != '\\' -> 0
            charAt(index + 1) == '\n' -> 2
            charAt(index + 1) == '\r' && charAt(index + 2) == '\n' -> 3
            else -> 0
        }

        private fun skipSplice() {
            position += spliceLength(position)
            line++
        }

        private fun countLines(from: Int, to: Int) {
            for (index in from until to) if (text[index] == '\n') line++
        }

        private fun lineComment() {
            val start = position
            val startLine = line
            while (position < end && text[position] != '\n') {
                if (spliceLength(position) > 0) skipSplice() else position++
            }
            addComment(start, startLine, if (text[position - 1] == '\r') position - 1 else position)
        }

        private fun blockComment() {
            val start = position
            val startLine = line
            val close = text.indexOf("*/", position + 2)
            val commentEnd = if (close < 0 || close + 2 > end) end else close + 2
            countLines(start, commentEnd)
            position = commentEnd
            addComment(start, startLine, commentEnd)
        }

        private fun addComment(start: Int, startLine: Int, commentEnd: Int) {
            comments.add(
                CppComment(
                    text = text.substring(start, commentEnd),
                    start = start,
                    line = startLine,
                    endLine = line,
                    ownsLines = isBlankBefore(start) && isBlankAfter(commentEnd),
                ),
            )
        }

        private fun isBlankBefore(offset: Int): Boolean {
            var index = offset - 1
            while (index >= 0 && text[index] != '\n') if (!isSpace(text[index--])) return false
            return true
        }

        private fun isBlankAfter(offset: Int): Boolean {
            var index = offset
            while (index < text.length && text[index] != '\n') if (!isSpace(text[index++])) return false
            return true
        }

        private fun directive() {
            val start = position++
            val startLine = line
            val content = StringBuilder()
            var directiveEnd = position
            while (position < end && text[position] != '\n') {
                val char = text[position]
                when {
                    char == '/' && charAt(position + 1) == '/' -> lineComment()
                    char == '/' && charAt(position + 1) == '*' -> {
                        blockComment()
                        content.append(' ')
                    }
                    spliceLength(position) > 0 -> {
                        skipSplice()
                        content.append(' ')
                    }
                    else -> {
                        val literalEnd = if (char == '"' || char == '\'') closingQuote(position) else -1
                        val chunkEnd = if (literalEnd < 0) position + 1 else literalEnd
                        content.append(text, position, chunkEnd)
                        countLines(position, chunkEnd)
                        position = chunkEnd
                        if (!isSpace(char)) directiveEnd = position
                    }
                }
            }
            val words = content.trim()
            val name = words.takeWhile { isIdentifierPart(it) }.toString()
            directives.add(
                CppDirective(
                    name = name,
                    argument = words.substring(name.length).trim().replace(whitespace, " "),
                    start = start,
                    end = directiveEnd,
                    line = startLine,
                    endLine = line,
                    tokenIndex = tokens.size,
                ),
            )
        }

        private fun token(first: Char) {
            when {
                isIdentifierStart(first) -> identifier()
                first.isDigit() || first == '.' && charAt(position + 1).isDigit() -> number()
                first == '"' -> literal(position, CppTokenType.STRING)
                first == '\'' && closingQuote(position) >= 0 -> literal(position, CppTokenType.CHAR)
                first in "(){}[];,~?" -> add(CppTokenType.PUNCTUATOR, first.toString(), position)
                else -> {
                    val symbol = punctuators.firstOrNull { text.startsWith(it, position) && position + it.length <= end }
                        ?: first.toString()
                    add(CppTokenType.PUNCTUATOR, symbol, position)
                }
            }
        }

        private fun identifier() {
            val start = position
            var index = position + 1
            while (index < end && isIdentifierPart(text[index])) index++
            val word = text.substring(start, index)
            when {
                charAt(index) == '"' && word in rawStringPrefixes && rawString(start, index) -> Unit
                charAt(index) == '"' && (word in literalPrefixes || word in rawStringPrefixes) -> {
                    position = index
                    literal(start, CppTokenType.STRING)
                }
                charAt(index) == '\'' && word in literalPrefixes && closingQuote(index) >= 0 -> {
                    position = index
                    literal(start, CppTokenType.CHAR)
                }
                else -> add(CppTokenType.IDENTIFIER, word, start)
            }
        }

        private fun number() {
            val start = position
            var index = position + 1
            while (index < end) {
                val char = text[index]
                val isExponentSign = (char == '+' || char == '-') && text[index - 1] in "eEpP" &&
                    // `0xE+1` is an addition: only hexadecimal floats take a sign, after `p`.
                    (text[index - 1] in "pP" || !text.startsWith("0x", start, ignoreCase = true))
                val isSeparator = char == '\'' && isIdentifierPart(charAt(index + 1))
                if (!isIdentifierPart(char) && char != '.' && !isExponentSign && !isSeparator) break
                index++
            }
            add(CppTokenType.NUMBER, text.substring(start, index), start)
        }

        /** Offset after the quote closing the literal opened at [open] on the same logical line, or -1. */
        private fun closingQuote(open: Int): Int {
            var index = open + 1
            while (index < end) {
                when (text[index]) {
                    '\\' -> index += maxOf(2, spliceLength(index))
                    '\n' -> return -1
                    text[open] -> return index + 1
                    else -> index++
                }
            }
            return -1
        }

        /** Reads the quoted literal at [position], whose prefix begins at [start], and any user-defined suffix. */
        private fun literal(start: Int, type: CppTokenType) {
            val startLine = line
            var index = closingQuote(position)
            if (index < 0) {
                index = position
                while (index < end && text[index] != '\n') index++
            } else {
                while (index < end && isIdentifierPart(text[index])) index++
            }
            countLines(position, index)
            tokens.add(CppToken(type, text.substring(start, index), start, index, startLine, line))
            position = index
        }

        /** Reads the raw string whose opening quote is at [quote]. Returns `false` if it is malformed or unterminated. */
        private fun rawString(start: Int, quote: Int): Boolean {
            var open = quote + 1
            while (open < end && text[open] != '(') {
                if (text[open] in " )\\\"\t\r\n" || open - quote > MAX_RAW_DELIMITER_LENGTH) return false
                open++
            }
            val terminator = ")" + text.substring(quote + 1, minOf(open, end)) + "\""
            val close = text.indexOf(terminator, open)
            if (close < 0 || close + terminator.length > end) return false

            val startLine = line
            var index = close + terminator.length
            while (index < end && isIdentifierPart(text[index])) index++
            countLines(quote, index)
            tokens.add(CppToken(CppTokenType.STRING, text.substring(start, index), start, index, startLine, line))
            position = index
            return true
        }

        private fun add(type: CppTokenType, symbol: String, start: Int) {
            position = start + symbol.length
            tokens.add(CppToken(type, symbol, start, position, line))
        }
    }
}
