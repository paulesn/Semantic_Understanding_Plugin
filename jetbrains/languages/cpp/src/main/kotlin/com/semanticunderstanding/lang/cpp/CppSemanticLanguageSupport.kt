package com.semanticunderstanding.lang.cpp

import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.isFile
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/**
 * C and C++ implementation of [SemanticLanguageSupport].
 *
 * Works on source text only, so it is independent of CLion's language engine and available in every IDE. This class
 * connects the IDE-free scanner ([CppStructureScanner] and friends) to documents and the virtual file system.
 */
class CppSemanticLanguageSupport : SemanticLanguageSupport {

    override val id: String = "cpp"
    override val displayName: String = "C++"
    override val markdownFenceTag: String = "cpp"
    override val fileExtensions: Set<String> = setOf(
        "c", "cc", "cpp", "cxx", "c++", "h", "hh", "hpp", "hxx", "h++", "ipp", "inl", "tpp", "cppm", "ixx", "cu", "cuh",
    )
    override val commentSyntax: CommentSyntax = CommentSyntax.C_STYLE

    /** Reads the headers that document functions defined in this file, by extracting its blocks once. */
    override fun prepare(psiFile: PsiFile, document: Document) {
        val directory = psiFile.originalFile.virtualFile?.parent ?: return
        val headers = HashMap<String, String?>()
        extract(psiFile, document) { path ->
            ProgressManager.checkCanceled()
            headers.getOrPut(path) {
                directory.findFileByRelativePath(path)?.takeIf { it.isFile && it.length <= MAX_HEADER_LENGTH }?.let(::textOf)
            }
        }
        document.putUserData(HEADERS_KEY, headers)
    }

    /** Uses the headers found by the latest [prepare]; functions documented in others appear undocumented until then. */
    override fun extractPsiBlocks(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        val headers = document.getUserData(HEADERS_KEY).orEmpty()
        return extract(psiFile, document, headers::get)
    }

    private fun extract(psiFile: PsiFile, document: Document, readHeader: (String) -> String?): List<SemanticBlock> {
        val structure = structureOf(document)
        val lines = SemanticBlockFactory.readLines(document)
        return CppBlockExtractor.extract(structure, lines, headerDocsOf(psiFile, structure, readHeader))
    }

    override fun findExitPoints(psiFile: PsiFile, document: Document): List<ExitPoint> = structureOf(document).exits

    override fun findRelatedOccurrences(psiFile: PsiFile, document: Document, offset: Int): List<TextRange> =
        CppOccurrenceFinder.find(document.text, structureOf(document), offset).map { TextRange(it.first, it.last + 1) }

    /** Something derived from a file or document that stays valid until the [stamp] changes. */
    private class Stamped<T>(val stamp: Long, val value: T)

    /** Blocks, exit points, and occurrences are requested separately for each version of the document. */
    private fun structureOf(document: Document): CppStructure {
        val stamp = document.modificationStamp
        document.getUserData(STRUCTURE_KEY)?.takeIf { it.stamp == stamp }?.let { return it.value }
        return CppStructureScanner.scan(document.text).also { document.putUserData(STRUCTURE_KEY, Stamped(stamp, it)) }
    }

    private fun headerDocsOf(psiFile: PsiFile, structure: CppStructure, read: (String) -> String?): CppHeaderDocs? {
        if (!CppHeaderDocs.isSourceFile(psiFile.name)) return null
        return CppHeaderDocs(psiFile.name, structure.quotedIncludes, read)
    }

    /** Current text of a header, including unsaved changes, with `\n` line breaks. */
    private fun textOf(file: VirtualFile): String {
        FileDocumentManager.getInstance().getCachedDocument(file)?.let { return it.text }
        file.getUserData(TEXT_KEY)?.takeIf { it.stamp == file.modificationStamp }?.let { return it.value }
        val text = LoadTextUtil.loadText(file).toString()
        file.putUserData(TEXT_KEY, Stamped(file.modificationStamp, text))
        return text
    }

    private companion object {
        val STRUCTURE_KEY: Key<Stamped<CppStructure>> = Key.create("semantic.understanding.cpp.structure")
        /** Header texts by path relative to the source file; `null` for paths without a readable file. */
        val HEADERS_KEY: Key<Map<String, String?>> = Key.create("semantic.understanding.cpp.headers")
        val TEXT_KEY: Key<Stamped<String>> = Key.create("semantic.understanding.cpp.header.text")

        /** Larger headers are generated amalgamations that would only slow down editing. */
        const val MAX_HEADER_LENGTH = 1_000_000L
    }
}
