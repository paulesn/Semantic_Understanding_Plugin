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

    private val code = CommentScanner.scan(lines, syntax).map { it.code }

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
        return openLinesByCloseLine[block.endLine]?.firstOrNull { it >= block.startLine }
    }

    /** The line ending with the colon that introduces an indented suite. */
    private fun suiteColonLine(block: SemanticBlock): Int? {
        var depth = 0
        for (line in block.startLine..block.endLine) {
            for (c in code[line]) {
                when (c) {
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                }
            }
            val text = code[line].trimEnd()
            if (depth == 0 && text.endsWith(':')) return line
            // The first statement ended without introducing a suite, e.g. a multi-line comprehension
            if (depth == 0 && text.isNotBlank() && !text.trimStart().startsWith("@")) return null
        }
        return null
    }
}
