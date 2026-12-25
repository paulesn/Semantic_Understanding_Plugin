package com.semanticunderstanding.lang.tsjs

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.tree.IElementType
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

private val whitespaceRegex = Regex("\\s+")
private val openingPaddingRegex = Regex("""([(\[]) """)
private val closingPaddingRegex = Regex(""",? ?([)\]])""")
private val trailingCommaRegex = Regex(""", }""")

/** Joining wrapped code removes at most two characters per remaining one, so this many are enough to fill a label. */
private const val RAW_CHARS_PER_LABEL_CHAR = 4

/** Direct children in source order, including keywords, punctuation, and whitespace. */
internal val PsiElement.allChildren: Sequence<PsiElement>
    get() = generateSequence(firstChild) { it.nextSibling }

/** First direct child of the given token or element type. */
internal fun PsiElement.childOfType(type: IElementType): PsiElement? =
    allChildren.firstOrNull { it.node.elementType == type }

internal val PsiElement.startOffset: Int
    get() = textRange.startOffset

internal val PsiElement.endOffset: Int
    get() = textRange.endOffset

/** Whether this element is neither whitespace, a comment, nor empty (like the attribute list of a plain `const`). */
internal fun PsiElement.isCode(): Boolean = this !is PsiWhiteSpace && this !is PsiComment && textLength > 0

/**
 * First token of actual code. JavaScript PSI binds JSDoc and some plain comments into the declaration they precede.
 * Descendants matching [skip], such as decorators, are passed over.
 */
internal fun PsiElement.firstCode(skip: (PsiElement) -> Boolean = { false }): PsiElement? {
    if (firstChild == null) return this
    return allChildren.filter { it.isCode() && !skip(it) }.firstNotNullOfOrNull { it.firstCode(skip) }
}

/**
 * Source between the offsets [from] and [until] on one line, clipped to [maxLength] characters.
 *
 * Comments are left out, and lists wrapped over several lines are joined the way one would write them on a single
 * line: `f(\n    a,\n    b,\n)` becomes `f(a, b)`.
 */
internal fun PsiElement.codeText(
    maxLength: Int,
    from: Int = startOffset,
    until: Int = endOffset,
    skip: (PsiElement) -> Boolean = { false },
): String {
    val source = StringBuilder()
    val maxRawLength = maxLength.toLong() * RAW_CHARS_PER_LABEL_CHAR

    fun append(element: PsiElement, start: Int) {
        val length = element.textLength
        if (length == 0 || start >= until || start + length <= from || source.length > maxRawLength) return
        when {
            !element.isCode() || skip(element) -> if (!source.endsWith(' ')) source.append(' ')
            element.firstChild == null -> source.append(element.text)
            else -> {
                var childStart = start
                for (child in element.allChildren) {
                    append(child, childStart)
                    childStart += child.textLength
                }
            }
        }
    }
    append(this, startOffset)
    return ellipsized(joinWrappedCode(source.toString()), maxLength)
}

/** Collapses the whitespace of [source] and removes the padding and trailing commas of wrapped lists. */
internal fun joinWrappedCode(source: String): String = source
    .replace(whitespaceRegex, " ")
    .replace(openingPaddingRegex, "$1")
    .replace(closingPaddingRegex, "$1")
    .replace(trailingCommaRegex, " }")
    .trim()
