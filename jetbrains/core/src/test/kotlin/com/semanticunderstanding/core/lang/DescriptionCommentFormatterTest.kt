package com.semanticunderstanding.core.lang

import com.semanticunderstanding.core.blocks.CommentTemplate
import org.junit.Assert.assertEquals
import org.junit.Test

class DescriptionCommentFormatterTest {

    @Test
    fun emptyCommentsPlaceTheCaretWhereTheSummaryGoes() {
        // "|" marks the caret
        assertEquals("    /// |\n", empty("    ", CommentTemplate.DOC_COMMENT))
        assertEquals("        // |\n", empty("        ", CommentTemplate.LINE_COMMENT))
        assertEquals("    # |\n", empty("    ", CommentTemplate.HASH_COMMENT, CommentSyntax.HASH_STYLE))
        assertEquals("    /**\n     * |\n     */\n", empty("    ", CommentTemplate.BLOCK_DOC_LINE))
        assertEquals("    \"\"\"|\"\"\"\n", empty("    ", CommentTemplate.DOCSTRING, CommentSyntax.HASH_STYLE))
        assertEquals("  {/* | */}\n", empty("  ", CommentTemplate.JSX_COMMENT, CommentSyntax.JS_STYLE))
    }

    @Test
    fun lineCommentsUseTheDelimitersOfTheLanguage() {
        assertEquals("  # |\n", empty("  ", CommentTemplate.LINE_COMMENT, CommentSyntax.HASH_STYLE))
        assertEquals("  {/* | */}\n", empty("  ", CommentTemplate.LINE_COMMENT, CommentSyntax.JSX_STYLE))
        assertEquals("# a\n# b\n", format(listOf("a", "b"), "", CommentTemplate.LINE_COMMENT, CommentSyntax.HASH_STYLE))
        assertEquals("// a\n", format(listOf("a"), "", CommentTemplate.LINE_COMMENT, CommentSyntax.JS_STYLE))
    }

    @Test
    fun formatsBlockDocComments() {
        assertEquals(
            "    /**\n     * Validates user credentials.\n     * Returns false on expired tokens.\n     */\n",
            format(listOf("Validates user credentials.", "Returns false on expired tokens."), "    ", CommentTemplate.BLOCK_DOC_LINE),
        )
        assertEquals("/**\n * Skips src/ * /x.\n */\n", format(listOf("Skips src/*/x."), "", CommentTemplate.BLOCK_DOC_LINE))
    }

    @Test
    fun keepsTextFromHavingAnEffectBeyondItsComment() {
        // Block comments nest in Kotlin, so `/*` would comment out the rest of the file
        assertEquals(
            "/**\n * Handles /api/ * here.\n */\n",
            format(listOf("Handles /api/* here."), "", CommentTemplate.BLOCK_DOC_LINE, CommentSyntax.JVM_STYLE),
        )
        // A backslash continues a line comment on the next line in C and C++
        assertEquals(
            "// Splits at \\.\n// or C:\\temp\\.\n",
            format(listOf("Splits at \\", "or C:\\temp\\ "), "", CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE),
        )
        assertEquals("/// Splits at \\.\n", format(listOf("Splits at \\"), "", CommentTemplate.DOC_COMMENT, CommentSyntax.C_STYLE))
        // Up to C++14, ??/ is another way to write it
        assertEquals("// Really??/.\n", format(listOf("Really??/"), "", CommentTemplate.LINE_COMMENT, CommentSyntax.C_STYLE))
        // Java translates unicode escapes before it recognizes comments
        assertEquals(
            "/**\n * In C:\\ users\n */\n",
            format(listOf("In C:\\users"), "", CommentTemplate.BLOCK_DOC_LINE, CommentSyntax.JAVA_STYLE),
        )
        assertEquals("// In C:\\users\n", format(listOf("In C:\\users"), "", CommentTemplate.LINE_COMMENT, CommentSyntax.JVM_STYLE))
    }

    @Test
    fun formatsJsxCommentsOnePerLine() {
        assertEquals(
            "  {/* Navigation header */}\n  {/* Closes with * / */}\n",
            format(listOf("Navigation header", "Closes with */"), "  ", CommentTemplate.JSX_COMMENT, CommentSyntax.JS_STYLE),
        )
    }

    @Test
    fun formatsDocstringsLikePep257() {
        val q = "\"\"\""
        assertEquals("    ${q}Loads the config.$q\n", docstring("Loads the config."))
        assertEquals(
            "    ${q}Loads the config.\n\n    Falls back to defaults.\n    Raises on bad YAML.\n    $q\n",
            docstring("Loads the config.", "Falls back to defaults.", "Raises on bad YAML."),
        )
    }

    @Test
    fun escapesDocstringContents() {
        val q = "\"\"\""
        assertEquals("    ${q}Splits on \\\\n and \\\"\\\"\\\".$q\n", docstring("Splits on \\n and \"\"\"."))
        assertEquals("    ${q}Says \"hi\\\"$q\n", docstring("Says \"hi\""))
        assertEquals("    ${q}Adds \\\"\\\"\\\"$q\n", docstring("Adds $q"))
        assertEquals("    ${q}Adds \\\\\\\"$q\n", docstring("Adds \\\""))
        // On its own line the closing delimiter cannot merge with a trailing quote
        assertEquals("    ${q}Says \"hi\"\n\n    More.\n    $q\n", docstring("Says \"hi\"", "More."))
        // A trailing backslash must not escape the closing delimiter
        assertEquals("    ${q}Ends with \\\\$q\n", docstring("Ends with \\"))
    }

    private fun docstring(vararg lines: String): String =
        format(lines.toList(), "    ", CommentTemplate.DOCSTRING, CommentSyntax.HASH_STYLE)

    private fun format(
        lines: List<String>,
        indent: String,
        template: CommentTemplate,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): String = DescriptionCommentFormatter.format(lines, indent, template, syntax)

    private fun empty(indent: String, template: CommentTemplate, syntax: CommentSyntax = CommentSyntax.C_STYLE): String {
        val comment = DescriptionCommentFormatter.emptyComment(indent, template, syntax)
        return comment.text.take(comment.caretOffset) + "|" + comment.text.drop(comment.caretOffset)
    }
}
