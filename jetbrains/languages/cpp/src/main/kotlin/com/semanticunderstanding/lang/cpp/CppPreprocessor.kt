package com.semanticunderstanding.lang.cpp

/**
 * One section of a conditional: an `#if`, `#elif`, or `#else` and the code tokens up to the next section.
 *
 * @property directive Directive opening the section.
 * @property tokens Indices of the section's tokens in the file's token list.
 */
internal class CppBranch(val directive: CppDirective, val tokens: IntRange)

/** A complete `#if ... #endif`; [end] is `null` while the closing directive has not been written yet. */
internal class CppConditional(val branches: List<CppBranch>, val end: CppDirective?)

/**
 * Code tokens as seen by the statement parser.
 *
 * @property main Tokens forming one consistent program.
 * @property alternatives Remaining fragments, in source order: branches that would repeat a construct already
 *   opened or closed by an earlier branch of the same conditional.
 */
internal class CppTokenSelection(val main: List<CppToken>, val alternatives: List<List<CppToken>>)

/** Interprets preprocessor conditionals without evaluating them. */
internal object CppPreprocessor {

    private val opening = setOf("if", "ifdef", "ifndef")
    private val continuing = setOf("elif", "elifdef", "elifndef", "else")

    /** Returns the conditionals of [stream]; enclosing ones precede the ones nested in them. */
    fun conditionals(stream: CppTokenStream): List<CppConditional> {
        class Open(val position: Int, val sections: MutableList<CppDirective>)

        val found = ArrayList<Pair<Int, CppConditional>>()
        val stack = ArrayDeque<Open>()

        fun close(open: Open, end: CppDirective?) {
            val branches = open.sections.mapIndexed { index, directive ->
                val next = open.sections.getOrNull(index + 1) ?: end
                CppBranch(directive, directive.tokenIndex until (next?.tokenIndex ?: stream.tokens.size))
            }
            found.add(open.position to CppConditional(branches, end))
        }

        stream.directives.forEachIndexed { position, directive ->
            when (directive.name) {
                in opening -> stack.addLast(Open(position, mutableListOf(directive)))
                in continuing -> stack.lastOrNull()?.sections?.add(directive)
                "endif" -> stack.removeLastOrNull()?.let { close(it, directive) }
            }
        }
        while (stack.isNotEmpty()) close(stack.removeLast(), end = null)
        return found.sortedBy { it.first }.map { it.second }
    }

    /**
     * Selects the tokens to parse. Branches consisting of whole statements all take part. When several branches of a
     * conditional are mere fragments, such as two alternative `if (...) {` lines sharing one closing brace, only the
     * first one does, because keeping all of them would unbalance the rest of the file.
     */
    fun select(tokens: List<CppToken>, conditionals: List<CppConditional>): CppTokenSelection {
        val isDropped = BooleanArray(tokens.size)
        val alternatives = ArrayList<List<CppToken>>()
        // Inner conditionals first, so that outer branches are judged by what is left of them.
        for (conditional in conditionals.asReversed()) {
            val fragments = conditional.branches.filter { !isSelfContained(tokens, it.tokens, isDropped) }
            val kept = fragments.firstOrNull { !isDisabled(it.directive) }
            for (fragment in fragments) {
                if (fragment === kept) continue
                alternatives.add(fragment.tokens.filter { !isDropped[it] }.map(tokens::get))
                for (index in fragment.tokens) isDropped[index] = true
            }
        }
        dropExclusiveOpenings(tokens, conditionals, isDropped, alternatives)
        return CppTokenSelection(
            main = if (alternatives.isEmpty()) tokens else tokens.filterIndexed { index, _ -> !isDropped[index] },
            alternatives = alternatives.sortedBy { it.first().start },
        )
    }

    /**
     * Balances files that spell alternatives as separate conditionals, in which case nothing says that they exclude
     * each other:
     *
     *     #ifdef UNIX
     *         if (error != EAGAIN) {
     *     #endif
     *     #ifdef WINDOWS
     *         if (error != WSAEWOULDBLOCK) {
     *     #endif
     *
     * As long as braces are missing at the end of the file, all but the first of such adjacent openings are dropped.
     */
    private fun dropExclusiveOpenings(
        tokens: List<CppToken>,
        conditionals: List<CppConditional>,
        isDropped: BooleanArray,
        alternatives: MutableList<List<CppToken>>,
    ) {
        fun openedBraces(range: IntRange): Int = range.sumOf { index ->
            if (isDropped[index]) 0 else BRACE_LEVELS[tokens[index].text] ?: 0
        }

        var missing = openedBraces(tokens.indices)
        var previousOpening: CppConditional? = null
        for (conditional in conditionals) {
            if (missing <= 0) return
            val range = conditional.branches.singleOrNull()?.tokens ?: continue
            val opened = openedBraces(range)
            if (opened <= 0) continue
            if (previousOpening?.end?.tokenIndex == range.first && opened <= missing) {
                alternatives.add(range.filter { !isDropped[it] }.map(tokens::get))
                for (index in range) isDropped[index] = true
                missing -= opened
            }
            previousOpening = conditional
        }
    }

    private val BRACE_LEVELS = mapOf("{" to 1, "}" to -1)

    /**
     * Returns the one of [conditionals] that is an include guard, i.e. the file starts with `#ifndef X` and `#define X`,
     * and ends with the matching `#endif`.
     */
    fun includeGuard(stream: CppTokenStream, conditionals: List<CppConditional>): CppConditional? {
        val directives = stream.directives.filterNot { it.name == "pragma" && it.argument == "once" }
        val conditional = conditionals.firstOrNull() ?: return null
        val opening = conditional.branches.first().directive
        if (conditional.branches.size > 1 || directives.size < 3 || directives.first() !== opening) return null
        if (directives.last() !== conditional.end) return null
        if (opening.tokenIndex != 0 || conditional.end.tokenIndex != stream.tokens.size) return null

        val guard = when (opening.name) {
            "ifndef" -> opening.argument
            "if" -> notDefinedRegex.matchEntire(opening.argument)?.groupValues?.get(1)
            else -> null
        }
        val definition = directives[1]
        val isDefined = definition.name == "define" && definition.tokenIndex == 0 &&
            definition.argument.substringBefore(' ') == guard
        return if (isDefined) conditional else null
    }

    private val notDefinedRegex = Regex("""!\s*defined\s*\(?\s*(\w+)\s*\)?""")

    private fun isDisabled(directive: CppDirective): Boolean =
        directive.name != "else" && (directive.argument == "0" || directive.argument == "false")

    private fun isSelfContained(tokens: List<CppToken>, range: IntRange, isDropped: BooleanArray): Boolean {
        var braces = 0
        var others = 0
        var last: CppToken? = null
        for (index in range) {
            if (isDropped[index]) continue
            val token = tokens[index]
            when (token.text) {
                "{" -> braces++
                "}" -> braces--
                "(", "[" -> others++
                ")", "]" -> others--
            }
            if (braces < 0 || others < 0) return false
            last = token
        }
        return braces == 0 && others == 0 && (last == null || last.text == ";" || last.text == "}")
    }
}
