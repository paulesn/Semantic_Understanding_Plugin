package com.semanticunderstanding.core.freshness.normalization

/** Normalizes languages in which a line break may end a statement as well as a semicolon. */
internal abstract class ScriptNormalizer(tokens: List<CodeToken>) : CodeNormalizer(tokens) {

    /** Whether a line starting with [code] starts a statement although the previous one could go on with it. */
    protected abstract fun startsStatement(code: String): Boolean

    override fun visit(index: Int, token: CodeToken) {
        if (isStatementAfterLineBreak(index, token)) append(";")
        super.visit(index, token)
    }

    private fun isStatementAfterLineBreak(index: Int, token: CodeToken): Boolean {
        val parent = token.parent
        if (index == 0 || !startsLine(index) || (parent != null && parent.bracket != "{")) return false
        // Something ends here anyway
        if (token.code == ";" || token.pair?.close == index) return false
        return isJump(index - 1) || (startsStatement(token.code) && endsOperand(index - 1))
    }

    /** Whether the token at [index] may be the last one of an expression. */
    protected open fun endsOperand(index: Int): Boolean =
        if (isWord(index)) at(index) !in OPERATORS else at(index) in OPERAND_ENDS && !endsCondition(index)

    override fun isRedundant(index: Int, token: CodeToken): Boolean =
        if (token.code == ";") isRedundantSemicolon(index, token) else super.isRedundant(index, token)

    /** Whether the statement would also end without the semicolon at [index]. */
    private fun isRedundantSemicolon(index: Int, token: CodeToken): Boolean {
        val previous = at(index - 1)
        // `for (;;)`, `if (a); else;`
        if (token.parent?.bracket == "(" || previous == "else" || previous == "do" || endsCondition(index - 1)) return false
        val next = tokens.getOrNull(index + 1)
        if (next == null || next.code == "}" || previous == "{") return true
        // `` `...` `` and `/.../` could continue the statement, too
        val isContinuation = next.code in CONTINUATIONS || next.literal?.first() == '`' || next.literal?.first() == '/'
        return !isJump(index - 1) && !isContinuation
    }

    /** Whether the token at [index] is a `return` or the like, or its label (`return@forEach`). */
    private fun isJump(index: Int): Boolean = at(if (at(index - 1) == "@") index - 2 else index) in JUMPS

    /** Whether the token at [index] ends `if (...)`, `while (...)`, or `for (...)`, so that a statement has to follow. */
    private fun endsCondition(index: Int): Boolean {
        val pair = tokens.getOrNull(index)?.pair?.takeIf { it.close == index } ?: return false
        return at(pair.open - 1) in CONDITION_KEYWORDS && at(pair.open - 2) != "."
    }

    protected companion object {
        /** Words that an operand or a statement follows, so that parentheses behind them do not contain arguments. */
        val OPERATORS = setOfTokens(
            "as await by case default delete do else extends if in instanceof is keyof new return satisfies throw typeof " +
                "void when while yield",
        )

        /** Words that end a statement if a line break or semicolon follows, although an expression may do so. */
        private val JUMPS = setOfTokens("break continue return yield")

        /** Tokens that would continue the statement in front of them if there was no semicolon. */
        private val CONTINUATIONS = setOfTokens("( [ { + - ++ -- * / .")

        private val OPERAND_ENDS = setOf(LITERAL, ")", "]", "}", "!!", "++", "--")
        private val CONDITION_KEYWORDS = setOf("if", "while", "for")
    }
}

/** Normalizes Kotlin. */
internal class KotlinNormalizer(tokens: List<CodeToken>) : ScriptNormalizer(tokens) {

    override fun startsStatement(code: String): Boolean = code in STATEMENT_STARTS

    /** The name of an infix function (`a or b`) does not end an expression. */
    override fun endsOperand(index: Int): Boolean {
        // Behind an operand on the same line, every other word is such a name
        var first = index
        while (isWord(first) && !startsLine(first) && super.endsOperand(first - 1)) first--
        return super.endsOperand(index) && (index - first) % 2 == 0
    }

    override fun visitLiteral(index: Int, text: String) {
        val lines = text.split('\n')
        val isTrimmed = lines.size > 1 && text.startsWith(TRIPLE_QUOTE) && when (at(index + 2)) {
            "trimMargin" -> true
            // Text behind the opening quotes counts as a line without indentation
            "trimIndent" -> lines.first().trim() == TRIPLE_QUOTE
            else -> false
        }
        when {
            !isTrimmed -> append(text)
            // Only closing quotes on the last line do not count as content
            lines.last().trim() == TRIPLE_QUOTE -> append(withoutCommonIndentation(lines.dropLast(1)) + "\n" + TRIPLE_QUOTE)
            else -> append(withoutCommonIndentation(lines))
        }
    }

