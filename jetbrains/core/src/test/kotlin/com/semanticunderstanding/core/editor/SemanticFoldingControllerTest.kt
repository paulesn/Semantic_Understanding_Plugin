package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for [SemanticFoldingController.matchBlockForFold] and [SemanticFoldingController.matchBlockForArrow].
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
    fun `matches multi-line function header where brace starts below fn line`() {
        val fnBlock = SemanticBlock(
            startLine = 2,
            endLine = 12,
            summary = "fn compute()",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
        )

        // Built-in { ... } fold starts at line 5 (opening brace) and ends at line 12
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

    @Test
    fun `an arrow in the header stands for the narrowest block around its fold`() {
        val function = block(0, 20)
        val statement = block(2, 10)
        val closure = block(2, 5)
        fun match(startLine: Int, endLine: Int) =
            SemanticFoldingController.matchBlockForArrow(listOf(function, statement, closure), startLine, endLine) { listOf(it.startLine) }

        assertEquals("The last line may belong to the next block, too", closure, match(2, 6))
        assertEquals(statement, match(2, 7))
        assertEquals("One-line functions are folded in two parts", function, match(0, 1))
        assertNull("The second part is not in the header", match(3, 4))
        assertNull("Other code around the block", match(2, 12))
    }

    private fun block(startLine: Int, endLine: Int) =
        SemanticBlock(startLine, endLine, "block $startLine-$endLine", "", SemanticBlockKind.CONTROL_FLOW, 0)
}
