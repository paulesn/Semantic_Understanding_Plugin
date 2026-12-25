package com.semanticunderstanding.lang.kotlin

import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * Kotlin implementation of [SemanticLanguageSupport], registered via `META-INF/semantic-understanding-kotlin.xml`
 * when `org.jetbrains.kotlin` is available in the host IDE.
 */
class KotlinSemanticLanguageSupport : SemanticLanguageSupport {

    override val id: String = "kotlin"
    override val displayName: String = "Kotlin"
    override val markdownFenceTag: String = "kotlin"
    override val fileExtensions: Set<String> = setOf("kt", "kts")
    override val commentSyntax: CommentSyntax = CommentSyntax.JVM_STYLE

    override fun supports(file: VirtualFile?, psiFile: PsiFile?): Boolean {
        if (super.supports(file, psiFile)) return true
        return file?.fileType?.name.equals("Kotlin", ignoreCase = true)
    }

    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> =
        KotlinPsiBlockExtractor.extract(psiFile, document)

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> =
        KotlinExitPointFinder.find(psiFile, document)
}
