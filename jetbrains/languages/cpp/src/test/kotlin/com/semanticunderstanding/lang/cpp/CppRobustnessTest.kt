package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.testing.ParityFixtures
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import kotlin.random.Random

/** The scanner runs on every keystroke, so it must cope with any intermediate state of a file. */
class CppRobustnessTest {

    private val sources = ParityFixtures.sources("cpp").map { Files.readString(it) }

    @Test
    fun `accepts every prefix of a file`() {
        for (source in sources) for (length in 0..source.length) analyze(source.take(length))
    }

    @Test
    fun `accepts files with characters missing or doubled`() {
        val random = Random(seed = 42)
        for (source in sources) {
            repeat(300) {
                val mutated = StringBuilder(source)
                repeat(random.nextInt(1, 6)) {
                    val position = random.nextInt(mutated.length)
                    when (random.nextInt(3)) {
                        0 -> mutated.deleteCharAt(position)
                        1 -> mutated.insert(position, mutated[position])
                        else -> mutated.insert(position, SPECIAL_CHARACTERS[random.nextInt(SPECIAL_CHARACTERS.length)])
                    }
                }
                analyze(mutated.toString())
            }
        }
    }

    @Test(timeout = 20_000)
    fun `handles extreme nesting and length in linear time`() {
        val count = 10_000
        val units = listOf(
            "{", "(", "[", "if (a) ", "if (a) {", "else ", "a<", "a::", "[&]{", "({;", "a, ", "x ? ", "case 1: ", "return ",
            "A(x)\n", "#ifdef A\nif (x) {\n#endif\n",
        )
        for (unit in units) {
            analyze(unit.repeat(count))
            analyze(unit.repeat(count) + "}".repeat(count))
            analyze("void f() {" + unit.repeat(count) + "}")
        }
        analyze("(".repeat(count) + ")".repeat(count))
        analyze("void f() {\n    if (a) { b(); } else { c(); }\n}\n".repeat(count))
    }

    /** Checks the invariants the editor relies on: lines inside the file, and blocks nested or disjoint. */
    private fun analyze(text: String) {
        val lines = text.lines()
        val structure = CppStructureScanner.scan(text)
        val blocks = CppBlockExtractor.extract(structure, lines)
        val enclosingEnds = ArrayDeque<Int>()
        for (block in blocks) {
            assertTrue(block.startLine in 0 until block.endLine && block.endLine <= lines.lastIndex)
            while (enclosingEnds.isNotEmpty() && enclosingEnds.last() < block.startLine) enclosingEnds.removeLast()
            val isNested = enclosingEnds.isEmpty() || block.endLine <= enclosingEnds.last()
            assertTrue("$block overlaps its predecessor in:\n$text", isNested)
            enclosingEnds.addLast(block.endLine)
        }
        assertTrue(structure.exits.all { it.offset in text.indices && it.line in lines.indices })
    }

    private companion object {
        const val SPECIAL_CHARACTERS = "{}()[]<>;:,\"'#/*\\\n"
    }
}
