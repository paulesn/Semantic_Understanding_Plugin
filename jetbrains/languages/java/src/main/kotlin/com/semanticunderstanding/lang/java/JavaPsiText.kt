package com.semanticunderstanding.lang.java

import com.intellij.openapi.util.TextRange
import com.intellij.psi.JavaTokenType
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiTryStatement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.elementType

/** Direct children in source order, including keywords, punctuation, and whitespace. */
internal val PsiElement.allChildren: Sequence<PsiElement>
    get() = generateSequence(firstChild) { it.nextSibling }

/**
 * Range from the first to the last token of actual code. Java PSI binds leading comments (including Javadoc)
 * and trailing same-line comments into declarations and statements; those are not part of the construct itself.
 */
internal fun PsiElement.codeRange(): TextRange {
    var first = this
    while (true) first = first.allChildren.firstOrNull(::isCode) ?: break
    var last = this
    while (true) last = generateSequence(last.lastChild) { it.prevSibling }.firstOrNull(::isCode) ?: break
    return TextRange(first.textRange.startOffset, last.textRange.endOffset)
}

/** The `finally` token, which the PSI interface does not expose. */
internal val PsiTryStatement.finallyKeyword: PsiElement?
    get() = allChildren.firstOrNull { it.elementType == JavaTokenType.FINALLY_KEYWORD }

/** Source text without comments and with collapsed whitespace, leaving out descendants matching [skip]. */
internal fun PsiElement.codeText(skip: (PsiElement) -> Boolean = { false }): String =
    allChildren.ifEmpty { sequenceOf(this) }.codeText(skip)

/** Joined [PsiElement.codeText] of consecutive elements. */
internal fun Sequence<PsiElement>.codeText(skip: (PsiElement) -> Boolean = { false }): String {
    val text = StringBuilder()
    fun append(element: PsiElement) {
        when {
            element is PsiComment || element is PsiWhiteSpace || skip(element) -> text.append(' ')
            element.firstChild == null -> text.append(element.text)
            else -> element.allChildren.forEach(::append)
        }
    }
    forEach(::append)
    return text.replace(whitespaceRegex, " ").trim()
}

private val whitespaceRegex = Regex("\\s+")

private fun isCode(element: PsiElement): Boolean =
    element !is PsiWhiteSpace && element !is PsiComment && element.textLength > 0
