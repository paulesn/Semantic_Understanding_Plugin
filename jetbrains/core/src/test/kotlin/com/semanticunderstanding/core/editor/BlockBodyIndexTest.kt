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

    private fun bodyOpenLine(source: String, startLine: Int, endLine: Int, syntax: CommentSyntax): Int? =
        BlockBodyIndex(source.trimIndent().lines(), syntax).bodyOpenLine(block(startLine, endLine))

    private fun block(startLine: Int, endLine: Int) =
        SemanticBlock(startLine, endLine, "block $startLine", "", SemanticBlockKind.FUNCTION, 0)
}
