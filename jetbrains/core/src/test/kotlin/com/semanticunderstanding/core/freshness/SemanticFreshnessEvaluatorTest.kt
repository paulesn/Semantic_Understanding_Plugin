package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.freshness.normalization.CodeNormalizer
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

class SemanticFreshnessEvaluatorTest {

    /** One line of comment followed by three lines of code. */
    private val description = BlockDescription(
        block = SemanticBlock(
            startLine = 0,
            endLine = 3,
            summary = "Adds.",
            description = "",
            kind = SemanticBlockKind.FUNCTION,
            depth = 0,
        ),
        key = KEY,
        bodyHash = "hash",
        commentText = "// Adds.",
        commentLines = 0..0,
        codeLines = lazyOf(setOf(1, 2, 3)),
    )

    private data class Result(
        val status: FreshnessStatus?,
        val baselines: Map<String, String?> = emptyMap(),
        val needsBlame: Boolean = false,
        val known: KnownDescription? = null,
    )

    private fun evaluate(
        verifiedHash: String? = null,
        lineTimestamps: Map<Int, Long>? = null,
        previousStatus: FreshnessStatus? = null,
        known: KnownDescription? = null,
    ): Result {
        val evaluation = SemanticFreshnessEvaluator.evaluate(
            listOf(description),
            lines = listOf("// Adds.", "fn add() {", "    a + b", "}"),
            storedHashes = if (verifiedHash == null) emptyMap() else mapOf(KEY to verifiedHash),
            unsavedHashes = emptyMap(),
            lineTimestamps = lineTimestamps,
            known = { code -> known.takeIf { code == description.code } },
            previous = if (previousStatus == null) emptyMap() else mapOf(KEY to Judgement("hash", previousStatus)),
        )
        return Result(evaluation.judgements[KEY]?.status, evaluation.verified, evaluation.needsBlame, evaluation.known[description.code])
    }

    @Test
    fun `a verified hash decides`() {
        assertEquals(Result(FreshnessStatus.FRESH, known = VERIFIED), evaluate(verifiedHash = "hash"))
        val stale = Result(FreshnessStatus.STALE, known = VERIFIED.copy(verifiedHash = "other"))
        assertEquals(stale, evaluate(verifiedHash = "other"))
    }

    @Test
    fun `the age of the lines decides about descriptions that were never verified`() {
        val fresh = Result(FreshnessStatus.FRESH, baselines = mapOf(KEY to "hash"), known = VERIFIED)
        assertEquals(fresh, evaluate(lineTimestamps = mapOf(1 to 20L, 2 to 10L, 3 to 10L, 4 to 10L)))
        val stale = Result(FreshnessStatus.STALE, known = OUTDATED)
        assertEquals(stale, evaluate(lineTimestamps = mapOf(1 to 10L, 2 to 10L, 3 to 20L, 4 to 10L)))
        assertEquals("Files without a history", fresh, evaluate(lineTimestamps = emptyMap()))
    }

    @Test
    fun `newer comments inside of a block do not make its description stale`() {
        val lines = listOf(
            "// Adds.", "fn add() {", "    // @step: Sum", "    a + b", "    /* The end of", "       the step */", "    // @end", "}",
        )
        val block = description.block.copy(endLine = 7)
        val annotated = BlockDescription(
            block, KEY, "hash", "// Adds.", 0..0, lazy { CodeNormalizer.codeLines(lines, CommentSyntax.C_STYLE) },
        )
        fun evaluateAt(codeTime: Long): FreshnessEvaluation {
            val times = listOf(10, 10, 30, codeTime, 30, 30, Long.MAX_VALUE, 10)
            val timestamps = times.withIndex().associate { (line, time) -> line + 1 to time }
            return SemanticFreshnessEvaluator.evaluate(
                listOf(annotated), lines, emptyMap(), emptyMap(), timestamps, { null }, emptyMap(),
            )
        }
        val fresh = evaluateAt(10)
        assertEquals(FreshnessStatus.FRESH, fresh.judgements[KEY]?.status)
        assertEquals(mapOf(KEY to "hash"), fresh.verified)
        assertEquals(FreshnessStatus.STALE, evaluateAt(20).judgements[KEY]?.status)
    }

