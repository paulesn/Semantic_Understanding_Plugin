package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Unit tests for [BlockContentHasher].
 */
class BlockContentHasherTest {

    @Test
    fun `body hash ignores whitespace, blank lines, and inline comment-only lines`() {
        val original = listOf(
            "    fn calc(x: i32) -> i32 {",
            "        let y = x + 1;",
            "        y * 2",
            "    }",
        )
        val reformatted = listOf(
            "fn calc(x: i32) -> i32 {",
            "",
            "    // temporary note",
            "    let   y = x + 1;",
            "    y * 2",
            "}",
        )

        val h1 = BlockContentHasher.computeBodyHash(original, 0..3, CommentSyntax.C_STYLE)
        val h2 = BlockContentHasher.computeBodyHash(reformatted, 0..5, CommentSyntax.C_STYLE)
        assertEquals(h1, h2)
    }

    @Test
    fun `body hash changes when actual code changes`() {
        val v1 = listOf("fn calc(x: i32) -> i32 {", "    x + 1", "}")
        val v2 = listOf("fn calc(x: i32) -> i32 {", "    x + 2", "}")

        val h1 = BlockContentHasher.computeBodyHash(v1, 0..2, CommentSyntax.C_STYLE)
        val h2 = BlockContentHasher.computeBodyHash(v2, 0..2, CommentSyntax.C_STYLE)
        assertNotEquals(h1, h2)
    }

    @Test
    fun `splits leading comments and body lines for doc comments and step blocks`() {
        val lines = listOf(
            "/// Validates request",
            "/// Checks auth token.",
            "pub fn validate() {",
            "    true",
            "}",
        )
        val block = SemanticBlock(0, 4, "Validates request", "Checks auth token.", SemanticBlockKind.FUNCTION, 0)

        val (commentRange, bodyRange) = BlockContentHasher.splitCommentAndBodyLines(block, lines, CommentSyntax.C_STYLE)
        assertEquals(0..1, commentRange)
        assertEquals(2..4, bodyRange)
    }

    @Test
    fun `identity keys are independent of line numbers and disambiguate duplicates`() {
        val b1 = SemanticBlock(2, 5, "Validate input", "", SemanticBlockKind.STEP, 0)
        val b2 = SemanticBlock(10, 15, "Validate input", "", SemanticBlockKind.STEP, 0)
        val shiftedB1 = b1.copy(startLine = 40, endLine = 43)

        val keys = BlockContentHasher.computeIdentityKeys("src/main.rs", listOf(b1, b2))
        val shiftedKeys = BlockContentHasher.computeIdentityKeys("src/main.rs", listOf(shiftedB1, b2))

        assertEquals(keys[0].toStorageKey(), shiftedKeys[0].toStorageKey())
        assertEquals(0, keys[0].occurrenceIndex)
        assertEquals(1, keys[1].occurrenceIndex)
        assertNotEquals(keys[0].toStorageKey(), keys[1].toStorageKey())
    }

    @Test
    fun `splits multi-line JavaDoc and KDoc blocks from body lines`() {
        val lines = listOf(
            "/**",
            " * Validates request payload.",
            " */",
            "fun validate(): Boolean {",
            "    return true",
            "}",
        )
        val block = SemanticBlock(0, 5, "Validates request payload.", "", SemanticBlockKind.FUNCTION, 0)

        val (commentRange, bodyRange) = BlockContentHasher.splitCommentAndBodyLines(block, lines, CommentSyntax.C_STYLE)
        assertEquals(0..2, commentRange)
        assertEquals(3..5, bodyRange)
    }
}
