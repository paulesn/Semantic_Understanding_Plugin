package com.semanticunderstanding.lang.python

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.exits.ExitPoint
import com.semanticunderstanding.core.exits.ExitPointKind
import com.semanticunderstanding.core.lang.CommentSyntax

/** Covers details of the Python PSI that the golden files in `testdata/parity/python` do not record. */
class PythonPsiExtractionTest : BasePlatformTestCase() {

    fun testDocstringsGoAboveTheFirstLineOfTheBody() {
        val (outer, method, inline) = blocks(
            """
            class Job:

            # Oddly indented
                # Retries
                attempts = 3

                def run(self):  # never raises
                    self.start()

                def stop(
                    self,
                ): self.cancel()
            """,
        )

        assertEquals(CommentTemplate.DOCSTRING, outer.commentTemplate)
        assertEquals(2, outer.insertionLine)
        assertEquals("    ", outer.insertionIndent)
        assertEquals(7, method.insertionLine)
        assertEquals("        ", method.insertionIndent)
        assertEquals(CommentTemplate.HASH_COMMENT, inline.commentTemplate)
        assertNull(inline.insertionLine)
        assertNull(inline.insertionIndent)
    }

    fun testDocstringsKeepTabIndentation() {
        val block = blocks("def run():\n\treturn 1\n").single()

        assertEquals("\t", block.insertionIndent)
    }

    fun testDocstringBlocksStartAtTheirCode() {
        val block = blocks(
            """
            # Superseded by the docstring
            @cached
            def run():
                '''Start.'''
            """,
        ).single()

        assertEquals("Start.", block.summary)
        assertEquals(1, block.startLine)
        assertEquals(1, block.annotationTargetLine)
        assertEquals(3..3, block.docLineRange)
    }

    fun testLiteralsWithoutTheRoleOfADocstring() {
        for (literal in listOf("f'x'", "b'x'", "rb'x'", "'a' 'b'", "('x')", "x = 'x'", "'x'.strip()")) {
            val block = blocks("def run():\n    $literal\n    pass").first()
            assertFalse(literal, block.hasExplicitDescription)
            assertEquals(literal, CommentTemplate.DOCSTRING, block.commentTemplate)
        }
    }

    fun testADocstringWithoutProseIsNotReplaced() {
        for (docstring in listOf("\"\"\"\"\"\"", "\"\"\"\n    :param x: Input.\n    \"\"\"")) {
            val block = blocks("# Runs.\ndef run(x):\n    $docstring\n    pass").single()
            assertEquals("Runs.", block.summary)
            assertEquals(0, block.startLine)
            assertNull(block.docLineRange)
            assertNull(block.insertionLine)
            assertEquals(CommentTemplate.HASH_COMMENT, block.commentTemplate)
        }
    }

    fun testDecoratorsKeepTheirQualifiedNames() {
        val block = blocks(
            """
            @app.route("/", methods=["GET"])
            @app.route("/", methods=["GET"])
            @staticmethod
            @plugins["auth"].required(role="admin")
            def index():
                pass
            """,
        ).single()

        assertEquals(listOf("@app.route", "@staticmethod", "@plugins[\"auth\"].required"), block.badges)
        assertEquals("@app.route(\"/\", methods=[\"GET\"])", block.rawAnnotations.first())
    }

    fun testOneLinersAreNotBlocks() {
        val labels = labels(
            """
            @overload
            def load(path: str) -> str: ...
            def documented(): "Does nothing."
            class Empty(Exception): pass
            if ready: run()
            # Trailing remark, but no suite
                # with several lines
            names = [name for name in people]
            key = lambda person: person.name
            """,
        )

        assertEquals(emptyList<String>(), labels)
    }

    fun testOnlyTheOutermostOfCoincidingConstructsIsABlock() {
        val labels = labels(
            """
            def total(rows): return sum(
                row.price for row in rows
            )
            matrix = [[
                cell for cell in row
            ] for row in rows]
            names = rows.filter(lambda row: (
                row.name
            )).map(str).unique()
            """,
        )

        assertEquals(listOf("def total(...)", "[… for row in rows]", "rows.filter().map().unique()"), labels)
    }

    fun testASharedLineBelongsToTheExpressionItStarts() {
        val blocks = blocks(
            """
            merged = merge([
                item
                for item in left
            ], [
                item
                for item in right
            ])
            """,
        )

        assertEquals(listOf(0 to 2, 3 to 6), blocks.map { it.startLine to it.endLine })
    }

    fun testCommentsDescribeOnlyTheOutermostBlockOfALine() {
        val (assignment, call) = blocks(
            """
            # Squares
            squares = apply(lambda x: (
                x * x
            ), [
                n for n in numbers
            ])
            """,
        )

        assertEquals("Squares", assignment.summary)
        assertFalse(call.hasExplicitDescription)
    }

