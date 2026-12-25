package com.semanticunderstanding.lang.cpp

/**
 * Look-ahead over a sequence of tokens. Positions are token indices; every position outside the sequence reads as an
 * empty token, so callers need no bounds checks.
 *
 * @param tokens Tokens to read.
 * @param match Index of the bracket paired with the one at each index.
 */
internal open class CppTokenReader(
    protected val tokens: List<CppToken>,
    protected val match: IntArray = matchBrackets(tokens),
) {

    protected fun text(index: Int): String = if (index in tokens.indices) tokens[index].text else ""

    protected fun isIdentifier(index: Int): Boolean =
        index in tokens.indices && tokens[index].type == CppTokenType.IDENTIFIER

    /** Whether the token at [index] is an identifier that may name something. */
    protected fun isName(index: Int): Boolean = isIdentifier(index) && tokens[index].text !in CPP_KEYWORDS

    /** Source of the tokens [from] until [to] on one line; indices outside the file are ignored. */
    protected fun source(from: Int, to: Int): String =
        joinTokens(tokens.subList(from.coerceIn(0, tokens.size), to.coerceIn(from.coerceIn(0, tokens.size), tokens.size)))

    /** Like [source], leaving out the tokens in [excluded]. */
    protected fun sourceWithout(from: Int, to: Int, excluded: List<IntRange>): String =
        joinTokens((from until to).filter { index -> excluded.none { index in it } }.map(tokens::get))

    /** Index after the token or bracket group at [index]. */
    protected fun skip(index: Int): Int = when (text(index)) {
        "(", "[", "{" -> if (match[index] == NONE) index + 1 else match[index] + 1
        else -> index + 1
    }

    /** Index of the `>` closing the template argument list opened at [open], or [NONE] for a comparison. */
    protected fun closeAngle(open: Int): Int {
        val limit = minOf(tokens.size, open + MAX_TEMPLATE_ARGUMENT_TOKENS)
        var level = 1
        var index = open + 1
        while (index < limit) {
            when (text(index)) {
                "<" -> if (isIdentifier(index - 1)) level++
                ">" -> if (--level == 0) return index
                ";", ")", "]", "}" -> return NONE
            }
            index = skip(index)
        }
        return NONE
    }

    /** Index after the token, bracket group, or template argument list at [index]. */
    protected fun skipType(index: Int): Int {
        val angle = if (text(index) == "<") closeAngle(index) else NONE
        return if (angle != NONE) angle + 1 else skip(index)
    }

    /** Whether `[[` at [index] starts an attribute. */
    protected fun isAttribute(index: Int): Boolean =
        text(index) == "[" && text(index + 1) == "[" && match[index] != NONE && match[index] == match[index + 1] + 1

    /** Index after the attributes starting at [from], whose positions are added to [found]. */
    protected fun skipAttributes(from: Int, found: MutableList<IntRange>? = null): Int {
        var index = from
        while (isAttribute(index)) {
            found?.add(index..match[index])
            index = match[index] + 1
        }
        return index
    }

    /** Splits the tokens [from] until [to] at commas outside brackets and template arguments; empty for no tokens. */
    protected fun splitByComma(from: Int, to: Int): List<IntRange> {
        if (from >= to) return emptyList()
        val parts = ArrayList<IntRange>()
        var start = from
        var index = from
        while (index < to) {
            if (text(index) == ",") {
                parts.add(start until index)
                start = index + 1
            }
            index = skipType(index)
        }
        parts.add(start until to)
        return parts
    }

    /** Index after the possibly qualified name at [from], including template arguments. */
    protected fun qualifiedId(from: Int): Int {
        var index = if (text(from) == "::") from + 1 else from
        while (isIdentifier(index)) {
            index++
            if (text(index) == "<") index = skipType(index)
            if (text(index) != "::") break
            index++
            if (text(index) == "template") index++
        }
        return index
    }

    companion object {
        const val NONE: Int = -1

        /** Keeps the search for a `>` short after a `<` that is a comparison. */
        private const val MAX_TEMPLATE_ARGUMENT_TOKENS = 1000

        private val macroNameRegex = Regex("_*[A-Z][A-Z0-9_]+")

        /** Whether [name] is spelled like a macro: upper-case and at least two characters long. */
        fun isMacroName(name: String): Boolean = macroNameRegex.matches(name)

        /** Keywords that only occur at the start of a statement. */
        val STATEMENT_KEYWORDS: Set<String> = setOf(
            "if", "else", "for", "while", "do", "switch", "case", "try", "catch", "return", "co_return", "break",
            "continue", "goto",
        )
        val MEMBER_ACCESS: Set<String> = setOf(".", "->")

        /**
         * Pairs the brackets of [tokens]. An unclosed `{` is paired with the end of the tokens; other brackets without a
         * counterpart are marked with [NONE].
         */
        private fun matchBrackets(tokens: List<CppToken>): IntArray {
            val match = IntArray(tokens.size) { NONE }
            fun pair(open: Int, close: Int) {
                match[open] = close
                match[close] = open
            }

            val open = ArrayDeque<Int>()
            var openBraces = 0
            for (index in tokens.indices) {
                when (val symbol = tokens[index].text) {
                    "(", "[" -> open.addLast(index)
                    "{" -> {
                        open.addLast(index)
                        openBraces++
                    }
                    "}" -> {
                        if (openBraces == 0) continue
                        openBraces--
                        // A brace also ends parentheses that were left open inside it.
                        while (tokens[open.last()].text != "{") open.removeLast()
                        pair(open.removeLast(), index)
                    }
                    ")", "]" -> {
                        val counterpart = if (symbol == ")") "(" else "["
                        var position = open.lastIndex
                        while (position >= 0 && tokens[open[position]].text != counterpart) {
                            if (tokens[open[position]].text == "{") position = 0
                            position--
                        }
                        if (position < 0) continue
                        while (open.size > position + 1) open.removeLast()
                        pair(open.removeLast(), index)
                    }
                }
            }
            for (index in open) if (tokens[index].text == "{") match[index] = tokens.size
            return match
        }
    }
}
