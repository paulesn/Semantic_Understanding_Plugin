package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.ecmascript6.psi.ES6ExportDefaultAssignment
import com.intellij.lang.ecmascript6.psi.JSExportAssignment
import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSAssignmentExpression
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSDestructuringElement
import com.intellij.lang.javascript.psi.JSExpression
import com.intellij.lang.javascript.psi.JSExpressionStatement
import com.intellij.lang.javascript.psi.JSField
import com.intellij.lang.javascript.psi.JSFieldVariable
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSParameter
import com.intellij.lang.javascript.psi.JSParenthesizedExpression
import com.intellij.lang.javascript.psi.JSPrefixExpression
import com.intellij.lang.javascript.psi.JSProperty
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSVarStatement
import com.intellij.lang.javascript.psi.TypeScriptSatisfiesExpression
import com.intellij.lang.javascript.psi.ecma6.TypeScriptCastExpression
import com.intellij.lang.javascript.psi.ecma6.TypeScriptNotNullExpression
import com.intellij.psi.PsiElement

/**
 * The declaration or statement a value belongs to, e.g. `export const x = <value>;`, `x: <value>`, `this.x = <value>;`,
 * `export default <value>;`, or `<value>;` on its own.
 *
 * @property owner Element whose lines the value's block covers.
 * @property prefix What precedes the value in a label, e.g. `"const x = "`; empty for a statement of its own.
 * @property symbolName Name the value can be referred to by, or `null` if it has none.
 */
internal class ValueBinding private constructor(
    val owner: PsiElement,
    val prefix: String,
    val symbolName: String?,
) {
    companion object {
        private const val MAX_TARGET_LENGTH = 40

        /** Calls returning an enhanced version of the function they receive, which therefore keeps its name. */
        private val FUNCTION_WRAPPERS = setOf(
            "memo", "forwardRef", "observer", "cache",
            "debounce", "throttle", "memoize", "once", "asyncHandler", "expressAsyncHandler", "catchAsync",
        )

        /** Finds what [value] is bound to, or returns `null` when it is part of a larger expression. */
        fun of(value: PsiElement): ValueBinding? {
            val expression = outermostEquivalent(value)
            return when (val parent = expression.parent) {
                is JSParameter -> null
                is JSFieldVariable -> {
                    val name = parent.nameIdentifier?.text ?: return null
                    if (parent is JSField) {
                        ValueBinding(ownerOf(parent), "$name = ", name)
                    } else {
                        ValueBinding(ownerOf(parent), "${keywordOf(parent)}$name = ", name)
                    }
                }
                is JSDestructuringElement -> {
                    val target = parent.target?.codeText(MAX_TARGET_LENGTH) ?: return null
                    if (parent.parent !is JSVarStatement) return null
                    ValueBinding(ownerOf(parent), "${keywordOf(parent)}$target = ", symbolName = null)
                }
                is JSFunction -> null
                is JSProperty -> {
                    val name = parent.allChildren.firstOrNull { it.isCode() }?.let(::nameText) ?: return null
                    ValueBinding(parent, "$name: ", name)
                }
                is JSAssignmentExpression -> ofAssignment(parent, expression)
                is ES6ExportDefaultAssignment -> ValueBinding(parent, "export default ", "default")
                is JSExportAssignment -> ValueBinding(parent, "export = ", "export")
                is JSExpressionStatement -> ValueBinding(parent, prefix = "", symbolName = null)
                else -> null
            }
        }

        /**
         * Finds the binding giving [function] its name, looking through wrappers such as `memo(...)` or
         * `forwardRef(...)`. Returns `null` for anonymous functions.
         */
        fun ofFunction(function: PsiElement): ValueBinding? {
            var value = function
            while (true) {
                of(value)?.let { binding -> return binding.takeIf { it.symbolName != null } }
                val arguments = outermostEquivalent(value).parent as? JSArgumentList ?: return null
                val call = arguments.parent as? JSCallExpression ?: return null
                val isWrapper = call !is JSNewExpression &&
                    call.calleeName() in FUNCTION_WRAPPERS &&
                    arguments.arguments.firstOrNull() === outermostEquivalent(value)
                if (!isWrapper) return null
                value = call
            }
        }

        /** Climbs through parentheses, type assertions, and `await`, none of which change what a value is. */
        private fun outermostEquivalent(value: PsiElement): PsiElement {
            var current = value
            while (true) {
                val parent = current.parent
                val isTransparent = parent is JSParenthesizedExpression ||
                    parent is TypeScriptCastExpression ||
                    parent is TypeScriptSatisfiesExpression ||
                    parent is TypeScriptNotNullExpression ||
                    parent is JSPrefixExpression && parent.operationSign == JSTokenTypes.AWAIT_KEYWORD
                if (!isTransparent) return current
                current = parent
            }
        }

        private fun ofAssignment(assignment: JSAssignmentExpression, value: PsiElement): ValueBinding? {
            val statement = assignment.parent as? JSExpressionStatement ?: return null
            if (assignment.operationSign != JSTokenTypes.EQ || assignment.rOperand !== value) return null
            val target = assignment.lOperand?.codeText(MAX_TARGET_LENGTH) ?: return null
            return ValueBinding(statement, "$target = ", target.substringAfterLast('.'))
        }

        /** The whole statement, unless it declares several variables. */
        private fun ownerOf(declaration: PsiElement): PsiElement {
            val statement = declaration.parent as? JSVarStatement ?: return declaration
            return if (statement.declarations.size == 1) statement else declaration
        }

        private fun keywordOf(declaration: PsiElement): String =
            (declaration.parent as? JSVarStatement)?.varKeyword?.let { "${it.text} " }.orEmpty()
    }
}

/** Last segment of the called function's name: `useState` for `React.useState(...)`. */
internal fun JSCallExpression.calleeName(): String? = (methodExpression as? JSReferenceExpression)?.referenceName

/** The expression inside parentheses and type assertions, or `this`. */
internal fun JSExpression.unwrapped(): JSExpression {
    var current = this
    while (true) {
        current = when (current) {
            is JSParenthesizedExpression -> current.innerExpression
            is TypeScriptCastExpression -> current.expression
            is TypeScriptSatisfiesExpression -> current.expression
            is TypeScriptNotNullExpression -> current.expression
            else -> null
        } ?: return current
    }
}

/** Name written by [nameElement], without the quotes of a string or the like. */
internal fun nameText(nameElement: PsiElement): String = nameElement.text.trim('\'', '"')
