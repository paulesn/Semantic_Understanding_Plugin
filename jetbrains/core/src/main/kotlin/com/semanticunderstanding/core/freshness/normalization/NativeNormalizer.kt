package com.semanticunderstanding.core.freshness.normalization

/** Normalizes Rust, C, and C++, which share a comment syntax. */
internal class NativeNormalizer(tokens: List<CodeToken>) : CodeNormalizer(tokens) {

    private var isInDirective = false

    override fun visit(index: Int, token: CodeToken) {
        separateDirective(index, token)
        super.visit(index, token)
        // rustfmt drops the comma after `=> { ... }`, but adds one when it removes the braces
        val opening = token.pair?.open ?: 0
        if (token.code == "}" && at(opening - 1) == "=>" && !endsList(index + 1) && at(index + 1) != ",") append(",")
    }

    /** Marks the end of preprocessor directives, and `#define F (x)` as opposed to `#define F(x)`. */
    private fun separateDirective(index: Int, token: CodeToken) {
        if (startsLine(index)) {
            if (isInDirective) append("")
            isInDirective = token.code == "#" && at(index + 1) in DIRECTIVES
        } else if (isInDirective && token.code == "(" && token.isSpaced && at(index - 2) == "define") {
            append(" ")
        }
    }

    /** clang-format breaks long strings into several literals. */
    override fun visitLiteral(index: Int, text: String) {
        val isContinued = isString(index) && isString(index + 1)
        val continuesPrevious = isString(index) && isString(index - 1)
        val start = if (continuesPrevious) 1 else 0
        append(text.substring(start, if (isContinued) text.lastIndex else text.length), isSeparate = !continuesPrevious)
    }

    private fun isString(index: Int): Boolean {
        val text = tokens.getOrNull(index)?.literal ?: return false
        return text.length > 1 && text.startsWith(LITERAL) && text.endsWith(LITERAL)
    }

    override fun isRedundant(index: Int, token: CodeToken): Boolean =
        if (token.code == ";") isBehindLastJump(index) else super.isRedundant(index, token)

    /** rustfmt ends `return a` with a semicolon even if nothing follows in the block. */
    private fun isBehindLastJump(index: Int): Boolean = at(index + 1) == "}" && isBehind(index, JUMPS, STATEMENT_ENDS)

    /** The braces around a match arm or closure that consists of a single expression. */
    override fun isRedundantPair(pair: BracketPair, close: Int): Boolean {
        val before = at(pair.open - 1)
        return pair.bracket == "{" && (before == "=>" || before == "|") && !pair.hasSemicolon && close > pair.open + 1
    }

    override fun isTrailingComma(index: Int): Boolean {
        // rustfmt puts a comma between a `where` clause and the body
        if (at(index + 1) == "{") return isBehind(index, WHERE, CLAUSE_ENDS)
        val pair = tokens.getOrNull(index + 1)?.pair
        // `$($name:expr,)*` in the pattern of a macro
        if (pair != null && at(pair.open - 1) == "$") return false
        val isTuple = pair?.bracket == "(" && !pair.isList && !isAttached(pair, RUST_OPERATORS)
        return !isTuple && super.isTrailingComma(index)
    }

    /** Whether one of the [words] precedes [index] within the same brackets, and none of the [ends] in between. */
    private fun isBehind(index: Int, words: Set<String>, ends: Set<String>): Boolean {
        val first = (tokens[index].parent?.open ?: -1) + 1
        var i = index - 1
        while (i >= first) {
            // Skips what is in nested brackets
            i = tokens[i].pair?.open ?: i
            if (at(i) in words) return true
            if (at(i) in ends) return false
            i--
        }
        return false
    }

    private companion object {
        /** Words before parentheses that contain a tuple instead of arguments. */
        val RUST_OPERATORS = setOfTokens("as break else for if in let match mut ref return where while")

        val WHERE = setOf("where")
        val CLAUSE_ENDS = setOf("{", ";")
        val JUMPS = setOfTokens("break continue return")
        val STATEMENT_ENDS = setOf(";")

        /** Preprocessor directives, which end with the line. */
        val DIRECTIVES = setOfTokens(
            "define elif elifdef elifndef else embed endif error if ifdef ifndef include include_next line pragma undef " +
                "warning",
        )
    }
}
