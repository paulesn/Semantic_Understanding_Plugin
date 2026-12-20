package com.semanticunderstanding.core.lang

import com.intellij.openapi.editor.Document
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock

/**
 * Service Provider Interface (SPI) implemented by each language-specific module under `languages/`.
 *
 * Language modules register their implementation via the `com.semanticunderstanding.languageSupport`
 * extension point inside an optional plugin descriptor (e.g. `META-INF/semantic-understanding-rust.xml`).
 */
interface SemanticLanguageSupport {

    /** Stable lowercase identifier for this language module (e.g., `"rust"`, `"kotlin"`, `"python"`). */
    val id: String

    /** Human-readable language name used in UI labels and LLM prompts (e.g., `"Rust"`). */
    val displayName: String

    /** Markdown fenced code block tag used in LLM prompts (e.g., `"rust"`, `"cpp"`, `"python"`). */
    val markdownFenceTag: String

    /** Lowercase file extensions handled by this language module (e.g., `setOf("rs")`). */
    val fileExtensions: Set<String>

    /** Comment syntax used for virtual `@step`/`@end` blocks and LLM output sanitization. */
    val commentSyntax: CommentSyntax

    /**
     * Returns `true` if this language support handles the given [file] or [psiFile].
     */
    fun supports(file: VirtualFile?, psiFile: PsiFile? = null): Boolean {
        val ext = file?.extension?.lowercase()
        return ext != null && ext in fileExtensions
    }

    /**
     * Extracts foldable language-specific PSI [SemanticBlock]s from [psiFile] using line offsets
     * from [document].
     */
    fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock>
}
