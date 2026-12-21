package com.semanticunderstanding.core.lang

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.editor.AddYourselfActionHandler
import com.semanticunderstanding.core.llm.LlmPromptBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlockDocCommentHelperTest {

    @Test
    fun extractsDocCommentAboveElementWithAnnotationsBetween() {
        val lines = """
            /**
             * Computes the shipping cost.
             */
            @Deprecated("use v2")
            public int computeCost() {
                return 0;
            }
        """.trimIndent().lines()

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(
            lines = lines,
            elementStartLine = 4,
            endLine = 6,
        )
        assertEquals(0, extracted.firstCommentLine)
        assertEquals(listOf("Computes the shipping cost."), extracted.lines)
    }

    @Test
    fun ignoresPlainBlockComments() {
        val lines = """
            /* Just an internal note */
            fun helper() {
                println("hi")
            }
        """.trimIndent().lines()

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(
            lines = lines,
            elementStartLine = 1,
            endLine = 3,
        )
        assertEquals(emptyList<String>(), extracted.lines)
        assertNull(extracted.firstCommentLine)
    }

    @Test
    fun formatsBlockDocLineTemplateAsJavaDocKDocBlock() {
        val llmFormatted = LlmPromptBuilder.formatGeneratedComments(
            rawResponse = "Validates user credentials.\nReturns false on expired tokens.",
            indent = "    ",
            template = CommentTemplate.BLOCK_DOC_LINE,
            commentSyntax = CommentSyntax.C_STYLE,
        )
        assertEquals(
            "    /**\n     * Validates user credentials.\n     * Returns false on expired tokens.\n     */\n",
            llmFormatted,
        )

        val insertion = AddYourselfActionHandler.buildCommentInsertion(
            lineText = "    fun foo() {",
            template = CommentTemplate.BLOCK_DOC_LINE,
        )
        assertEquals("    /**\n     * \n     */\n", insertion)
        val caret = AddYourselfActionHandler.computeCaretOffsetInInsertion(
            lineText = "    fun foo() {",
            template = CommentTemplate.BLOCK_DOC_LINE,
            insertion = insertion,
        )
        assertEquals("    /**\n     * ".length, caret)
    }
}
