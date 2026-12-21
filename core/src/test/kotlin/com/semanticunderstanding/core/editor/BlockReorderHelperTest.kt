package com.semanticunderstanding.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BlockReorderHelperTest {

    @Test
    fun movesBlockDownPreservingSeparatingBlankLine() {
        val source = """
            /// First function
            fn alpha() {
                1
            }

            /// Second function
            fn beta() {
                2
            }
        """.trimIndent()

        val plan = computePlanForText(source, sourceStartLine = 0, sourceEndLine = 3, targetInsertLine = 9)
        assertNotNull(plan)
        val result = applyPlan(source, plan!!)
        assertEquals(
            """
            /// Second function
            fn beta() {
                2
            }

            /// First function
            fn alpha() {
                1
            }
            """.trimIndent(),
            result,
        )
        assertEquals(5, plan.newStartLine)
        assertEquals(8, plan.newEndLine)
    }

    @Test
    fun movesBlockUpPreservingCommentsAndBlankLine() {
        val source = """
            /// First function
            fn alpha() {
                1
            }

            /// Second function
            fn beta() {
                2
            }
        """.trimIndent()

        val plan = computePlanForText(source, sourceStartLine = 5, sourceEndLine = 8, targetInsertLine = 0)
        assertNotNull(plan)
        val result = applyPlan(source, plan!!)
        assertEquals(
            """
            /// Second function
            fn beta() {
                2
            }

            /// First function
            fn alpha() {
                1
            }
            """.trimIndent(),
            result,
        )
        assertEquals(0, plan.newStartLine)
        assertEquals(3, plan.newEndLine)
    }

    @Test
    fun returnsNullWhenDroppedInsideOrAdjacentToOwnRange() {
        val source = """
            fn a() {
                1
            }
            fn b() {
                2
            }
        """.trimIndent()

        for (target in 0..3) {
            assertNull(computePlanForText(source, sourceStartLine = 0, sourceEndLine = 2, targetInsertLine = target))
        }
    }

    @Test
    fun reindentsMovedStepBlockToMatchDestinationScope() {
        val source = """
            fn run() {
                // @step: prepare
                let x = 1;
                // @end
                if ready {
                    do_work();
                }
            }
        """.trimIndent()

        // Move @step (lines 1..3, 4-space indent) inside `if ready {` before `do_work();` (line 5, 8-space indent)
        val plan = computePlanForText(source, sourceStartLine = 1, sourceEndLine = 3, targetInsertLine = 5)
        assertNotNull(plan)
        val result = applyPlan(source, plan!!)
        assertEquals(
            """
            fn run() {
                if ready {
                    // @step: prepare
                    let x = 1;
                    // @end
                    do_work();
                }
            }
            """.trimIndent(),
            result,
        )
    }

    @Test
    fun snapsDropTargetAboveOrBelowCollapsedCards() {
        val cards = listOf(
            CollapsedCardSpan(startLine = 10, endLine = 25, topY = 200, bottomY = 240),
        )
        // Upper half -> snap to startLine (10)
        assertEquals(10, BlockReorderHelper.resolveSnapTargetLine(210, 15, 50, cards))
        // Lower half -> snap to endLine + 1 (26)
        assertEquals(26, BlockReorderHelper.resolveSnapTargetLine(235, 15, 50, cards))
        // Outside any card -> keep raw line
        assertEquals(4, BlockReorderHelper.resolveSnapTargetLine(80, 4, 50, cards))
    }

    @Test
    fun remapsCollapsedCardRangesAfterMoveDownAndUp() {
        // Move block 0..3 down to 5..8 while block 5..8 was also collapsed
        val remappedDown = BlockReorderHelper.remapCollapsedRangesAfterMove(
            existingRanges = setOf(0 to 3, 5 to 8, 12 to 15),
            sourceStart = 0,
            sourceEnd = 3,
            newStart = 5,
            newEnd = 8,
        )
        assertEquals(setOf(5 to 8, 1 to 4, 12 to 15), remappedDown)

        // Move block 5..8 up to 0..3 while block 0..3 was also collapsed
        val remappedUp = BlockReorderHelper.remapCollapsedRangesAfterMove(
            existingRanges = setOf(0 to 3, 5 to 8, 12 to 15),
            sourceStart = 5,
            sourceEnd = 8,
            newStart = 0,
            newEnd = 3,
        )
        assertEquals(setOf(0 to 3, 4 to 7, 12 to 15), remappedUp)
    }

    private fun computePlanForText(
        text: String,
        sourceStartLine: Int,
        sourceEndLine: Int,
        targetInsertLine: Int,
    ): BlockMovePlan? {
        val lines = text.split('\n')
        val starts = IntArray(lines.size)
        val ends = IntArray(lines.size)
        var offset = 0
        for (i in lines.indices) {
            starts[i] = offset
            ends[i] = offset + lines[i].length
            offset = ends[i] + 1
        }
        return BlockReorderHelper.computeMovePlan(
            lines = lines,
            lineStartOffsets = starts,
            lineEndOffsets = ends,
            sourceStartLine = sourceStartLine,
            sourceEndLine = sourceEndLine,
            targetInsertLine = targetInsertLine,
            adjustIndentation = true,
        )
    }

    private fun applyPlan(text: String, plan: BlockMovePlan): String =
        text.substring(0, plan.replaceStartOffset) + plan.replacementText + text.substring(plan.replaceEndOffset)
}
