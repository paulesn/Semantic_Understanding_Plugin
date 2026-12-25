package com.semanticunderstanding.lang.java

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiBreakStatement
import com.intellij.psi.PsiClassInitializer
import com.intellij.psi.PsiContinueStatement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLabeledStatement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNewExpression
import com.intellij.psi.PsiReturnStatement
import com.intellij.psi.PsiStatement
import com.intellij.psi.PsiSwitchStatement
import com.intellij.psi.PsiThrowStatement
import com.intellij.psi.PsiTryStatement
import com.intellij.psi.PsiYieldStatement
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind

/**
 * Finds `return`, `throw`, `break`, `continue`, `yield`, and `finally` in Java PSI.
 *
 * `throw new X(...)` is marked as checked or unchecked without resolving `X`: by its name, or because the
 * surrounding code could not compile if `X` were checked.
 */
object JavaExitPointFinder {

    /** Unchecked exception families, matched as suffixes so project-specific subclasses are recognized. */
    private val uncheckedSuffixes = listOf(
        "Error",
        "RuntimeException",
        "IllegalArgumentException",
        "IllegalStateException",
        "NullPointerException",
        "UnsupportedOperationException",
        "IndexOutOfBoundsException",
        "ArithmeticException",
        "ClassCastException",
        "ConcurrentModificationException",
    )

    /** Further unchecked JDK exceptions whose names are not safe as suffixes (`GeneralSecurityException` is checked). */
    private val uncheckedNames = setOf(
        "UncheckedIOException",
        "NumberFormatException",
        "NoSuchElementException",
        "SecurityException",
        "DateTimeException",
        "DateTimeParseException",
        "CompletionException",
        "CancellationException",
        "RejectedExecutionException",
        "NegativeArraySizeException",
        "ArrayStoreException",
        "PatternSyntaxException",
    )

    /** Returns all exit points of [psiFile] in document order. */
    fun find(psiFile: PsiFile, document: Document): List<ExitPoint> {
        val exits = mutableListOf<ExitPoint>()
        fun add(anchor: PsiElement, kind: ExitPointKind, label: String) {
            val offset = anchor.textRange.startOffset
            exits.add(ExitPoint(document.getLineNumber(offset), offset, kind, label))
        }

        PsiTreeUtil.processElements(psiFile) { element ->
            when (element) {
                is PsiReturnStatement -> add(element, ExitPointKind.RETURN, labelOf(element))
                is PsiThrowStatement -> add(element, ExitPointKind.THROW, labelOf(element) + checkedSuffix(element))
                is PsiYieldStatement -> add(element, ExitPointKind.YIELD, labelOf(element))
                is PsiContinueStatement -> add(element, ExitPointKind.CONTINUE, labelOf(element))
                is PsiBreakStatement -> if (!onlyLeavesSwitch(element)) add(element, ExitPointKind.BREAK, labelOf(element))
                is PsiTryStatement -> element.finallyKeyword?.let { add(it, ExitPointKind.FINALLY, "finally") }
            }
            true
        }
        return exits.sortedBy { it.offset }
    }

    /** Whether exceptions named [typeName] are unchecked judging by the simple name alone. */
    fun isUncheckedByName(typeName: String): Boolean =
        typeName in uncheckedNames || uncheckedSuffixes.any { typeName.endsWith(it) }

    private fun labelOf(statement: PsiStatement): String = ExitPoint.labelOf(statement.codeText().removeSuffix(";"))

    private fun onlyLeavesSwitch(statement: PsiBreakStatement): Boolean {
        val target = statement.findExitedStatement()
        return generateSequence(target) { (it as? PsiLabeledStatement)?.statement }.lastOrNull() is PsiSwitchStatement
    }

    private fun checkedSuffix(statement: PsiThrowStatement): String {
        val created = statement.exception as? PsiNewExpression ?: return ""
        val typeName = created.classOrAnonymousClassReference?.referenceName ?: return ""
        return if (isUncheckedByName(typeName) || !allowsCheckedException(statement)) " (unchecked)" else " (checked)"
    }

    /**
     * Whether a checked exception thrown at [statement] could be legal: some enclosing `try` catches, or the enclosing
     * method declares `throws`. Lambdas and initializers depend on other declarations and count as allowing it.
     */
    private fun allowsCheckedException(statement: PsiThrowStatement): Boolean {
        var child: PsiElement = statement
        while (true) {
            when (val parent = child.parent) {
                null, is PsiFile, is PsiLambdaExpression, is PsiClassInitializer -> return true
                is PsiTryStatement -> if (child === parent.tryBlock && parent.catchSections.isNotEmpty()) return true
                is PsiMethod -> return parent.throwsList.referenceElements.isNotEmpty() ||
                    parent.modifierList.annotations.any { it.nameReferenceElement?.referenceName == "SneakyThrows" }
            }
            child = child.parent
        }
    }
}
