package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BlockBodyIndexTest {

    @Test
    fun `finds the colon of wrapped and decorated Python headers`() {
        val source = """
            @cached
            # note: really
            def load(
                path: str,  # where:
                mode: str = ":",
            ) -> dict[str, int]:  # returns
                return {
                    "a": 1,
                }
        """
        assertEquals(5, bodyOpenLine(source, 0, 8, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun `finds the brackets of a Python comprehension`() {
        val source = """
            names = [
                user.name
                for user in users if user.active
            ]
        """
        assertEquals(0, bodyOpenLine(source, 0, 3, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun `finds the brace closed on the last line`() {
        val component = """
            function Card({
              title, // {
              body,
            }) {
              return "}";
            }
        """
        assertEquals(3, bodyOpenLine(component, 0, 5, CommentSyntax.JS_STYLE))

        val nested = """
            run(() => {
              return wrap({
                a: 1,
              })})
        """
        assertEquals(0, bodyOpenLine(nested, 0, 3, CommentSyntax.JS_STYLE))
    }

    @Test
    fun `is unknown without a bracket spanning lines`() {
        assertNull(bodyOpenLine("a()\n  .b()\n  .c();", 0, 2, CommentSyntax.C_STYLE))
        assertNull(bodyOpenLine("a", 0, 5, CommentSyntax.C_STYLE))
    }

    @Test
    fun `folding the last statement of a Python function does not match the function`() {
        val source = """
            def defaults():
                x = 1
                return {
                    "a": x,
                }
        """
        val function = block(0, 4)
        val index = BlockBodyIndex(source.trimIndent().lines(), CommentSyntax.HASH_STYLE)
        fun match(foldStartLine: Int) =
            SemanticFoldingController.matchBlockForFold(listOf(function), foldStartLine, 4, index::bodyOpenLine)

        assertEquals(function, match(0))
        assertNull(match(2))
    }

    @Test
    fun `indentation based folds match the innermost statement they start in`() {
        val source = """
            @decorated
            def outer():
                for x in y:
                    if x:
                        run(x)
        """
        val outer = block(0, 4)
        val loop = block(2, 4)
        val branch = block(3, 4)
        val index = BlockBodyIndex(source.trimIndent().lines(), CommentSyntax.HASH_STYLE)
        val matches = (1..3).map {
            SemanticFoldingController.matchBlockForFold(listOf(outer, loop, branch), it, 4, index::bodyOpenLine)
        }
        assertEquals(listOf(outer, loop, branch), matches)
    }

    @Test
    fun `the header ends where the first body begins`() {
        val branches = """
            // Oversized frames never reach the parser
            if (isLarge(
                frame,
            ) && !isTrusted()) {
                reject();
            } else {
                parse();
            }
        """
        assertEquals(listOf(1, 3), headerLines(branches, 0, 7))
        assertEquals(5, bodyOpenLine(branches, 0, 7, CommentSyntax.C_STYLE))
        assertEquals("The closing brace belongs to another statement", listOf(1), headerLines("a();\nrun(() -> {\n}, () -> {\n});", 1, 1))
    }

    @Test
    fun `the brace of a header may have its own line`() {
        assertEquals(listOf(0, 1), headerLines("if (a)\n{\n    b();\n}\nelse\n{\n    c();\n}", 0, 7))
        assertEquals(listOf(0, 2), headerLines("if size > LIMIT\n    && !is_trusted()\n{\n    b();\n} else {\n}", 0, 5))
        assertEquals("Not that of a statement inside", listOf(0), headerLines("if (a)\n    b(() -> {\n    });\nelse\n    c();", 0, 4))
        assertEquals(listOf(0, 4), headerLines("let a = if b\n    && matches!(\n        c,\n    )\n{\n    d\n} else {\n    e\n};", 0, 8))
        assertEquals(listOf(0), headerLines("rows\n    .stream()\n    .toList()", 0, 2))
    }

    @Test
    fun `what is inside of a call or between parameters is not part of the header`() {
        assertEquals(listOf(0), headerLines("describe('a', () => {\n  // One\n  const b = {\n    c,\n  };\n});", 0, 5, CommentSyntax.JS_STYLE))
        assertEquals(listOf(0), headerLines("describe(\n  'a',\n  () => {\n    b();\n  },\n);", 0, 5, CommentSyntax.JS_STYLE))
        assertEquals(listOf(0), headerLines("const A = () => (\n  <p>\n    b\n  </p>\n);", 0, 4, CommentSyntax.JS_STYLE))
        assertEquals(listOf(0), headerLines("a.then((b) => {\n  c();\n}).catch((d) => {\n  e();\n});", 0, 4, CommentSyntax.JS_STYLE))
        assertEquals(listOf(0, 4), headerLines("data class A(\n    /** B. */\n    val b: Int,\n    val c: List<Int> = listOf(\n)) {\n}", 0, 5))
        assertEquals(listOf(0, 2), headerLines("if (a.some((b) => {\n  return b;\n})) {\n  c();\n} else {\n}", 0, 5, CommentSyntax.JS_STYLE))
    }

    @Test
    fun `a type in braces is not the body`() {
        val syntax = CommentSyntax.JS_STYLE
        assertEquals(listOf(0, 4), headerLines("function wide(\n  a: string,\n): Promise<{\n  b: string;\n}> {\n  return b(a);\n}", 0, 6, syntax))
        assertEquals(listOf(0, 4), headerLines("function Card({\n  a,\n}: Props): {\n  b: string;\n} {\n  return a;\n}", 0, 6, syntax))
        assertEquals(listOf(0, 2), headerLines("const f = (a: string): Record<string, {\n  b: string;\n}> => {\n  return a;\n};", 0, 4, syntax))
        assertEquals(listOf(0), headerLines("case f(a): {\n  b();\n  break;\n}", 0, 3, syntax))
    }

    @Test
    fun `the last statement of a clause does not stand for the clause`() {
        val clauses = """
            try {
                a();
            } catch (B b) {
                throw new C(
                    b
                );
            } finally {
                d();
            }
        """
        assertEquals("Its brace is closed on the line of the next clause", 2, bodyOpenLine(clauses, 2, 5, CommentSyntax.C_STYLE))
        assertEquals(6, bodyOpenLine(clauses, 0, 8, CommentSyntax.C_STYLE))
        val decorated = """
            @app.get(
                "/orders",
            )
            def orders():
                return {
                    "a": 1,
                }
        """
        assertEquals(3, bodyOpenLine(decorated, 0, 6, CommentSyntax.HASH_STYLE))
    }

    @Test
    fun `annotations and comments are not part of the header`() {
        val annotated = """
            /** Lists all orders. */
            @Override
            @GetMapping(
                path = "/orders)",
            ) // Public
            @Cached void list() {
            }
        """
        assertEquals(listOf(5), headerLines(annotated, 0, 6))
        assertEquals(listOf(1), headerLines("#[cfg(\n    unix)] fn a() {\n}", 0, 2, CommentSyntax.RUST_STYLE))
        assertEquals(listOf(0), headerLines("@interface Marker {\n    int value();\n}", 0, 2))
        assertEquals(listOf(2, 3), headerLines("# Loads it\n@app.route('/')\ndef load(\n    path):\n    pass", 0, 4, CommentSyntax.HASH_STYLE))
        val jsx = "{/* Shown to guests */}\n{user === null && (\n  <Login />\n)}"
        assertEquals(listOf(1), headerLines(jsx, 0, 3, CommentSyntax.JS_STYLE))
        assertEquals(emptyList<Int>(), headerLines("// Nothing\n@Override", 0, 1))
        assertEquals(emptyList<Int>(), headerLines("@Override(", 0, 0))
    }

    @Test
    fun `finds places for a fold behind others on the same line`() {
        val index = BlockBodyIndex(listOf("  }) catch (\"{\") {", "run(a, {", "a"), CommentSyntax.C_STYLE)
        assertEquals(listOf(4, 17), index.foldableColumns(0))
        assertEquals(listOf(7), index.foldableColumns(1))
        assertEquals(emptyList<Int>(), index.foldableColumns(2))
        assertEquals(emptyList<Int>(), index.foldableColumns(3))
    }

    private fun headerLines(source: String, startLine: Int, endLine: Int, syntax: CommentSyntax = CommentSyntax.C_STYLE): List<Int> =
        BlockBodyIndex(source.trimIndent().lines(), syntax).headerLines(block(startLine, endLine))

    private fun bodyOpenLine(source: String, startLine: Int, endLine: Int, syntax: CommentSyntax): Int? =
        BlockBodyIndex(source.trimIndent().lines(), syntax).bodyOpenLine(block(startLine, endLine))

    private fun block(startLine: Int, endLine: Int) =
        SemanticBlock(startLine, endLine, "block $startLine", "", SemanticBlockKind.FUNCTION, 0)
}
