package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText

/** The counterpart of `codeCopies.test.ts`. */
class CodeCopiesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var directory: Path
    private lateinit var copies: CodeCopies

    @Before
    fun setUp() {
        directory = temporaryFolder.root.toPath().resolve("data").resolve("verified-code")
        copies = CodeCopies(directory)
    }

    @Test
    fun `keeps whole blocks by their description and code`() {
        val code = verified(KEY, "// Doubles", "fn f(x) {", "", "\treturn x * 2; // ü", "}")
        assertNull(read(code.bodyHash))
        copies.save(emptyList())
        assertFalse(directory.exists())

        copies.save(listOf(code))
        assertEquals(code.lines, read(code.bodyHash))
        assertEquals(listOf("$FILE-${code.bodyHash}.txt"), directory.listDirectoryEntries().map { it.name })
        // The code is the same, so the last form counts
        val formatted = verified("renamed.rs::load::112233445566#3", "fn f(x) { return x * 2; }")
        copies.save(listOf(formatted))
        assertEquals(formatted.lines, read(code.bodyHash))
    }

    @Test
    fun `tells apart blocks with the same code`() {
        val other = "a.rs::load::aabbccddeeff#0"
        val first = verified(KEY, "// First", "go();")
        val second = verified(other, "// Second", "  go();")
        copies.save(listOf(first, second))
        assertEquals(first.lines, read(first.bodyHash))
        assertEquals(second.lines, read(first.bodyHash, other))
        // The description had another wording when its code was verified, or the block was not known yet
        assertEquals(true, read(first.bodyHash, "a.rs::load::000000000000#0") in listOf(first.lines, second.lines))
        copies.save(listOf(verified(null, "wait();")))
        assertEquals(listOf("wait();"), read(hashOf(listOf("wait();"))))
    }

    @Test
    fun `does not return anything but the code asked for`() {
        val code = verified(KEY, "one();")
        copies.save(listOf(code))
        directory.resolve("$FILE-${code.bodyHash}.txt").writeText("two();")
        assertNull(read(code.bodyHash))
        // Hashes are read from a file in the repository
        directory.resolveSibling("secret.txt").writeText("three();")
        assertNull(read("../secret"))
        assertNull(read(""))
        assertNull(read("\u0000"))
    }

    @Test
    fun `keeps a limited number of blocks of limited size`() {
        val many = List(500) { verified(KEY, "f($it);") }
        copies.save(many)
        many.forEachIndexed { index, code ->
            Files.setLastModifiedTime(directory.resolve("$FILE-${code.bodyHash}.txt"), FileTime.fromMillis(1000L + index))
        }
        copies.save(listOf(verified(KEY, "x".repeat(100_001))))
        assertEquals(500, directory.listDirectoryEntries().size)

        // Whatever is saved again is not the oldest anymore
        copies.save(listOf(many[0], verified(KEY, "new();")))
        assertEquals(500, directory.listDirectoryEntries().size)
        assertEquals(many[0].lines, read(many[0].bodyHash))
        assertNull(read(many[1].bodyHash))
        assertEquals(many[2].lines, read(many[2].bodyHash))
    }

    @Test
    fun `goes on after a failure`() {
        val obstacle = directory.parent.apply { writeText("in the way") }
        assertThrows(IOException::class.java) { copies.save(listOf(verified(KEY, "x"))) }
        Files.delete(obstacle)
        copies.save(listOf(verified(KEY, "x")))
        assertEquals(listOf("x"), read(hashOf(listOf("x"))))
        // Half of an emoji
        val torn = verified(KEY, "\"\uD83D\"")
        copies.save(listOf(torn))
        assertEquals(listOf("\"?\""), read(torn.bodyHash))
    }

    @Test
    fun `finds the code that descriptions did match but do not anymore`() {
        fun judged(judgements: Map<String, String>) = judgements.mapValues { (key, hash) ->
            Judgement(hash, if (key.startsWith("Old")) FreshnessStatus.STALE else FreshnessStatus.FRESH)
        }
        fun find(former: Map<String, String>, current: Map<String, String>) =
            CodeCopies.findAbandonedCode(judged(former), judged(current)).joinToString(" ")
        val former = mapOf("A#0" to "a", "B#0" to "b", "A#1" to "a", "Old#0" to "c")
        assertEquals("", find(former, former))
        assertEquals("B#0", find(former, former + mapOf("B#0" to "b2", "Old#0" to "c2")))
        // The blocks cannot be found for the moment
        assertEquals("A#0 B#0 A#1", find(former, emptyMap()))
        // Others have the same code, or have it now
        assertEquals("A#0", find(former, former + ("A#0" to "a2")))
        assertEquals("A#0 B#0", find(mapOf("A#0" to "a", "B#0" to "b"), mapOf("A#0" to "b", "B#0" to "a")))
        assertEquals("A#0", find(mapOf("A#0" to "a", "B#0" to "a"), mapOf("B#0" to "a")))
        // Somebody is typing a description
        assertEquals("", find(mapOf("A#0" to "a", "B#0" to "b"), mapOf("A2#0" to "a", "B#0" to "b")))
        assertEquals("A#0", find(mapOf("A#0" to "a"), mapOf("A2#0" to "a2")))
        assertEquals("the former description has returned", "A#0", find(mapOf("A#0" to "a"), mapOf("Old#0" to "a")))
    }

    private fun verified(key: String?, vararg lines: String) = VerifiedCode(key, hashOf(lines.asList()), lines.asList())

    private fun read(hash: String, key: String = KEY): List<String>? = copies.read(key, hash, CommentSyntax.C_STYLE)

    private fun hashOf(lines: List<String>): String = BlockContentHasher.computeBodyHash(lines, lines.indices)

    private companion object {
        const val KEY = "a.rs::load::112233445566#0"
        const val FILE = "112233445566"
    }
}
