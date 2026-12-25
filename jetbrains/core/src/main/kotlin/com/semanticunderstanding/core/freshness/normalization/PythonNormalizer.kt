package com.semanticunderstanding.core.freshness.normalization

/** Normalizes Python, where line breaks and indentation matter outside of brackets. */
internal class PythonNormalizer(tokens: List<CodeToken>) : CodeNormalizer(tokens) {

    /** Indentation of the current statement and the ones around it. */
    private val indentations = ArrayDeque<Int>()
    private var statementStart = 0
    private var isInDocstring = false

    override fun visit(index: Int, token: CodeToken) {
        val indentation = indentationOfStatement(index, token)
        if (indentation != null) {
            isInDocstring = isDocstring(index)
            if (!isInDocstring) startStatement(index, indentation)
        }
        if (!isInDocstring) super.visit(index, token)
    }

    /** How far the statement starting with the [token] at [index] is indented, or `null` if none starts there. */
    private fun indentationOfStatement(index: Int, token: CodeToken): Int? {
        if (token.parent != null || token.pair?.close == index) return null
        val current = indentations.lastOrNull() ?: 0
        if (at(index - 1) == ";") return token.indentation ?: current
        // `if done: return`
        val isSuite = at(index - 1) == ":" && at(statementStart) in COMPOUND_STATEMENTS
        return token.indentation ?: if (isSuite) current + 1 else null
    }

    /** Whether the statement starting at [start] is nothing but a string, i.e. a comment on the code around it. */
    private fun isDocstring(start: Int): Boolean {
        val literal = if (isPrefix(start)) start + 1 else start
        return at(literal) == LITERAL && endsStatement(literal + 1)
    }

    /** Whether the token at [index] is the prefix of a string literal, such as `rb`. */
    private fun isPrefix(index: Int): Boolean =
        isWord(index) && at(index).length <= 2 && at(index + 1) == LITERAL && !tokens[index + 1].isSpaced

    private fun endsStatement(index: Int): Boolean = index >= tokens.size || startsLine(index) || at(index) == ";"

    /** Separates the statement at [index] from the previous one, and marks where a block starts or ends in between. */
    private fun startStatement(index: Int, indentation: Int) {
        val separator = StringBuilder("\n")
        while ((indentations.lastOrNull() ?: 0) > indentation) {
            indentations.removeLast()
            separator.append('<')
        }
        if (indentations.lastOrNull() != indentation) {
            if (indentations.isNotEmpty()) separator.append('>')
            indentations.addLast(indentation)
        }
        if (index > 0) append(separator.toString())
        statementStart = index
    }

    override fun visitLiteral(index: Int, text: String) {
        val isRaw = isPrefix(index - 1) && at(index - 1).contains('r', ignoreCase = true)
        append(withDoubleQuotes(text, isRaw))
    }

    override fun isRedundant(index: Int, token: CodeToken): Boolean =
        (token.code == ";" && token.parent == null) || super.isRedundant(index, token)

    /** Parentheses around a whole expression, without which it could not be wrapped. */
    override fun isRedundantPair(pair: BracketPair, close: Int): Boolean {
        if (pair.bracket != "(" || close == pair.open + 1 || tokens[pair.open].parent != null) return false
        val before = at(pair.open - 1)
        val after = at(close + 1)
        val isAtEnd = endsStatement(close + 1)
        val statement = at(statementStart)
        if (statement == "assert") {
            return !pair.isList && if (before == "assert") isAtEnd || after == "," else before == "," && isAtEnd
        }
        val isWhole = before in WRAPPING_KEYWORDS ||
            (before == "in" && (statement == "for" || statement == "async")) ||
            // An assignment, but no comparison
            (before == "=" && at(pair.open - 2) !in COMPARISON_STARTS)
        return isWhole && (isAtEnd || after == ":")
    }

    override fun isTrailingComma(index: Int): Boolean {
        val pair = tokens.getOrNull(index + 1)?.pair
        // `(a,)` is a tuple, and `a[b,]` is indexed by one
        val isTuple = pair != null && pair.bracket != "{" && !pair.isList &&
            isAttached(pair, OPERATORS) == (pair.bracket == "[")
        return !isTuple && super.isTrailingComma(index)
    }

    private companion object {
        /** Words before parentheses that contain an expression instead of arguments. */
        val OPERATORS = setOfTokens(
            "and as assert await case del elif else except for if in is lambda match not or raise return while with yield",
        )

        /** Words before an expression that Black parenthesizes to wrap it. */
        val WRAPPING_KEYWORDS = setOfTokens("del elif if import return while with yield")

        /** First words of statements that contain others. */
        val COMPOUND_STATEMENTS =
            setOfTokens("async case class def elif else except finally for if match try while with")

        val COMPARISON_STARTS = setOf("=", "<", ">")
    }
}
