package com.semanticunderstanding.lang.python

import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import org.junit.Assert.assertEquals
import org.junit.Test

class PythonLineCommentsTest {

    @Test
    fun `contiguous comments with the indentation of the statement describe it`() {
        val source = """
            |        # end of the suite above
            |    ## Close the file
            |    #: before moving it.
            |    file.close()
        """
        assertEquals(described(1, "Close the file", "before moving it."), describing(source))
    }

    @Test
    fun `blank lines and code separate comments from a statement`() {
        assertEquals(PythonLineComments.NONE, describing("# Unrelated\n\nrun()"))
        assertEquals(described(1, "Related"), describing("setup()  # Unrelated\n# Related\nrun()"))
    }

    @Test
    fun `separators, directives, and file headers are skipped`() {
        val source = """
            |#!/usr/bin/env python
            |# vim: set fileencoding=utf-8 :
            |# ---------
            |# Main loop
            |# ---------
            |# type: ignore[attr-defined]
            |# pylint: disable=all
            |# noqa
            |run()
        """
        assertEquals(described(3, "Main loop"), describing(source))
        assertEquals(PythonLineComments.NONE, describing("#!/usr/bin/env python\n# -*- coding: utf-8 -*-\nrun()"))
    }

    @Test
    fun `block markers end the search`() {
        assertEquals(described(1, "Describes run"), describing("# @end\n# Describes run\nrun()"))
        assertEquals(described(1, "Describes run"), describing("# region Setup\n# Describes run\nrun()"))
        assertEquals(PythonLineComments.NONE, describing("# @step(io): Load\n# Belongs to the step\nrun()"))
        assertEquals(PythonLineComments.NONE, describing("# Unrelated\n# endregion\nrun()"))
    }

    @Test
    fun `lines that were not registered are no comments`() {
        val lines = listOf("x = '''", "# text'''", "run()")
        assertEquals(PythonLineComments.NONE, PythonLineComments(lines).describing(2))
    }

    @Test
    fun `a suite includes deeper comments following it`() {
        val source = """
            |if ready:
            |    run()
            |
            |    # @end
            |
            |        # deeper still
            |# not in the suite
            |    # unreachable
        """
        assertEquals(5, comments(source).endOfSuite(codeEndLine = 1, headerIndentation = 0))
        assertEquals(1, comments("if a:\n    b()\n\n").endOfSuite(codeEndLine = 1, headerIndentation = 0))
        assertEquals(1, comments("if a:\n    b()\n    c()").endOfSuite(codeEndLine = 1, headerIndentation = 0))
    }

    private fun described(firstLine: Int, vararg lines: String) = ExtractedComments(lines.toList(), firstLine)

    /** Comments describing the last line of [source]. */
    private fun describing(source: String): ExtractedComments {
        val lines = linesOf(source)
        return comments(source).describing(lines.lastIndex)
    }

    private fun comments(source: String): PythonLineComments {
        val lines = linesOf(source)
        val comments = PythonLineComments(lines)
        lines.forEachIndexed { index, line -> if ('#' in line) comments.add(index, line.indexOf('#')) }
        return comments
    }

    private fun linesOf(source: String): List<String> =
        (if (source.contains('|')) source.trimMargin() else source).split('\n')
}
