package com.semanticunderstanding.lang.tsjs

import com.intellij.lang.javascript.psi.JSEmbeddedContent
import com.intellij.lang.javascript.psi.JSXmlLiteralExpression
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlTokenType

/**
 * Tells JSX children, where text like `// note` would be rendered and comments must be written as `{/* ... */}`,
 * from the surrounding JavaScript, JSX tags with their attributes, and embedded `{expression}`s.
 */
internal object JsxContext {

    /** Whether text inserted at [offset] of [file] ends up between the tags of a JSX element or fragment. */
    fun isInChildren(file: PsiFile, offset: Int): Boolean {
        var element = file.findElementAt(offset) ?: return false
        // Text inserted at the very start of an element precedes it and belongs to the element's parent.
        while (true) {
            val parent = element.parent ?: return false
            if (parent is PsiFile || parent.startOffset != offset) break
            element = parent
        }
        while (true) {
            when (val parent = element.parent) {
                null, is PsiFile, is JSEmbeddedContent -> return false
                is JSXmlLiteralExpression -> return isChild(element)
                else -> element = parent
            }
        }
    }

    /** Whether [part] of a JSX element is located between (or at the boundary of) its opening and closing tag. */
    fun isChild(part: PsiElement): Boolean {
        for (previous in generateSequence(part.prevSibling) { it.prevSibling }) {
            if (isTagToken(previous, XmlTokenType.XML_END_TAG_START, FRAGMENT_END)) return false
            if (isTagToken(previous, XmlTokenType.XML_TAG_END, FRAGMENT_START)) return true
        }
        return false
    }

    /** Fragment delimiters have token types of their own that the JavaScript plugin does not expose. */
    private fun isTagToken(element: PsiElement, type: Any, fragmentToken: String): Boolean =
        element.firstChild == null && (element.node.elementType == type || element.textMatches(fragmentToken))

    private const val FRAGMENT_START = "<>"
    private const val FRAGMENT_END = "</>"
}
