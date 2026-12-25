package com.semanticunderstanding.core.lang

/**
 * Turns the inline markup of doc comments (Javadoc, KDoc, JSDoc, Doxygen) into the plain text shown on cards and in
 * hover popups.
 *
 * Only what is certainly markup is replaced: generic types such as `List<String>`, unpaired tags, Markdown, and KDoc's
 * `[links]` stay as they are, and so does everything inside `backticks`.
 */
object DocMarkup {

    /** A text containing none of these has no markup. */
    private const val MARKUP_CHARACTERS = "{<&@\\"

    /** `{@code List<String>}` with up to one level of braces inside, or a Markdown code span on one line. */
    private val verbatimRegex =
        Regex("""\{@(?:code|literal)\s([^{}]*+(?:\{[^{}]*+\}[^{}]*+)*+)\}|(?<!`)(`++)[^`\n]++\2""")
    private val placeholderRegex = Regex("\uE000(\\d+)\uE001")

    private val linkRegex = Regex("""\{@link(?:plain|code)?\s([^{}]*)\}""")

    /** Target of a link, whose parameter list may contain spaces, and its label: `Foo#bar(int, int) label`. */
    private val linkContentRegex =
        Regex("""([^\s|(]+(?:\([^)]*\))?)\s*\|?\s*(.*)""", RegexOption.DOT_MATCHES_ALL)

    /** `{@return the size}`, which Javadoc turns into a sentence. What was in braces inside of it has been replaced already. */
    private val returnRegex = Regex("""\{@return\s([^{}]*)\}""")

    /** Doxygen commands formatting the following word: `\p size`, `@c nullptr`. */
    private val wordCommandRegex = Regex("""(^|[\s(])[@\\](?:p|c|a|e|em|b|ref)\s+""")

    private val lineBreakRegex =
        Regex("""(?:(?<![ \t])[ \t]+)?</?(?:p|br)(?:\s[^<>]*)?/?>[ \t]*""", RegexOption.IGNORE_CASE)
    private val formattingTagRegex = Regex(
        """<(/?)(b|i|u|em|strong|code|tt|kbd|var|samp|sub|sup|a|pre|ul|ol|li)(?:\s[^<>]*)?>""",
        RegexOption.IGNORE_CASE,
    )
    private val entityRegex = Regex("&(lt|gt|amp);")
    private val entities = mapOf("lt" to "<", "gt" to ">", "amp" to "&")

    /** Replaces the markup in the consecutive [lines] of a comment, dropping lines that are blank afterwards. */
    fun toPlainLines(lines: List<String>): List<String> =
        toPlainText(lines.joinToString("\n")).lines().map { it.trim() }.filter { it.isNotEmpty() }

    /** Replaces the markup in [text], which may have several lines. */
    fun toPlainText(text: String): String {
        if (text.none { it in MARKUP_CHARACTERS }) return text

        // Code is set aside because it may look like markup
        val verbatim = mutableListOf<String>()
        val marked = verbatimRegex.replace(text) { match ->
            verbatim.add(match.groups[1]?.value?.trim() ?: match.value)
            "\uE000${verbatim.lastIndex}\uE001"
        }
        var plain = linkRegex.replace(marked) { linkText(it.groupValues[1].trim()) }
        plain = returnRegex.replace(plain) { "Returns " + it.groupValues[1].trim() }
        plain = wordCommandRegex.replace(plain, "$1")
        plain = lineBreakRegex.replace(plain, " ")
        plain = withoutPairedTags(plain)
        plain = entityRegex.replace(plain) { entities.getValue(it.groupValues[1]) }
        return placeholderRegex.replace(plain) { verbatim[it.groupValues[1].toInt()] }.trim()
    }

    /** The label of a link if it has one, otherwise `Foo.bar` for the target `Foo#bar`. */
    private fun linkText(content: String): String {
        val (target, label) = linkContentRegex.matchEntire(content)?.destructured ?: return content
        return when {
            label.isNotEmpty() -> label
            "://" in target -> target
            else -> target.removePrefix("#").replace('#', '.')
        }
    }

    /** Removes the formatting tags that are closed, which `List<A>` in front of a link is not. */
    private fun withoutPairedTags(text: String): String {
        val open = mutableMapOf<String, MutableList<Int>>()
        val paired = mutableSetOf<Int>()
        for (tag in formattingTagRegex.findAll(text)) {
            val (slash, name) = tag.destructured
            val sameName = open.getOrPut(name.lowercase(), ::mutableListOf)
            if (slash.isEmpty()) sameName.add(tag.range.first) else sameName.removeLastOrNull()?.let { paired += listOf(it, tag.range.first) }
        }
        return formattingTagRegex.replace(text) { if (it.range.first in paired) "" else it.value }
    }
}
