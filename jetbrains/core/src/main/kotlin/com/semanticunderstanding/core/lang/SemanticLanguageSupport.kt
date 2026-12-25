package com.semanticunderstanding.core.lang

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint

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
     * Loads whatever [extractPsiBlocks] needs beyond the document itself, such as other files. Called in a background
     * read action before blocks are refreshed, and may be cancelled and repeated at any time.
     */
    fun prepare(psiFile: PsiFile, document: Document) = Unit

    /**
     * Extracts foldable language-specific PSI [SemanticBlock]s from [psiFile] using line offsets
     * from [document].
     *
     * Runs on the UI thread, where file access is prohibited: read files in [prepare]. Also runs in background read actions,
     * for [psiFile]s that are copies of a file with other text, see
     * [BlockExtraction.Copy][com.semanticunderstanding.core.editor.BlockExtraction.Copy].
     */
    fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock>

    /**
     * Returns the comment syntax in effect at [offset]: the one to use when *inserting* a comment there, and the only
     * one whose delimiters start a comment. Languages embedding several syntaxes override this (e.g., JSX comments
     * inside TSX markup).
     */
    fun commentSyntaxAt(psiFile: PsiFile?, offset: Int): CommentSyntax = commentSyntax

    /**
     * Finds early-exit and suspension constructs (`return`, `throw`, `?`, `await`, ...) shown as gutter
     * markers. Returns an empty list when the language does not support exit points.
     */
    fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> = emptyList()

    /**
     * Resolves every occurrence (declaration and usages within the file) of the symbol at [offset] for
     * "Fade Unrelated Code" mode. Returns `null` to use the platform's generic reference search.
     */
    fun findRelatedOccurrences(psiFile: PsiFile, document: Document, offset: Int): List<TextRange>? = null
}
