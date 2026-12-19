package com.semanticunderstanding.rustrover.editor

import com.semanticunderstanding.rustrover.blocks.SemanticBlock
import com.semanticunderstanding.rustrover.blocks.SemanticBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for [SemanticFoldingController.matchBlockForFold].
 */
class SemanticFoldingControllerTest {

    @Test
    fun `matches exact start and end lines`() {
        val fnBlock = SemanticBlock(
            startLine = 5,
            endLine = 15,
            summary = "fn handle()",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
        )

        val matched = SemanticFoldingController.matchBlockForFold(listOf(fnBlock), 5, 15)
        assertEquals(fnBlock, matched)
    }

    @Test
    fun `matches multi-line Rust function header where brace starts below fn line`() {
        val fnBlock = SemanticBlock(
            startLine = 2,
            endLine = 12,
            summary = "fn compute()",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
        )

        // Rust's built-in { ... } fold starts at line 5 (opening brace) and ends at line 12
        val matched = SemanticFoldingController.matchBlockForFold(listOf(fnBlock), 5, 12)
        assertEquals(fnBlock, matched)
    }

    @Test
    fun `prefers narrowest matching block when end lines match`() {
        val outer = SemanticBlock(
            startLine = 1,
            endLine = 20,
            summary = "outer",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
        )
        val inner = SemanticBlock(
            startLine = 10,
            endLine = 20,
            summary = "inner",
            description = "",
            kind = SemanticBlockKind.CONTROL_FLOW,
            depth = 1,
        )

        val matched = SemanticFoldingController.matchBlockForFold(listOf(outer, inner), 11, 20)
        assertEquals(inner, matched)
    }

    @Test
    fun `returns null when no block ends on foldEndLine`() {
        val fnBlock = SemanticBlock(
            startLine = 2,
            endLine = 10,
            summary = "fn foo()",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
        )

        assertNull(SemanticFoldingController.matchBlockForFold(listOf(fnBlock), 2, 9))
    }
}
