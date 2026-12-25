package com.semanticunderstanding.core.freshness

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [GitBlameFreshnessProvider] porcelain parsing and freshness evaluation.
 */
class GitBlameFreshnessProviderTest {

    @Test
    fun `parses committed and uncommitted porcelain timestamps`() {
        val porcelain = """
            1111111111111111111111111111111111111111 1 1 1
            author Alice
            author-time 1700000000
            	/// Old doc comment
            2222222222222222222222222222222222222222 2 2 1
            author Bob
            author-time 1700005000
            	fn foo() {
            0000000000000000000000000000000000000000 3 3 1
            author Not Committed Yet
            author-time 1700009000
            	    let x = 2;
        """.trimIndent()

        val timestamps = GitBlameFreshnessProvider.parsePorcelainTimestamps(porcelain)
        assertEquals(1700000000L, timestamps[1])
        assertEquals(1700005000L, timestamps[2])
        assertEquals(Long.MAX_VALUE, timestamps[3])
    }

    @Test
    fun `git describes every commit only once, and repositories may use longer hashes`() {
        for (length in listOf(40, 64)) {
            val (first, second) = listOf("1", "2").map { it.repeat(length) }
            val porcelain = listOf(
                "$first 1 1 1", "author-time 1700000000", "\t/// Doc comment",
                "$second 2 2 1", "author-time 1700005000", "\tfn foo() {",
                "$first 3 3 2", "\t    let x = 2;",
                "$first 4 4", "\t}",
            ).joinToString("\n")
            assertEquals(
                mapOf(1 to 1700000000L, 2 to 1700005000L, 3 to 1700000000L, 4 to 1700000000L),
                GitBlameFreshnessProvider.parsePorcelainTimestamps(porcelain),
            )
        }
    }

    @Test
    fun `marks block stale when body timestamp is newer than comment timestamp`() {
        val timestamps = mapOf(
            1 to 1700000000L, // comment line (0-based 0)
            2 to 1700000000L, // fn header (0-based 1)
            3 to 1700005000L, // edited body line (0-based 2)
        )

        assertEquals(
            FreshnessStatus.STALE,
            GitBlameFreshnessProvider.evaluateFreshness(timestamps, commentRange = 0..0, codeLines = 1..2),
        )
    }

    @Test
    fun `only lines of code can make a description stale`() {
        fun statusOf(timestamps: Map<Int, Long>, codeLines: Set<Int>) =
            GitBlameFreshnessProvider.evaluateFreshness(timestamps, commentRange = 0..0, codeLines = codeLines)
        // Another comment, or the end of a docstring sharing its line with code
        assertEquals(FreshnessStatus.FRESH, statusOf(mapOf(1 to 100, 2 to 500, 3 to 100), setOf(2)))
        assertEquals(FreshnessStatus.FRESH, statusOf(mapOf(1 to 100, 2 to 100, 3 to 100), setOf(0, 1, 2)))
        val noDescription = GitBlameFreshnessProvider.evaluateFreshness(mapOf(1 to 100, 2 to 500), IntRange.EMPTY, setOf(0, 1))
        assertEquals(FreshnessStatus.FRESH, noDescription)
    }

    @Test
    fun `marks block fresh when comment is at least as new as body`() {
        val timestamps = mapOf(
            1 to 1700005000L, // updated comment
            2 to 1700005000L, // body
            3 to 1700001000L, // older body line
        )

        assertEquals(
            FreshnessStatus.FRESH,
            GitBlameFreshnessProvider.evaluateFreshness(timestamps, commentRange = 0..0, codeLines = 1..2),
        )
    }
}
