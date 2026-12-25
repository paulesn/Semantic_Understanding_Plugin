package com.semanticunderstanding.lang.python

import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.SemanticBlockFactory.ellipsized

/**
 * A docstring split into what the card shows and what its hover popup lists.
 *
 * @property prose Non-blank lines above the first section, summary first.
 * @property facts One entry per documented parameter, attribute, result, and exception, e.g.
 *   `Parameter path (str): File to read.`
 */
internal data class PythonDocstring(
    val prose: List<String>,
    val facts: List<String>,
)

/**
 * Pure parser for docstring literals in plain, Google, NumPy, and reStructuredText (Sphinx) style.
 *
 * Styles are not configured or guessed upfront: whatever section is recognized ends the prose.
 */
internal object PythonDocstringParser {

    private const val PARAMETER = "Parameter"
    private const val ATTRIBUTE = "Attribute"
    private const val RETURNS = "Returns"
    private const val YIELDS = "Yields"
    private const val RAISES = "Raises"

    /** Known section titles and the prefix of the facts they list; `null` for sections without facts. */
    private val sectionPrefixes: Map<String, String?> = buildMap {
        listOf(
            "args", "arguments", "params", "parameters", "other parameters", "keyword args", "keyword arguments",
        ).forEach { put(it, PARAMETER) }
        put("attributes", ATTRIBUTE)
        listOf("return", "returns").forEach { put(it, RETURNS) }
        listOf("yield", "yields").forEach { put(it, YIELDS) }
        listOf("raise", "raises").forEach { put(it, RAISES) }
        listOf(
            "attention", "caution", "danger", "error", "example", "examples", "hint", "important", "methods", "note",
            "notes", "receives", "references", "see also", "tip", "todo", "warning", "warnings", "warns",
        ).forEach { put(it, null) }
    }

    /** reStructuredText field names and the prefix of the facts they contribute to. */
    private val fieldPrefixes = mapOf(
        "param" to PARAMETER, "parameter" to PARAMETER, "arg" to PARAMETER, "argument" to PARAMETER,
        "key" to PARAMETER, "keyword" to PARAMETER, "kwarg" to PARAMETER, "type" to PARAMETER,
        "ivar" to ATTRIBUTE, "cvar" to ATTRIBUTE, "var" to ATTRIBUTE, "vartype" to ATTRIBUTE,
        "return" to RETURNS, "returns" to RETURNS, "rtype" to RETURNS,
        "yield" to YIELDS, "yields" to YIELDS,
        "raise" to RAISES, "raises" to RAISES, "except" to RAISES, "exception" to RAISES,
    )
    private val typeFields = setOf("type", "vartype", "rtype")

    /** Scientific docstrings explain parameters over many paragraphs; the popup only needs the gist. */
    private const val MAX_FACT_LENGTH = 160

    private val whitespaceRegex = Regex("""\s+""")
    private val bulletRegex = Regex("""^[-*•]\s+""")
    private val openingRegex = Regex("""^([A-Za-z]*)("{3}|'{3}|["'])""")
    private val escapeRegex = Regex("""\\([\n"'\\])""")
    private val underlineRegex = Regex("""[-=]{3,}""")
    private val fieldRegex = Regex(""":(\w+)(?:\s+([^:]+))?:(.*)""")

    /** Parses the source text of a string [literal], including its prefix and quotes. */
    fun parse(literal: String): PythonDocstring {
        val opening = openingRegex.find(literal) ?: return PythonDocstring(emptyList(), emptyList())
        val (prefix, quotes) = opening.destructured
        val content = literal.substring(opening.range.last + 1).removeSuffix(quotes)
        val isRaw = prefix.contains('r', ignoreCase = true)
        return SectionReader(dedent(if (isRaw) content else unescape(content))).read()
    }

    /**
     * Resolves the escapes needed to write quotes, backslashes, and wrapped lines; escapes for other characters
     * read better as they were typed.
     */
    private fun unescape(content: String): String =
        escapeRegex.replace(content) { match -> match.groupValues[1].takeIf { it != "\n" }.orEmpty() }

    /** The first line starts right behind the quotes, so only the other lines tell the indentation (PEP 257). */
    private fun dedent(content: String): List<Line> {
        val lines = content.split('\n')
        val margin = lines.drop(1).filter(String::isNotBlank).minOfOrNull(::indentation) ?: 0
        return lines.mapIndexed { index, line ->
            Line(indent = if (index == 0) 0 else (indentation(line) - margin).coerceAtLeast(0), text = line.trim())
        }
    }

    private fun indentation(line: String): Int = PythonLineComments.indentationOf(line).length

    private class Line(val indent: Int, val text: String) {
        val isBlank: Boolean get() = text.isEmpty()
    }

    private class Fact(val prefix: String, val name: String = "", var type: String = "", var text: String = "") {

        fun render(): String? {
            val subject = when {
                name.isEmpty() -> type
                type.isEmpty() -> name
                else -> "$name ($type)"
            }
            return when {
                subject.isEmpty() && text.isEmpty() -> null
                subject.isEmpty() -> "$prefix $text"
                text.isEmpty() -> "$prefix $subject"
                else -> "$prefix $subject: $text"
            }?.replace(whitespaceRegex, " ")?.let { ellipsized(it, MAX_FACT_LENGTH) }
        }
    }

    private class SectionReader(private val lines: List<Line>) {

        private val prose = mutableListOf<String>()
        private val facts = mutableListOf<Fact>()
        private var index = 0

