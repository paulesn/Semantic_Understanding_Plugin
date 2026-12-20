package com.semanticunderstanding.core.llm

import com.intellij.openapi.editor.Document
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind

/**
 * Source code context extracted around a target [SemanticBlock] for LLM prompt construction.
 */
data class BlockContext(
    val blockCode: String,
    val beforeContext: String,
    val afterContext: String,
    val blockKind: SemanticBlockKind,
    val commentTemplate: CommentTemplate,
    val indent: String,
    val languageDisplayName: String = "Rust",
    val markdownFenceTag: String = "rust",
)

/**
 * Extracts a target block's source text and surrounding lines from an editor [Document].
 */
object BlockContextExtractor {

    /**
     * Extracts [BlockContext] for [block] at live line range `[startLine]..[endLine]` from [document].
     */
    fun extract(
        document: Document,
        block: SemanticBlock,
        startLine: Int = block.startLine,
        endLine: Int = block.endLine,
        linesBefore: Int = 25,
        linesAfter: Int = 10,
        languageDisplayName: String = "Rust",
        markdownFenceTag: String = "rust",
    ): BlockContext {
        val lines = List(document.lineCount) { idx ->
            val s = document.getLineStartOffset(idx)
            val e = document.getLineEndOffset(idx)
            document.charsSequence.subSequence(s, e).toString()
        }
        return extractFromLines(
            lines = lines,
            startLine = startLine,
            endLine = endLine,
            kind = block.kind,
            template = block.commentTemplate,
            linesBefore = linesBefore,
            linesAfter = linesAfter,
            languageDisplayName = languageDisplayName,
            markdownFenceTag = markdownFenceTag,
        )
    }

    /**
     * Pure line-based context extractor for unit testing and document processing.
     */
    fun extractFromLines(
        lines: List<String>,
        startLine: Int,
        endLine: Int,
        kind: SemanticBlockKind,
        template: CommentTemplate,
        linesBefore: Int = 25,
        linesAfter: Int = 10,
        languageDisplayName: String = "Rust",
        markdownFenceTag: String = "rust",
    ): BlockContext {
        if (lines.isEmpty()) {
            return BlockContext("", "", "", kind, template, "", languageDisplayName, markdownFenceTag)
        }
        val clampedStart = startLine.coerceIn(0, lines.lastIndex)
        val clampedEnd = endLine.coerceIn(clampedStart, lines.lastIndex)

        val beforeStart = (clampedStart - linesBefore.coerceAtLeast(0)).coerceAtLeast(0)
        val afterEnd = (clampedEnd + linesAfter.coerceAtLeast(0)).coerceAtMost(lines.lastIndex)

        val beforeContext = if (beforeStart < clampedStart) {
            lines.subList(beforeStart, clampedStart).joinToString("\n")
        } else {
            ""
        }
        val blockCode = lines.subList(clampedStart, clampedEnd + 1).joinToString("\n")
        val afterContext = if (clampedEnd < afterEnd) {
            lines.subList(clampedEnd + 1, afterEnd + 1).joinToString("\n")
        } else {
            ""
        }
        val indent = lines[clampedStart].takeWhile { it == ' ' || it == '\t' }

        return BlockContext(
            blockCode = blockCode,
            beforeContext = beforeContext,
            afterContext = afterContext,
            blockKind = kind,
            commentTemplate = template,
            indent = indent,
            languageDisplayName = languageDisplayName,
            markdownFenceTag = markdownFenceTag,
        )
    }
}
