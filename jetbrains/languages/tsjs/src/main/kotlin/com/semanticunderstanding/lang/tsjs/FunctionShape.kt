package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSBlockStatement
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSFunctionExpression
import com.intellij.psi.PsiElement

/**
 * Splits a function into signature and body. Curried arrow functions (`(store) => (next) => { ... }`) count as a
 * single function whose signature ends at the last arrow.
 *
 * @property signatureEnd Offset where the signature ends, excluding the arrow.
 * @property isArrow Whether an arrow separates signature and body.
 * @property curried The nested functions covered by this one.
 */
internal class FunctionShape private constructor(
    val signatureEnd: Int,
    val body: PsiElement,
    val isArrow: Boolean,
    val curried: List<JSFunctionExpression>,
) {
    val hasBlockBody: Boolean
        get() = body is JSBlockStatement

    /** Offset of the bracket the body starts with, or `null` for a body like `a + b`. */
    val bodyBracketOffset: Int?
        get() = body.startOffset.takeIf { body.firstCode()?.text in OPENING_BRACKETS }

    companion object {
        private val OPENING_BRACKETS = setOf("{", "(", "[")

        /** Returns `null` without a body: overloads, abstract methods, types like `new () => T`, and incomplete code. */
        fun of(function: JSFunction): FunctionShape? {
            val curried = mutableListOf<JSFunctionExpression>()
            var current = function
            while (true) {
                val arrow = (current as? JSFunctionExpression)?.childOfType(JSTokenTypes.EQGT) ?: break
                val body = generateSequence(arrow.nextSibling) { it.nextSibling }.firstOrNull { it.isCode() }
                    ?: return null
                if (body !is JSFunctionExpression) {
                    return FunctionShape(arrow.startOffset, body, isArrow = true, curried)
                }
                curried.add(body)
                current = body
            }
            return current.block?.let { FunctionShape(it.startOffset, it, isArrow = false, curried) }
        }
    }
}
