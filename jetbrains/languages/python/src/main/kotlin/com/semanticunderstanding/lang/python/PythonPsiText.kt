package com.semanticunderstanding.lang.python

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace

private val whitespaceRegex = Regex("\\s+")

/** Direct children in source order, including keywords, punctuation, comments, and whitespace. */
internal val PsiElement.allChildren: Sequence<PsiElement>
    get() = generateSequence(firstChild) { it.nextSibling }

/** Source text on a single line, without comments and line continuations. */
internal fun PsiElement.codeText(): String = sequenceOf(this).codeText()

/** Joined [PsiElement.codeText] of consecutive elements. */
internal fun Sequence<PsiElement>.codeText(): String {
    val text = StringBuilder()
    fun append(element: PsiElement) {
        when {
            element is PsiComment || element is PsiWhiteSpace -> text.append(' ')
            element.firstChild == null || !mayNeedCleanup(element) -> text.append(element.text)
            else -> element.allChildren.forEach(::append)
        }
    }
    forEach(::append)
    return text.replace(whitespaceRegex, " ").trim()
}

/** Whether [element] can contain comments or line continuations (or strings looking like them). */
private fun mayNeedCleanup(element: PsiElement): Boolean = element.textContains('#') || element.textContains('\\')

/** End offset of the last actual code; the PSI attaches trailing comments of an indented suite to it. */
internal fun PsiElement.codeEndOffset(): Int {
    var last = this
    while (true) last = generateSequence(last.lastChild) { it.prevSibling }.firstOrNull(::isCode) ?: break
    return last.textRange.endOffset
}

internal fun isCode(element: PsiElement): Boolean =
    element !is PsiWhiteSpace && element !is PsiComment && element.textLength > 0
