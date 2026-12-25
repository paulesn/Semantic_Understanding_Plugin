package com.semanticunderstanding.lang.java

import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * Java implementation of [SemanticLanguageSupport], registered via `META-INF/semantic-understanding-java.xml`
 * when `com.intellij.modules.java` is available in the host IDE.
 */
class JavaSemanticLanguageSupport : SemanticLanguageSupport {

    override val id: String = "java"
    override val displayName: String = "Java"
    override val markdownFenceTag: String = "java"
    override val fileExtensions: Set<String> = setOf("java")
    override val commentSyntax: CommentSyntax = CommentSyntax.JAVA_STYLE

    override fun supports(file: VirtualFile?, psiFile: PsiFile?): Boolean {
        if (super.supports(file, psiFile)) return true
        return file?.fileType?.name.equals("JAVA", ignoreCase = true)
    }

    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> =
        JavaPsiBlockExtractor.extract(psiFile, document)

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> =
        JavaExitPointFinder.find(psiFile, document)
}
