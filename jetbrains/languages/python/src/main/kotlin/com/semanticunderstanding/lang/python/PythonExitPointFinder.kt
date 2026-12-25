package com.semanticunderstanding.lang.python

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.jetbrains.python.PyTokenTypes
import com.jetbrains.python.psi.PyBreakStatement
import com.jetbrains.python.psi.PyCallExpression
import com.jetbrains.python.psi.PyComprehensionElement
import com.jetbrains.python.psi.PyContinueStatement
import com.jetbrains.python.psi.PyExpression
import com.jetbrains.python.psi.PyFinallyPart
import com.jetbrains.python.psi.PyForStatement
import com.jetbrains.python.psi.PyPrefixExpression
import com.jetbrains.python.psi.PyRaiseStatement
import com.jetbrains.python.psi.PyReferenceExpression
import com.jetbrains.python.psi.PyReturnStatement
import com.jetbrains.python.psi.PyWithStatement
import com.jetbrains.python.psi.PyYieldExpression
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind

/**
 * Finds the places where Python code leaves or suspends the surrounding function: `return`, `raise`, `break`,
 * `continue`, `yield`, `await`, `async for`, `async with`, `finally`, and calls that end the process.
 */
object PythonExitPointFinder {

    /** Functions raising `SystemExit` or terminating the process immediately. */
    private val exitingFunctions = setOf("sys.exit", "exit", "quit", "os._exit")

    /** Finds all exit points of [psiFile] in source order, using line offsets from [document]. */
    fun find(psiFile: PsiFile, document: Document): List<ExitPoint> {
        val exits = mutableListOf<ExitPoint>()

        fun add(kind: ExitPointKind, anchor: PsiElement?, source: String) {
            val offset = anchor?.textRange?.startOffset ?: return
            exits.add(ExitPoint(document.getLineNumber(offset), offset, kind, ExitPoint.labelOf(source)))
        }

        PsiTreeUtil.processElements(psiFile) { element ->
            when (element) {
                is PyReturnStatement -> add(ExitPointKind.RETURN, element, statementText(element))
                is PyRaiseStatement -> add(ExitPointKind.THROW, element, statementText(element))
                is PyBreakStatement -> add(ExitPointKind.BREAK, element, "break")
                is PyContinueStatement -> add(ExitPointKind.CONTINUE, element, "continue")
                is PyYieldExpression -> add(ExitPointKind.YIELD, element, element.codeText())
                is PyPrefixExpression ->
                    if (isAwait(element)) add(ExitPointKind.AWAIT, element, element.codeText())
                is PyCallExpression ->
                    if (isExiting(element)) add(ExitPointKind.THROW, element, element.codeText())
                is PyForStatement -> if (element.isAsync) {
                    val head = asyncFor(element.forPart.target, element.forPart.source)
                    add(ExitPointKind.AWAIT, asyncKeywords(element).firstOrNull(), head)
                }
                is PyComprehensionElement -> {
                    val asyncClauses = element.forComponents.filter { it.isAsync }
                    asyncKeywords(element).zip(asyncClauses.asSequence()).forEach { (keyword, clause) ->
                        val head = asyncFor(
                            clause.getIteratorVariable<PyExpression>(),
                            clause.getIteratedList<PyExpression>(),
                        )
                        add(ExitPointKind.AWAIT, keyword, head)
                    }
                }
                is PyWithStatement -> if (element.isAsync) {
                    val items = element.withItems.joinToString { it.codeText() }
                    add(ExitPointKind.AWAIT, asyncKeywords(element).firstOrNull(), "async with $items")
                }
                is PyFinallyPart -> add(ExitPointKind.FINALLY, element, "finally")
            }
            true
        }
        return exits.sortedBy { it.offset }
    }

    /** Source of [statement] without the semicolon that may end it. */
    private fun statementText(statement: PsiElement): String = statement.codeText().removeSuffix(";").trimEnd()

    private fun asyncKeywords(element: PsiElement): Sequence<PsiElement> =
        element.allChildren.filter { it.elementType == PyTokenTypes.ASYNC_KEYWORD }

    private fun asyncFor(target: PyExpression?, source: PyExpression?): String =
        "async for ${target?.codeText().orEmpty()} in ${source?.codeText().orEmpty()}"

    private fun isExiting(call: PyCallExpression): Boolean {
        val callee = call.callee as? PyReferenceExpression ?: return false
        return callee.asQualifiedName()?.toString() in exitingFunctions
    }
}
