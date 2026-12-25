package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.javascript.JSTokenTypes
import com.intellij.lang.javascript.psi.JSArgumentList
import com.intellij.lang.javascript.psi.JSBreakStatement
import com.intellij.lang.javascript.psi.JSCallExpression
import com.intellij.lang.javascript.psi.JSContinueStatement
import com.intellij.lang.javascript.psi.JSForInStatement
import com.intellij.lang.javascript.psi.JSFunction
import com.intellij.lang.javascript.psi.JSLabeledStatement
import com.intellij.lang.javascript.psi.JSLoopStatement
import com.intellij.lang.javascript.psi.JSNewExpression
import com.intellij.lang.javascript.psi.JSPrefixExpression
import com.intellij.lang.javascript.psi.JSReferenceExpression
import com.intellij.lang.javascript.psi.JSReturnStatement
import com.intellij.lang.javascript.psi.JSSwitchStatement
import com.intellij.lang.javascript.psi.JSThrowStatement
import com.intellij.lang.javascript.psi.JSTryStatement
import com.intellij.lang.javascript.psi.JSYieldExpression
import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind

/**
 * Finds the places where TypeScript and JavaScript code leaves or suspends the surrounding function: `return`, `throw`,
 * `break`, `continue`, `await`, `yield`, `finally`, and calls that reject a promise or end the process.
 */
object TsJsExitPointFinder {

    /** Longer than any tooltip, so that [ExitPoint.labelOf] decides where a label is cut. */
    private const val MAX_SOURCE_LENGTH = 100

    /** Finds all exit points of [psiFile] in source order, using line offsets from [document]. */
    fun find(psiFile: PsiFile, document: Document): List<ExitPoint> {
        val exits = mutableListOf<ExitPoint>()
        PsiTreeUtil.processElements(psiFile) { element ->
            exitPointOf(element, document)?.let(exits::add)
            true
        }
        return exits.sortedBy { it.offset }
    }

    private fun exitPointOf(element: PsiElement, document: Document): ExitPoint? {
        val kind = when (element) {
            is JSReturnStatement -> ExitPointKind.RETURN
            is JSThrowStatement -> ExitPointKind.THROW
            is JSContinueStatement -> ExitPointKind.CONTINUE
            is JSBreakStatement -> if (leavesOnlySwitch(element)) return null else ExitPointKind.BREAK
            is JSYieldExpression -> ExitPointKind.YIELD
            is JSPrefixExpression ->
                if (element.operationSign == JSTokenTypes.AWAIT_KEYWORD) ExitPointKind.AWAIT else return null
            is JSCallExpression -> if (isRejectionOrExit(element)) ExitPointKind.THROW else return null
            is JSForInStatement -> {
                val keyword = element.childOfType(JSTokenTypes.AWAIT_KEYWORD) ?: return null
                val head = element.codeText(MAX_SOURCE_LENGTH, until = element.body?.startOffset ?: element.endOffset)
                return exitPoint(document, ExitPointKind.AWAIT, keyword, head)
            }
            is JSTryStatement -> {
                val keyword = element.childOfType(JSTokenTypes.FINALLY_KEYWORD) ?: return null
                return exitPoint(document, ExitPointKind.FINALLY, keyword, "finally")
            }
            else -> return null
        }
        // Comments above a statement can be part of it
        val anchor = element.firstCode() ?: return null
        return exitPoint(document, kind, anchor, element.codeText(MAX_SOURCE_LENGTH).removeSuffix(";"))
    }

    private fun exitPoint(document: Document, kind: ExitPointKind, anchor: PsiElement, source: String): ExitPoint =
        ExitPoint(document.getLineNumber(anchor.startOffset), anchor.startOffset, kind, ExitPoint.labelOf(source))

    /** Whether [statement] merely ends a `case`, as opposed to leaving a loop or labeled statement. */
    private fun leavesOnlySwitch(statement: JSBreakStatement): Boolean {
        val label = statement.label
        for (enclosing in generateSequence(statement.parent) { it.parent }) {
            when (enclosing) {
                is JSFunction, is PsiFile -> return false
                is JSLabeledStatement ->
                    if (label != null && enclosing.label == label) return enclosing.statement is JSSwitchStatement
                is JSSwitchStatement -> if (label == null) return true
                is JSLoopStatement -> if (label == null) return false
            }
        }
        return false
    }

    /** `process.exit(...)`, `Promise.reject(...)`, or the `reject(...)` function a promise executor receives. */
    private fun isRejectionOrExit(call: JSCallExpression): Boolean {
        val callee = call.methodExpression as? JSReferenceExpression ?: return false
        if (isGlobalMethod(callee, "Promise", "reject") || isGlobalMethod(callee, "process", "exit")) return true
        if (callee.qualifier != null || call is JSNewExpression) return false
        return callee.referenceName?.let { rejectsEnclosingPromise(call, it) } == true
    }

    /** Whether [name] is the second parameter of the enclosing function passed to `new Promise(...)`. */
    private fun rejectsEnclosingPromise(call: JSCallExpression, name: String): Boolean {
        // The innermost function with a parameter of this name declares what is called.
        var function = PsiTreeUtil.getParentOfType(call, JSFunction::class.java)
        while (function != null) {
            val index = function.parameterVariables.indexOfFirst { it.name == name }
            if (index >= 0) return index == 1 && isPromiseExecutor(function)
            function = PsiTreeUtil.getParentOfType(function, JSFunction::class.java)
        }
        return false
    }

    private fun isPromiseExecutor(function: JSFunction): Boolean {
        val arguments = function.parent as? JSArgumentList ?: return false
        val callee = (arguments.parent as? JSNewExpression)?.methodExpression as? JSReferenceExpression
        return callee != null && callee.qualifier == null && callee.referenceName == "Promise" &&
            arguments.arguments.firstOrNull() === function
    }

    private fun isGlobalMethod(callee: JSReferenceExpression, owner: String, method: String): Boolean {
        val qualifier = callee.qualifier as? JSReferenceExpression ?: return false
        return callee.referenceName == method && qualifier.qualifier == null && qualifier.referenceName == owner
    }
}
