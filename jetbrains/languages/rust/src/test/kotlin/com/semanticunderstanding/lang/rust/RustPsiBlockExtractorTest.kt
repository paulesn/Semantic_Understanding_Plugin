package com.semanticunderstanding.lang.rust

import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for the line-based comment and header extraction in [RustPsiBlockExtractor].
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

    @Test
    fun `reads block docs and docs placed after wrapped attributes`() {
        val blockDocs = listOf(
            "/**",
            " * Parses a frame.",
            " * Rejects empty input.",
            " */",
            "fn parse() {",
            "}",
        )
        assertComments(blockDocs, elementStartLine = 0, expectedFirstLine = 0, "Parses a frame.", "Rejects empty input.")

        val wrappedAttribute = listOf(
            "#[cfg_attr(",
            "    feature = \"docs\",",
            "    doc(cfg(feature = \"a]b\")),",
            ")]",
            "/// Only with the feature.",
            "fn gated() {",
            "}",
        )
        assertComments(wrappedAttribute, elementStartLine = 0, expectedFirstLine = 4, "Only with the feature.")
        assertEquals("fn gated()", RustPsiBlockExtractor.extractDeclarationHeaderFromLines(wrappedAttribute, 0, 6))
    }

    @Test
    fun `does not read docs of nested items`() {
        val lines = listOf(
            "#[inline] fn outer() {",
            "    /// Belongs to inner",
            "    fn inner() {}",
            "}",
        )
        assertComments(lines, elementStartLine = 0, expectedFirstLine = null)
    }

    @Test
    fun `module docs, rulers and block comments are not descriptions`() {
        for (above in listOf("//! Module docs", "////////////////", "/* note */", "/*** banner ***/", "let a = 1; // trailing")) {
            assertComments(listOf(above, "fn run() {", "}"), elementStartLine = 1, expectedFirstLine = null)
        }
    }

    @Test
    fun `decorative lines and tool directives are skipped`() {
        val banner = listOf("// -----", "// Parsing", "// noqa", "// Accepts tabs", "// -----", "fn parse() {", "}")
        assertComments(banner, elementStartLine = 5, expectedFirstLine = 1, "Parsing", "Accepts tabs")
        for (line in listOf("// -----", "// ====", "//", "// @formatter:off", "/// -----", "/// ***")) {
            assertComments(listOf(line, "fn parse() {", "}"), elementStartLine = 1, expectedFirstLine = null)
            assertComments(listOf(line, "fn parse() {", "}"), elementStartLine = 0, expectedFirstLine = null)
        }
        val docs = listOf("/// ----", "/// Parses", "///", "/// ```", "/// |---|", "/// ```", "/// ----", "fn parse() {", "}")
        assertComments(docs, elementStartLine = 0, expectedFirstLine = 1, "Parses", "", "```", "|---|", "```")
        val directives = listOf("// Parses", "/* noinspection A */", "// noinspection B", "match input {", "}")
        assertComments(directives, elementStartLine = 3, expectedFirstLine = 0, "Parses")
    }

    @Test
    fun `comments end at semantic markers`() {
        for (marker in listOf("// @end", "//@end", "// region Setup", "// region", "// endregion")) {
            val lines = listOf("// Earlier", marker, "// Current", "if ready {", "}")
            assertComments(lines, elementStartLine = 3, expectedFirstLine = 2, "Current")
        }
    }

    @Test
    fun `lines below a step marker describe the step`() {
        for (marker in listOf("// @step: Prepare", "// @step(io): Prepare", "// @desc: Details")) {
            val lines = listOf(marker, "// More details", "if ready {", "}")
            assertComments(lines, elementStartLine = 2, expectedFirstLine = null)
        }
    }

    @Test
    fun `plain comments are found above attributes`() {
        val lines = listOf("// Hot path", "#[inline]", "#[must_use]", "fn run() {", "}")
        assertComments(lines, elementStartLine = 1, expectedFirstLine = 0, "Hot path")
        assertComments(lines, elementStartLine = 3, expectedFirstLine = 0, "Hot path")
    }

    @Test
    fun `header keeps every parameter and drops trailing comments`() {
        val lines = listOf(
            "pub unsafe fn copy<T>(",
            "    source: *const T, // must be aligned",
            "    target: *mut T,",
            "    count: usize,",
            "    stride: usize,",
            ") -> usize",
            "where",
            "    T: Copy,",
            "{",
        )
        assertEquals(
            "pub unsafe fn copy<T>( source: *const T, target: *mut T, count: usize, stride: usize, ) -> usize where T: Copy,",
            RustPsiBlockExtractor.extractDeclarationHeaderFromLines(lines, 0, lines.lastIndex),
        )
    }

    private fun assertComments(
        lines: List<String>,
        elementStartLine: Int,
        expectedFirstLine: Int?,
        vararg expected: String,
    ) {
        val extracted = RustPsiBlockExtractor.extractLeadingCommentsFromLines(lines, elementStartLine, lines.lastIndex)
        assertEquals("comments in $lines", expected.toList(), extracted.lines.toList())
        assertEquals("first comment line in $lines", expectedFirstLine, extracted.firstCommentLine)
    }
}
