package com.semanticunderstanding.lang.tsjs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests for [JsDocReader]: which JSDoc belongs to a declaration, and which facts its tags contribute. */
class JsDocReaderTest {

    @Test
    fun `reads parameters, results, and errors`() {
        assertEquals(
            listOf(
                "Parameter id: Primary key",
                "Parameter options.limit: Page size, at most 100",
                "Parameter locale: BCP 47 tag",
                "Returns the user",
                "Throws NotFoundError: when there is none",
            ),
            facts(
                """
                /**
                 * Loads a user.
                 *
                 * @param id - Primary key
                 * @param {number} [options.limit=10] - Page size,
                 *   at most 100
                 * @arg {string} locale BCP 47 tag
                 * @returns {Promise<{ id: string }>} the user
                 * @throws {NotFoundError} when there is none
                 */
                """,
            ),
        )
    }

    @Test
    fun `mentions types only without a text`() {
        assertEquals(
            listOf("Parameter id: string", "Parameter name", "Returns Promise<void>", "Throws RangeError"),
            facts(
                """
                /**
                 * @param {string} id
                 * @param name
                 * @return {Promise<void>}
                 * @exception {RangeError}
                 */
                """,
            ),
        )
    }

    @Test
    fun `skips other and incomplete tags`() {
        assertEquals(
            listOf("Returns User or null", "Throws if the file is locked"),
            facts(
                """
                /**
                 * @example
                 * load('a');
                 * @template T
                 * @param
                 * @returns {@link User} or null
                 * @throws if the file is locked
                 * @throws
                 */
                """,
            ),
        )
        assertEquals(emptyList<String>(), facts("/** Only prose with user@example.com. */"))
        assertEquals(listOf("Returns {unbalanced"), facts("/** @returns {unbalanced */"))
        assertEquals(listOf("Returns the size"), facts("/** @returns the size */"))
    }

    @Test
    fun `tells prose from tags`() {
        assertTrue(hasProse("/** Loads. */"))
        assertTrue(hasProse("/**\n * Loads.\n * @returns x\n */"))
        assertFalse(hasProse("/** @returns x */"))
        assertFalse(hasProse("/**\n *\n * @returns x\n */"))
        assertFalse(hasProse("/** */"))
    }

    @Test
    fun `finds the JSDoc of a declaration`() {
        assertEquals(0..2, find("/**\n * Doc.\n */\nfoo() {", startLine = 3))
        assertEquals(0..0, find("/** Doc. */ foo() {", startLine = 0))
        assertEquals("// comments may follow", 0..0, find("/** @internal */\n// note\nfoo() {", startLine = 2))
        assertEquals("directives may follow", 0..0, find("/** Doc. */\n/* istanbul ignore next */\nfoo() {", startLine = 2))
        assertEquals("between decorators", 1..1, find("@dec()\n/** Doc. */\nfoo() {", startLine = 0, keywordLine = 2))
    }

    @Test
    fun `ignores comments that belong to something else`() {
        assertNull(find("/** File overview. */\n\nfoo() {", startLine = 2))
        assertNull(find("/* Doc. */\nfoo() {", startLine = 1))
        assertNull(find("let a; /** trailing */\nfoo() {", startLine = 1))
        assertNull(find("foo() {", startLine = 0))
    }

    private fun facts(source: String): List<String> = JsDocReader.facts(source.trimIndent().lines())

    private fun hasProse(source: String): Boolean = JsDocReader.hasProse(source.lines())

    private fun find(source: String, startLine: Int, keywordLine: Int = startLine): IntRange? =
        JsDocReader.find(source.lines(), startLine, keywordLine)
}
