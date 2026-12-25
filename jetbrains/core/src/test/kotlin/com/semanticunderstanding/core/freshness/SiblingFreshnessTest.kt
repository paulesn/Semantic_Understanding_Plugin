package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Judges descriptions of the same name and wording, whose identity keys only differ in a counter. */
class SiblingFreshnessTest {

    /** Verified hashes in the hash file by counter. */
    private val stored = mutableMapOf<String, String>()
    private val unsaved = mutableMapOf<String, String?>()
    private val known = mutableMapOf<String, KnownDescription>()
    private var previous = emptyMap<String, Judgement>()
    private var hidden = emptyList<HiddenDescription>()

    /**
     * Evaluates a file with one block for each of [codes], and returns their statuses. A block consists of a comment and a
     * line of code. The blocks of those ending with a question mark are not found because they are incomplete, a hyphen only
     * hides the name.
     *
     * @param ages Age of these two lines, by default none, so that everything not known to be outdated is trusted.
     */
    private fun show(codes: String, ages: ((String) -> Pair<Long, Long>)? = null, isBlameKnown: Boolean = true): String {
        val counters = mutableMapOf<String, Int>()
        val descriptions = codes.split(' ').withIndex().filterNot { (_, code) -> code.endsWith('?') }.map { (index, code) ->
            val line = 2 * index
            val name = if (code.endsWith('-')) "FUNCTION" else "new"
            val counter = counters.merge(name, 1, Int::plus)!! - 1
            val block = SemanticBlock(line, line + 1, "Creates it.", "", SemanticBlockKind.FUNCTION, 0, symbolName = name)
            BlockDescription(block, "a.txt::$name::1#$counter", code, "// Creates it.", line..line, lazyOf(setOf(line + 1)))
        }
        val timestamps = descriptions.flatMap { description ->
            val (comment, code) = ages?.invoke(description.bodyHash) ?: return@flatMap emptyList()
            listOf(description.commentLines.first + 1 to comment, description.codeLines.value.first() + 1 to code)
        }
        val lines = codes.split(' ').flatMap { listOf("    // Creates it.", "    $it") }
        val evaluation = SemanticFreshnessEvaluator.evaluate(
            descriptions, lines, stored, unsaved, timestamps.toMap().takeIf { isBlameKnown }, known::get, previous, hidden,
        )
        known += evaluation.known
        unsaved += evaluation.verified
        previous = evaluation.judgements
        hidden = evaluation.hidden
        return descriptions.joinToString(" ") { previous.getValue(it.key).status.name }
    }

    private fun save() {
        for ((key, hash) in unsaved) if (hash != null) stored[key] = hash else stored -= key
        unsaved.clear()
    }

    /** Forgets everything but the hash file. */
    private fun restart() {
        unsaved.clear()
        known.clear()
        previous = emptyMap()
        hidden = emptyList()
    }

    private fun storedCodes(): String = (0..9).mapNotNull { stored["a.txt::new::1#$it"] }.joinToString(" ")

    /** Starts with a saved file in which all of [codes] are verified. */
    private fun startWith(codes: String) {
        stored.clear()
        restart()
        show(codes)
        save()
        assertEquals(codes, storedCodes())
    }

    private fun markFresh(index: Int, code: String) {
        unsaved["a.txt::new::1#$index"] = code
    }

    /** Runs [scenario] without saving in between, and with saving and even restarting after each step. */
    private fun inEachWay(codes: String, scenario: (name: String, step: () -> Unit) -> Unit) {
        val steps = mapOf("unsaved" to {}, "saved" to ::save, "restarted" to { save(); restart() })
        for ((name, step) in steps) {
            startWith(codes)
            scenario(name, step)
        }
    }

    @Test
    fun `adding and removing siblings does not affect the others`() = inEachWay("a b c") { name, step ->
        assertEquals(name, "FRESH FRESH FRESH FRESH", show("d a b c"))
        step()
        assertEquals(name, "FRESH FRESH FRESH", show("d a c"))
        step()
        assertEquals(name, "FRESH FRESH FRESH FRESH", show("d a c e"))
        step()
        assertEquals(name, "STALE FRESH FRESH STALE", show("d2 a c e2"))
        save()
        assertEquals(name, "d a c e", storedCodes())
    }

