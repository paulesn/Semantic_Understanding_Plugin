package com.semanticunderstanding.rustrover.blocks

import com.semanticunderstanding.rustrover.editor.AddYourselfActionHandler
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [RustPsiBlockExtractor] helpers and [AddYourselfActionHandler].
 */
class RustPsiBlockExtractorTest {

    @Test
    fun `splits comment lines into summary and description`() {
        val (summary, desc) = RustPsiBlockExtractor.splitSummaryAndDescription(
            listOf("  Parses incoming payload  ", "", "  Validates checksum. ", "  Returns error on mismatch. ")
        )
        assertEquals("Parses incoming payload", summary)
        assertEquals("Validates checksum.\nReturns error on mismatch.", desc)
    }

    @Test
    fun `returns empty pair for blank comments`() {
        val (summary, desc) = RustPsiBlockExtractor.splitSummaryAndDescription(listOf("  ", ""))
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

        val merged = RustPsiBlockExtractor.mergeBlocks(
            virtualBlocks = listOf(virtualBlock),
            psiBlocks = listOf(overlappingPsi, separatePsi),
        )

        assertEquals(2, merged.size)
        assertEquals("Custom step summary", merged[0].summary)
        assertEquals("fn helper(...)", merged[1].summary)
    }

    @Test
    fun `buildCommentInsertion preserves indentation for doc and line comments`() {
        assertEquals(
            "    /// \n",
            AddYourselfActionHandler.buildCommentInsertion("    fn foo() {", CommentTemplate.DOC_COMMENT),
        )
        assertEquals(
            "        // \n",
            AddYourselfActionHandler.buildCommentInsertion("        match x {", CommentTemplate.LINE_COMMENT),
        )
    }

    @Test
    fun `extracts doc comments that start inside RsFunction range`() {
        val lines = listOf(
            "/// Validates incoming request",
            "/// Checks protocol version and auth token.",
            "#[inline]",
            "fn validate() {",
            "    true",
            "}",
        )

        val extracted = RustPsiBlockExtractor.extractLeadingCommentsFromLines(lines, 0, 5)
        assertEquals(0, extracted.firstCommentLine)
        val (summary, desc) = RustPsiBlockExtractor.splitSummaryAndDescription(extracted.lines)
        assertEquals("Validates incoming request", summary)
        assertEquals("Checks protocol version and auth token.", desc)
    }

    @Test
    fun `extracts preceding line comments above control-flow expressions`() {
        val lines = listOf(
            "fn run() {",
            "    // Unrelated comment",
            "",
            "    // Handle missing credentials",
            "    // Returns 401 immediately.",
            "    if !ok {",
            "        return;",
            "    }",
            "}",
        )

        val extracted = RustPsiBlockExtractor.extractLeadingCommentsFromLines(lines, 5, 7)
        assertEquals(3, extracted.firstCommentLine)
        val (summary, desc) = RustPsiBlockExtractor.splitSummaryAndDescription(extracted.lines)
        assertEquals("Handle missing credentials", summary)
        assertEquals("Returns 401 immediately.", desc)
    }
}
