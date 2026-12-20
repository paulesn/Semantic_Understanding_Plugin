package com.semanticunderstanding.core.blocks

import com.semanticunderstanding.core.editor.AddYourselfActionHandler
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [SemanticBlockMerger] and [AddYourselfActionHandler].
 */
class SemanticBlockMergerTest {

    @Test
    fun `splits comment lines into summary and description`() {
        val (summary, desc) = SemanticBlockMerger.splitSummaryAndDescription(
            listOf("  Parses incoming payload  ", "", "  Validates checksum. ", "  Returns error on mismatch. ")
        )
        assertEquals("Parses incoming payload", summary)
        assertEquals("Validates checksum.\nReturns error on mismatch.", desc)
    }

    @Test
    fun `returns empty pair for blank comments`() {
        val (summary, desc) = SemanticBlockMerger.splitSummaryAndDescription(listOf("  ", ""))
        assertEquals("", summary)
        assertEquals("", desc)
    }

    @Test
    fun `mergeBlocks prefers virtual block when start and end lines match`() {
        val virtualBlock = SemanticBlock(
            startLine = 2,
            endLine = 10,
            summary = "Custom step summary",
            description = "Detailed step info",
            kind = SemanticBlockKind.STEP,
            depth = 0,
            hasExplicitDescription = true,
        )
        val overlappingPsi = SemanticBlock(
            startLine = 2,
            endLine = 10,
            summary = "if cond",
            description = "",
            kind = SemanticBlockKind.CONTROL_FLOW,
            depth = 0,
            hasExplicitDescription = false,
        )
        val separatePsi = SemanticBlock(
            startLine = 12,
            endLine = 20,
            summary = "fn helper(...)",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
            hasExplicitDescription = false,
        )

        val merged = SemanticBlockMerger.mergeBlocks(
            virtualBlocks = listOf(virtualBlock),
            psiBlocks = listOf(overlappingPsi, separatePsi),
        )

        assertEquals(2, merged.size)
        assertEquals("Custom step summary", merged[0].summary)
        assertEquals("fn helper(...)", merged[1].summary)
    }

    @Test
    fun `buildCommentInsertion preserves indentation for doc, line, and hash comments`() {
        assertEquals(
            "    /// \n",
            AddYourselfActionHandler.buildCommentInsertion("    fn foo() {", CommentTemplate.DOC_COMMENT),
        )
        assertEquals(
            "        // \n",
            AddYourselfActionHandler.buildCommentInsertion("        match x {", CommentTemplate.LINE_COMMENT),
        )
        assertEquals(
            "    # \n",
            AddYourselfActionHandler.buildCommentInsertion("    with open(p) as f:", CommentTemplate.HASH_COMMENT),
        )
    }
}