    @Test
    fun `moving or indenting a block does not verify its description`() {
        val stale = Result(FreshnessStatus.STALE, known = OUTDATED)
        fun sameAge(time: Long) = (1..4).associateWith { time }
        assertEquals(FreshnessStatus.FRESH, evaluate(lineTimestamps = sameAge(Long.MAX_VALUE)).status)
        assertEquals(stale, evaluate(lineTimestamps = sameAge(Long.MAX_VALUE), known = OUTDATED))
        assertEquals("committed", stale, evaluate(lineTimestamps = sameAge(30), known = OUTDATED))
        assertEquals("no history", stale, evaluate(lineTimestamps = emptyMap(), known = OUTDATED))
        assertEquals(FreshnessStatus.FRESH, evaluate(lineTimestamps = sameAge(10), known = OUTDATED).status)
        // Other parts of the comment were adapted
        val other = OUTDATED.copy(text = "// Subtracts.")
        assertEquals(FreshnessStatus.FRESH, evaluate(lineTimestamps = sameAge(Long.MAX_VALUE), known = other).status)
    }

    @Test
    fun `keeps the last status until the age of the lines is known`() {
        assertEquals(Result(FreshnessStatus.UNKNOWN, needsBlame = true), evaluate())
        assertEquals(Result(FreshnessStatus.STALE, needsBlame = true), evaluate(previousStatus = FreshnessStatus.STALE))
    }

    @Test
    fun `a verified hash follows a block that is renamed`() {
        val former = Judgement("former", FreshnessStatus.FRESH)
        fun evaluate(previous: Map<String, Judgement>, formerHash: String = "former", isAgeKnown: Boolean = true) = SemanticFreshnessEvaluator.evaluate(
            listOf(description),
            lines = listOf("// Adds.", "fn add() {", "    a + b", "}"),
            storedHashes = mapOf(FORMER_KEY to formerHash),
            unsavedHashes = emptyMap(),
            lineTimestamps = mapOf(1 to 10L, 2 to 20L, 3 to 10L, 4 to 10L).takeIf { isAgeKnown },
            known = { null },
            previous = previous,
        )
        fun baselinesAfter(vararg previous: Pair<String, Judgement>) = evaluate(previous.toMap()).verified
        assertEquals(mapOf(KEY to "former"), baselinesAfter(FORMER_KEY to former))
        assertEquals("only the name is another one", emptyMap<String, String?>(), evaluate(mapOf(FORMER_KEY to former), formerHash = "hash").verified)
        // Git answers later, and by then the block may have been renamed again
        val waiting = evaluate(mapOf(FORMER_KEY to former), isAgeKnown = false).judgements
        assertEquals(mapOf(KEY to Judgement("hash", FreshnessStatus.UNKNOWN, "former")), waiting)
        assertEquals(mapOf(KEY to "former"), baselinesAfter("a.txt::total::1#0" to waiting.getValue(KEY)))
        // Nobody can tell in these cases
        val none = emptyMap<String, String?>()
        assertEquals("several have disappeared", none, baselinesAfter(FORMER_KEY to former, "a.txt::plus::1#0" to former))
        assertEquals("it had another text", none, baselinesAfter("a.txt::sum::2#0" to former))
        assertEquals("the other one was deleted", none, baselinesAfter(FORMER_KEY to former, KEY to Judgement("hash", FreshnessStatus.STALE)))
    }

    private companion object {
        const val KEY = "a.txt::add::1#0"
        const val FORMER_KEY = "a.txt::sum::1#0"
        val VERIFIED = KnownDescription("// Adds.", verifiedHash = "hash")
        val OUTDATED = KnownDescription("// Adds.", time = 10)
    }
}
