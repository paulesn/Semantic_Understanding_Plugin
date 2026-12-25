package com.semanticunderstanding.lang.cpp

import org.junit.Assert.assertEquals
import org.junit.Test

class CppOccurrenceFinderTest {

    private val source = """
        #define LIMIT 10 // LIMIT
        int count = LIMIT;
        struct Config { int size; };

        int first(const Config& config, int count) {
            // count
            int size = config.size + count, total{0};
            for (auto& [key, value] : entries) {
                total += value * size;
            }
            auto add = [&, step = 2](int amount) { total += amount * step; };
            if (count > LIMIT) goto done;
            std::vector<Config*> items;
            use(items, "count");
        done:
            return total * count;
        }

        int second(Config* config) {
            return config->size * count + first(*config, this->count);
        }
    """.trimIndent()

    /** Lines (0-based) on which the name at the [occurrence]-th mention of [name] in the text is found again. */
    private fun lines(name: String, occurrence: Int): List<Int> {
        val offset = Regex("\\b$name\\b").findAll(source).elementAt(occurrence).range.first
        val found = CppOccurrenceFinder.find(source, CppStructureScanner.scan(source), offset)
        found.forEach { assertEquals(name, source.substring(it)) }
        return found.map { range -> source.substring(0, range.first).count { it == '\n' } }
    }

    @Test
    fun `parameters and local variables are limited to their function`() {
        assertEquals(listOf(4, 6, 11, 15), lines("count", 1))
        assertEquals(listOf(4, 6), lines("config", 0))
        assertEquals(listOf(6, 8), lines("size", 1))
        assertEquals(listOf(6, 8, 10, 15), lines("total", 0))
        assertEquals(listOf(12, 13), lines("items", 0))
    }

    @Test
    fun `bindings, captures, lambda parameters, and labels are local`() {
        assertEquals(listOf(7, 8), lines("value", 0))
        assertEquals(listOf(10, 10), lines("step", 0))
        assertEquals(listOf(10, 10), lines("amount", 0))
        assertEquals(listOf(11, 14), lines("done", 0))
    }

    @Test
    fun `members, functions, and globals are searched in the whole file`() {
        assertEquals(listOf(2, 6, 6, 8, 19), lines("size", 0))
        assertEquals(listOf(2, 6, 6, 8, 19), lines("size", 2))
        assertEquals(listOf(4, 19), lines("first", 0))
        assertEquals(listOf(2, 4, 12, 18), lines("Config", 1))
        assertEquals(listOf(1, 4, 6, 11, 15, 19, 19), lines("count", 0))
        assertEquals(listOf(1, 4, 6, 11, 15, 19, 19), lines("count", 7))
    }

    @Test
    fun `macros are found in directives`() {
        assertEquals(listOf(0, 1, 11), lines("LIMIT", 0))
        assertEquals(listOf(0, 1, 11), lines("LIMIT", 2))
    }

    @Test
    fun `a product is not a declaration`() {
        val text = "void f() {\n    x = a * b;\n    y(a * b);\n    a * c = d;\n}\nint b;"
        val structure = CppStructureScanner.scan(text)

        assertEquals(3, CppOccurrenceFinder.find(text, structure, text.indexOf("b;")).size)
        assertEquals(1, CppOccurrenceFinder.find(text, structure, text.indexOf("c =")).size)
    }

    @Test
    fun `finds nothing at keywords, literals, and comments`() {
        val structure = CppStructureScanner.scan(source)

        for (text in listOf("int first", "// count", "10 //", "\"count\"", "+ count")) {
            val offset = source.indexOf(text) + if (text.startsWith("//")) 4 else 0
            assertEquals(text, emptyList<IntRange>(), CppOccurrenceFinder.find(source, structure, offset))
        }
        assertEquals(emptyList<IntRange>(), CppOccurrenceFinder.find("", CppStructureScanner.scan(""), 0))
    }

    @Test
    fun `a caret behind the name selects it`() {
        assertEquals(2, CppOccurrenceFinder.find("a = b; b", CppStructureScanner.scan("a = b; b"), 5).size)
    }
}
