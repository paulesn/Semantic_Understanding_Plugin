package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.changes.TextVersion
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings

/**
 * All blocks of a text, ordered by start line, then larger blocks first.
 *
 * @property virtualRanges `(startLine, endLine)` of the comment-delimited ones. Their kind does not tell: a `try` statement
 *   and a `@step(error)` are both of kind ERROR.
 */
class ExtractedBlocks(val blocks: List<SemanticBlock>, val virtualRanges: Set<Pair<Int, Int>>) {

    /** Whether [block], one of the [blocks], is delimited by comments such as `@step` and `@end`. */
    fun isCommentDelimited(block: SemanticBlock): Boolean = (block.startLine to block.endLine) in virtualRanges
}

/** Finds the blocks of a text, be it that of an editor or another version of a file. */
object BlockExtraction {

    /**
     * Finds the blocks in [document], the text of [psiFile]. Without a file or [language], these are only the
     * comment-delimited ones.
     *
     * @param includeRegions Whether `region` comments delimit blocks as well.
     */
    fun extract(
        document: Document,
        psiFile: PsiFile?,
        language: SemanticLanguageSupport?,
        includeRegions: Boolean = SemanticUnderstandingSettings.getInstance().includeRegions,
    ): ExtractedBlocks {
        val virtualBlocks = SemanticBlockParser.parse(
            text = document.immutableCharSequence,
            includeRegions = includeRegions,
            commentSyntax = language?.commentSyntax ?: CommentSyntax.C_STYLE,
        )
        val psiBlocks = if (psiFile != null && language != null) language.extractPsiBlocks(psiFile, document) else emptyList()
        val blocks = SemanticBlockMerger.mergeBlocks(virtualBlocks, psiBlocks)
            .filter { it.startLine >= 0 && it.endLine in it.startLine until document.lineCount }
        return ExtractedBlocks(blocks, virtualBlocks.mapTo(mutableSetOf()) { it.startLine to it.endLine })
    }

    /**
     * Finds the blocks in the current text of [document], including what is not saved yet, together with the freshness of their
     * descriptions. Blocks on a single line are left out, as there is nothing to collapse. Must be called on the UI thread.
     */
    fun extractCurrent(project: Project?, document: Document, language: SemanticLanguageSupport?): ExtractedBlocks =
        annotate(project, document, language, extractUnannotated(project, document, language))

    /** Like [extractCurrent], but with all blocks and without judging the descriptions. */
    fun extractUnannotated(project: Project?, document: Document, language: SemanticLanguageSupport?): ExtractedBlocks {
        if (document.lineCount == 0) return ExtractedBlocks(emptyList(), emptySet())
        val psiFile = project?.takeUnless { it.isDisposed }?.let(PsiDocumentManager::getInstance)?.run {
            if (isUncommited(document)) commitDocument(document)
            getPsiFile(document)
        }
        return extract(document, psiFile, language)
    }

    /** The [extracted] blocks that can be collapsed, together with what is known about their descriptions. */
    fun annotate(project: Project?, document: Document, language: SemanticLanguageSupport?, extracted: ExtractedBlocks): ExtractedBlocks {
        val blocks = extracted.blocks.filter { it.startLine < it.endLine }
        val syntax = language?.commentSyntax ?: CommentSyntax.C_STYLE
        val annotated =
            project?.takeUnless { it.isDisposed }?.let { SemanticFreshnessService.getInstance(it).annotate(document, blocks, syntax) }
        return ExtractedBlocks(annotated ?: blocks, extracted.virtualRanges)
    }

    /**
     * A copy of a file with other text, which exists in memory only. Nothing about it depends on the UI thread: it may be
     * created and analyzed in a background read action.
     */
    class Copy private constructor(val psiFile: PsiFile, private val language: SemanticLanguageSupport) {

        private val document: Document by lazy { EditorFactory.getInstance().createDocument(psiFile.text) }

        /** The lines of the text without line breaks. */
        val lines: List<String> by lazy { SemanticBlockFactory.readLines(document) }

        /**
         * Finds the blocks of the copy. Descriptions taken from other files, such as the header of a C++ file, are missing;
         * the lines and the code of the blocks are the same as in an editor.
         */
        fun extract(): ExtractedBlocks = extract(document, psiFile, language)

        /** Prepares the copy for being compared with another version of the file. */
        fun version(): TextVersion =
            TextVersion.of(lines, extract().blocks, language.commentSyntax)

        /** Like [extract], but without the comment-delimited blocks. */
        fun extractPsiBlocks(): List<SemanticBlock> = language.extractPsiBlocks(psiFile, document)

        companion object {
            /** Creates a copy of [file], which is written in [language], with [text], whose line breaks do not matter. */
            fun of(file: PsiFile, language: SemanticLanguageSupport, text: CharSequence): Copy? {
                val normalized = StringUtil.convertLineSeparators(text.toString())
                return PsiFileFactory.getInstance(file.project)
                    .createFileFromText(file.name, file.language, normalized, false, true)
                    ?.let { Copy(it, language) }
            }
        }
    }
}