    @Test
    fun `swapped siblings stay verified and can become outdated`() = inEachWay("a b") { name, step ->
        assertEquals(name, "FRESH FRESH", show("b a"))
        step()
        assertEquals(name, "FRESH STALE", show("b a2"))
        step()
        assertEquals(name, "FRESH FRESH", show("b a"))
        save()
        assertEquals(name, "b a", storedCodes())
    }

    @Test
    fun `an outdated sibling stays outdated wherever it goes`() {
        for (isSaving in listOf(false, true)) {
            startWith("a b c")
            fun check(expected: String, codes: String) {
                assertEquals("$codes, saving: $isSaving", expected, show(codes))
                if (isSaving) save()
            }
            check("STALE FRESH FRESH", "a2 b c")
            check("FRESH STALE FRESH FRESH", "d a2 b c")
            check("FRESH FRESH FRESH STALE", "d b c a2")
            // Cut and pasted
            check("FRESH FRESH FRESH", "d b c")
            check("FRESH STALE FRESH FRESH", "d a2 b c")
            check("FRESH STALE STALE FRESH", "d a2 b2 c")
            check("FRESH STALE STALE FRESH", "d b2 a2 c")
            save()
            restart()
            check("FRESH STALE STALE FRESH", "d b2 a2 c")
            check("FRESH FRESH FRESH FRESH", "d b a c")
        }
    }

    @Test
    fun `a change of one of several equal siblings is noticed`() = inEachWay("a a") { name, step ->
        assertEquals(name, "STALE FRESH", show("a2 a"))
        step()
        assertEquals(name, "STALE FRESH", show("a2 a"))
        assertEquals(name, "FRESH FRESH", show("a a"))
        step()
        assertEquals(name, "FRESH STALE", show("a a2"))
        assertEquals(name, "FRESH FRESH FRESH", show("b a a"))
        step()
        assertEquals(name, "FRESH FRESH STALE", show("b a a2"))
    }

    @Test
    fun `a copy with the former code does not take the place of the outdated original`() = inEachWay("a") { name, step ->
        assertEquals(name, "STALE", show("a2"))
        assertEquals(name, "STALE FRESH", show("a2 a"))
        step()
        assertEquals(name, "STALE FRESH", show("a2 a"))
    }

    @Test
    fun `changes are noticed while git has not answered yet`() {
        startWith("a b")
        assertEquals("UNKNOWN FRESH FRESH", show("c a b", isBlameKnown = false))
        assertEquals("UNKNOWN STALE FRESH", show("c a2 b", isBlameKnown = false))
        assertEquals("FRESH STALE FRESH", show("c a2 b"))
        save()
        assertEquals("c a b", storedCodes())
    }

    @Test
    fun `the age of the lines decides about siblings that were never verified`() {
        fun ages(code: String) = if (code.startsWith("old")) 10L to 20L else 10L to 10L
        assertEquals("STALE FRESH", show("old b", ::ages))
        // Moved code is as new as its description
        fun moved(code: String) = if (code.startsWith("old")) 30L to 30L else 10L to 10L
        assertEquals("FRESH STALE", show("b old", ::moved))
        assertEquals("FRESH", show("b", ::moved))
        assertEquals("FRESH FRESH", show("c b", ::ages))
        assertEquals("STALE FRESH FRESH", show("old c b", ::moved))
        assertEquals("STALE STALE FRESH FRESH", show("old old2 c b", ::ages))
        assertEquals("UNKNOWN STALE STALE FRESH FRESH", show("d old old2 c b", isBlameKnown = false))
        assertEquals("FRESH STALE STALE FRESH FRESH", show("d old old2 c b", ::moved))
    }

    @Test
    fun `what was verified for one sibling counts for it only`() {
        startWith("a b")
        assertEquals("STALE FRESH", show("a2 b"))
        markFresh(0, "a2")
        assertEquals("FRESH FRESH", show("a2 b"))
        assertEquals("FRESH STALE", show("a2 b2"))
        assertEquals("STALE FRESH", show("b2 a2"))
        // Generated for code equal to that of a sibling, but changed since
        show("c b2 a2", isBlameKnown = false)
        markFresh(0, "a2")
        assertEquals("STALE STALE FRESH", show("c b2 a2"))
    }

