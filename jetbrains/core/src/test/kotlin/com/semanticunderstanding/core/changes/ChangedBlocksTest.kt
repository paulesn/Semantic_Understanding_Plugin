package com.semanticunderstanding.core.changes

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The counterpart of `changedBlocks.test.ts`. `ChangedSamples` covers the real languages. */
class ChangedBlocksTest {

    @Test
    fun `everything around a change is open, everything else is not`() {
        val former = "a {\nx\nb {\ny\n}\nc {\nz\n}\n}\nd {\n}"
        assertEquals("open: a b | cards: c d | lines: 0 1 2 3 4 8", compare(former, former.replace("y", "y2")))
        assertEquals("open: a | cards: b c d | lines: 0 7", compare(former, former.replace("x\n", "")))
        assertEquals("open:  | cards: a b c d | lines: ", compare(former, former.replace("d {", "\n\n  d {  ")))
    }

    @Test
    fun `of several copies, nobody can tell which one is new`() {
        val block = "a {\nx\n}\n"
        assertEquals("open: a a | cards:  | lines: 0 1 2 3 4 5", compare(block, block + block))
        assertEquals("open:  | cards: a | lines: ", compare(block + block, block))
        // Only the one outside can be new, as the block around the other one is known
        assertEquals("open: a | cards: b a | lines: 5 6 7", compare("b {\n$block}\n", "b {\n$block}\n$block"))
    }

    @Test
    fun `blocks that say more than their card stay code`() {
        val former = "a {\nif {\nx\n}\n// told {\nx\n// }\nif {\n1\n2\n3\n4\n}\nif {\n1\n2\n3\n}\ny\n}"
        assertEquals("open: a | cards: told if | lines: 0 1 2 3 13 14 15 16 17 18 19", compare(former, former.replace("y", "z")))
    }

    @Test
    fun `a line that belongs to an open block is not hidden`() {
        val former = "a {\n1\n2\n3\n4\n}, b {\n1\n2\n3\n4\n}\n"
        assertEquals("open:  | cards: a b | lines: ", compare(former, former))
        assertEquals("open: a | cards:  | lines: 0 1 2 3 4 5 6", compare(former, former.replace("1\n2\n3\n4\n},", "1\n5\n2\n3\n4\n},")))
    }

    @Test
    fun `lines outside of blocks`() {
        val former = "one\ntwo\n\nthree\nfour\na {\n}\nfive"
        assertEquals("open:  | cards: a | lines: 1", compare(former, former.replace("two", "new")))
        assertEquals("open:  | cards: a | lines: 0 2", compare(former, former.replace("two\n", "")))
        assertEquals("the first line of all", "open:  | cards: a | lines: 0", compare(former, former.replace("one\n", "")))
        assertEquals("the last line of all, without any blank line", "open:  | cards:  | lines: 0", compare("one\ntwo", "one"))
        assertEquals("open:  | cards: a | lines: ", compare(former, former.replace("\nfive", "")))
        assertEquals("open:  | cards: a | lines: 8", compare(former, "$former\nsix"))
        assertEquals("open:  | cards:  | lines: ", compare(former, ""))
        assertEquals("open:  | cards:  | lines: 0", compare("", "one"))
    }

    @Test
    fun `tells what has changed`() {
        val former = "import\na {\nx\nif {\ny\n}\n}\nb {\n}"
        assertEquals("1 block changed since today.", message(former, former.replace("y", "z")))
        assertEquals("2 blocks changed since today.", message(former, former.replace("x", "z").replace("y", "z")))
        val others = former.replace("import\n", "").replace("y", "z")
        assertEquals("1 block and other code changed since today.", message(former, others))
        assertEquals("Code outside of blocks changed since today.", message(former, former.replace("import", "import2")))
        val moved = "b {\n}\nimport\na {\nx\nif {\ny\n}\n}"
        assertEquals("No block changed since today. Some blocks were moved or removed.", message(former, moved))
        assertEquals("No block changed since today. Removed: b.", message(former, former.replace("b {\n}", "")))
        assertEquals("No block changed since today. Removed: a and b.", message(former, "import\nif {\ny\n}"))
    }

    @Test
    fun `tells about blocks that were moved or removed, whatever else has changed`() {
        val former = "if {\ncheck\n}\nif {\nx\n}\nb {\ny\n}\nc {\n}\nend"
        val without = former.replace("if {\ncheck\n}\n", "")
        val some = "Some blocks were moved or removed."
        val other = "Other blocks were moved or removed."
        assertEquals("No block changed since today. $some", message(former, without))
        assertEquals("1 block changed since today. $other", message(former, without.replace("y", "z")))
        assertEquals("No block changed since today. Removed: c. $other", message(former, without.replace("c {\n}\n", "")))
        assertEquals("Code outside of blocks changed since today. $some", message(former, without.replace("end", "END")))
        val swapped = "b {\ny\n}\nif {\ncheck\n}\nif {\nx\n}\nc {\n}\nend"
        assertEquals("1 block changed since today. $other", message(former, swapped.replace("x", "z")))
        assertEquals("a line", "Code outside of blocks changed since today.", message(former, "end\n" + former.replace("\nend", "")))
        assertEquals("1 block changed since today.", message(former, former.replace("check", "test")))
        assertEquals("with the block inside", "No block changed since today. Removed: a.", message("a {\nif {\nx\n}\n}\nb {\n}", "b {\n}"))
    }

