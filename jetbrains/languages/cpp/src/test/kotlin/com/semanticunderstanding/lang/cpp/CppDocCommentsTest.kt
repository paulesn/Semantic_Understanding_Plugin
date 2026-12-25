package com.semanticunderstanding.lang.cpp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CppDocCommentsTest {

    /** Description of the code on the last line of [source]. */
    private fun docAbove(source: String): CppDoc? {
        val text = source.trimIndent()
        return CppDocComments(CppLexer.tokenize(text).comments, text.lines()).above(text.lines().lastIndex)
    }

    @Test
    fun `understands every comment style`() {
        val comments = listOf(
            "/// Reads.", "//! Reads.", "/** Reads. */", "/*! Reads. */", "/* Reads. */", "// Reads.", "/**\n * Reads.\n **/",
        )
        for (comment in comments) {
            assertEquals(comment, listOf("Reads."), docAbove("$comment\nvoid read();")?.prose)
        }
    }

    @Test
    fun `renders commands as details`() {
        val doc = docAbove(
            """
            /*!
             * \file reader.hpp
             * \private
             * \headerfile reader.hpp <io/reader.hpp>
             * \brief Reads the \p size next bytes
             *        into a buffer.
             * \param[in] size: Number of bytes,
             *        at most 1024
             * \param out
             * \return The number of bytes read,
             *
             * Blocks until data is available.
             * \retval -1 on failure
             * \pre The reader is open.
             * \code{.cpp}
             * read(1, buffer);
             * \endcode
             * \see \ref write
             */
            void read();
            """,
        )!!

        assertEquals(
            listOf("Reads the size next bytes", "into a buffer.", "Blocks until data is available."),
            doc.prose.filter { it.isNotEmpty() },
        )
        assertEquals(
            listOf(
                "Parameter size: Number of bytes, at most 1024", "Parameter out", "Returns The number of bytes read,",
                "Returns -1: on failure", "Precondition: The reader is open.", "See: write",
            ),
            doc.details,
        )
    }

    @Test
    fun `comments must be directly above and belong to the code below`() {
        assertNull(docAbove("// Separate\n\nvoid run();"))
        assertNull(docAbove("int x; // Trailing\nvoid run();"))
        assertNull(docAbove("int x; /* Trailing\n */\nvoid run();"))
        assertNull(docAbove("///< Documents the previous member\nvoid run();"))
        assertNull(docAbove("// endregion\nvoid run();"))
        assertNull(docAbove("// SPDX-License-Identifier: MIT\n// Reads.\nvoid run();"))
    }

    @Test
    fun `lines below a step marker describe the step`() {
        assertNull(docAbove("// @step: Load\n// Reads the file.\nif (x) {"))
        assertEquals(listOf("Parse it"), docAbove("// @end\n// Parse it\nif (x) {")?.prose)
    }

    @Test
    fun `looks past remarks for tools and at the closest style only`() {
        val doc = docAbove("// Section\n/// Reads.\n// NOLINTNEXTLINE(foo)\n// ----\nvoid run();")

        assertEquals(listOf("Reads."), doc?.prose)
        assertEquals(1, doc?.lines?.first)
        assertNull(docAbove("// clang-format off\nvoid run();"))
    }

    @Test
    fun `a description begins below rulers and directives`() {
        assertEquals(1..3, docAbove("// ----\n// Reads\n// the file.\n// ----\nvoid run();")?.lines)
        assertEquals(1..1, docAbove("// NOLINTBEGIN\n// Reads.\nvoid run();")?.lines)
        assertEquals(0..2, docAbove("/**\n * Reads.\n */\nvoid run();")?.lines)
        assertEquals(2..3, docAbove("// clang-format off\n/// ----\n/// @param a Used\n// NOLINTNEXTLINE\nint size(int a);")?.lines)
    }

    @Test
    fun `a description goes above commands that say nothing`() {
        assertEquals(1..2, docAbove("// ----\n/// \\ingroup io\n// NOLINTNEXTLINE\nvoid run();")?.lines)
        assertEquals(0..2, docAbove("/// \\code\n/// run();\n/// \\endcode\nvoid run();")?.lines)
        assertEquals(emptyList<String>(), docAbove("/// \\ingroup io\nvoid run();")?.prose)
        assertNull(docAbove("///\n// ----\nvoid run();"))
    }

    @Test
    fun `a return description stands in for missing prose`() {
        val doc = docAbove("/// @param a Ignored\n/// @return the size\nint size(int a);")
        assertEquals(listOf("Returns the size"), doc?.prose)
        assertEquals(listOf("Parameter a: Ignored"), doc?.details)

        val parametersOnly = docAbove("/// @param a Used\nint size(int a);")
        assertNotNull(parametersOnly)
        assertEquals(emptyList<String>(), parametersOnly?.prose)
        assertEquals(listOf("Parameter a: Used"), parametersOnly?.details)
    }
}
