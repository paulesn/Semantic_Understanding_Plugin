package com.semanticunderstanding.core.freshness.normalization

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

/** Tests [CodeNormalizer] with the cases that the VS Code extension is tested with, too. */
class CodeNormalizerTest {

    @Test
    fun `ignores white space, line breaks, and comments`() {
        val java = Code(CommentSyntax.JAVA_STYLE)
        java.same(
            "int f(int a) { return g(a, 1); }",
            "int f(int a)\n{\n    return g(a, 1);\n}",
            "\tint f( int a ){\n\n\t\treturn g(a,\n\t\t\t1) ; // note\n\t}",
            "/** Docs. */ int f(int a /* in */) {\n    // note\n    /* longer\n       note */\n    return g(a, 1);\n}",
        )
        java.same("Map<String, List<X>> a;", "Map<String,List<X> > a;")
        java.different("return a;", "returna;", "return b;", "return a, b;", "return \"a\";")
        java.different("a - -b", "a--b", "a - b")
        java.different("a - --b", "a-- - b")
        java.different("if (x) foo();", "if (x); foo();")
    }

    @Test
    fun `nested comments are ignored where they exist`() {
        for (syntax in listOf(CommentSyntax.RUST_STYLE, CommentSyntax.JVM_STYLE)) {
            Code(syntax).same("a = b", "a /* c /* d */ e */ = b", "a = /*\n/* c */\n*/ b")
        }
        Code(CommentSyntax.JAVA_STYLE).different("a = b", "a /* c /* d */ e */ = b")
        Code(CommentSyntax.JAVA_STYLE).same("a = b", "a /* c /* d */ = b")
    }

    @Test
    fun `string literals count as they are`() {
        Code(CommentSyntax.JAVA_STYLE).different(
            "\"a b\"",
            "\"a  b\"",
            "\"a b \"",
            "\"ab\"",
            "\"a /* b */\"",
            "\"a // b\"",
            "\"a\" + \"b\"",
        )
        Code(CommentSyntax.C_STYLE).different("' '", "'  '", "'a'", "'\\''")
        Code(CommentSyntax.C_STYLE).different("r\"a\n b\"", "r\"a\nb\"", "r\"a b\"")
        Code(CommentSyntax.JS_STYLE).different("/a b/", "/a  b/", "/ab/")
        Code(CommentSyntax.HASH_STYLE).different(
            "x = \"\"\"a\n  b\"\"\"",
            "x = \"\"\"a\n b\"\"\"",
            "x = \"\"\"a b\"\"\"",
            "x = f\"a b\"",
        )
    }

    @Test
    fun `interpolated code is code`() {
        val js = Code(CommentSyntax.JS_STYLE)
        js.same("`a \${b + f(\"x\")} c`", "`a \${ b+f(\n  'x',\n) /* note */ } c`")
        js.different("`a \${b} c`", "`a \${b}  c`", "`a \${c} c`", "`a b c`", "`\${a},\${b}`", "`\${a}\${b}`")
        js.different("`\${a}\nb \${c}`", "`\${a}\nd \${c}`", "`\${a}\n  b \${c}`", "`\${a}\n\nb \${c}`", "`\${a}\n\${c}`", "`\${a}\${c}`")
        js.different("`\${a}', '\${b}`", "`\${a}\", \"\${b}`")
        Code(CommentSyntax.JVM_STYLE).same("\"a \${b + c}\"", "\"a \${b+c}\"")
        Code(CommentSyntax.JAVA_STYLE).different("\"a \${b + c}\"", "\"a \${b+c}\"")
    }