        fun read(): PythonDocstring {
            var inProse = true
            while (index < lines.size) {
                val line = lines[index]
                val isAtStart = inProse && prose.isEmpty()
                when {
                    line.isBlank || BlockDocCommentHelper.isDecorative(line.text) -> index++
                    isAtStart && isUnderlined(index) && line.text.lowercase() !in sectionPrefixes -> {
                        prose.add(line.text)
                        index += 2
                    }
                    readSection() -> inProse = false
                    else -> {
                        if (inProse) prose.add(line.text)
                        index++
                    }
                }
            }
            return PythonDocstring(prose, facts.mapNotNull(Fact::render))
        }

        /** Consumes the section starting at [index], if any. */
        private fun readSection(): Boolean {
            when {
                isField(lines[index]) -> readField()
                isUnderlined(index) -> readNumpySection()
                isGoogleHeader(index) -> readGoogleSection()
                else -> return false
            }
            return true
        }

        private fun isUnderlined(at: Int): Boolean =
            !lines[at].isBlank && at < lines.lastIndex && underlineRegex.matches(lines[at + 1].text)

        /** `Args:` on a line of its own, followed by an indented body. */
        private fun isGoogleHeader(at: Int): Boolean {
            val line = lines[at]
            if (!line.text.endsWith(':') || googleTitle(line) !in sectionPrefixes) return false
            val body = lines.drop(at + 1).firstOrNull { !it.isBlank } ?: return false
            return body.indent > line.indent
        }

        private fun googleTitle(line: Line): String = line.text.removeSuffix(":").trimEnd().lowercase()

        /** `:param x: ...`, as opposed to prose starting with a role such as ``:class:`Foo` ``. */
        private fun isField(line: Line): Boolean {
            val (name, _, text) = fieldRegex.matchEntire(line.text)?.destructured ?: return false
            return name.lowercase() in fieldPrefixes || text.isEmpty() || text.first().isWhitespace()
        }

        private fun readField() {
            val (name, argument, text) = checkNotNull(fieldRegex.matchEntire(lines[index].text)).destructured
            val body = (listOf(text.trim()) + takeIndented(lines[index].indent).map { it.text }).joinText()
            val field = name.lowercase()
            val prefix = fieldPrefixes[field] ?: return
            // "param int x": the type may precede the name
            val subject = argument.trim().substringAfterLast(' ').replace("\\", "")
            if (field in typeFields) {
                factFor(prefix, subject) { it.type.isEmpty() }.type = body
                return
            }
            val fact = factFor(prefix, subject) { it.text.isEmpty() }
            fact.text = body
            argument.trim().substringBeforeLast(' ', missingDelimiterValue = "").takeIf(String::isNotEmpty)
                ?.let { fact.type = it }
        }

        /** Types and descriptions arrive as separate fields in any order; [isFree] tells whether one is missing. */
        private fun factFor(prefix: String, name: String, isFree: (Fact) -> Boolean): Fact =
            facts.firstOrNull { it.prefix == prefix && it.name == name && isFree(it) }
                ?: Fact(prefix, name).also(facts::add)

        /**
         * ```
         * Args:
         *     path (str): File to read,
         *         relative to the root.
         * ```
         */
        private fun readGoogleSection() {
            val prefix = sectionPrefixes[googleTitle(lines[index])]
            val body = takeIndented(lines[index].indent)
            if (prefix == null || body.isEmpty()) return
            if (prefix == RETURNS || prefix == YIELDS) {
                facts.add(Fact(prefix, text = body.map { it.text }.joinText()))
                return
            }
            entries(body, body.first().indent).forEach { entry ->
                facts.add(Fact(prefix, text = entry.map { it.text }.joinText().replace(bulletRegex, "")))
            }
        }

        /**
         * ```
         * Parameters
         * ----------
         * path : str
         *     File to read.
         * ```
         */
        private fun readNumpySection() {
            val header = lines[index]
            val prefix = sectionPrefixes[header.text.lowercase()]
            index += 2
            val body = mutableListOf<Line>()
            while (index < lines.size && !isUnderlined(index) && !isField(lines[index])) body.add(lines[index++])
            if (prefix == null) return
            for (entry in entries(body.filterNot { it.isBlank }, header.indent)) {
                val subject = entry.first().text
                facts.add(
                    Fact(
                        prefix = prefix,
                        name = subject.substringBefore(':').trim(),
                        type = subject.substringAfter(':', missingDelimiterValue = "").trim(),
                        text = entry.drop(1).map { it.text }.joinText(),
                    )
                )
            }
        }

        /** Splits [body] into entries, each starting with a line indented by at most [entryIndent]. */
        private fun entries(body: List<Line>, entryIndent: Int): List<List<Line>> {
            val entries = mutableListOf<MutableList<Line>>()
            for (line in body) {
                if (entries.isEmpty() || line.indent <= entryIndent) entries.add(mutableListOf())
                entries.last().add(line)
            }
            return entries
        }

        /** Consumes the line at [index] and the non-blank lines following it that are indented deeper than [indent]. */
        private fun takeIndented(indent: Int): List<Line> {
            val body = mutableListOf<Line>()
            index++
            while (index < lines.size && (lines[index].isBlank || lines[index].indent > indent)) {
                if (!lines[index].isBlank) body.add(lines[index])
                index++
            }
            return body
        }

        private fun List<String>.joinText(): String = filter(String::isNotEmpty).joinToString(" ")
    }
}
