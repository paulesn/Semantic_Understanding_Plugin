package com.semanticunderstanding.core.freshness

import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.CommentSyntax
import java.nio.file.Path

/**
 * Coordinates [BlockContentHasher], [SemanticHashStore], and [GitBlameFreshnessProvider]
 * to evaluate and update freshness status for semantic blocks in an editor.
 */
object SemanticFreshnessEvaluator {

    /**
     * Annotates each block in [blocks] with its computed [FreshnessStatus].
     *
     * - Unannotated blocks receive [FreshnessStatus.UNKNOWN].
     * - Blocks present in [SemanticHashStore] compare their stored hash against the current
     *   normalized body hash.
     * - Blocks absent from [SemanticHashStore] fall back to [GitBlameFreshnessProvider] (triggering
     *   an async blame if uncached and calling [onAsyncBlameReady] on EDT when ready).
     */
    fun annotateBlocks(
        project: Project?,
        editor: Editor,
        blocks: List<SemanticBlock>,
        commentSyntax: CommentSyntax,
        onAsyncBlameReady: () -> Unit,
    ): List<SemanticBlock> {
        if (project == null || project.isDisposed || blocks.isEmpty()) return blocks
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return blocks
        val relativePath = computeRelativePath(project, file.path)
        val lines = readLines(editor.document)
        val keys = BlockContentHasher.computeIdentityKeys(relativePath, blocks)
        val store = SemanticHashStore.getInstance(project)

        var blameResult: GitBlameFreshnessProvider.BlameLookupResult? = null

        return blocks.mapIndexed { index, block ->
            if (!block.hasExplicitDescription) {
                return@mapIndexed block.copy(freshness = FreshnessStatus.UNKNOWN)
            }

            val key = keys[index]
            val (commentRange, bodyRange) = BlockContentHasher.splitCommentAndBodyLines(block, lines, commentSyntax)
            val currentBodyHash = BlockContentHasher.computeBodyHash(lines, bodyRange, commentSyntax)
            val storedHash = store.getExpectedBodyHash(key)

            val status = if (storedHash != null) {
                if (storedHash == currentBodyHash) FreshnessStatus.FRESH else FreshnessStatus.STALE
            } else {
                if (blameResult == null) {
                    blameResult = GitBlameFreshnessProvider.getCachedOrLoadAsync(
                        project = project,
                        absoluteFilePath = file.path,
                        modificationStamp = editor.document.modificationStamp,
                        documentText = editor.document.text,
                        onReady = onAsyncBlameReady,
                    )
                }
                val lookup = blameResult!!
                if (!lookup.isLoaded) {
                    FreshnessStatus.FRESH
                } else {
                    val timestamps = lookup.lineTimestamps
                    val evaluated = if (timestamps != null) {
                        GitBlameFreshnessProvider.evaluateFreshness(timestamps, commentRange, bodyRange)
                    } else {
                        FreshnessStatus.FRESH
                    }
                    // Record baseline hash for hand-written comments that are currently fresh
                    // so subsequent edits to the code body immediately flag them as stale.
                    if (evaluated == FreshnessStatus.FRESH) {
                        store.markFresh(key, currentBodyHash)
                    }
                    evaluated
                }
            }

            block.copy(freshness = status)
        }
    }

    /**
     * Marks [targetBlock] as accurate/fresh in [SemanticHashStore] using its current normalized body hash.
     */
    fun markBlockFresh(
        project: Project,
        editor: Editor,
        targetBlock: SemanticBlock,
        allBlocks: List<SemanticBlock>,
        commentSyntax: CommentSyntax,
    ) {
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val relativePath = computeRelativePath(project, file.path)
        val lines = readLines(editor.document)
        val keys = BlockContentHasher.computeIdentityKeys(relativePath, allBlocks)

        val idx = allBlocks.indexOfFirst {
            it.startLine == targetBlock.startLine && it.endLine == targetBlock.endLine
        }
        val key = if (idx >= 0) {
            keys[idx]
        } else {
            BlockContentHasher.computeIdentityKeys(relativePath, listOf(targetBlock)).first()
        }
        val (_, bodyRange) = BlockContentHasher.splitCommentAndBodyLines(targetBlock, lines, commentSyntax)
        val currentBodyHash = BlockContentHasher.computeBodyHash(lines, bodyRange, commentSyntax)
        SemanticHashStore.getInstance(project).markFresh(key, currentBodyHash)
    }

    private fun computeRelativePath(project: Project, absolutePath: String): String {
        val base = project.basePath ?: return absolutePath
        return runCatching {
            Path.of(base).relativize(Path.of(absolutePath)).toString().replace('\\', '/')
        }.getOrDefault(absolutePath)
    }

    private fun readLines(document: Document): List<String> =
        List(document.lineCount) { idx ->
            document.charsSequence.subSequence(
                document.getLineStartOffset(idx),
                document.getLineEndOffset(idx),
            ).toString()
        }
}
