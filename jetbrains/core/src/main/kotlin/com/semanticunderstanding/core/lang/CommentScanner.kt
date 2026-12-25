package com.semanticunderstanding.core.lang

/** What the boundary between two source lines is nested in. */
enum class LineContext {
    /** Ordinary code (including the code inside a template literal's `${...}`). */
    CODE,

    /** The contents of a string literal spanning several lines. */
    STRING,

    /** A `/* ... */` comment spanning several lines. */
    BLOCK_COMMENT,
}

/**
 * Lexical facts about one source line.
 *
 * @property start Context the line begins in; anything but [LineContext.CODE] means its leading text is not code.
 * @property end Context the line ends in, i.e. where the next line begins.
 * @property commentColumn 0-based column of the line comment running to the end of the line, or `null`.
 * @property commentSyntax Delimiters of that comment (the primary syntax or one of its alternates).
 * @property code The line with string literals and comments blanked out by spaces, keeping every column.
 * @property kinds What each column belongs to: [CODE], a string [LITERAL], or a [COMMENT]. Other than in [code], code
 *   interpolated into a literal counts as code, including the `${` and `}` around it.
 */
data class ScannedLine(
    val start: LineContext,
    val end: LineContext,
    val commentColumn: Int?,
    val commentSyntax: CommentSyntax?,
    val code: String,
    val kinds: String,
) {
    /** Characters used in [kinds]. */
    companion object {
        const val CODE = 'c'
        const val LITERAL = 's'
        const val COMMENT = '/'
    }
}

/**
 * Lightweight lexer locating line comments without being fooled by string literals, block comments,
 * regular expressions, lifetimes, or digit separators.
 *
 * It needs no language grammar: everything it knows comes from a [CommentSyntax], so it works on plain text and
 * behaves identically in every IDE. The state of multi-line literals is carried from line to line.
 */
object CommentScanner {

    /** Unterminated literals tolerated per file before giving up on resynchronizing. */
    private const val MAX_RECOVERIES = 8

    /**
     * Scans consecutive [lines] of one file.
     *
     * A literal that is never closed (typically while typing) does not swallow the rest of the file: scanning
     * restarts as plain code on the line after the one that opened it.
     *
     * @param syntaxAt Syntax in effect at a line and column, for languages embedding several ([CommentSyntax.alternates]).
     *   Only consulted where a comment seems to start: `//` is text between JSX tags, and `{/* */}` an empty object
     *   outside of them. `null` accepts every delimiter everywhere.
     */
    fun scan(
        lines: List<String>,
        syntax: CommentSyntax,
        syntaxAt: ((line: Int, column: Int) -> CommentSyntax)? = null,
    ): List<ScannedLine> {
        val result = ArrayList<ScannedLine>(lines.size)
        var lexer = LineLexer(syntax, syntaxAt)
        var recoveries = 0
        while (true) {
            while (result.size < lines.size) {
                result.add(lexer.scan(lines[result.size], result.size))
            }
            val openLine = lexer.openLine ?: return result
            if (++recoveries > MAX_RECOVERIES) return result
            while (result.size > openLine + 1) result.removeLast()
            result.add(result.removeLast().copy(end = LineContext.CODE))
            lexer = LineLexer(syntax, syntaxAt)
        }
    }

    /** Scans a single [line] in isolation, without any state from preceding lines. */
    fun scanLine(line: String, syntax: CommentSyntax): ScannedLine = LineLexer(syntax).scan(line, 0)

    /**
     * Returns the source of the block comment starting with the first character of [firstLine] that is not white space,
     * line by line and without the code around it. A comment that is never closed extends to the last of the [lines].
     */
    fun blockCommentAt(lines: List<String>, firstLine: Int, syntax: CommentSyntax): List<String> {
        val lexer = LineLexer(syntax)
        val comment = mutableListOf<String>()
        for (line in firstLine..lines.lastIndex) {
            val scanned = lexer.scan(lines[line], line)
            val start = if (line == firstLine) lines[line].length - lines[line].trimStart().length else 0
            val end = scanned.kinds.drop(start).indexOfFirst { it != ScannedLine.COMMENT }
            comment.add(if (end < 0) lines[line].substring(start) else lines[line].substring(start, start + end))
            if (end >= 0 || scanned.end != LineContext.BLOCK_COMMENT) break
        }
        return comment
    }
}

