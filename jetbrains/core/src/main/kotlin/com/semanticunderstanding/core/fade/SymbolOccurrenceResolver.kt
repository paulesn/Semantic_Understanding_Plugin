package com.semanticunderstanding.core.fade

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiReference
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil

/**
 * Finds all occurrences of a symbol within one file through the platform's reference resolution, which works for
 * every language whose plugin contributes references.
 */
object SymbolOccurrenceResolver {

    /**
     * Resolves the symbol named by [identifier] and returns its declaration and usages in [psiFile].
     *
     * References of the same name that resolve to nothing are included: they may well mean this symbol, such as a
     * method called on an expression of unknown type, and must not be presented as unrelated.
     *
     * Returns `null` when the platform cannot answer reliably: while indexing, when nothing resolves, or when the
     * search does not even find the occurrence it started from (languages without a reference search). Must be
     * called in a read action, off the EDT.
     */
    fun findOccurrences(editor: Editor, psiFile: PsiFile, identifier: TextRange): List<TextRange>? {
        if (DumbService.isDumb(psiFile.project)) return null
        return try {
            val target = findTarget(editor, identifier) ?: return null
            val usages = ReferencesSearch.search(target, LocalSearchScope(psiFile)).findAll()
                .filter { it.element.containingFile == psiFile }
                .map { it.absoluteRange }
            val resolved = (usages + listOfNotNull(declarationRange(target, psiFile))).toSet()
            if (resolved.none { it.intersectsStrict(identifier) }) return null
            (resolved + unresolvedNamesakes(psiFile, identifier)).toList()
        } catch (_: IndexNotReadyException) {
            null
        }
    }

    private fun findTarget(editor: Editor, identifier: TextRange): PsiElement? {
        val flags = TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED or TargetElementUtil.ELEMENT_NAME_ACCEPTED
        val target = TargetElementUtil.getInstance().findTargetElement(editor, flags, identifier.startOffset)
        // Imports and path strings resolve to files or directories; matching the name is more useful for those.
        return target?.takeUnless { it is PsiFileSystemItem }
    }

    /** References in code called like [identifier] that the language cannot bind to a target. */
    private fun unresolvedNamesakes(psiFile: PsiFile, identifier: TextRange): Sequence<TextRange> {
        val text = psiFile.text
        return FadeRangeCalculator.wordOccurrences(text, identifier.substring(text)).filter { word ->
            val reference = psiFile.findReferenceAt(word.startOffset)
            reference != null && isInCode(reference) && reference.resolve() == null
        }
    }

    /** Whether [reference] is an expression rather than a path, key, or the like inside of a string or comment. */
    private fun isInCode(reference: PsiReference): Boolean =
        !reference.isSoft && reference.element !is PsiLanguageInjectionHost &&
            PsiTreeUtil.getParentOfType(reference.element, PsiComment::class.java, false) == null

    private fun declarationRange(target: PsiElement, psiFile: PsiFile): TextRange? {
        if (target.containingFile != psiFile) return null
        val name = (target as? PsiNameIdentifierOwner)?.nameIdentifier
        return name?.textRange ?: target.textRange?.let { TextRange.from(target.textOffset, 1) }
    }
}
