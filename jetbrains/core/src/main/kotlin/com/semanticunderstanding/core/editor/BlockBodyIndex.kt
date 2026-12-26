package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentInsertionMode
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax

/**
 * Tells the body fold of a block apart from folds of code that merely ends on the same line.
 *
 * Without closing braces, a Python function ends together with whatever its last statement is:
 * ```
 * def defaults():
 *     return {        # folding this dict must not collapse the whole function
 *         "a": 1,
 *     }
 * ```
 * The same happens in brace languages when several closing brackets share a line.
 */
class BlockBodyIndex(lines: List<String>, private val syntax: CommentSyntax) {

    private val code = CommentScanner.scan(lines, syntax).mapIndexed { line, scanned ->
        if (jsxCommentRegex.matches(lines[line])) "" else scanned.code
    }

    /** For each line, the earlier lines holding the brackets that are closed on it, outermost first. */
    private val openLinesByCloseLine: Map<Int, List<Int>> = buildMap<Int, MutableList<Int>> {
        val open = ArrayDeque<Int>()
        for ((index, line) in code.withIndex()) {
            for (c in line) {
                when (c) {
                    '(', '[', '{' -> open.addLast(index)
                    ')', ']', '}' -> {
                        val openLine = open.removeLastOrNull() ?: continue
                        if (openLine < index) getOrPut(index) { mutableListOf() }.add(0, openLine)
                    }
                }
            }
        }
    }

    /**
     * Returns the last line of [block]'s header, i.e. the line its body opens on, or `null` if it cannot be
     * determined. An editor fold collapsing the block's body starts on or before this line.
     */
    fun bodyOpenLine(block: SemanticBlock): Int? {
        if (block.startLine !in code.indices || block.endLine !in code.indices) return null
        if (syntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE) {
            suiteColonLine(block)?.let { return it }
        }
        val lastOpened = openLinesByCloseLine[block.endLine]?.firstOrNull { it >= block.startLine }
        // The body of `catch (...) {` in front of `} finally {` is closed on the line after the block. What is closed on its
        // last line then is only the last statement in there.
        val header = headerLines(block)
        if (lastOpened in header) return lastOpened
        return openLinesByCloseLine[block.endLine + 1]?.firstOrNull { it in header } ?: lastOpened
    }

    /**
     * Returns the lines of [block]'s header next to which an arrow stands for the whole block: its first code after comments
     * and annotations, and the one its first body opens on if the header is wrapped, such as `) {`. Unlike [bodyOpenLine],
     * that is the body of the `if` rather than of its `else`. What is between them, such as parameters, does not count.
     */
    fun headerLines(block: SemanticBlock): List<Int> {
        if (block.startLine !in code.indices || block.endLine !in code.indices) return emptyList()
        val first = firstCodeLine(block.startLine..block.endLine) ?: return emptyList()
        val last = if (syntax.docInsertionMode == CommentInsertionMode.INSIDE_BODY_FIRST_LINE) {
            suiteColonLine(block)
        } else {
            wrappedBraceLine(first, block.endLine)
        }
        return listOfNotNull(first, last).distinct()
    }

    /** The line with the brace that opens the body of a header starting on [firstLine], unless it is that line itself. */
    private fun wrappedBraceLine(firstLine: Int, endLine: Int): Int? {
        var line = firstLine
        while (true) {
            if (firstOpenBracket(line) == null) {
                // The header may go on, up to a brace that has a line of its own
                if (code[line].trimEnd().lastOrNull() in STATEMENT_ENDS || ++line > endLine) return null
                if (code[line].trimStart().startsWith('{') && firstOpenBracket(line) != null) return line
            } else {
                // Behind a condition, parameters, or arguments
                line = lineClosing(line, endLine) ?: return null
                if (opensBody(line)) return line
            }
        }
    }

    /** Whether [line] ends within a body, as opposed to a type in braces such as `): Promise<{`. */
    private fun opensBody(line: Int): Boolean = firstOpenBracket(line) == '{' && !openedTypeRegex.containsMatchIn(code[line])

    /** The first bracket on [line] that is not closed there. */
    private fun firstOpenBracket(line: Int): Char? {
        val open = ArrayDeque<Char>()
        for (c in code[line]) {
            when (c) {
                '(', '[', '{' -> open.addLast(c)
                ')', ']', '}' -> open.removeLastOrNull()
            }
        }
        return open.firstOrNull()
    }

    /**
     * Columns on [line] where a block can be folded if other folds are in the way at its start: behind the brackets closing
     * a preceding block, as in `} catch (...) {`, and at the last bracket opened, as in `run(first, () => {`.
     */
    fun foldableColumns(line: Int): List<Int> {
        val text = code.getOrNull(line) ?: return emptyList()
        return listOfNotNull(
            closingBracketsRegex.matchAt(text, 0)?.value?.length,
            text.indexOfLast { it in "([{" }.takeIf { it >= 0 },
        )
    }

    /** Whether [lines] hold nothing but comments and blank lines. */
    fun isOnlyComments(lines: IntRange): Boolean = lines.all { code.getOrNull(it)?.isBlank() == true }

    /** The line up to [endLine] that closes the first bracket left open on [line], unless that opens a body. */
    private fun lineClosing(line: Int, endLine: Int): Int? {
        if (opensBody(line)) return null
        var depth = 0
        for (index in line..endLine) {
            for (c in code[index]) {
                when (c) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> if (depth > 0 && --depth == 0 && index > line) return index
                }
            }
        }
        return null
    }

    private fun firstCodeLine(lines: IntRange): Int? {
        var line = lines.first
        var column = 0
        while (line <= lines.last) {
            val text = code[line]
            while (column < text.length && text[column].isWhitespace()) column++
            if (column >= text.length) {
                line++
                column = 0
                continue
            }
            val annotation = annotationRegex.matchAt(text, column) ?: return line
            // Arguments may follow, which may wrap
            var depth = if (annotation.value.endsWith('[')) 1 else 0
            column = annotation.range.last + 1
            while (depth > 0 || code[line].getOrNull(column) == '(') {
                when (code[line].getOrNull(column++)) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                    null -> {
                        if (++line > lines.last) return null
                        column = 0
                    }
                }
            }
        }
        return null
    }

    /** The line ending with the colon that introduces an indented suite. */
    private fun suiteColonLine(block: SemanticBlock): Int? {
        var depth = 0
        // Decorators may wrap
        val firstLine = firstCodeLine(block.startLine..block.endLine) ?: return null
        for (line in firstLine..block.endLine) {
            for (c in code[line]) {
                when (c) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                }
            }
            val text = code[line].trimEnd()
            if (depth == 0 && text.endsWith(':')) return line
            // The first statement ended without introducing a suite, e.g. a multi-line comprehension
            if (depth == 0 && text.isNotBlank()) return null
        }
        return null
    }

    private companion object {
        /** What the header of a block does not end with. */
        val STATEMENT_ENDS = setOf(';', ',', '}')

        /** Start of an annotation, decorator, or attribute. Java's `@interface` declares one instead. */
        val annotationRegex = Regex("""@(?!interface\b)[\w.:]+|#\[""")
        /** The end of a line behind the parameters on which the braces of a type are opened, as in TypeScript. */
        val openedTypeRegex = Regex("""\).*[:<|&,]\s*\{\s*$""")

        /** A comment in JSX, whose braces are not those of a block. */
        val jsxCommentRegex = Regex("""\s*\{/\*.*\*/}\s*""")
        val closingBracketsRegex = Regex("""\s*[})\]]+""")
    }
}
