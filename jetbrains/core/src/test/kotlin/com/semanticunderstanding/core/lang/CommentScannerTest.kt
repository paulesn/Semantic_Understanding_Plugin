package com.semanticunderstanding.core.lang

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Unit tests for [CommentScanner]: every line's comment is listed as `line:text`. */
class CommentScannerTest {

    @Test
    fun `Rust raw strings, byte strings, and plain strings span lines`() {
        assertComments(
            CommentSyntax.C_STYLE,
            """
            let query = r#"
                select "a" // not a comment
                -- "# // after raw
            let plain = "first // no
                second // no"; // after plain
            let bytes = br##"x "# // no"##; // bytes
            let c = cr"C:\"; // c string
            """,
            "2:// after raw", "4:// after plain", "5:// bytes", "6:// c string",
        )
    }

    @Test
    fun `lifetimes, labels, and char literals do not open strings`() {
        assertComments(
            CommentSyntax.C_STYLE,
            """
            fn longest<'a>(x: &'a str, y: &'a str) -> &'a str { // lifetimes
            'outer: loop { // label
            let quote = '"'; // quote
            let escaped = ('\'', '\\', '\u{1F600}', b'\''); // escapes
            let emoji = '😀'; // surrogate pair
            let raw = r#type; // raw identifier
            """,
            "0:// lifetimes", "1:// label", "2:// quote", "3:// escapes", "4:// surrogate pair", "5:// raw identifier",
        )
    }

    @Test
    fun `C++ digit separators, prefixed chars, and raw strings`() {
        assertComments(
            CommentSyntax.C_STYLE,
            """
            int big = 1'000'000; // digits
            auto hex = 0xFF'FFu; // hex
            wchar_t w = L'"'; // wide
            auto raw = R"sql(
                select ")" // no
            )sql"; // raw
            auto url = u8R"(http://x)"; // utf8
            """,
            "0:// digits", "1:// hex", "2:// wide", "5:// raw", "6:// utf8",
        )
        assertComments(CommentSyntax.C_STYLE, "log(R\"too long for a delimiter: \"); // (note)", "0:// (note)")
    }

    @Test
    fun `block comments span lines`() {
        assertComments(
            CommentSyntax.C_STYLE,
            """
            /* open // no
               still "open // no
             */ int x; // after
            int y; /* one */ /* two */ // both
            """,
            "2:// after", "3:// both",
        )
    }

    @Test
    fun `only Rust and Kotlin nest block comments`() {
        val source = """
            /* a /* b */ int x; // x
             */ int y; // y
            /*/ */ int z; // z
            /*/**/*/ int w; // w
            """
        for (syntax in listOf(CommentSyntax.RUST_STYLE, CommentSyntax.JVM_STYLE)) {
            assertComments(syntax, source, "1:// y", "2:// z", "3:// w")
        }
        for (syntax in listOf(CommentSyntax.C_STYLE, CommentSyntax.JAVA_STYLE, CommentSyntax.JS_STYLE)) {
            assertComments(syntax, source, "0:// x", "1:// y", "2:// z", "3:// w")
        }
        assertEquals("cc/////////////////cc", CommentScanner.scanLine("a /* b /* c */ d */ e", CommentSyntax.RUST_STYLE).kinds)
    }

    @Test
    fun `an unterminated nested comment does not swallow the rest of the file`() {
        assertComments(CommentSyntax.RUST_STYLE, "/* a /* b */\nc(); // c\n/* d */ // d", "1:// c", "2:// d")
        val deep = "/*".repeat(100_000)
        assertEquals(5, CommentScanner.scan(listOf(deep, "c(); // c"), CommentSyntax.RUST_STYLE)[1].commentColumn)
        assertEquals(2, CommentScanner.blockCommentAt(listOf(deep, "c();"), 0, CommentSyntax.RUST_STYLE).size)
    }

    @Test
    fun `reads a block comment without the code around it`() {
        val lines = listOf("  /* a", " /* b */ c", "", " */ d(); /* e */", "f();")
        assertEquals(
            listOf("/* a", " /* b */ c", "", " */"),
            CommentScanner.blockCommentAt(lines, 0, CommentSyntax.RUST_STYLE),
        )
        assertEquals(listOf("/* a", " /* b */"), CommentScanner.blockCommentAt(lines, 0, CommentSyntax.C_STYLE))
        val unclosed = listOf("/* a", "", "b")
        assertEquals(unclosed, CommentScanner.blockCommentAt(unclosed, 0, CommentSyntax.C_STYLE))
    }

    @Test
    fun `JavaScript strings, templates, and interpolation`() {
        assertComments(
            CommentSyntax.JS_STYLE,
            """
            const url = 'http://x'; // single
            const it = "it's"; // apostrophe
            const t = `a // no
              ${'$'}{items.map((i) => { // inside interpolation
                return `<li>${'$'}{i} // no</li>`;
              })} // no
              // no`; // after template
            const cont = 'a \
              // no'; // after continuation
            """,
            "0:// single", "1:// apostrophe", "3:// inside interpolation", "6:// after template", "8:// after continuation",
        )
    }

    @Test
    fun `JavaScript regular expressions and divisions`() {
        assertComments(
            CommentSyntax.JS_STYLE,
            """
            const a = /\/\//.test(s); // escaped slashes
            const b = s.replace(/["'`]/g, ""); // quotes
            const c = /[/"]/; // class
            const d = x => /"/.test(x); // arrow
            if (a) return /'/; // return
            const e = total / count; // division
            const f = (a + b) / 2 / c; // two divisions
              / total; // leading division
            """,
            "0:// escaped slashes", "1:// quotes", "2:// class", "3:// arrow", "4:// return",
            "5:// division", "6:// two divisions", "7:// leading division",
        )
    }

