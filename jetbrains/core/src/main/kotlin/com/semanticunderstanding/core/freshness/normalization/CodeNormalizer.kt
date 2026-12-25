package com.semanticunderstanding.core.freshness.normalization

import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * Reduces code to what matters to the program: its tokens, one per line. White space, line breaks, and comments are left
 * out, and so is the punctuation that formatters add or remove when they wrap code, which depends on the language.
 */
internal open class CodeNormalizer(protected val tokens: List<CodeToken>) {

    private val result = StringBuilder()
    private val codeLines = mutableSetOf<Int>()

    /** Returns the normalized code. May be called once. */
    fun normalize(): String {
        for ((index, token) in tokens.withIndex()) {
            val length = result.length
            visit(index, token)
            val isCode = result.length > length && !isRedundant(index, token) && !belongsToComment(index)
            if (isCode) codeLines += token.line..token.lastLine
        }
        return result.toString()
    }

    /** Adds what the [token] at [index] contributes to the result. */
    protected open fun visit(index: Int, token: CodeToken) {
        if (token.literal != null) {
            visitLiteral(index, token.literal.toString())
        } else if (!isRedundant(index, token)) {
            append(token.code)
        }
    }

    protected open fun visitLiteral(index: Int, text: String) = append(text)

    /** Whether the token at [index], although part of the result, is on its line only because of a comment. */
    protected open fun belongsToComment(index: Int): Boolean = false

    /** Adds [text] to the result, by default as a token of its own. */
    protected fun append(text: String, isSeparate: Boolean = true) {
        if (isSeparate && result.isNotEmpty()) result.append('\n')
        result.append(text)
    }

    /** Whether the word or symbol at [index] could be missing without changing the program. */
    protected open fun isRedundant(index: Int, token: CodeToken): Boolean =
        if (token.code == ",") isTrailingComma(index) else token.pair?.let(::isRedundant) == true

    private fun isRedundant(pair: BracketPair): Boolean = pair.close?.let { isRedundantPair(pair, it) } == true

    /** Whether the brackets of [pair], which end at [close], could be missing without changing the program. */
    protected open fun isRedundantPair(pair: BracketPair, close: Int): Boolean = false

    protected open fun isTrailingComma(index: Int): Boolean {
        // `[a, , b]` and `[, ]` have empty elements
        val isEmptyElement = index == 0 || at(index - 1) == "," || tokens[index - 1].pair?.open == index - 1
        return !isEmptyElement && at(index + 1) in LIST_ENDS
    }

    /** Whether a list ends in front of the token at [index]. */
    protected fun endsList(index: Int): Boolean = index >= tokens.size || at(index) in LIST_ENDS

    /** The word or symbol at [index], [LITERAL], or an empty string outside of the code. */
    protected fun at(index: Int): String = tokens.getOrNull(index)?.code.orEmpty()

    /** Whether the token at [index] is the first one of a line that does not continue the previous one. */
    protected fun startsLine(index: Int): Boolean = tokens.getOrNull(index)?.indentation != null

    protected fun isWord(index: Int): Boolean = tokens.getOrNull(index)?.isWord == true

    /** Whether brackets belong to what is in front of them, like those of a call. They do not after [operators]. */
    protected fun isAttached(pair: BracketPair, operators: Set<String>): Boolean {
        val before = at(pair.open - 1)
        if (isWord(pair.open - 1)) return before !in operators || at(pair.open - 2) == "."
        return before == ")" || before == "]" || before == ">" || before == "!"
    }

    companion object {
        /** What a trailing comma may precede. `;` ends the constants of an enum, `->` the conditions of a `when` branch. */
        private val LIST_ENDS = setOf(")", "]", "}", ">", ";", "->")

        private val escapeOrQuoteRegex = Regex("""\\[\s\S]|"""")

        /**
         * Returns what [lines] of code mean to the program, so that two versions which differ only in formatting or
         * comments give the same result. The result is not meant to be read or compiled.
         */
        fun normalize(lines: List<String>, syntax: CommentSyntax): String = normalizerFor(lines, syntax).normalize()

        /**
         * Returns the positions of those [lines] that contain code. All others are blank or contain nothing but comments, or
         * punctuation added by a formatter.
         */
        fun codeLines(lines: List<String>, syntax: CommentSyntax): Set<Int> =
            normalizerFor(lines, syntax).apply { normalize() }.codeLines

        private fun normalizerFor(lines: List<String>, syntax: CommentSyntax): CodeNormalizer {
            val tokens = CodeTokenizer.tokenize(lines, syntax)
            return when {
                syntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE -> PythonNormalizer(tokens)
                syntax.singleQuotedStrings -> JavaScriptNormalizer(tokens)
                syntax.unicodeEscapes -> JavaNormalizer(tokens)
                syntax.multiLineStringDelimiters.isNotEmpty() -> KotlinNormalizer(tokens)
                else -> NativeNormalizer(tokens)
            }
        }

        /** Creates a set of the tokens in [text], which are separated by spaces. */
        internal fun setOfTokens(text: String): Set<String> = text.split(' ').toSet()

        /**
         * Text of a string [literal] with `'` or `"` delimiters in the form with `"`, which Black and Prettier prefer.
         * Backslashes belong to the content of a [raw][isRaw] one.
         */
        internal fun withDoubleQuotes(literal: String, isRaw: Boolean = false): String {
            if (literal.startsWith("'''")) return "\"\"\"" + literal.drop(3).dropLast(3) + "\"\"\""
            val quote = literal[0]
            val isQuoted = (quote == '\'' || quote == '"') && literal.length > 1 && literal.endsWith(quote)
            if (!isQuoted || literal.startsWith("\"\"\"")) return literal
            val content = literal.substring(1, literal.lastIndex)
            if (isRaw) return "\"$content\""
            val escaped = content.replace(escapeOrQuoteRegex) { match ->
                when (match.value) {
                    "\\'" -> "'"
                    "\"" -> "\\\""
                    else -> match.value
                }
            }
            return "\"$escaped\""
        }

        /** Removes the indentation that all [lines] of a `"""` literal but the first one have in common. */
        internal fun withoutCommonIndentation(lines: List<String>): String {
            val width = lines.drop(1).filter { it.isNotBlank() }.minOfOrNull { it.length - it.trimStart().length } ?: 0
            return lines.withIndex().joinToString("\n") { (index, line) ->
                when {
                    index == 0 -> line
                    line.isBlank() -> ""
                    else -> line.substring(width)
                }
            }
        }
    }
}

/** Normalizes Java. The common indentation of a text block is not part of its content. */
internal class JavaNormalizer(tokens: List<CodeToken>) : CodeNormalizer(tokens) {

    override fun visitLiteral(index: Int, text: String) =
        append(if (text.startsWith("\"\"\"")) withoutCommonIndentation(text.split('\n')) else text)
}
