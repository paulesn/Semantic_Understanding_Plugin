package com.semanticunderstanding.core.lang

import org.junit.Assert.assertEquals
import org.junit.Test

class DocMarkupTest {

    @Test
    fun linksShowTheirLabelOrTarget() {
        assertPlain("See Foo.bar.", "See {@link Foo#bar}.")
        assertPlain("See the bar.", "See {@link Foo#bar the bar}.")
        assertPlain("See bar(int, int).", "See {@link #bar(int, int)}.")
        assertPlain("See the sum.", "See {@linkplain Foo#bar(int, int) the sum}.")
        assertPlain("See the docs.", "See {@link https://example.com/#top|the docs}.")
        assertPlain("See https://example.com/#top.", "See {@link https://example.com/#top}.")
        assertPlain("See Foo and [Foo.bar].", "See {@link\nFoo} and [Foo.bar].")
        assertPlain("Returns the Size, or {}", "{@return the {@link Size}, or {@code {}}}")
    }

    @Test
    fun codeIsTakenLiterally() {
        assertPlain("Returns List<b>x</b> &lt; {a: 1}", "Returns {@code List<b>x</b> &lt; {a: 1}}")
        assertPlain("Escapes @Override", "Escapes {@literal @}Override")
        assertPlain("Renders `<p>` and `&amp;` for a & b", "Renders `<p>` and `&amp;` for <code>a &amp; b</code>")
    }

    @Test
    fun htmlTagsAreRemoved() {
        assertPlain("Never null, see below", "<b>Never</b> null, <a href=\"#x\">see <i>below</i></a>")
        assertPlain("First. Second", "<p>First.<br/>Second</p>")
        assertPlain("First.  Second", "First. <p> <br> Second")
        assertPlain(
            "A List<A> of links to <b>bold ones",
            "A List<A> of <a href=\"#x\">links</a> to <b>bold <b><i>ones</i></b>",
        )
        assertPlain("a < b && c > d", "<code>a &lt; b &amp;&amp; c &gt; d</code>")
        assertPlain("&lt;", "&amp;lt;")
        val lines = listOf("First.", "", "<p>", "<b>Second", "paragraph.</b>")
        assertEquals(listOf("First.", "Second", "paragraph."), DocMarkup.toPlainLines(lines))
    }

    @Test
    fun wordsFormattedByDoxygenCommandsStay() {
        assertPlain("Scales size (or nullptr) by gain", """Scales \p size (or @c nullptr) by \e gain""")
        assertPlain("mail me@c example", "mail me@c example")
    }

    @Test
    fun codeAndProseWithoutMarkupStayUntouched() {
        val texts = listOf(
            "Maps List<String> to Map<K, V>", "a < b and c > d", "Renders an <i> icon", "{ a: 1 }", "x & y", """C:\path""",
        )
        for (text in texts) assertPlain(text, text)
    }

    @Test(timeout = 30_000)
    fun longCommentsTakeNoLongerThanTheirLengthRequires() {
        for (unit in listOf("<li>", "`", "{@link ", "{@code {a}", "&nbsp; ")) DocMarkup.toPlainText(unit.repeat(200_000))
        DocMarkup.toPlainText("<b>".repeat(100_000) + "</b>".repeat(100_000))
        DocMarkup.toPlainText("{@link" + " ".repeat(400_000) + "&")
        assertPlain("{a}".repeat(100_000), "{@code " + "{a}".repeat(100_000) + "}")
    }

    private fun assertPlain(expected: String, text: String) = assertEquals(expected, DocMarkup.toPlainText(text))
}
