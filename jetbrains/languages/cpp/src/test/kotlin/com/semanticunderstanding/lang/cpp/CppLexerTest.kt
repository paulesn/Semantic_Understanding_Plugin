package com.semanticunderstanding.lang.cpp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CppLexerTest {

    private fun tokens(text: String): List<String> = CppLexer.tokenize(text).tokens.map { it.text }

    @Test
    fun `reads raw strings up to their own delimiter`() {
        val tokens = CppLexer.tokenize("auto s = u8R\"x(a \" )\" // {\n)x\"; next").tokens

        assertEquals(listOf("auto", "s", "=", "u8R\"x(a \" )\" // {\n)x\"", ";", "next"), tokens.map { it.text })
        assertEquals(0, tokens[3].line)
        assertEquals(1, tokens[3].endLine)
        assertEquals(1, tokens[5].line)
    }

    @Test
    fun `an unterminated raw string ends with its line`() {
        assertEquals(listOf("f", "(", "R\"(open", "}"), tokens("f(R\"(open\n}"))
        assertEquals(listOf("R\"bad delimiter(\"", ";"), tokens("R\"bad delimiter(\";"))
    }

    @Test
    fun `keeps escapes, prefixes, and suffixes inside literals`() {
        assertEquals(listOf("L\"a\\\"b\"", ","), tokens("L\"a\\\"b\","))
        assertEquals(listOf("\"12\"_kb", ";"), tokens("\"12\"_kb;"))
        assertEquals(listOf("'\\''", "u'\"'", "'{'"), tokens("'\\'' u'\"' '{'"))
    }

    @Test
    fun `tells digit separators from character literals`() {
        assertEquals(listOf("1'000'000", ";"), tokens("1'000'000;"))
        assertEquals(listOf("0xFF'FF", "+", "1.5e-3f", "-", ".5"), tokens("0xFF'FF+1.5e-3f-.5"))
        assertEquals(listOf("0xE", "+", "1"), tokens("0xE+1"))
        assertEquals(listOf("0x1p-3"), tokens("0x1p-3"))
    }

    @Test
    fun `a lone quote does not swallow the line`() {
        assertEquals(listOf("don", "'", "t", "{"), tokens("don't {"))
    }

    @Test
    fun `splits closing angle brackets but not other operators`() {
        assertEquals(listOf("a", "<", "b", "<", "c", ">", ">", "d"), tokens("a<b<c>>d"))
        assertEquals(listOf("a", "<=>", "b", "<<", "c", "->", "d", "::", "e", "..."), tokens("a<=>b<<c->d::e..."))
    }

    @Test
    fun `line comments continue after a backslash`() {
        val stream = CppLexer.tokenize("a; // one \\\n two\nb; /* c\nd */ e;")

        assertEquals(listOf("a", ";", "b", ";", "e", ";"), stream.tokens.map { it.text })
        assertEquals(listOf("// one \\\n two", "/* c\nd */"), stream.comments.map { it.text })
        assertEquals(listOf(0 to 1, 2 to 3), stream.comments.map { it.line to it.endLine })
        assertEquals(4, CppLexer.tokenize("a \\\n\\\r\n\n\nb").tokens.last().line)
    }

    @Test
    fun `knows which comments have their lines to themselves`() {
        val stream = CppLexer.tokenize("  // own\nint a; // trailing\n/* a */ int b;\n/* c\n */\n#endif // d")

        assertEquals(listOf(true, false, false, true, false), stream.comments.map { it.ownsLines })
    }

    @Test
    fun `reads directives with continuation lines and comments`() {
        val stream = CppLexer.tokenize(
            "#  if  defined(A) && \\\n   B /* why\n */ > 2 // see above\nx;\n" +
                "#include \"dir//a.h\"\n  #define M(x) '{' \\\n  #x\ny # z",
        )

        assertEquals(listOf("if", "include", "define"), stream.directives.map { it.name })
        assertEquals(listOf("defined(A) && B > 2", "\"dir//a.h\"", "M(x) '{' #x"), stream.directives.map { it.argument })
        assertEquals(listOf(0 to 2, 4 to 4, 5 to 6), stream.directives.map { it.line to it.endLine })
        assertEquals(listOf(0, 2, 2), stream.directives.map { it.tokenIndex })
        assertEquals(listOf("x", ";", "y", "#", "z"), stream.tokens.map { it.text })
        assertEquals(7, stream.tokens.last().line)
    }

    @Test
    fun `tokenizes the inside of a directive on request`() {
        val text = "a;\n#define AREA(w) \\\n  ((w) * HEIGHT) // HEIGHT"
        val tokens = CppLexer.tokenizeDirective(text, CppLexer.tokenize(text).directives.single())

        assertEquals(1, tokens.count { it.text == "HEIGHT" })
        assertTrue(tokens.all { text.substring(it.start, it.end) == it.text })
        assertEquals(2, tokens.first { it.text == "HEIGHT" }.line)
    }

    @Test
    fun `joins wrapped source into one line`() {
        fun joined(text: String) = joinTokens(CppLexer.tokenize(text).tokens)

        assertEquals("template <typename A, typename B>", joined("template <\n  typename A, // first\n  typename B\n>"))
        assertEquals("void Foo::bar(int a, int b) { a < b; }", joined("void Foo::\n  bar(\n  int a\n  , int b\n) { a < b; }"))
        assertEquals("a < b", joined("a <\n  b"))
    }
}
