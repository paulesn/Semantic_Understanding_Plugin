package com.semanticunderstanding.lang.rust

import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * Rust implementation of [SemanticLanguageSupport], registered via `META-INF/semantic-understanding-rust.xml`
 * when `com.jetbrains.rust` is available in the host IDE.
 */
class RustSemanticLanguageSupport : SemanticLanguageSupport {

    override val id: String = "rust"
    override val displayName: String = "Rust"
    override val markdownFenceTag: String = "rust"
    override val fileExtensions: Set<String> = setOf("rs")
    override val commentSyntax: CommentSyntax = CommentSyntax.RUST_STYLE

    override fun supports(file: VirtualFile?, psiFile: PsiFile?): Boolean {
        if (super.supports(file, psiFile)) return true
        return file?.fileType?.name.equals("Rust", ignoreCase = true)
    }

    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> =
        RustPsiBlockExtractor.extract(psiFile, document)

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> =
        RustExitPointFinder.find(psiFile, document)
}