    @Test
    fun `ignores trailing commas except where they have a meaning`() {
        Code(CommentSyntax.JAVA_STYLE).same("int[] a = {1, 2};", "int[] a = {\n    1,\n    2,\n};")
        Code(CommentSyntax.JVM_STYLE).same(
            "enum class A { B, C; val d = 1 }",
            "enum class A {\n    B,\n    C,\n    ;\n\n    val d = 1\n}",
        )
        Code(CommentSyntax.JVM_STYLE).same("when (x) { 1, 2 -> a }", "when (x) {\n    1,\n    2,\n    -> a\n}")

        val js = Code(CommentSyntax.JS_STYLE)
        js.same("f(a, [b, c], { d })", "f(\n  a,\n  [b, c,],\n  { d, },\n)")
        js.different("[a, b]", "[a, , b]", "[a, b, ,]", "[, a, b]")

        val rust = Code(CommentSyntax.C_STYLE)
        rust.same("f(a)", "f(\n    a,\n)")
        rust.same("f::<A, B>(a)", "f::<\n    A,\n    B,\n>(a,)")
        rust.same("vec![a]", "vec![\n    a,\n]")
        rust.different("let a = (b,);", "let a = (b);", "let a = (b, c);")
        rust.different("\$(\$a:expr),*", "\$(\$a:expr,)*", "\$(\$a:expr)*")

        val python = Code(CommentSyntax.HASH_STYLE)
        python.same("f(a)", "f(\n    a,\n)")
        python.same("x = [a]", "x = [\n    a,\n]")
        python.same("x = (a,)", "x = (\n    a,\n)", "x = a,")
        python.different("x = (a,)", "x = (a)")
        python.different("x[a,]", "x[a]")
    }

    @Test
    fun `Python line breaks and indentation matter outside of brackets`() {
        val python = Code(CommentSyntax.HASH_STYLE)
        python.same(
            "def f(a, b=\"x\"):\n    if a:\n        return b\n    return a + b",
            "def f(\n    a,\n    b=\"x\",\n):\n\n    # note\n    if a:  # note\n        return b\n\n    return a+b",
            "    def f(a, b=\"x\"):\n      if a:\n         return b\n      return a \\\n        + b",
            "def f(a, b=\"x\"):\n\tif a: return b\n\treturn a + b;",
        )
        python.different("if a:\n    b()\nc()", "if a:\n    b()\n    c()")
        python.different(
            "if a:\n    if b:\n        c()\n    d()",
            "if a:\n    if b:\n        c()\n        d()",
            "if a:\n    if b:\n        c()\nd()",
        )
        python.different("return a\nb()", "return\na\nb()", "return a, b()")
        python.same("a = 1; b = 2", "a = 1\nb = 2")
        python.same("class A: ...", "class A:\n    ...")
    }

    @Test
    fun `Python ignores parentheses around wrapped expressions`() {
        val python = Code(CommentSyntax.HASH_STYLE)
        python.same("x = a and b", "x = (\n    a\n    and b\n)")
        python.same("if a and b:\n    return a", "if (\n    a\n    and b\n):\n    return (\n        a\n    )")
        python.same("for x in a, b:\n    pass", "for x in (\n    a,\n    b,\n):\n    pass")
        python.same("from a import b, c", "from a import (\n    b,\n    c,\n)")
        python.same("from a import b", "from a import (\n    b,\n)")
        python.same("with a as b, c as d:\n    pass", "with (\n    a as b,\n    c as d,\n):\n    pass")
        python.same("assert a, \"m\"", "assert (\n    a\n), \"m\"", "assert a, (\n    \"m\"\n)")
        python.different("x = (a or b).c", "x = a or b.c")
        python.different("x = y in (a, b)", "x = y in a, b")
        python.different("assert (a, b)", "assert a, b")
        python.different("if a >= (b or c): pass", "if a >= b or c: pass")
        python.different("f(a, (b, c))", "f(a, b, c)")
    }

    @Test
    fun `Python docstrings are comments`() {
        val python = Code(CommentSyntax.HASH_STYLE)
        python.same(
            "class A:\n    def f(self):\n        return 1",
            "class A:\n    \"\"\"Docs.\"\"\"\n\n    def f(self):\n        r'''\n        More docs.\n        '''\n        return 1",
        )
        python.different("f(\"a\")", "f(\"b\")")
        python.different("x = \"a\"", "x = \"b\"")
        python.different("return\"a\"", "return\"b\"")
        python.same("return \"a\"", "return\"a\"")
    }

