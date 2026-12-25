package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [CollectSemanticBlockHelper].
 */
class CollectSemanticBlockHelperTest {

    @Test
    fun `builds manual opening and closing markers with exact caret offset`() {
        val cOpening = CollectSemanticBlockHelper.buildManualOpening("    ", CommentSyntax.C_STYLE)
        assertEquals("    // @step: \n", cOpening.text)
        assertEquals("    // @step: ".length, cOpening.caretOffsetInText)
        assertEquals("\n    // @end", CollectSemanticBlockHelper.buildClosingLine("    ", CommentSyntax.C_STYLE))

        val pyOpening = CollectSemanticBlockHelper.buildManualOpening("    ", CommentSyntax.HASH_STYLE)
        assertEquals("    # @step: \n", pyOpening.text)
        assertEquals("    # @step: ".length, pyOpening.caretOffsetInText)
        assertEquals("\n    # @end", CollectSemanticBlockHelper.buildClosingLine("    ", CommentSyntax.HASH_STYLE))

        val jsxOpening = CollectSemanticBlockHelper.buildManualOpening("  ", CommentSyntax.JSX_STYLE)
        assertEquals("  {/* @step:  */}\n", jsxOpening.text)
        assertEquals("  {/* @step: ".length, jsxOpening.caretOffsetInText)
        assertEquals("\n  {/* @end */}", CollectSemanticBlockHelper.buildClosingLine("  ", CommentSyntax.JSX_STYLE))
    }

    @Test
    fun `formats AI response into step summary and detail comment lines`() {
        val raw = """
            ```rust
            // Validate incoming headers
            - Ensures version header is present.
            - Rejects expired tokens.
            ```
        """.trimIndent()

        val opening = CollectSemanticBlockHelper.buildAiOpeningBlock(raw, "    ", CommentSyntax.C_STYLE)
        assertEquals(
            "    // @step: Validate incoming headers\n" +
                "    // Ensures version header is present.\n" +
                "    // Rejects expired tokens.\n",
            opening,
        )
    }

    @Test
    fun `computes minimum indentation across non-blank selected lines`() {
        val lines = listOf(
            "fn main() {",
            "    let a = 1;",
            "",
            "        let b = a + 1;",
            "    println!(\"{}\", b);",
            "}",
        )
        assertEquals("    ", CollectSemanticBlockHelper.computeMinIndent(lines, 1, 4))
    }

    @Test
    fun `formats AI responses for JSX and hash comments`() {
        assertEquals(
            "  {/* @step: Navigation header */}\n  {/* Renders links. */}\n",
            CollectSemanticBlockHelper.buildAiOpeningBlock("Navigation header\n- Renders links.", "  ", CommentSyntax.JSX_STYLE),
        )
        assertEquals(
            "# @step: Open stream\n",
            CollectSemanticBlockHelper.buildAiOpeningBlock("@step: Open stream", "", CommentSyntax.HASH_STYLE),
        )
        assertEquals("", CollectSemanticBlockHelper.buildAiOpeningBlock("```\n```", "", CommentSyntax.HASH_STYLE))
    }

    @Test
    fun `string contents do not lower the indentation of the markers`() {
        val lines = listOf("    sql = '''", "SELECT 1", "'''", "    run(sql)")
        assertEquals("    ", CollectSemanticBlockHelper.computeMinIndent(lines, 0, 3, CommentSyntax.HASH_STYLE))
    }
}
