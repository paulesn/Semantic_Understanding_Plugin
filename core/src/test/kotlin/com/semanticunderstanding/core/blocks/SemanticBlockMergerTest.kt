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

    @Test
    fun `isTwoLineCard is enabled only for structural blocks with headers`() {
        val fnWithHeader = SemanticBlock(0, 5, "Validates input", "", SemanticBlockKind.FUNCTION, 0, header = "fn validate()")
        val structWithHeader = SemanticBlock(0, 5, "Holds config", "", SemanticBlockKind.TYPE, 0, header = "struct Config")
        val implWithHeader = SemanticBlock(0, 5, "Parser impl", "", SemanticBlockKind.IMPL, 0, header = "impl Parser")
        val fnWithoutHeader = SemanticBlock(0, 5, "fn validate()", "", SemanticBlockKind.FUNCTION, 0, header = null)
        val flowWithHeader = SemanticBlock(0, 5, "Error check", "", SemanticBlockKind.CONTROL_FLOW, 0, header = "if err")

        org.junit.Assert.assertTrue(fnWithHeader.isTwoLineCard)
        org.junit.Assert.assertTrue(structWithHeader.isTwoLineCard)
        org.junit.Assert.assertTrue(implWithHeader.isTwoLineCard)
        org.junit.Assert.assertFalse(fnWithoutHeader.isTwoLineCard)
        org.junit.Assert.assertFalse(flowWithHeader.isTwoLineCard)
    }

    @Test
    fun `splitHeaderAroundSymbol isolates identifier at word boundaries`() {
        val (p1, s1, suf1) = com.semanticunderstanding.core.ui.SemanticCardFoldRenderer.splitHeaderAroundSymbol(
            "pub fn find_qasm_files(dir: &Path) -> Vec<PathBuf>",
            "find_qasm_files",
        )
        assertEquals("pub fn ", p1)
        assertEquals("find_qasm_files", s1)
        assertEquals("(dir: &Path) -> Vec<PathBuf>", suf1)

        val (p2, s2, suf2) = com.semanticunderstanding.core.ui.SemanticCardFoldRenderer.splitHeaderAroundSymbol(
            "pub struct CircuitConfig<T>",
            "CircuitConfig",
        )
        assertEquals("pub struct ", p2)
        assertEquals("CircuitConfig", s2)
        assertEquals("<T>", suf2)

        // Word-boundary safety: "fn" should not match inside "fn_helper" if target is "helper"
        val (p3, s3, suf3) = com.semanticunderstanding.core.ui.SemanticCardFoldRenderer.splitHeaderAroundSymbol(
            "fn fn_helper()",
            "helper",
        )
        assertEquals("fn fn_helper()", p3)
        assertEquals("", s3)
        assertEquals("", suf3)
    }
}