    @Test
    fun `Python and JavaScript the kind of quotes does not matter`() {
        for (code in listOf(Code(CommentSyntax.HASH_STYLE), Code(CommentSyntax.JS_STYLE))) {
            code.same("x = \"a\"", "x = 'a'")
            code.same("x = \"it's\"", "x = 'it\\'s'")
            code.same("x = \"\\\"\"", "x = '\"'")
            code.different("x = \"\\\"\"", "x = \"'\"", "x = \"\\\\\"", "x = \"\\n\"")
        }
        Code(CommentSyntax.HASH_STYLE).same("x = r\"\\d\"", "x = r'\\d'")
        Code(CommentSyntax.HASH_STYLE).different("x = r'\"'", "x = r'\\\"'")
        Code(CommentSyntax.HASH_STYLE).different("x = Rb\"'\"", "x = Rb'\\''")
        Code(CommentSyntax.JVM_STYLE).different("\"a\"", "'a'")
    }

    @Test
    fun `Rust ignores braces, commas, and where clauses changed by rustfmt`() {
        val rust = Code(CommentSyntax.C_STYLE)
        rust.same(
            "match a { A => b(c), B => d }",
            "match a {\n    A => {\n        b(c)\n    }\n    B => d,\n}",
            "match a {\n    A => { b(c) },\n    B => { d },\n}",
        )
        rust.different(
            "match a { A => b(c), B => d }",
            "match a { A => { b(c); } B => d }",
            "match a { A => {} B => d }",
        )
        rust.same("a.map(|b| b + 1)", "a.map(|b| {\n    b + 1\n})")
        rust.different("a.map(|b| b + 1)", "a.map(|b| { b + 1; })")
        rust.same("fn f<T>(t: T) where T: Copy {}", "fn f<T>(t: T)\nwhere\n    T: Copy,\n{\n}")
        rust.different("fn f() { a; }", "fn f() { a }")
        rust.same("if a { return b(|| { c; }) }", "if a {\n    return b(|| {\n        c;\n    });\n}")
        rust.same("loop { a; break }", "loop {\n    a;\n    break;\n}")
        rust.different("if a { return b; }", "if a { b; }", "if a { return; b; }", "if a { return; b }")
    }

    @Test
    fun `C++ preprocessor directives end with the line`() {
        val cpp = Code(CommentSyntax.C_STYLE)
        cpp.same("#define A 1\nint a;", "#  define A   1  // note\n\nint  a ;")
        cpp.same("#define F(x) \\\n    a(x); \\\n    b(x)\nint a;", "#define F(x)  \\\n  a(x);  b(x)\nint a;")
        cpp.different("#define A 1\nint a;", "#define A\n1 int a;", "#define A 1 int\na;")
        cpp.different("#define F(x) y", "#define F (x) y")
        cpp.same("#[test]\nfn a() {}", "#[test] fn a() {}")
    }

    @Test
    fun `C++ adjacent string literals are one`() {
        val cpp = Code(CommentSyntax.C_STYLE)
        cpp.same("f(\"abcdef\");", "f(\"abc\"\n  \"def\");")
        cpp.different("f(\"abcdef\");", "f(\"abc\", \"def\");", "f(\"abc\" u8\"def\");")
        cpp.same("int *a = &b;", "int* a=&b;")
        cpp.different("a && b", "a & &b")
    }

    @Test
    fun `Java and Kotlin the common indentation of trimmed text blocks does not matter`() {
        val java = Code(CommentSyntax.JAVA_STYLE)
        java.same("a = \"\"\"\n    b\n      c\n    \"\"\";", "a = \"\"\"\n  b\n    c\n  \"\"\";")
        java.different(
            "a = \"\"\"\n    b\n      c\n    \"\"\";",
            "a = \"\"\"\n    b\n    c\n    \"\"\";",
            "a = \"\"\"\n    b\n      c\n  \"\"\";",
        )

        val kotlin = Code(CommentSyntax.JVM_STYLE)
        kotlin.same(
            "a = \"\"\"\n    b\n      c\n\"\"\".trimIndent()",
            "a = \"\"\"\n        b\n          c\n    \"\"\".trimIndent()",
        )
        kotlin.same(
            "a = \"\"\"\n    b\n\"\"\".trimIndent()",
            "a = \"\"\"\n  b\n\u00a0\"\"\".trimIndent()",
        )
        kotlin.same(
            "a = \"\"\"|b\n    |c\"\"\".trimMargin()",
            "a = \"\"\"|b\n        |c\"\"\".trimMargin()",
        )
        kotlin.different("a = \"\"\"b\n    c\n\"\"\".trimIndent()", "a = \"\"\"b\n  c\n\"\"\".trimIndent()")
        kotlin.different("a = \"\"\"\n    b\n\"\"\"", "a = \"\"\"\n  b\n\"\"\"")
        kotlin.different("a = \"\"\"\n.trimIndent()", "a = \"\"\"\n\"\"\".trimIndent()")
    }

