package com.semanticunderstanding.core.blocks

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SemanticBlockParser] across C-style, hash-style (Python), and JSX comment syntaxes.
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

    @Test
    fun `parses Python hash-style virtual semantic blocks`() {
        val code = """
            def load():
                # @step(resource): Open config stream
                # Reads UTF-8 YAML from disk.
                data = read()
                # @end
        """.trimIndent()

        val blocks = SemanticBlockParser.parse(code, commentSyntax = CommentSyntax.HASH_STYLE)
        assertEquals(1, blocks.size)
        assertEquals(SemanticBlockKind.RESOURCE, blocks[0].kind)
        assertEquals("Open config stream", blocks[0].summary)
        assertEquals("Reads UTF-8 YAML from disk.", blocks[0].description)
        assertEquals(1, blocks[0].startLine)
        assertEquals(4, blocks[0].endLine)
    }

    @Test
    fun `parses JSX virtual semantic blocks`() {
        val code = """
            <div>
                {/* @step(dsl): Navigation header */}
                {/* Renders top-level links and search bar. */}
                <Header />
                {/* @end */}
            </div>
        """.trimIndent()

        val blocks = SemanticBlockParser.parse(code, commentSyntax = CommentSyntax.JSX_STYLE)
        assertEquals(1, blocks.size)
        assertEquals(SemanticBlockKind.DSL, blocks[0].kind)
        assertEquals("Navigation header", blocks[0].summary)
        assertEquals("Renders top-level links and search bar.", blocks[0].description)
    }
}
