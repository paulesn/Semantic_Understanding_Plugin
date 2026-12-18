package com.semanticunderstanding.rustrover.blocks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SemanticBlockParser].
 */
class SemanticBlockParserTest {

    @Test
    fun `parses basic step block with contiguous description`() {
        val code = """
            fn process() {
                // @step: Validate incoming header
                // Checks protocol version and auth token.
                // Rejects malformed payloads early.
                let ok = true;
                // @end
            }
        """.trimIndent()

        val blocks = SemanticBlockParser.parse(code)
        assertEquals(1, blocks.size)
        val block = blocks.first()
        assertEquals(1, block.startLine)
        assertEquals(5, block.endLine)
        assertEquals(5, block.lineCount)
        assertEquals("Validate incoming header", block.summary)
        assertEquals(
            "Checks protocol version and auth token.\nRejects malformed payloads early.",
            block.description,
        )
        assertEquals(SemanticBlockKind.STEP, block.kind)
        assertEquals(0, block.depth)
    }

    @Test
    fun `parses kind tags and explicit desc tags`() {
        val code = """
            // @step(validation): Check bounds
            // @desc: Ensures index stays within slice length.
            let x = 1;
            // @end
            // @step(unknown_tag): Fallback kind
            let y = 2;
            // @end
        """.trimIndent()

        val blocks = SemanticBlockParser.parse(code)
        assertEquals(2, blocks.size)

        assertEquals(SemanticBlockKind.VALIDATION, blocks[0].kind)
        assertEquals("Check bounds", blocks[0].summary)
        assertEquals("Ensures index stays within slice length.", blocks[0].description)

        assertEquals(SemanticBlockKind.STEP, blocks[1].kind)
        assertEquals("Fallback kind", blocks[1].summary)
    }

    @Test
    fun `parses nested step blocks with accurate depth`() {
        val code = """
            // @step(io): Outer request flow
            // @step(transform): Parse JSON body
            let body = "{}";
            // @end
            // @step(error): Map error status
            let err = 0;
            // @end
            // @end
        """.trimIndent()

        val blocks = SemanticBlockParser.parse(code)
        assertEquals(3, blocks.size)

        assertEquals("Outer request flow", blocks[0].summary)
        assertEquals(0, blocks[0].depth)
        assertEquals(0, blocks[0].startLine)
        assertEquals(7, blocks[0].endLine)

        assertEquals("Parse JSON body", blocks[1].summary)
        assertEquals(1, blocks[1].depth)
        assertEquals(1, blocks[1].startLine)
        assertEquals(3, blocks[1].endLine)

        assertEquals("Map error status", blocks[2].summary)
        assertEquals(1, blocks[2].depth)
        assertEquals(4, blocks[2].startLine)
        assertEquals(6, blocks[2].endLine)
    }

    @Test
    fun `supports region and endregion when enabled`() {
        val code = """
            // region Helper utilities
            fn helper() {}
            // endregion
        """.trimIndent()

        val withRegions = SemanticBlockParser.parse(code, includeRegions = true)
        assertEquals(1, withRegions.size)
        assertEquals(SemanticBlockKind.REGION, withRegions[0].kind)
        assertEquals("Helper utilities", withRegions[0].summary)

        val withoutRegions = SemanticBlockParser.parse(code, includeRegions = false)
        assertTrue(withoutRegions.isEmpty())
    }

    @Test
    fun `ignores unclosed blocks and unmatched end markers`() {
        val code = """
            // @end
            // @step: Unclosed step
            let a = 1;
        """.trimIndent()

        val blocks = SemanticBlockParser.parse(code)
        assertTrue(blocks.isEmpty())
    }

    @Test
    fun `handles CRLF line endings`() {
        val code = "// @step(io): Read file\r\n// Reads config.\r\nlet f = 1;\r\n// @end\r\n"

        val blocks = SemanticBlockParser.parse(code)
        assertEquals(1, blocks.size)
        assertEquals("Read file", blocks[0].summary)
        assertEquals("Reads config.", blocks[0].description)
        assertEquals(SemanticBlockKind.IO, blocks[0].kind)
    }
}