    @Test
    fun `JavaScript and Kotlin semicolons at the end of a line are optional`() {
        for (code in listOf(Code(CommentSyntax.JS_STYLE), Code(CommentSyntax.JVM_STYLE))) {
            code.same("a();\nb();", "a()\nb()", "a(); b()")
            code.same("if (a) { b(); }", "if (a) { b() }")
            code.different("if (a) b()", "if (a); b()")
            code.different("return a()", "return\na()")
            code.same("return;\na()", "return\na()")
            code.different("a();\n(b)", "a()(b)")
            code.different("for (;;) a()", "for (;) a()")
            code.different("a++\nb", "a\n++b")
        }
        val kotlin = Code(CommentSyntax.JVM_STYLE)
        kotlin.different("a = b + c", "a = b\n+ c")
        kotlin.same("a = b + c", "a = b +\n    c", "a =\n    b + c")
        kotlin.same("a();\n(b)", "a()\n(b)")
        kotlin.same("if (a) (b)", "if (a)\n    (b)")
        kotlin.same("a = b or (c shl 1)", "a = b or\n    (c shl 1)")
        kotlin.same("a = f(b) to -1", "a = f(b) to\n    -1")
        kotlin.different("a = b or c\n(d as E).f()", "a = b or c(d as E).f()")
        kotlin.different("a = b\n(d as E).f()", "a = b(d as E).f()")
        kotlin.same("f(a ?: return)", "f(\n    a ?: return\n)")
        kotlin.different("return@forEach a()", "return@forEach\na()")
        Code(CommentSyntax.JS_STYLE).different("a\n[1].b()", "a;\n[1].b()")
        Code(CommentSyntax.JAVA_STYLE).different("a(); b();", "a() b();")
    }

    @Test
    fun `JavaScript ignores what Prettier adds to wrap code`() {
        val js = Code(CommentSyntax.JS_STYLE)
        js.same("return a && b;", "return (\n  a &&\n  b\n);")
        js.different("return (a || b).c;", "return a || b.c;")
        js.different("return (a & b) > 0;", "return a & b > 0;")
        js.different("(a) => (a & b) > 0", "(a) => a & b > 0")
        js.same("(a) => (b ? c : d)", "a =>\n  b ? c : d")
        js.different("() => ({ a })", "() => { a }")
        js.different("f((a, b))", "f(a, b)")
        js.same("type A = B | C;", "type A =\n  | B\n  | C;")
        js.different("a || b", "a | b")
    }

    @Test
    fun `JavaScript ignores the wrapping of JSX`() {
        val js = Code(CommentSyntax.JS_STYLE)
        js.same(
            "return <p>Don't {a} worry, <b>it's fine</b></p>;",
            "return (\n  <p>\n    Don't {a}{\" \"}\n    worry,\n    {/* note */}\n    <b>\n      it's fine\n    </b>\n  </p>\n);",
        )
        js.different(
            "<p>Don't {a} worry</p>",
            "<p>Don't {b} worry</p>",
            "<p>Do {a} worry</p>",
            "<p>Don't {a} worry 😀</p>",
            "<p>Don't {a} worry 😁</p>",
        )
        js.same("val a = () => {/* nothing */};", "val a = () => {};", "val a = () => {\n  // nothing\n};")
        js.different("f({ /* nothing */ })", "f()")
    }

    private fun codeLinesOf(syntax: CommentSyntax, vararg lines: String): List<String> =
        CodeNormalizer.codeLines(lines.asList(), syntax).sorted().map(lines::get)