    private companion object {
        const val TRIPLE_QUOTE = "\"\"\""
        val STATEMENT_STARTS = setOf("(", "[", "+", "-", "++", "--")
    }
}

/** Normalizes JavaScript and TypeScript including JSX, in which white space next to tags and braces is ignored, too. */
internal class JavaScriptNormalizer(tokens: List<CodeToken>) : ScriptNormalizer(tokens) {

    override fun startsStatement(code: String): Boolean = code == "++" || code == "--"

    override fun visitLiteral(index: Int, text: String) {
        val parent = tokens[index].parent
        val isJsxSpace = isSpace(index) && parent?.close?.let { isRedundantPair(parent, it) } == true
        // What is between two `${...}` may have quotes at both ends, too
        val isPart = at(index - 1) == "}" && !tokens[index].isSpaced
        if (!isJsxSpace) append(if (isPart) text else withDoubleQuotes(text))
    }

    private fun isSpace(index: Int): Boolean =
        tokens.getOrNull(index)?.literal?.toString().let { it == "\" \"" || it == "' '" }

    override fun isRedundant(index: Int, token: CodeToken): Boolean {
        val isTypeOperator = token.code == "|" || token.code == "&"
        return if (isTypeOperator) isLeadingOperator(index) else super.isRedundant(index, token)
    }

    /** Whether nothing precedes the `|` or `&` at [index], which is how Prettier wraps `type A = B | C`. */
    private fun isLeadingOperator(index: Int): Boolean = at(index - 1).let { it in OPERAND_STARTS || it in OPERATORS }

    /**
     * The braces of a comment between JSX tags. In front of text, they are not redundant because they could be anything there,
     * but nothing else is on their lines.
     */
    override fun belongsToComment(index: Int): Boolean {
        val pair = tokens[index].pair?.takeIf { it.bracket == "{" && it.close == it.open + 1 } ?: return false
        val next = pair.open + 2
        return tokens[pair.open + 1].isBehindComment && startsLine(pair.open) && (next >= tokens.size || startsLine(next))
    }

    override fun isRedundantPair(pair: BracketPair, close: Int): Boolean = when (pair.bracket) {
        "(" -> close > pair.open + 1 && isRedundantParenthesis(pair, close)
        "{" -> isJsxSpace(pair, close)
        else -> false
    }

    /** `{" "}`, by which Prettier preserves a space at the end of a line, or the braces of a comment between JSX tags. */
    private fun isJsxSpace(pair: BracketPair, close: Int): Boolean {
        if (close == pair.open + 2) return isSpace(pair.open + 1)
        val before = at(pair.open - 1)
        val after = at(close + 1)
        val isBetweenTags = after == "<" || (after == "{" && (before == ">" || before == "}"))
        return close == pair.open + 1 && (pair.open == 0 || isBetweenTags)
    }

    private fun isRedundantParenthesis(pair: BracketPair, close: Int): Boolean {
        val before = at(pair.open - 1)
        val first = at(pair.open + 1)
        val after = at(close + 1)
        return when {
            // `(a) => b`
            close == pair.open + 2 && isWord(pair.open + 1) && after == "=>" -> true
            // `a ? (b) : c`
            before == "?" && after == ":" -> true
            // `(<div></div>)`
            first == "<" && at(close - 1) == ">" && !isAttached(pair, OPERATORS) -> true
            before == "return" || before == "throw" || (before == "=>" && first != "{") ->
                !pair.isList && endsExpression(close + 1)
            else -> false
        }
    }

    /** Whether an expression ends in front of the token at [index]. */
    private fun endsExpression(index: Int): Boolean {
        val isNextStatement = startsLine(index) && isWord(index) && at(index) !in BINARY_OPERATORS
        return index >= tokens.size || at(index) in EXPRESSION_ENDS || isNextStatement
    }

    private companion object {
        val OPERAND_STARTS = setOfTokens("= : ( < , [ { => ?")
        val EXPRESSION_ENDS = setOfTokens(", ; ) ] }")
        val BINARY_OPERATORS = setOf("as", "in", "instanceof", "satisfies")
    }
}
