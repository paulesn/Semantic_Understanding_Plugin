package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.javascript.psi.JSArrayLiteralExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSObjectLiteralExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.ecma6.ES6TaggedTemplateExpression
import com.intellij.lang.javascript.psi.ecma6.TypeScriptNotNullExpression
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

/** Source-like renderings of calls whose bulky arguments are elided, e.g. `fetch(url).then().catch()`. */
internal object CallLabels {

    private const val MAX_ARGUMENTS_LENGTH = 30
    private const val MAX_ABBREVIATED_LENGTH = 60
    private const val MAX_ROOT_LENGTH = 40
    const val MAX_LABEL_LENGTH = 80

    /** Renders [expression], asking [arguments] for the text between the parentheses of every call in it. */
    fun render(expression: JSExpression?, arguments: (JSCallExpression) -> String = ::shortArguments): String =
        when (expression) {
            null -> "..."
            is JSNewExpression -> "new ${render(expression.methodExpression, arguments)}(${arguments(expression)})"
            is JSCallExpression -> {
                val callee = expression.methodExpression?.let { render(it, arguments) } ?: "import"
                "$callee(${arguments(expression)})"
            }
            is ES6TaggedTemplateExpression -> "${render(expression.tag, arguments)}(...)"
            is TypeScriptNotNullExpression -> "${render(expression.expression, arguments)}!"
            is JSReferenceExpression -> {
                val qualifier = expression.qualifier
                if (qualifier == null) {
                    expression.codeText(MAX_ROOT_LENGTH)
                } else {
                    val access = if (expression.isElvis) "?." else "."
                    render(qualifier, arguments) + access + expression.referenceName.orEmpty()
                }
            }
            else -> expression.codeText(MAX_ROOT_LENGTH)
        }

    /**
     * Renders a call chain. Calls leading up to the first one in [operators] keep their arguments if these are short;
     * from there on only the names matter.
     */
    fun renderChain(chain: JSCallExpression, operators: Set<String>): String {
        val firstOperator = memberCalls(chain).last { it.calleeName() in operators }
        // Receivers are nested in the calls made on them, so whatever is inside of the first operator precedes it.
        val label = render(chain) { call ->
            if (call !== firstOperator && call.endOffset <= firstOperator.endOffset) shortArguments(call) else ""
        }
        return ellipsized(label, MAX_LABEL_LENGTH)
    }

    /** The calls of [chain] that are made on a receiver, last one first. */
    fun memberCalls(chain: JSCallExpression): List<JSCallExpression> = buildList {
        var current: JSExpression? = chain
        while (current != null) {
            val callee = (current as? JSCallExpression)?.methodExpression as? JSReferenceExpression
            if (current is JSCallExpression && callee?.qualifier != null) add(current)
            current = when (current) {
                is JSNewExpression -> null
                is JSCallExpression -> current.methodExpression
                is JSReferenceExpression -> current.qualifier
                is TypeScriptNotNullExpression -> current.expression
                else -> null
            }
        }
    }

    /** All arguments of [call] if they are short, otherwise with literals and functions abbreviated. */
    fun shortArguments(call: JSCallExpression): String {
        val arguments = call.arguments
        val list = call.argumentList
        if (list == null || arguments.isEmpty()) return ""
        val from = arguments.first().startOffset
        val until = arguments.last().endOffset
        if (until - from <= MAX_ARGUMENTS_LENGTH && !list.textContains('\n')) {
            return list.codeText(MAX_ARGUMENTS_LENGTH, from, until)
        }
        val abbreviated = arguments.joinToString { abbreviate(it.unwrapped()) }
        return if (abbreviated.length <= MAX_ABBREVIATED_LENGTH) abbreviated else "..."
    }

    private fun abbreviate(argument: JSExpression): String = when (argument) {
        is JSObjectLiteralExpression -> "{…}"
        is JSArrayLiteralExpression -> "[…]"
        is JSFunctionExpression -> "..."
        is JSCallExpression -> render(argument) { if (it.arguments.isEmpty()) "" else "..." }
        else -> argument.codeText(MAX_ARGUMENTS_LENGTH)
    }
}