    @Test
    fun `comments and docstrings are not among the lines of code`() {
        val rust = codeLinesOf(
            CommentSyntax.RUST_STYLE,
            "/// Runs.", "fn run() {", "    // @step: Greet", "", "    greet(); // Hi",
            "    /* outer /* inner */", "       still a comment */", "    // @end", "}",
        )
        assertEquals(listOf("fn run() {", "    greet(); // Hi", "}"), rust)
        val text = arrayOf("let text = \"", "// no comment", "", "\";")
        assertEquals(text.asList(), codeLinesOf(CommentSyntax.RUST_STYLE, *text))

        val python = codeLinesOf(
            CommentSyntax.HASH_STYLE,
            "class A:", "    \"\"\"Doc.\"\"\"", "    def f(self):", "        '''More", "        than one line.'''",
            "        # Note", "        return \"\"\"", "text\"\"\"",
        )
        assertEquals(listOf("class A:", "    def f(self):", "        return \"\"\"", "text\"\"\""), python)
        val strings = codeLinesOf(
            CommentSyntax.HASH_STYLE,
            "run(", "    # @step: Select the fruit", "    \"apple\",", "    \"pear\"", "    # @end", ")",
        )
        assertEquals("Arguments are no docstrings", listOf("run(", "    \"apple\",", "    \"pear\"", ")"), strings)
    }

    @Test
    fun `braces that rustfmt removes are no code, wherever the match arm is`() {
        val lines = listOf(
            "match a {", "    A => {", "        b()", "    }", "    B => {", "        c()", "    }",
            "    C => {", "        d();", "        e()", "    }", "}",
        )
        val codeLines = CodeNormalizer.codeLines(lines, CommentSyntax.RUST_STYLE)
        assertEquals(setOf(0, 1, 2, 4, 5, 7, 8, 9, 10, 11), codeLines)
    }

    @Test
    fun `comments between JSX tags are no lines of code, whatever is next to them`() {
        fun linesOf(vararg lines: String) =
            codeLinesOf(CommentSyntax.JS_STYLE, "<p>", *lines, "</p>").drop(1).dropLast(1)
        val tag = listOf("<b>{`a", "\${b}", "`}</b>")
        assertEquals(tag, linesOf("{/* @step: Name */}", *tag.toTypedArray(), "{/* @end */}"))
        assertEquals(listOf("Hello {name}"), linesOf("{/* May be empty */}", "Hello {name}", "{/* @end */}"))
        assertEquals(listOf("Hello", "{name}"), linesOf("Hello", "{/* More than", "    one line */}", "{name}"))
        assertEquals(listOf("Hello", "{name}"), linesOf("Hello", "{", "    // Another kind", "}", "{name}"))
        // Next to code, or without a comment
        val code = arrayOf("Hello {/* you */}", "{/* and */} me", "{}", "you")
        assertEquals(code.asList(), linesOf(*code))
    }

    @Test(timeout = 30_000)
    fun `huge literals and lists`() {
        val lists = "{".repeat(50_000) + "}, {}".repeat(50_000)
        CodeNormalizer.normalize(listOf(lists), CommentSyntax.C_STYLE)
        val textBlock = listOf("a = \"\"\"") + List(200_000) { "  b" } + "  \"\"\";"
        assertEquals(
            "a\n=\n\"\"\"".length + 200_000 * 2 + "\n\"\"\"\n;".length,
            CodeNormalizer.normalize(textBlock, CommentSyntax.JAVA_STYLE).length,
        )
    }

    /** Asserts that versions of the same code are considered equal, and that different code is not. */
    private class Code(private val syntax: CommentSyntax) {

        fun same(original: String, vararg versions: String) {
            for (version in versions) assertEquals(version, normalize(original), normalize(version))
        }

        fun different(vararg versions: String) {
            val normalized = versions.map(::normalize)
            normalized.forEachIndexed { index, result ->
                assertEquals(versions[index], index, normalized.indexOf(result))
            }
        }

        private fun normalize(code: String): String = CodeNormalizer.normalize(code.split("\n"), syntax)
    }
}