/** Stack-based lexer remembering which literals are still open at the end of each line. */
private class LineLexer(
    private val syntax: CommentSyntax,
    syntaxAt: ((line: Int, column: Int) -> CommentSyntax)? = null,
) {

    private sealed interface Frame {
        val openLine: Int
    }

    private class BlockComment(override val openLine: Int) : Frame {
        /** Number of comments to be closed: this one and those nested in it. */
        var depth = 1
    }

    /** @property interpolation Whether `${` switches back to code inside this literal. */
    private class Literal(
        override val openLine: Int,
        val terminator: String,
        val escapes: Boolean = true,
        val spansLines: Boolean = true,
        val interpolation: Boolean = false,
    ) : Frame

    private class Interpolation(override val openLine: Int, val allowsComments: Boolean) : Frame {
        var braceDepth = 0
    }

    private val frames = ArrayDeque<Frame>()
    private val commentSyntaxes = listOf(syntax) + syntax.alternates

    /** Languages with a single syntax have nothing to tell apart. */
    private val syntaxAt = syntaxAt.takeIf { syntax.alternates.isNotEmpty() }

    private val isCStyle = syntax.linePrefix == "//" || syntax.linePrefix == CommentSyntax.JSX_STYLE.linePrefix
    private val isJavaScript = isCStyle && syntax.singleQuotedStrings
    private val isJvm = isCStyle && TRIPLE_QUOTE in syntax.multiLineStringDelimiters
    private val isKotlin = isJvm && !syntax.unicodeEscapes

    /** Rust and C++: raw strings, and plain `"..."` literals that may contain line breaks. */
    private val isNative = isCStyle && !isJavaScript && !isJvm

    /** Last token before the current position, or `null` at the start of a line. */
    private var previousToken: String? = null
    private var consumedLiteral = false

    /** Column up to which the last unsuccessful search for the end of a regular expression went. */
    private var regexSearchEnd = 0

    /** Line that opened the outermost construct still open, or `null` when the lexer is back in plain code. */
    val openLine: Int?
        get() = frames.firstOrNull()?.openLine

    private val context: LineContext
        get() = when (frames.lastOrNull()) {
            is Literal -> LineContext.STRING
            is BlockComment -> LineContext.BLOCK_COMMENT
            is Interpolation, null -> LineContext.CODE
        }

    fun scan(line: String, lineIndex: Int): ScannedLine {
        val start = context
        val code = line.toCharArray()
        val kinds = CharArray(line.length)
        var commentColumn: Int? = null
        var commentSyntax: CommentSyntax? = null
        previousToken = null
        regexSearchEnd = 0

        var i = 0
        while (i < line.length) {
            val outer = frames.lastOrNull()
            val depth = frames.size
            if (allowsLineComment()) {
                val opened = commentSyntaxes.firstOrNull { opensLineComment(line, i, it) && isInEffect(it, lineIndex, i) }
                if (opened != null) {
                    commentColumn = i
                    commentSyntax = opened
                    code.fill(' ', i)
                    kinds.fill(ScannedLine.COMMENT, i)
                    break
                }
            }
            consumedLiteral = false
            val next = when (val frame = frames.lastOrNull()) {
                is BlockComment -> scanBlockComment(line, i, frame)
                is Literal -> scanLiteral(line, i, lineIndex, frame)
                is Interpolation -> scanInterpolation(line, i, lineIndex, frame)
                null -> scanCode(line, i, lineIndex)
            }.coerceAtMost(line.length)
            if (outer != null || consumedLiteral || frames.isNotEmpty()) code.fill(' ', i, next)
            // Opening and closing delimiters belong to what they delimit
            val frame = if (frames.size > depth) frames.last() else outer
            kinds.fill(if (consumedLiteral) ScannedLine.LITERAL else kindIn(frame), i, next)
            i = next
        }

        closeSingleLineLiterals(line)
        return ScannedLine(start, context, commentColumn, commentSyntax, String(code), String(kinds))
    }

    private fun kindIn(frame: Frame?): Char = when (frame) {
        is BlockComment -> ScannedLine.COMMENT
        is Literal -> ScannedLine.LITERAL
        is Interpolation, null -> ScannedLine.CODE
    }

    /**
     * Ends literals that cannot contain a line break, together with everything nested in them. The code inside
     * `${...}` may be wrapped even then.
     */
    private fun closeSingleLineLiterals(line: String) {
        if (frames.lastOrNull() is Interpolation) return
        val trailingBackslashes = line.length - line.trimEnd('\\').length
        if (trailingBackslashes % 2 == 1) return
        // Only Kotlin has code in such literals, all of which is inside of the first one
        val index = if (isKotlin) 0 else frames.lastIndex
        val literal = frames.getOrNull(index) as? Literal ?: return
        while (!literal.spansLines && frames.size > index) frames.removeLast()
    }

    private fun allowsLineComment(): Boolean = when (val frame = frames.lastOrNull()) {
        null -> true
        is Interpolation -> frame.allowsComments
        else -> false
    }

    private fun isInEffect(candidate: CommentSyntax, lineIndex: Int, column: Int): Boolean =
        syntaxAt == null || syntaxAt.invoke(lineIndex, column).linePrefix == candidate.linePrefix

    private fun opensLineComment(line: String, index: Int, candidate: CommentSyntax): Boolean {
        if (!line.startsWith(candidate.linePrefix, index)) return false
        if (candidate.lineSuffix.isEmpty()) return !isUrlScheme(line, index)
        // A delimited comment only counts as a line comment when nothing follows it
        val close = line.indexOf("*/", index + candidate.linePrefix.length)
        return close >= 0 && line.startsWith(candidate.lineSuffix, close) &&
            (close + candidate.lineSuffix.length until line.length).all { line[it].isWhitespace() }
    }

    /** `https://` outside a string literal, e.g. in JSX text. */
    private fun isUrlScheme(line: String, index: Int): Boolean =
        syntax.linePrefix == "//" && URL_SCHEMES.any { line.regionMatches(index - it.length, it, 0, it.length) }

    private fun scanBlockComment(line: String, index: Int, comment: BlockComment): Int {
        var i = index
        while (i < line.length) {
            when {
                line.startsWith("*/", i) -> comment.depth--
                syntax.nestedBlockComments && line.startsWith("/*", i) -> comment.depth++
                else -> {
                    i++
                    continue
                }
            }
            i += 2
            if (comment.depth == 0) {
                frames.removeLast()
                return i
            }
        }
        return i
    }

    private fun scanLiteral(line: String, index: Int, lineIndex: Int, literal: Literal): Int {
        if (literal.escapes && line[index] == '\\') return index + 2
        if (line.startsWith(literal.terminator, index)) {
            frames.removeLast()
            previousToken = literal.terminator
            var end = index + literal.terminator.length
            if (isJvm && literal.terminator == TRIPLE_QUOTE) {
                // Kotlin: extra quotes belong to the string's content ("""say "hi"""")
                while (end < line.length && line[end] == '"') end++
            }
            return end
        }
        if (literal.interpolation && line.startsWith("\${", index)) {
            frames.addLast(Interpolation(lineIndex, allowsComments = literal.spansLines))
            previousToken = "{"
            return index + 2
        }
        return index + 1
    }

    private fun scanInterpolation(line: String, index: Int, lineIndex: Int, frame: Interpolation): Int {
        when (line[index]) {
            '{' -> frame.braceDepth++
            '}' -> if (frame.braceDepth-- == 0) {
                frames.removeLast()
                return index + 1
            }
        }
        return scanCode(line, index, lineIndex)
    }

    private fun scanCode(line: String, index: Int, lineIndex: Int): Int {
        val c = line[index]
        if (c.isWhitespace()) return index + 1
        if (c.isWordPart()) return scanWord(line, index, lineIndex)

        val multiLineDelimiter = syntax.multiLineStringDelimiters.firstOrNull { line.startsWith(it, index) }
        if (multiLineDelimiter != null) return openMultiLineLiteral(line, index, lineIndex, multiLineDelimiter)

        val literalEnd = when {
            c == '"' || (c == '\'' && syntax.singleQuotedStrings && !isApostrophe(line, index)) -> {
                frames.addLast(Literal(lineIndex, c.toString(), spansLines = isNative, interpolation = isKotlin))
                return index + 1
            }
            c == '\'' && !isJavaScript -> charLiteralEnd(line, index)
            isCStyle && line.startsWith("/*", index) -> {
                frames.addLast(BlockComment(lineIndex))
                return index + 2
            }
            isJavaScript && c == '/' -> regexLiteralEnd(line, index)
            else -> null
        }
        previousToken = if (c == '>' && index > 0 && line[index - 1] == '=') "=>" else c.toString()
        if (literalEnd == null) return index + 1
        consumedLiteral = true
        previousToken = "\""
        return literalEnd
    }

    /** `don't` outside of a string literal, i.e. in JSX text. */
    private fun isApostrophe(line: String, index: Int): Boolean =
        isJavaScript && line.getOrNull(index - 1)?.isWordPart() == true &&
            previousToken !in REGEX_PRECEDING_TOKENS && previousToken !in IMPORT_KEYWORDS

    private fun openMultiLineLiteral(line: String, index: Int, lineIndex: Int, delimiter: String): Int {
        val contentStart = index + delimiter.length
        frames.addLast(
            Literal(
                openLine = lineIndex,
                terminator = delimiter,
                // Java text blocks always start on a fresh line and support escapes; Kotlin raw strings do not
                escapes = !isJvm || line.substring(contentStart).isBlank(),
                interpolation = delimiter == "`",
            )
        )
        return contentStart
    }

    private fun scanWord(line: String, start: Int, lineIndex: Int): Int {
        var end = start
        while (end < line.length && (line[end].isWordPart() || isDigitSeparator(line, start, end))) end++
        val word = line.substring(start, end)
        previousToken = word
        return (if (isNative) openRawString(line, word, end, lineIndex) else null) ?: end
    }

    /** C++14 digit separators: `1'000'000`. */
    private fun isDigitSeparator(line: String, wordStart: Int, index: Int): Boolean =
        isNative && line[index] == '\'' && line[wordStart].isDigit() && line.getOrNull(index + 1)?.isWordPart() == true

    /** Rust `r"..."` / `br#"..."#` and C++ `R"delimiter(...)delimiter"`; returns the start of the contents. */
    private fun openRawString(line: String, prefix: String, index: Int, lineIndex: Int): Int? {
        if (prefix in RUST_RAW_PREFIXES) {
            var quote = index
            while (line.getOrNull(quote) == '#') quote++
            if (line.getOrNull(quote) != '"') return null
            frames.addLast(Literal(lineIndex, "\"" + "#".repeat(quote - index), escapes = false))
            return quote + 1
        }
        if (prefix in CPP_RAW_PREFIXES && line.getOrNull(index) == '"') {
            val paren = (index + 1..index + 1 + MAX_RAW_DELIMITER_LENGTH).firstOrNull { line.getOrNull(it) == '(' }
                ?: return null
            frames.addLast(Literal(lineIndex, ")" + line.substring(index + 1, paren) + "\"", escapes = false))
            return paren + 1
        }
        return null
    }

    /** End of a character literal at [start], or `null` for lifetimes and loop labels (`'a`, `'outer:`). */
    private fun charLiteralEnd(line: String, start: Int): Int? {
        if (line.getOrNull(start + 1) == '\\') {
            val close = line.indexOf('\'', start + 3)
            return if (close in 0..start + MAX_CHAR_ESCAPE_LENGTH) close + 1 else null
        }
        val contentLength = if (line.getOrNull(start + 1)?.isHighSurrogate() == true) 2 else 1
        return if (line.getOrNull(start + 1 + contentLength) == '\'') start + contentLength + 2 else null
    }

    /** End of a JavaScript regular expression at [start], or `null` when the slash is a division or tag. */
    private fun regexLiteralEnd(line: String, start: Int): Int? {
        val token = previousToken
        if (token != null && token !in REGEX_PRECEDING_TOKENS) return null
        if (line.getOrNull(start + 1) == '>') return null // JSX "/>"
        var inCharacterClass = false
        var i = start + 1
        while (i < line.length) {
            when (line[i]) {
                '\\' -> i++
                '[', ']' -> {
                    // From here on, the search would go like the one before
                    if (i < regexSearchEnd) return null
                    inCharacterClass = line[i] == '['
                }
                '/' -> if (!inCharacterClass) {
                    // "a\n / b // note": the would-be closing slash starts a comment, so this was a division
                    val next = line.getOrNull(i + 1)
                    if (next != '/' && next != '*') return i + 1
                    break
                }
            }
            i++
        }
        regexSearchEnd = maxOf(i, regexSearchEnd)
        return null
    }

    private fun Char.isWordPart(): Boolean = isLetterOrDigit() || this == '_' || this == '$'

    private companion object {
        const val TRIPLE_QUOTE = "\"\"\""

        /** Longest escape is `'\u{10FFFF}'`. */
        const val MAX_CHAR_ESCAPE_LENGTH = 12

        /** Limit for the delimiter of a C++ raw string. */
        const val MAX_RAW_DELIMITER_LENGTH = 16

        val RUST_RAW_PREFIXES = setOf("r", "br", "cr")
        val CPP_RAW_PREFIXES = setOf("R", "LR", "uR", "UR", "u8R")
        val URL_SCHEMES = listOf("http:", "https:", "ws:", "wss:", "ftp:", "file:")
        val IMPORT_KEYWORDS = setOf("from", "import")
        val REGEX_PRECEDING_TOKENS = setOf(
            "(", ",", "=", ":", "[", "!", "&", "|", "?", "{", "}", ";", "=>",
            "return", "typeof", "case", "in", "of", "do", "else", "void", "delete", "throw", "await", "yield",
        )
    }
}
