package com.semanticunderstanding.lang.tsjs

import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.DocMarkup
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * Pure, line-based reader for the block tags of JSDoc comments. The prose above the tags becomes a card's
 * description, the tags become facts for its hover popup.
 */
internal object JsDocReader {

    private val tagRegex = Regex("""^@(\w+)\s*(.*)$""")
    private val nameRegex = Regex("""^(?:\[\s*([^\s=\]]+)[^\]]*]+|(\S+))\s*(.*)$""")
    private val leadingDashRegex = Regex("""^[-–—]\s*""")

    /**
     * Finds the JSDoc comment of a declaration whose first token is on [startLine] and whose keyword or name is on
     * [keywordLine]: directly above it (`//` comments and directives may be in between), or between its decorators.
     */
    fun find(lines: List<String>, startLine: Int, keywordLine: Int): IntRange? {
        val last = (startLine - 1 downTo 0)
            .firstOrNull { !lines[it].trimStart().startsWith("//") && !ToolDirectives.isForCodeBelow(lines[it]) }
        if (last != null && lines[last].trimEnd().endsWith("*/")) {
            val first = BlockDocCommentHelper.findDocCommentStart(lines, last)
            if (first != null && lines[first].trimStart().startsWith("/**")) return first..last
        }
        val inner = (startLine..keywordLine).firstOrNull { lines[it].trimStart().startsWith("/**") } ?: return null
        return (inner..keywordLine).firstOrNull { "*/" in lines[it] }?.let { inner..it }
    }

    /** Whether the JSDoc comment in [docLines] says anything besides its tags. */
    fun hasProse(docLines: List<String>): Boolean =
        BlockDocCommentHelper.extractLeadingCommentsFromLines(docLines, 0, docLines.lastIndex).lines.isNotEmpty()

    /**
     * Returns one fact per `@param`, `@returns`, and `@throws` tag (and their synonyms) in [docLines], in source
     * order. A `{type}` is only mentioned when there is no text. Text continued on the following lines belongs to
     * the tag; other tags are skipped.
     */
    fun facts(docLines: List<String>): List<String> {
        val tags = mutableListOf<Pair<String, StringBuilder>>()
        for (content in BlockDocCommentHelper.contentOfDocComment(docLines)) {
            val match = tagRegex.matchEntire(content)
            if (match != null) {
                tags.add(match.groupValues[1] to StringBuilder(match.groupValues[2]))
            } else if (content.isNotEmpty()) {
                tags.lastOrNull()?.second?.append(' ')?.append(content)
            }
        }
        return tags.mapNotNull { (tag, body) -> fact(tag, body.toString().trim()) }
    }

    private fun fact(tag: String, body: String): String? {
        val (type, rest) = splitType(body)
        return when (tag) {
            "param", "arg", "argument" -> {
                val (optionalName, name, text) = nameRegex.matchEntire(rest)?.destructured ?: return null
                subjectFact("Parameter ${optionalName.ifEmpty { name }}", plainText(text).ifEmpty { type })
            }
            "returns", "return" -> plainText(rest).ifEmpty { type }.takeIf { it.isNotEmpty() }?.let { "Returns $it" }
            "throws", "exception" -> when {
                type.isNotEmpty() -> subjectFact("Throws $type", plainText(rest))
                rest.isNotEmpty() -> "Throws ${DocMarkup.toPlainText(rest)}"
                else -> null
            }
            else -> null
        }
    }

    private fun subjectFact(subject: String, text: String): String = if (text.isEmpty()) subject else "$subject: $text"

    private fun plainText(text: String): String = DocMarkup.toPlainText(text.replace(leadingDashRegex, ""))

    /** Splits `{Promise<{ id: string }>} the user` into the type between the balanced braces and the text after it. */
    private fun splitType(body: String): Pair<String, String> {
        // `{@link X}` at the beginning is prose, not a type
        if (!body.startsWith("{") || body.startsWith("{@")) return "" to body
        var depth = 0
        for ((index, char) in body.withIndex()) {
            if (char == '{') depth++
            if (char == '}' && --depth == 0) return body.substring(1, index).trim() to body.substring(index + 1).trim()
        }
        return "" to body
    }
}
