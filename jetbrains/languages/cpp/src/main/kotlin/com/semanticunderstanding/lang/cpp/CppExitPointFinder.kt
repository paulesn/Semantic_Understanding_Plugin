package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind

/**
 * Finds all exit points except `break`, whose meaning depends on the enclosing statement and which is therefore left to
 * [CppStatementParser].
 *
 * @param contextOf Returns the syntactic surroundings of an offset.
 * @param exceptionSpecifications Indices of the `throw` keywords that belong to a function signature.
 */
internal class CppExitPointFinder(
    tokens: List<CppToken>,
    match: IntArray,
    private val contextOf: (Int) -> CppContext,
    private val exceptionSpecifications: Set<Int>,
    private val exits: MutableList<ExitPoint>,
) : CppTokenReader(tokens, match) {

    /** Adds the exit points among [tokens] to [exits]. */
    fun find() {
        for (index in tokens.indices) {
            if (!isIdentifier(index)) continue
            val word = text(index)
            when (word) {
                "return", "co_return" -> addExit(index, ExitPointKind.RETURN, statementEnd(index + 1))
                "throw" -> if (isThrow(index)) addExit(index, ExitPointKind.THROW, statementEnd(index + 1))
                "co_yield" -> addExit(index, ExitPointKind.YIELD, statementEnd(index + 1))
                "co_await" -> addExit(index, ExitPointKind.AWAIT, operandEnd(index + 1))
                "goto" -> addExit(index, ExitPointKind.GOTO, statementEnd(index + 1))
                "continue" -> if (text(index + 1) == ";") addExit(index, ExitPointKind.CONTINUE, index + 1)
                else -> if (text(index + 1) == "(" && match[index + 1] != NONE && isReturnMacro(word) &&
                    contextOf(tokens[index].start).scope == CppScope.FUNCTION
                ) {
                    addExit(index, ExitPointKind.PROPAGATE, match[index + 1] + 1)
                }
            }
        }
    }

    /** Excludes the specifications in `void f() throw(X);` and variables called `throw` in C. */
    private fun isThrow(index: Int): Boolean =
        index !in exceptionSpecifications && !(text(index + 1) == "(" && text(index + 2) == ")") &&
            text(index - 1) !in MEMBER_ACCESS && text(index + 1) !in ASSIGNMENT_OR_END

    private fun isReturnMacro(name: String): Boolean {
        if (!isMacroName(name)) return false
        val words = name.split('_')
        val position = words.indexOf("RETURN")
        return if (position < 0) {
            words.first().startsWith("BAIL")
        } else {
            // `NO_RETURN(...)` is an attribute and Qt's `Q_RETURN_ARG(...)` an argument.
            words.getOrNull(position - 1) != "NO" && words.getOrNull(position + 1) != "ARG"
        }
    }

    /** Index of the `;`, closing bracket, or `:` of a conditional expression ending the expression at [from]. */
    private fun statementEnd(from: Int): Int {
        var index = from
        var conditionals = 0
        while (index < tokens.size) {
            when (text(index)) {
                ";", ")", "]", "}" -> return index
                "?" -> conditionals++
                ":" -> if (conditionals-- == 0) return index
                else -> if (isIdentifier(index) && text(index) in STATEMENT_KEYWORDS) return index
            }
            index = skip(index)
        }
        return index
    }

    /** Index after the operand of a unary operator: prefix operators, then a primary expression with its suffixes. */
    private fun operandEnd(from: Int): Int {
        var index = from
        while (text(index) in PREFIX_OPERATORS) index++
        while (index < tokens.size) {
            val angle = if (text(index) == "<") closeAngle(index) else NONE
            index = when {
                angle != NONE && text(angle + 1) in TEMPLATE_CALL_FOLLOWERS -> angle + 1
                text(index) == "(" || text(index) == "[" -> skip(index)
                text(index) == "{" && (isName(index - 1) || text(index - 1) == ">") -> skip(index)
                text(index) == "." || text(index) == "->" || text(index) == "::" -> index + 1
                tokens[index].type != CppTokenType.PUNCTUATOR &&
                    (index == from || tokens[index - 1].type == CppTokenType.PUNCTUATOR && text(index - 1) !in CLOSERS) ->
                    index + 1
                else -> return index
            }
        }
        return index
    }

    private fun addExit(index: Int, kind: ExitPointKind, end: Int) {
        val label = joinTokens(tokens.subList(index, end.coerceIn(index + 1, tokens.size)), LABEL_SOURCE_LENGTH)
        exits.add(ExitPoint(tokens[index].line, tokens[index].start, kind, ExitPoint.labelOf(label)))
    }

    private companion object {
        /** More than enough source for a label, which is clipped anyway. */
        const val LABEL_SOURCE_LENGTH = 200
        val ASSIGNMENT_OR_END = setOf("=", ",", ")", "]", ".", "->")
        val PREFIX_OPERATORS = setOf("*", "&", "!", "-", "+", "~", "co_await")
        val TEMPLATE_CALL_FOLLOWERS = setOf("(", "{", "::")
        val CLOSERS = setOf(")", "]", "}", ">")
    }
}
