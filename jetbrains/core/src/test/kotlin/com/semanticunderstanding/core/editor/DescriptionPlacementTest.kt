package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.editor.DescriptionPlacement.CaretPosition
import com.semanticunderstanding.core.editor.DescriptionPlacement.InsertionPoint
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

class DescriptionPlacementTest {

    private val pythonLines = """
        import os

        class A:
            def load(self):
                return 1
    """.trimIndent().lines()

    @Test
    fun insertsAboveTheBlockByDefault() {
        val block = block(3, 4)
        assertEquals(InsertionPoint(3, "    "), DescriptionPlacement.insertionPoint(block, 3, pythonLines))
    }

    @Test
    fun followsAnExplicitInsertionPointThroughEditsAboveTheBlock() {
        val block = block(1, 2).copy(insertionLine = 2, insertionIndent = "        ")
        assertEquals(InsertionPoint(4, "        "), DescriptionPlacement.insertionPoint(block, 3, pythonLines))
        // Without an explicit indent the line at the insertion point decides
        assertEquals(
            InsertionPoint(4, "        "),
            DescriptionPlacement.insertionPoint(block.copy(insertionIndent = null), 3, pythonLines),
        )
    }

    @Test
    fun commentsAreOnlyPossibleBetweenCompleteLines() {
        assertEquals(
            "Code inside of a template literal can contain comments",
            listOf(0, 1, 3, 4, 5, 7, 8),
            possibleLines(
                CommentSyntax.JS_STYLE,
                "a();", "b(`", "  \${items.map((item) => {", "    return item;", "  })}`);", "/*", "*/ c();", "// d \\",
            ),
        )
        assertEquals(listOf(0, 3, 4), possibleLines(CommentSyntax.HASH_STYLE, "sql = '''", "a", "'''", "# b \\"))
        assertEquals(listOf(0, 3, 4, 5), possibleLines(CommentSyntax.HASH_STYLE, "a = \\", "  b + \\  ", "  c", "d()", ""))
        assertEquals(listOf(0, 4), possibleLines(CommentSyntax.C_STYLE, "#define A(x) \\", "do { /* a */ \\", "  b(x); \\", "} while (0)"))
    }

    @Test
    fun movesDescriptionsAboveTheStatementOnlyIfTheyAreFoundThere() {
        val lines = listOf("a()", "  b = \\", "    1 + \\", "    2")
        val asked = mutableListOf<InsertionPoint>()
        fun place(line: Int, isDescription: Boolean): DescriptionPlace =
            DescriptionPlacement.nearestPossible(InsertionPoint(line, "    "), lines, CommentSyntax.HASH_STYLE) {
                asked += it
                isDescription
            }
        assertEquals(InsertionPoint(1, "    "), place(1, false))
        assertEquals(emptyList<InsertionPoint>(), asked)
        assertEquals(InsertionPoint(1, "  "), place(3, true))
        assertEquals(CommentObstacle.BACKSLASH, place(3, false))
    }

    @Test
    fun descriptionsGoAboveDirectivesForTheCodeBelow() {
        val c = CommentSyntax.C_STYLE
        val line = CommentTemplate.LINE_COMMENT
        assertEquals(1, above(line, c, "a();", "// NOLINTNEXTLINE", "/* cppcheck-suppress foo */", "if (b) {"))
        assertEquals(0, above(CommentTemplate.BLOCK_DOC_LINE, CommentSyntax.JS_STYLE, "// @ts-ignore", "// prettier-ignore", "@A"))
        assertEquals("ranges stay in front", 1, above(line, c, "// NOLINTBEGIN", "// NOLINTNEXTLINE", "if (b) {"))
        assertEquals(1, above(line, c, "// NOLINTBEGIN", "if (b) {"))
        assertEquals(2, above(line, c, "// NOLINTNEXTLINE", "", "if (b) {"))

        val markup = CommentTemplate.JSX_COMMENT
        assertEquals(1, above(markup, CommentSyntax.JS_STYLE, "<ul>", "  {/* @ts-ignore */}", "  {rows.map(() => ("))
        assertEquals("text", 1, above(markup, CommentSyntax.JS_STYLE, "  // @ts-ignore", "  {rows.map(() => ("))

        val hash = CommentTemplate.HASH_COMMENT
        val file = arrayOf("#!/usr/bin/env python", "# coding: utf-8", "# pylint: disable-next=foo", "if a:")
        assertEquals(2, above(hash, CommentSyntax.HASH_STYLE, *file))
        assertEquals("another suite", 1, above(hash, CommentSyntax.HASH_STYLE, "    # pylint: disable-next=foo", "if a:"))
    }

    @Test
    fun descriptionsStayOutOfStringsAndCommentsThatLookLikeDirectives() {
        val line = CommentTemplate.LINE_COMMENT
        assertEquals(2, above(line, CommentSyntax.C_STYLE, "/* Old:", "// NOLINTNEXTLINE */", "if (b) {"))
        assertEquals(2, above(line, CommentSyntax.JS_STYLE, "a = `", "// prettier-ignore `", "if (b) {"))
        assertEquals(2, above(CommentTemplate.HASH_COMMENT, CommentSyntax.HASH_STYLE, "a = \"\"\"", "# noinspection A\"\"\"", "if b:"))
    }