    @Test
    fun `tells what is gone from a block that was renamed or changed otherwise`() {
        val former = "a {\nb {\n1\n}\nc {\n2\n}\nif {\n3\n}\nd {\n4\n}\n}"
        val renamed = former.replace("a {", "z {")
        assertEquals("1 block changed since today. Removed: a.", message(former, renamed))
        assertEquals("1 block changed since today. Removed: a and c.", message(former, renamed.replace("c {\n2\n}\n", "")))
        val isTold = "1 block changed since today. Removed: a. Other blocks were moved or removed."
        assertEquals(isTold, message(former, renamed.replace("if {\n3\n}\n", "")))
        assertEquals("nothing is left of it", "1 block changed since today. Removed: a.", message(former, "z {\n}"))
        val guarded = former.replace("c {", "guard\nc {")
        assertEquals("a line between two cards", "2 blocks changed since today.", message(guarded, former.replace("4", "5")))
    }

    @Test
    fun `counts changes that made a block look like another one`() {
        val former = "a {\nif {\nx\nb {\n1\n}\n}\n}\nc {\nif {\ny\nd {\n2\n}\n}\n}"
        assertEquals("2 blocks changed since today.", message(former, former.replace("x", "y").replace("1", "3")))
    }

    @Test
    fun `names what is not there anymore`() {
        fun type(name: String, vararg methods: String) = "$name {\n${methods.joinToString("") { "$it {\n$name $it\n}\n" }}}\n"
        val former = type("A", "run", "stop") + type("B", "run", "stop")
        assertEquals("without its methods", "B", removed(former, type("A", "run", "stop")))
        assertEquals("fun stop() in B", removed(former, type("A", "run", "stop") + type("B", "run")))
        assertEquals("renamed, still with its methods", "A", removed(former, type("C", "run", "stop") + type("B", "run", "stop")))
        val moved = type("A", "run") + type("B", "run") + "stop {\nA stop\n}\nstop {\nB stop\n}"
        assertEquals("moved", "", removed(former, moved))
        // Nobody can tell this from moving and changing it
        val replaced = former.replace("stop {\nA stop\n}\n", "") + type("C", "stop")
        assertEquals("3 blocks changed since today. Other blocks were moved or removed.", message(former, replaced))
        assertEquals("the method of the other type", "B", removed(former, type("A", "run", "stop").replace("A run", "changed")))
        assertEquals("one of two overloads", "fun a()", removed("a {\n}\na {\nx\n}", "a {\n}"))

        assertEquals("on a single line", "", removed("a {\nx\n}", "fun a() = x"))
        assertEquals("what is at its place still mentions it", "", removed("a {\nx\n}", "return a(b)"))
        assertEquals("something else mentions it", "a", removed("a {\nx\n}\nend", "end\nreturn a(b)"))
        assertEquals("only one of them", "a", removed("a {\nx\n}\na {\n}", "fun a() = x"))
        assertEquals("a", removed("a {\nx\n}", "fun ab() = x"))
        assertEquals("that line was there before", "a", removed("a {\nx\n}\nfun a() = y", "fun a() = y"))

        val many = listOf("a", "b", "c", "d", "e").map { "$it {\n}" }
        assertEquals("No block changed since today. Removed: b, c, d and e.", message(many.joinToString("\n"), many[0]))
        assertEquals("No block changed since today. Removed: a, b, c and 2 more.", message(many.joinToString("\n"), ""))
    }

    @Test
    fun `finds the places that differ`() {
        assertEquals("", hunksOf("abc", "abc"))
        assertEquals("", hunksOf("", ""))
        assertEquals("b>x@1", hunksOf("abc", "axc"))
        assertEquals("b>@1", hunksOf("abc", "ac"))
        assertEquals(">b@1", hunksOf("ac", "abc"))
        assertEquals("abc>@0", hunksOf("abc", ""))
        assertEquals(">abc@0", hunksOf("", "abc"))
        assertEquals("a>x@0 d>y@3", hunksOf("abcdef", "xbcyef"))
        assertEquals("one of several similar parts", "y}{>@5", hunksOf("a{x}{y}{z}b", "a{x}{z}b"))
        assertEquals("nothing that occurs once is in both", "xa>@0 >y@4", hunksOf("xa{}{}{}", "{}{}y{}"))
        assertEquals("the longer part stays", ">xyz@0 xyz>@13", hunksOf("0123456789xyz", "xyz0123456789"))
        assertEquals("xyz>@0 >xyz@10", hunksOf("xyz0123456789", "0123456789xyz"))
    }