    @Test
    fun `a generated description counts for the sibling that is found later`() {
        startWith("a b")
        hidden += HiddenDescription(KnownDescription("// Creates it.", verifiedHash = "c"), siblingKey = null, count = Int.MAX_VALUE)
        assertEquals("FRESH FRESH", show("a b c?"))
        // Another one is added in the meantime
        assertEquals("FRESH FRESH FRESH", show("d a b c?"))
        assertEquals("FRESH FRESH FRESH STALE", show("d a b c2", isBlameKnown = false))
        assertEquals("FRESH FRESH FRESH FRESH", show("d a b c"))
        // It does not count twice
        assertEquals("FRESH FRESH FRESH FRESH FRESH", show("d a b c e"))
    }

    @Test
    fun `changes of code that is incomplete for a moment are noticed`() {
        for (isSaving in listOf(false, true)) {
            startWith("a b c")
            fun check(expected: String, codes: String) {
                assertEquals("$codes, saving: $isSaving", expected, show(codes))
                if (isSaving) save()
            }
            check("FRESH FRESH", "a? b c")
            check("STALE FRESH FRESH", "a2 b c")
            check("FRESH FRESH", "a2? b c")
            check("FRESH FRESH FRESH", "d a2? b c")
            check("FRESH STALE FRESH FRESH", "d a3 b c")
            // An unclosed string can hide all of them
            check("", "d? a3? b? c?")
            check("FRESH STALE STALE FRESH", "d a3 b2 c")
            check("FRESH FRESH FRESH FRESH", "d a b c")
            check("FRESH FRESH FRESH FRESH", "d- a b c")
            check("STALE FRESH FRESH FRESH", "d2 a b c")
            check("FRESH FRESH FRESH FRESH", "d a b c")
            // The incomplete one is removed
            check("FRESH FRESH FRESH", "d a b? c")
            check("FRESH FRESH FRESH", "d a c")
            check("FRESH FRESH FRESH FRESH", "d a e c")
            save()
            assertEquals("d a e c", storedCodes())
        }
    }

    @Test
    fun `a sibling that was cut stays verified when it is pasted after saving`() {
        startWith("a b")
        // Git often takes the comment of a moved function for that of another one
        fun misjudged(@Suppress("UNUSED_PARAMETER") code: String) = 10L to 20L
        assertEquals("FRESH", show("b", ::misjudged))
        save()
        assertEquals("FRESH FRESH", show("b a", ::misjudged))
        assertEquals("FRESH", show("a", ::misjudged))
        save()
        assertEquals("FRESH FRESH", show("a b", ::misjudged))
    }

    @Test
    fun `an outdated sibling stays outdated if another is removed while git has not answered yet`() {
        startWith("a")
        assertEquals("STALE", show("a2"))
        assertEquals("UNKNOWN STALE", show("c a2", isBlameKnown = false))
        assertEquals("STALE", show("a2", isBlameKnown = false))
        assertEquals("STALE", show("a2"))

        // The same without a verified hash
        restart()
        fun ages(code: String) = if (code == "old") 10L to 20L else 10L to 10L
        assertEquals("FRESH STALE FRESH", show("a old b", ::ages))
        save()
        assertEquals("FRESH FRESH STALE FRESH", show("a c old b", ::ages))
        unsaved.clear()
        assertEquals("FRESH STALE FRESH", show("a old b", isBlameKnown = false))
    }

    @Test
    fun `undoing a change restores what was verified`() {
        startWith("a b c")
        assertEquals("FRESH FRESH", show("a c"))
        // Something else was changed, so the text is still unsaved
        assertEquals("FRESH FRESH FRESH", show("a b c", { 10L to 20L }))
        unsaved.clear()
        assertEquals("FRESH FRESH FRESH", show("a b c", { 10L to 20L }))
        assertEquals(emptyMap<String, String?>(), unsaved)
    }
}