    /** Where a description of the block on the last of the [lines] goes. */
    private fun above(template: CommentTemplate, syntax: CommentSyntax, vararg lines: String): Int {
        val point = InsertionPoint(lines.lastIndex, DescriptionPlacement.indentationOf(lines.last()))
        val result = DescriptionPlacement.aboveDirectives(point, template, lines.asList(), syntax)
        assertEquals(point.indent, result.indent)
        return result.line
    }

    private fun possibleLines(syntax: CommentSyntax, vararg lines: String): List<Int> {
        val scanned = CommentScanner.scan(lines.asList(), syntax)
        return (0..lines.size).filter { DescriptionPlacement.commentObstacle(it, scanned) == null }
    }

    @Test
    fun findsTheEndOfTheSummaryInEveryCommentStyle() {
        assertEquals(CaretPosition(0, 15), caret("Loads config", "// Loads config", "f {", "}"))
        assertEquals(CaretPosition(1, 15), caret("Loads config", "/**", " * Loads config", " */", "f {", "}"))
        assertEquals(CaretPosition(0, 16), caret("Loads config", "/** Loads config */", "f {", "}"))
        assertEquals(CaretPosition(0, 23), caret("Loads config", "{/* @step: Loads config */}", "<A />", "{/* @end */}"))
    }

    @Test
    fun findsTheSummaryInsideADocstringOfAMovedBlock() {
        val lines = listOf("", "def load():", "    '''Loads config.", "", "    Details.", "    '''", "    return 1")
        val block = block(0, 5).copy(summary = "Loads config.", hasExplicitDescription = true, docLineRange = 1..4)
        assertEquals(CaretPosition(2, 20), DescriptionPlacement.summaryCaret(block, 1, lines))
    }

    @Test
    fun fallsBackToTheFirstCommentLineForPlaceholders() {
        assertEquals(CaretPosition(0, 9), caret("Semantic Step", "// @step:", "f {", "}"))
        assertEquals(CaretPosition(0, 10), caret("Semantic Step", "{/* @step: */}", "f {", "}"))
        assertEquals(CaretPosition(0, 3), caret("Escaped \"text\"", "'''", "a", "'''"))
    }

    @Test
    fun findsTheLineOfASummaryWithInlineMarkup() {
        val line = " * Loads {@code List<Row>} <b>now</b>"
        assertEquals(CaretPosition(1, line.length), caret("Loads List<Row> now", "/**", line, " */", "f {", "}"))
    }

    @Test
    fun separatesDescriptionsFromTheStepAbove() {
        val code = listOf("// @step: Load", "// Reads the file.", "if (x) {", "}", "// @end", "if (y) {", "}")
        assertEquals("\n", separator(code, 2, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
        assertEquals("\n", separator(code, 1, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
        assertEquals("", separator(code, 5, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
        // Doc comments cannot be mistaken for the description of a step
        assertEquals("", separator(code, 2, CommentTemplate.DOC_COMMENT, CommentSyntax.C_STYLE))
        assertEquals("", separator(code, 2, CommentTemplate.BLOCK_DOC_LINE, CommentSyntax.C_STYLE))

        val python = listOf("# @step: Load", "if x:", "    pass")
        assertEquals("\n", separator(python, 1, CommentTemplate.HASH_COMMENT, CommentSyntax.HASH_STYLE))
        assertEquals("", separator(python, 1, CommentTemplate.DOCSTRING, CommentSyntax.HASH_STYLE))

        val markup = listOf("{/* @step: List */}", "{rows.map((row) => (", "))}")
        assertEquals("\n", separator(markup, 1, CommentTemplate.JSX_COMMENT, CommentSyntax.JS_STYLE))

        val detached = listOf("// @step: Load", "", "if (x) {", "}")
        assertEquals("", separator(detached, 2, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
    }

    @Test
    fun separatesDescriptionsFromRemarksOnOtherCode() {
        val cases = listOf("        // fall through", "    // ----", "    // NOLINTNEXTLINE", "    case 3:")
        assertEquals("\n", separator(cases, 1, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
        assertEquals("\n", separator(cases, 3, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
        // Rulers and directives are never part of a description
        assertEquals("", separator(cases.drop(1), 2, CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
    }

    private fun separator(lines: List<String>, line: Int, template: CommentTemplate, syntax: CommentSyntax): String =
        DescriptionPlacement.separatorBefore(line, template, lines, syntax)

    private fun caret(summary: String, vararg lines: String): CaretPosition =
        DescriptionPlacement.summaryCaret(
            block(0, lines.lastIndex).copy(summary = summary, hasExplicitDescription = true),
            0,
            lines.toList(),
        )

    private fun block(startLine: Int, endLine: Int) = SemanticBlock(
        startLine = startLine,
        endLine = endLine,
        summary = "load",
        description = "",
        kind = SemanticBlockKind.FUNCTION,
        depth = 0,
        hasExplicitDescription = false,
    )
}