    fun testPipelinesCallMethodsOnSeveralLines() {
        val labels = labels(
            """
            logging.getLogger(__name__).info(
                "%s",
                name,
            )
            requests.get(
                url,
            ).json()
            path = (Path(__file__)
                .resolve()
                .parent.joinpath("data")
                .samples)
            result = (
                handlers["load"]("a.csv")
                .sort()
                .head()
            )
            @retry(times=3).on(
                Timeout,
            ).build()
            def run():
                pass
            """,
        )

        val expected = listOf(
            "requests.get().json()",
            "Path().resolve().parent.joinpath().samples",
            "handlers[…]().sort().head()",
            "def run(...)",
        )
        assertEquals(expected, labels)
    }

    fun testConditionsLoseTheirWrappingParentheses() {
        val labels = labels(
            """
            if (
                a  # first
                or b
            ):
                pass
            while ((a, b)):
                pass
            if (a) and (b):
                pass
            """,
        )

        assertEquals(listOf("if a or b", "while ((a, b))", "if (a) and (b)"), labels)
    }

    fun testExitPointsAreAnchoredAtTheirKeyword() {
        val source = """
            async def run():
                async  with lock:
                    async for x in xs:
                        yield await \
                            x.load()  # slow
                return [y  # last
                        async for y in ys]  # done
        """.trimIndent()
        val exits = exits(source)

        assertEquals(
            listOf(
                ExitPointKind.AWAIT, ExitPointKind.AWAIT, ExitPointKind.YIELD, ExitPointKind.AWAIT,
                ExitPointKind.RETURN, ExitPointKind.AWAIT,
            ),
            exits.map { it.kind },
        )
        assertEquals(
            listOf("async", "async", "yield", "await", "return", "async"),
            exits.map { source.substring(it.offset).takeWhile(Char::isLetter) },
        )
        assertEquals(listOf(1, 2, 3, 3, 5, 6), exits.map { it.line })
        assertEquals("yield await x.load()", exits[2].label)
        assertEquals("return [y async for y in ys]", exits[4].label)
    }

    fun testOnlyProcessExitingFunctionsAreExits() {
        val exits = exits(
            """
            sys.exit(1)
            os._exit(1)
            exit()
            quit()
            parser.exit()
            app.sys.exit()
            exit
            exits()
            """,
        )

        assertEquals(listOf("sys.exit(1)", "os._exit(1)", "exit()", "quit()"), exits.map { it.label })
        assertTrue(exits.all { it.kind == ExitPointKind.THROW })
    }

    fun testIncompleteCodeIsTolerated() {
        val snippets = listOf(
            "def", "def f(", "def f(\n", "def f():\n", "def f()\n    pass", "async", "async def\n\n",
            "class\n", "class A(\n    B", "@", "@app.\ndef f():\n    pass", "@x\n@y\n",
            "if\n", "if x:\n\nelse:\n", "for x\n  in\n", "for\n    x\nelse:\n    y", "while\n    x",
            "try:\n    a\n", "try:\n    a\nexcept", "try:\n    a\nexcept (\n    A,", "finally:\n    x",
            "with\n    a", "with (a as\n  b", "match x:\n    case\n", "match x:\n    case [\n        1,\n",
            "[x\n for", "[x\n for y\n if", "f(x\n  for x", "{a:\n for b in c}", "x = {\n1:\n\n\n\n",
            "x = lambda\n", "x = lambda a,\n    b", "a\\\n.b(\n).c(\n).", "x = '''\n# a",
            "def f():\n    '''", "def f():\n    \"\"\"Doc", "return", "yield from", "await", "raise from",
            "#", "", "\n\n",
        )
        for (snippet in snippets) {
            blocks(snippet)
            exits(snippet)
        }
    }

    fun testSupportsPythonFilesAndScripts() {
        val support = PythonSemanticLanguageSupport()
        for (name in listOf("a.py", "a.pyi", "a.pyw", "A.PY")) {
            assertTrue(name, support.supports(myFixture.configureByText(name, "").virtualFile))
        }
        assertFalse(support.supports(myFixture.configureByText("a.txt", "").virtualFile))
        assertFalse(support.supports(null))
        assertTrue(support.supports(myFixture.addFileToProject("bin/deploy", "#!/usr/bin/env python\nrun()\n").virtualFile))
        assertEquals(CommentSyntax.HASH_STYLE, support.commentSyntax)
    }

    private fun labels(source: String): List<String> = blocks(source).map { it.summary }

    private fun blocks(source: String): List<SemanticBlock> {
        val file = myFixture.configureByText("sample.py", source.trimIndent())
        return PythonSemanticLanguageSupport().extractPsiBlocks(file, myFixture.editor.document)
    }

    private fun exits(source: String): List<ExitPoint> {
        val file = myFixture.configureByText("sample.py", source.trimIndent())
        return PythonSemanticLanguageSupport().findExitPoints(file, myFixture.editor.document)
    }
}
