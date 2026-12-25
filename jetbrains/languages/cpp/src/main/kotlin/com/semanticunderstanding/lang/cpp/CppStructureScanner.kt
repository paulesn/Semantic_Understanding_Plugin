package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.SemanticBlockFactory.compactLabel

/**
 * Recognizes the structure of C and C++ source text without a compiler, an index, or IDE services.
 *
 * The scan is purely syntactic and never fails; malformed or unfinished code merely yields fewer constructs.
 */
internal object CppStructureScanner {

    private const val CONDITION_LENGTH = 40

    /** Scans the complete source [text] of a file. */
    fun scan(text: String): CppStructure {
        val stream = CppLexer.tokenize(text)
        val conditionals = CppPreprocessor.conditionals(stream)
        val selection = CppPreprocessor.select(stream.tokens, conditionals)

        val result = CppParseResult()
        val main = CppStatementParser(selection.main, result)
        main.parseFile()
        for (fragment in selection.alternatives) {
            CppStatementParser(fragment, result).parseFragment(main.contextAt(fragment.first().start))
        }

        val order = compareBy<CppConstruct>({ it.startOffset }, { -it.endOffset })
        val statements = result.constructs.sortedWith(order)
        val includeGuard = CppPreprocessor.includeGuard(stream, conditionals)
        val directives = conditionalConstructs(conditionals.filter { it !== includeGuard }) + regionConstructs(stream)
        return CppStructure(
            stream = stream,
            constructs = (statements + withoutCrossings(directives, statements)).sortedWith(order),
            functions = result.functions.sortedBy { it.startLine },
            exits = result.exits.sortedBy { it.offset },
        )
    }

    /** One construct per conditional, plus one for each of its `#elif` and `#else` sections. */
    private fun conditionalConstructs(conditionals: List<CppConditional>) = conditionals.flatMap { conditional ->
        val end = conditional.end ?: return@flatMap emptyList()

        val opening = conditional.branches.first().directive
        val whole = preprocessorConstruct(opening, end.end, end.endLine, directiveLabel(opening))
        val sections = conditional.branches.drop(1).mapIndexed { index, branch ->
            val next = conditional.branches.getOrNull(index + 2)?.directive ?: end
            preprocessorConstruct(
                opening = branch.directive,
                endOffset = next.start,
                endLine = next.line - 1,
                label = directiveLabel(branch.directive),
                details = listOf("Alternative to: ${directiveLabel(opening)}"),
                bodyLine = branch.directive.endLine,
            )
        }
        listOf(whole) + sections
    }

    /** `#pragma region <name>` ... `#pragma endregion`, also in the C#-like spelling `#region`. */
    private fun regionConstructs(stream: CppTokenStream): List<CppConstruct> {
        val regions = ArrayList<CppConstruct>()
        val open = ArrayDeque<CppDirective>()
        for (directive in stream.directives) {
            val words = if (directive.name == "pragma") directive.argument else "${directive.name} ${directive.argument}"
            when (words.substringBefore(' ')) {
                "region" -> open.addLast(directive)
                "endregion" -> {
                    val start = open.removeLastOrNull() ?: continue
                    val isPragma = start.name == "pragma"
                    regions.add(
                        preprocessorConstruct(
                            opening = start,
                            endOffset = directive.end,
                            endLine = directive.endLine,
                            label = if (isPragma) "#pragma region" else "#region",
                            explicitName = if (isPragma) start.argument.removePrefix("region").trim() else start.argument,
                        ),
                    )
                }
            }
        }
        return regions
    }

    private fun preprocessorConstruct(
        opening: CppDirective,
        endOffset: Int,
        endLine: Int,
        label: String,
        explicitName: String? = null,
        details: List<String> = emptyList(),
        bodyLine: Int? = null,
    ) = CppConstruct(
        kind = SemanticBlockKind.PREPROCESSOR,
        label = label,
        startOffset = opening.start,
        endOffset = endOffset,
        startLine = opening.line,
        endLine = endLine,
        details = details,
        bodyLine = bodyLine,
        explicitName = explicitName?.ifEmpty { null },
    )

    private fun directiveLabel(directive: CppDirective): String {
        val argument = if (directive.argument.isEmpty()) "" else " ${compactLabel(directive.argument, CONDITION_LENGTH)}"
        return "#${directive.name}$argument"
    }

    /**
     * Drops the [directives] that overlap a statement without one containing the other, for example the
     * `#ifdef __cplusplus` around the opening line of an `extern "C" {` block. Folds must be properly nested, and the
     * code structure is more useful than the conditional.
     */
    private fun withoutCrossings(
        directives: List<CppConstruct>,
        statements: List<CppConstruct>,
    ): List<CppConstruct> {
        val multiLine = statements.filter { it.endLine > it.startLine }
        val byStart = multiLine.sortedBy { it.startLine }
        val byEnd = multiLine.sortedBy { it.endLine }
        return directives.filter { directive ->
            val lines = directive.startLine..directive.endLine
            val leavesAtEnd = byStart.within(lines) { it.startLine }.any { it.endLine > directive.endLine }
            val entersAtStart = byEnd.within(lines) { it.endLine }.any { it.startLine < directive.startLine }
            !leavesAtEnd && !entersAtStart
        }
    }

    /** The part of this list, sorted by [key], whose keys lie in [lines]. */
    private inline fun List<CppConstruct>.within(
        lines: IntRange,
        crossinline key: (CppConstruct) -> Int,
    ): Sequence<CppConstruct> {
        val found = binarySearch { if (key(it) < lines.first) -1 else 1 }
        return subList(-found - 1, size).asSequence().takeWhile { key(it) <= lines.last }
    }
}
