package com.semanticunderstanding.lang.python

import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.jetbrains.python.PythonFileType
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * Python implementation of [SemanticLanguageSupport], registered via `META-INF/semantic-understanding-python.xml`
 * when the Python plugin (`com.intellij.modules.python`) is available in the host IDE.
 */
class PythonSemanticLanguageSupport : SemanticLanguageSupport {

    override val id: String = "python"
    override val displayName: String = "Python"
    override val markdownFenceTag: String = "python"
    override val fileExtensions: Set<String> = setOf("py", "pyi", "pyw")
    override val commentSyntax: CommentSyntax = CommentSyntax.HASH_STYLE

    /** Scripts without an extension are recognized by the IDE from their `#!/usr/bin/env python` line. */
    override fun supports(file: VirtualFile?, psiFile: PsiFile?): Boolean =
        super.supports(file, psiFile) || file?.fileType === PythonFileType.INSTANCE

    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> =
        PythonPsiBlockExtractor.extract(psiFile, document)

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> =
        PythonExitPointFinder.find(psiFile, document)
}
