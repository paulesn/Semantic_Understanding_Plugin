package com.semanticunderstanding.lang.python

import org.junit.Assert.assertEquals
import org.junit.Test

class PythonDocstringParserTest {

    @Test
    fun `reads all quote styles and prefixes`() {
        val literals = listOf(
            "\"\"\"Load a file.\"\"\"", "'''Load a file.'''", "\"Load a file.\"", "'Load a file.'",
            "r\"\"\"Load a file.\"\"\"", "R'Load a file.'", "u\"Load a file.\"", "U'''Load a file.'''",
            "\"\"\"\n    Load a file.\n    \"\"\"", "\"\"\"\\\nLoad a file.\n\"\"\"",
        )
        for (literal in literals) {
            assertEquals(literal, PythonDocstring(listOf("Load a file."), emptyList()), PythonDocstringParser.parse(literal))
        }
    }

    @Test
    fun `resolves only escapes of quotes, backslashes, and line breaks`() {
        assertEquals(
            listOf("""Split "a\b" at \n and 'x'."""),
            PythonDocstringParser.parse(""""Split \"a\\b\" at \n and \'x\'."""").prose,
        )
        assertEquals(listOf("""Match \"\\d\"."""), PythonDocstringParser.parse("r'''Match \\\"\\\\d\\\".'''").prose)
        assertEquals(listOf("One long sentence."), PythonDocstringParser.parse("\"\"\"One \\\nlong sentence.\"\"\"").prose)
    }

    @Test
    fun `empty and unterminated literals are tolerated`() {
        val empty = PythonDocstring(emptyList(), emptyList())
        for (literal in listOf("", "\"\"\"\"\"\"", "''", "\"\"\"", "\"\"\"\n\n\"\"\"", "Args")) {
            assertEquals(literal, empty, PythonDocstringParser.parse(literal))
        }
        assertEquals(listOf("Load", "a file"), PythonDocstringParser.parse("\"\"\"Load\n    a file\n").prose)
    }

    @Test
    fun `prose keeps lines and drops blank ones`() {
        val docstring = parse(
            """
            Summary.

            First paragraph
            on two lines.

                indented example
            """,
        )
        assertEquals(listOf("Summary.", "First paragraph", "on two lines.", "indented example"), docstring.prose)
    }

    @Test
    fun `Google sections become facts`() {
        val docstring = parse(
            """
            Send a mail.

            Args:
                to (str | None): Recipient,
                    or nobody.

                - subject:  Shown   in the inbox.
                **headers: Extra headers.
            Keyword Args:
                retries: How often to try.
            Returns:
                bool: Whether it was accepted.
                Not whether it was read.
            Raises:
                smtplib.SMTPException: If the server refuses.
                ValueError
            Yields:
                Progress in percent.
            Note:
                Not thread safe.
            """,
        )
        assertEquals(listOf("Send a mail."), docstring.prose)
        assertEquals(
            listOf(
                "Parameter to (str | None): Recipient, or nobody.",
                "Parameter subject: Shown in the inbox.",
                "Parameter **headers: Extra headers.",
                "Parameter retries: How often to try.",
                "Returns bool: Whether it was accepted. Not whether it was read.",
                "Raises smtplib.SMTPException: If the server refuses.",
                "Raises ValueError",
                "Yields Progress in percent.",
            ),
            docstring.facts,
        )
    }

    @Test
    fun `only known titles followed by an indented body start a Google section`() {
        val docstring = parse(
            """
            Usage notes:
                call it twice
            Note: this is slow.
            Args:
            nothing indented here
            Example:
            """,
        )
        val expected = listOf(
            "Usage notes:", "call it twice", "Note: this is slow.", "Args:", "nothing indented here", "Example:",
        )
        assertEquals(PythonDocstring(expected, emptyList()), docstring)
    }

    @Test
    fun `NumPy sections become facts`() {
        val docstring = parse(
            """
            Fit a line.

            Parameters
            ----------
            x, y : array_like
                Coordinates.

                Both of the same length.
            weights: ndarray, optional
            *args
                Passed on.

            Returns
            -------
            float
                The slope.

            See Also
            --------
            polyfit : More general.

            Raises
            ------
            LinAlgError
                If there is no solution.
            """,
        )
        assertEquals(listOf("Fit a line."), docstring.prose)
        assertEquals(
            listOf(
                "Parameter x, y (array_like): Coordinates. Both of the same length.",
                "Parameter weights (ndarray, optional)",
                "Parameter *args: Passed on.",
                "Returns float: The slope.",
                "Raises LinAlgError: If there is no solution.",
            ),
            docstring.facts,
        )
    }

    @Test
    fun `an underlined first line is the title`() {
        val docstring = parse(
            """
            Mail client
            ===========

            Sends mails.

            Usage
            -----
            Call it.
            """,
        )
        assertEquals(PythonDocstring(listOf("Mail client", "Sends mails."), emptyList()), docstring)
        assertEquals(
            PythonDocstring(emptyList(), listOf("Parameter x (int)")),
            parse("\nParameters\n----------\nx : int\n"),
        )
    }

    @Test
    fun `reStructuredText fields become facts`() {
        val docstring = parse(
            """
            :class:`Mail` factory.

            :type to: str
            :param to: Recipient
            :param int retries: How often
                to try
            :param \*args: Passed on
            :type port: int
            :rtype: Mail
            :return: The mail
            :raise ValueError: if ``to`` is empty
            :raises ValueError: if it is no address
            :ivar state: Current state
            :unknown field: ignored
            :meta private:

            Trailing remarks are not part of the summary.
            """,
        )
        assertEquals(listOf(":class:`Mail` factory."), docstring.prose)
        assertEquals(
            listOf(
                "Parameter to (str): Recipient",
                "Parameter retries (int): How often to try",
                "Parameter *args: Passed on",
                "Parameter port (int)",
                "Returns Mail: The mail",
                "Raises ValueError: if ``to`` is empty",
                "Raises ValueError: if it is no address",
                "Attribute state: Current state",
            ),
            docstring.facts,
        )
    }

    @Test
    fun `long facts are clipped`() {
        val fact = parse("Args:\n    x: ${"word ".repeat(60)}\n", summary = "Go.").facts.single()
        assertEquals(160, fact.length)
        assertEquals("Parameter x: word word", fact.take(22))
        assertEquals('…', fact.last())
    }

    private fun parse(content: String, summary: String = ""): PythonDocstring =
        PythonDocstringParser.parse("\"\"\"$summary\n${content.trimIndent()}\n\"\"\"")
}
