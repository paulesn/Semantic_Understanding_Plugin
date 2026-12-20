package com.semanticunderstanding.lang.rust

import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for Rust-specific comment extraction in [RustPsiBlockExtractor].
 */
class RustPsiBlockExtractorTest {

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
        val (summary, desc) = SemanticBlockMerger.splitSummaryAndDescription(extracted.lines)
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
        val (summary, desc) = SemanticBlockMerger.splitSummaryAndDescription(extracted.lines)
        assertEquals("Handle missing credentials", summary)
        assertEquals("Returns 401 immediately.", desc)
    }
}
