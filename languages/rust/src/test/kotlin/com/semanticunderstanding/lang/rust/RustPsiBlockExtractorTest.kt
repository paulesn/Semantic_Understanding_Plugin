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

    @Test
    fun `extracts declaration header skipping doc comments and attributes`() {
        val lines = listOf(
            "/// Finds all QASM files.",
            "#[inline]",
            "pub fn find_qasm_files(dir: &Path) -> Vec<PathBuf> {",
            "    vec![]",
            "}",
        )

        val header = RustPsiBlockExtractor.extractDeclarationHeaderFromLines(lines, 0, 4)
        assertEquals("pub fn find_qasm_files(dir: &Path) -> Vec<PathBuf>", header)
    }

    @Test
    fun `collapses multi-line function signature and struct headers`() {
        val fnLines = listOf(
            "pub fn parse(",
            "    input: &str,",
            "    strict: bool,",
            ") -> Result<(), Error> {",
            "    Ok(())",
            "}",
        )
        assertEquals(
            "pub fn parse( input: &str, strict: bool, ) -> Result<(), Error>",
            RustPsiBlockExtractor.extractDeclarationHeaderFromLines(fnLines, 0, 5),
        )

        val structLines = listOf(
            "#[derive(Debug, Clone)]",
            "pub struct CircuitConfig {",
            "    pub threads: usize,",
            "}",
        )
        assertEquals(
            "pub struct CircuitConfig",
            RustPsiBlockExtractor.extractDeclarationHeaderFromLines(structLines, 0, 3),
        )
    }
}