    /** The former characters of each place, the current ones, and where they are. */
    private fun hunksOf(former: String, current: String): String =
        Hunks.between(former.map(Char::toString), current.map(Char::toString)).joinToString(" ") {
            "${former.substring(it.formerStart, it.formerEnd)}>${current.substring(it.start, it.end)}@${it.start}"
        }

    @Test
    fun `tells where each of the former lines is`() {
        fun places(former: String, current: String): String {
            val hunks = Hunks.between(former.map(Char::toString), current.map(Char::toString))
            return Hunks.placesIn(hunks, former.length).joinToString(" ") {
                when (it) {
                    is Place.SameLine -> "${it.line}"
                    is Place.Replaced -> "#${it.hunk}"
                }
            }
        }
        assertEquals("0 1 2", places("abc", "abc"))
        assertEquals("#0 2 3 #1 4 5", places("abcdef", "xxbcef"))
        assertEquals("1 2", places("ab", "cab"))
        assertEquals("#0 #0", places("ab", ""))
    }

    @Test
    fun `copes with any text`() {
        fun count(former: List<String>, current: List<String>) =
            Hunks.between(former, current).sumOf { it.formerEnd - it.formerStart + it.end - it.start }
        // Every division makes only one more line unique
        val nested = (0 until 8000).flatMap { listOf("$it", "${it + 1}") }
        assertTrue(count(nested, nested.reversed()) > 0)
        assertEquals(60_000, count(List(30_000) { "a$it" }, List(30_000) { "b$it" }))
        assertTrue(count(List(30_000) { "${it % 7}" }, List(29_000) { "${it % 5}" }) <= 59_000)
    }

    @Test
    fun `white space only counts where it means something`() {
        fun keys(syntax: CommentSyntax, vararg lines: String) = TextVersion.of(lines.asList(), emptyList(), syntax).keys
        assertEquals(listOf("a b", null, "}", null), keys(CommentSyntax.C_STYLE, "  a b ", " ", "\t}", ""))
        assertEquals(listOf("  a:", null, "    b"), keys(CommentSyntax.HASH_STYLE, "  a: ", "   ", "    b"))
        val string = keys(CommentSyntax.JVM_STYLE, " a = \"\"\" ", "  b ", "", "  \"\"\" ")
        assertEquals(listOf("a = \"\"\" ", "  b ", "", "  \"\"\""), string)

        fun same(a: String, b: String) = version(a).hasSameLinesAs(version(b))
        assertTrue(same("a\n\n  b", " a \nb\n"))
        assertFalse(same("a\nb", "b\na"))
        assertFalse(same("a\nb", "a"))
        assertFalse(same("a", "a\nb"))
        assertTrue(same("", "\n"))
    }

    private fun compare(former: String, current: String): String {
        val changes = ChangedBlocks.find(version(former), version(current))
        fun names(blocks: List<SemanticBlock>) = blocks.joinToString(" ") { it.summary }
        return "open: ${names(changes.changed)} | cards: ${names(changes.cards)} | lines: ${changes.openLines.joinToString(" ")}"
    }

    private fun message(former: String, current: String): String =
        ChangedBlocks.find(version(former), version(current)).describe("today")

    private fun removed(former: String, current: String): String =
        ChangedBlocks.find(version(former), version(current)).removed.joinToString(", ")

    /** Blocks of [text]: `name {` up to the `}` on the same level is a function, `// name {` up to `// }` something described. */
    private fun version(text: String): TextVersion {
        val lines = text.lines()
        val open = mutableListOf<Int>()
        val blocks = mutableListOf<SemanticBlock>()
        for ((index, line) in lines.withIndex()) {
            if (Regex("^\\s*(// )?}").containsMatchIn(line)) {
                val start = open.removeLastOrNull()
                if (start != null) blocks += blockOf(lines[start], start, index)
            }
            if (line.trimEnd().endsWith("{")) open += index
        }
        return TextVersion.of(lines, blocks.sortedWith(compareBy({ it.startLine }, { -it.endLine })), CommentSyntax.C_STYLE)
    }

    private fun blockOf(firstLine: String, startLine: Int, endLine: Int): SemanticBlock {
        val (comment, name) = checkNotNull(Regex("^\\s*(// )?}?,? ?(\\w*)").find(firstLine)).destructured
        val isFunction = comment.isEmpty() && name.isNotEmpty() && name != "if"
        return SemanticBlock(
            startLine = startLine,
            endLine = endLine,
            summary = name,
            description = "",
            kind = if (isFunction) SemanticBlockKind.FUNCTION else SemanticBlockKind.CONTROL_FLOW,
            depth = 0,
            hasExplicitDescription = comment.isNotEmpty(),
            annotationTargetLine = startLine,
            header = "fun $name()".takeIf { isFunction },
            symbolName = name.takeIf { isFunction },
        )
    }
}
