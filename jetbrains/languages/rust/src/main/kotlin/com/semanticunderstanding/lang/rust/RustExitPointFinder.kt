package com.semanticunderstanding.lang.rust

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind
import org.rust.lang.core.psi.RsBreakExpr
import org.rust.lang.core.psi.RsContExpr
import org.rust.lang.core.psi.RsFieldLookupExpr
import org.rust.lang.core.psi.RsMacroCall
import org.rust.lang.core.psi.RsRetExpr
import org.rust.lang.core.psi.RsTryExpr

/**
 * Finds the places where Rust code leaves or suspends the surrounding function: `?`, `return`, `break`,
 * `continue`, `.await`, and macros that diverge or return early.
 *
 * Arguments of the standard formatting and assertion macros, `vec!`, and `dbg!` are searched as well, because they
 * are known to be expressions. Other macros receive raw tokens whose meaning is unknown.
 */
object RustExitPointFinder {

    /** Macros that panic (`panic!`, ...) or return an error (`bail!`, `ensure!`; anyhow, eyre, snafu). */
    private val exitingMacros = setOf("panic", "todo", "unimplemented", "unreachable", "bail", "ensure")

    /** Finds all exit points of [psiFile] in source order, using line offsets from [document]. */
    fun find(psiFile: PsiFile, document: Document): List<ExitPoint> {
        val exits = mutableListOf<ExitPoint>()
        RustPsiWalker.processElements(psiFile) { element -> exitPointOf(element, document)?.let(exits::add) }
        return exits.sortedBy { it.offset }
    }

    private fun exitPointOf(element: PsiElement, document: Document): ExitPoint? = when (element) {
        is RsTryExpr -> exitPoint(document, ExitPointKind.PROPAGATE, element.q, element.text)
        is RsRetExpr -> exitPoint(document, ExitPointKind.RETURN, element.`return`, element.text)
        is RsBreakExpr -> exitPoint(document, ExitPointKind.BREAK, element.`break`, element.text)
        is RsContExpr -> exitPoint(document, ExitPointKind.CONTINUE, element.`continue`, element.text)
        is RsFieldLookupExpr -> {
            val field = element.fieldLookup.identifier
            if (field?.text == "await") exitPoint(document, ExitPointKind.AWAIT, field, element.text) else null
        }
        is RsMacroCall -> {
            if (element.path.referenceName in exitingMacros) {
                // The element itself may start with attributes and end with `;`.
                val call = TextRange(element.path.textRange.startOffset, element.textRange.endOffset)
                exitPoint(document, ExitPointKind.THROW, element.path, document.getText(call).removeSuffix(";"))
            } else {
                null
            }
        }
        else -> null
    }

    private fun exitPoint(document: Document, kind: ExitPointKind, anchor: PsiElement, source: String): ExitPoint {
        val offset = anchor.textRange.startOffset
        return ExitPoint(document.getLineNumber(offset), offset, kind, ExitPoint.labelOf(source))
    }
}
