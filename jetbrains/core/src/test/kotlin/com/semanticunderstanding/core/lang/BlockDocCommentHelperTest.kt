package com.semanticunderstanding.core.lang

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
    fun commentsBelowAStepMarkerDescribeTheStepOnly() {
        val lines = """
            // @step: Validate
            // Rejects expired tokens.
            if (expired) {
                return;
            }
        """.trimIndent().lines()
        assertEquals(emptyList<String>(), leadingComments(lines, 2).lines)
    }

    @Test
    fun skipsDirectivesSeparatorsAndRegionMarkers() {
        val lines = """
            // Unrelated
            // region Helpers
            // ---------------
            // Formats a price.
            // eslint-disable-next-line max-lines-per-function
            function format() {
            }
        """.trimIndent().lines()
        val extracted = leadingComments(lines, 5)
        assertEquals(listOf("Formats a price."), extracted.lines)
        assertEquals(3, extracted.firstCommentLine)
    }

    @Test
    fun looksPastDirectivesForTheCodeBelow() {
        for (directives in listOf("// prettier-ignore", "/* istanbul ignore next */\n// @ts-ignore\n@Input()")) {
            for (comment in listOf("/** Formats a price. */", "// Formats a price.")) {
                val lines = "$comment\n$directives\nfunction format() {\n}".lines()
                val extracted = leadingComments(lines, lines.size - 2 - directives.lines().count { it.startsWith("@") })
                assertEquals("$lines", listOf("Formats a price."), extracted.lines)
                assertEquals("$lines", 0, extracted.firstCommentLine)
            }
        }
        val fileComment = listOf("/** Formats prices. */", "/* eslint-disable no-console */", "function format() {", "}")
        assertEquals(emptyList<String>(), leadingComments(fileComment, 2).lines)
    }

    @Test
    fun understandsDoxygenStyles() {
        assertEquals(listOf("Parses."), leadingComments(listOf("/// Parses.", "int parse() {", "}"), 1).lines)
        assertEquals(listOf("Parses."), leadingComments(listOf("/*! Parses. */", "int parse() {", "}"), 1).lines)
    }

    @Test
    fun doesNotBorrowTheDocOfAnEarlierDeclaration() {
        val lines = """
            /** Number of retries. */
            int retries; /* tuned */
            void run() {
            }
        """.trimIndent().lines()
        assertEquals(emptyList<String>(), leadingComments(lines, 2).lines)
    }

    @Test
    fun doesNotBorrowTheDocOfAnAnnotatedDeclarationAround() {
        val lines = """
            /** Subtracts. */
            @Deprecated MINUS("-") {
                @Override
                int apply() {
                }
            }
        """.trimIndent().lines()
        assertEquals(emptyList<String>(), leadingComments(lines, 2).lines)
        assertEquals(listOf("Subtracts."), leadingComments(lines, 1).lines)
    }

    @Test
    fun removesInlineMarkupFromDocCommentsOnly() {
        val doc = listOf("/**", " * Loads {@code List<Row>}.", " * <p>", " * <b>Never</b> null.", " */", "void a() {", "}")
        assertEquals(listOf("Loads List<Row>.", "Never null."), leadingComments(doc, 5).lines)
        assertEquals(listOf("Renders <b>x</b>"), leadingComments(listOf("// Renders <b>x</b>", "void a() {", "}"), 1).lines)
    }

    @Test
    fun readsCommentsInsideBodies() {
        val lines = listOf("} catch (E e) {", "    // Retry once", "    // with a delay", "    retry();", "}")
        val comment = BlockDocCommentHelper.extractLineCommentsInside(lines, 1, 4)
        assertEquals(listOf("Retry once", "with a delay"), comment?.prose)
        assertEquals(1..2, comment?.lines)
        assertNull(BlockDocCommentHelper.extractLineCommentsInside(lines, 3, 4))
        assertNull(BlockDocCommentHelper.extractLineCommentsInside(listOf("{", "// @step: X", "}"), 1, 2))
    }

    @Test
    fun skipsSeparatorsAndDirectivesInsideBodies() {
        val lines = listOf("{", "// -----", "// Retry once", "// NOPMD", "// with a delay", "// -----", "// @end", "}")
        val comment = BlockDocCommentHelper.extractLineCommentsInside(lines, 1, 7)
        assertEquals(listOf("Retry once", "", "with a delay"), comment?.prose)
        assertEquals(2..4, comment?.lines)
        assertNull(BlockDocCommentHelper.extractLineCommentsInside(listOf("{", "// -----", "//", "}"), 1, 3))
    }

    @Test
    fun skipsDecorativeLinesOfDocComments() {
        val banner = """
            /*******************
             * Parses the input.
             * ----
             * // e.g. 1 + 2
             * **Never** fails.
             ******************/
            f() {
            }
        """.trimIndent().lines()
        val comments = leadingComments(banner, 6)
        assertEquals(listOf("Parses the input.", "// e.g. 1 + 2", "**Never** fails."), comments.lines)
        assertEquals(0, comments.firstCommentLine)
        val bold = listOf("/** **Never** fails.", "**Always** fast. ***/", "f() {", "}")
        assertEquals(listOf("**Never** fails.", "**Always** fast."), leadingComments(bold, 2).lines)
        assertNull(leadingComments(listOf("/*************/", "f() {", "}"), 1).firstCommentLine)
        assertNull(leadingComments(listOf("/**/", "f() {", "}"), 1).firstCommentLine)
    }

    @Test
    fun codeBehindADocCommentIsNotPartOfIt() {
        val lines = listOf("/** Parses. */ int parse() {", "    return 1;", "}")
        assertEquals(listOf("Parses."), leadingComments(lines, 0).lines)
    }

    @Test
    fun commentOpenersInsideOfADocCommentAreTextUnlessCommentsCanBeNested() {
        val lines = listOf("/**", " * Handles /api/* requests.", " */", "handle() {", "}")
        assertEquals(listOf("Handles /api/* requests."), leadingComments(lines, 3).lines)
        assertNull(leadingComments(lines, 3, CommentSyntax.JVM_STYLE).firstCommentLine)

        val nested = listOf("/**", " * Runs", " * /* the", " * body */", " * once.", " */", "run() {", "}")
        val prose = listOf("Runs", "/* the", "body */", "once.")
        assertEquals(prose, leadingComments(nested, 6, CommentSyntax.JVM_STYLE).lines)
        assertEquals(prose, leadingComments(nested, 0, CommentSyntax.JVM_STYLE).lines)
        val plain = listOf("/* a /** b */", " */", "run() {", "}")
        assertNull(leadingComments(plain, 2, CommentSyntax.JVM_STYLE).firstCommentLine)
    }

    private fun leadingComments(
        lines: List<String>,
        elementStartLine: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ) = BlockDocCommentHelper.extractLeadingCommentsFromLines(lines, elementStartLine, lines.lastIndex, syntax)
}
