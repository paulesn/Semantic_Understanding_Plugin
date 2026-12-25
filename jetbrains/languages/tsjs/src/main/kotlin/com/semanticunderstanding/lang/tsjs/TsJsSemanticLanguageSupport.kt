package com.semanticunderstanding.lang.tsjs

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * TypeScript and JavaScript implementation of [SemanticLanguageSupport], including JSX, registered via
 * `META-INF/semantic-understanding-tsjs.xml` when the `JavaScript` plugin is available in the host IDE.
 */
class TsJsSemanticLanguageSupport : SemanticLanguageSupport {

    override val id: String = "tsjs"
    override val displayName: String = "TypeScript / JavaScript"
    override val markdownFenceTag: String = "tsx"
    override val fileExtensions: Set<String> = setOf("ts", "tsx", "js", "jsx", "mjs", "cjs", "mts", "cts")
    override val commentSyntax: CommentSyntax = CommentSyntax.JS_STYLE

    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> =
        TsJsPsiBlockExtractor.extract(psiFile, document)

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> =
        TsJsExitPointFinder.find(psiFile, document)

    /** Between JSX tags only `{/* ... */}` is a comment; `//` would become text of the page. */
    override fun commentSyntaxAt(psiFile: PsiFile?, offset: Int): CommentSyntax =
        if (psiFile != null && JsxContext.isInChildren(psiFile, offset)) CommentSyntax.JSX_STYLE else commentSyntax
}