    @Test
    fun `JSX comments, URLs in text, and self-closing tags`() {
        assertComments(
            CommentSyntax.JS_STYLE,
            """
            <p>Visit http://example.com now</p>
            <Foo a={b} /> {/* trailing */}
            {/* standalone */}
            {/* leading */} <Bar />
            {/* wrapped
                // no */}
            <br /> // code
            """,
            "1:{/* trailing */}", "2:{/* standalone */}", "6:// code",
        )
        assertComments(CommentSyntax.JS_STYLE, "{/* code */ a /* follows */}")
    }

    @Test(timeout = 30_000)
    fun `long lines and deep nesting take no longer than their length requires`() {
        val sources = listOf(
            listOf("[/".repeat(200_000)),
            listOf("[/".repeat(200_000) + "]//"),
            listOf("{/**/}".repeat(100_000) + " ".repeat(400_000)),
            List(50_000) { "`\${" } + List(50_000) { "\"" },
        )
        for (lines in sources) CommentScanner.scan(lines, CommentSyntax.JS_STYLE)
    }

    @Test
    fun `Python strings and docstrings`() {
        assertComments(
            CommentSyntax.HASH_STYLE,
            """
            def f():  # signature
                '''Summary # no
                # no
                '''  # after docstring
                a = "#" + '#'  # quotes
                b = ${"\"\"\""}say "hi" \${"\"\"\""} # no${"\"\"\""}  # escaped
                c = r"\"#"  # raw
                d = "it's"  # apostrophe
            """,
            "0:# signature", "3:# after docstring", "4:# quotes", "5:# escaped", "6:# raw", "7:# apostrophe",
        )
    }

    @Test
    fun `Java text blocks and Kotlin raw strings`() {
        val q = "\"\"\""
        assertComments(
            CommentSyntax.JVM_STYLE,
            """
            String s = $q
                a \$q b // no
                $q; // text block
            val path = $q C:\$q // raw string without escapes
            val quoted = ${q}say "hi"$q" // extra quote
            char c = '"'; // char
            """,
            "2:// text block", "3:// raw string without escapes", "4:// extra quote", "5:// char",
        )
    }

    @Test
    fun `string templates may contain quotes but no comments`() {
        assertComments(
            CommentSyntax.JVM_STYLE,
            """
            val a = "${'$'}{if (x) "http://a" else "b"}" // nested quotes
            @Value("${'$'}{service.url:http://localhost:8080}") // placeholder
            String open = "${'$'}{" + name; // unbalanced
            int next = 1; // recovered
            val wrapped = "url=${'$'}{
                if (x) "http://a" else "b"
            }, // no" // after wrapped template
            """,
            "0:// nested quotes", "1:// placeholder", "3:// recovered", "6:// after wrapped template",
        )
    }

    @Test
    fun `an unterminated literal does not swallow the rest of the file`() {
        assertComments(
            CommentSyntax.JS_STYLE,
            """
            const a = 1; // before
            const broken = `oops // no
            const b = 2; // after
            """,
            "0:// before", "2:// after",
        )
        assertComments(
            CommentSyntax.C_STYLE,
            """
            /* never closed // no
            let b = "also open; // no
            let c = 1; // after
            """,
            "2:// after",
        )
    }

    @Test
    fun `reports the context at line boundaries and blanks out literals`() {
        val scanned = CommentScanner.scan(
            listOf("x = f('(', '''a", "  b(", "''')  # c", "/* no */"),
            CommentSyntax.HASH_STYLE,
        )
        assertEquals(
            listOf(LineContext.CODE, LineContext.STRING, LineContext.STRING, LineContext.CODE),
            scanned.map { it.start },
        )
        assertEquals("x = f(   ,     ", scanned[0].code)
        assertEquals("    ", scanned[1].code)
        assertEquals("   )     ", scanned[2].code)
        assertNull(scanned[3].commentColumn)
    }

    @Test
    fun `tells what each column belongs to`() {
        fun assertKinds(syntax: CommentSyntax, vararg linesAndKinds: Pair<String, String>) {
            val scanned = CommentScanner.scan(linesAndKinds.map { it.first }, syntax)
            assertEquals(linesAndKinds.map { it.second }, scanned.map { it.kinds })
        }
        assertKinds(CommentSyntax.C_STYLE, "a(' ', /* b */ 1) // c" to "ccssscc///////cccc////")
        assertKinds(CommentSyntax.HASH_STYLE, "a = '''b" to "ccccssss", "c''' + d # e" to "ssssccccc///")
        assertKinds(CommentSyntax.JS_STYLE, "`a \${b + 'c' /* d */} e`" to "sssccccccsssc///////csss")
    }

    @Test
    fun `only Kotlin has templates in ordinary strings`() {
        val source = "a.startsWith(\"\${\"); // note\nb.endsWith(\"}\"); // note"
        assertComments(CommentSyntax.JAVA_STYLE, source, "0:// note", "1:// note")
        assertComments(CommentSyntax.JVM_STYLE, "\"\${a(\"//\")}\" // note", "0:// note")
    }

    @Test
    fun `apostrophes in JSX text start no string`() {
        val source = "<p>Don't</p> // note\nimport'a // b'; // note\ncase'c // d': // note"
        assertComments(CommentSyntax.JS_STYLE, source, "0:// note", "1:// note", "2:// note")
    }

    private fun assertComments(syntax: CommentSyntax, source: String, vararg expected: String) {
        val lines = source.trimIndent().lines()
        val actual = CommentScanner.scan(lines, syntax).mapIndexedNotNull { index, line ->
            line.commentColumn?.let { "$index:${lines[index].substring(it)}" }
        }
        assertEquals(expected.toList(), actual)
    }
}
