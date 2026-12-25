package com.semanticunderstanding.core.lang

import com.semanticunderstanding.core.blocks.CommentTemplate

/**
 * Pure formatter turning description text into source comments for every [CommentTemplate], shared by
 * "Add yourself" and AI generation.
 */
object DescriptionCommentFormatter {

    private const val TRIPLE_QUOTE = "\"\"\""

    /** An unescaped quote at the end, after any escaped backslashes. */
    private val trailingQuote = Regex("""(?<!\\)((?:\\\\)*)"$""")
    private val lineContinuation = Regex("""(?:\\|\?\?/)\s*$""")

    /**
     * An empty comment ready to be typed into.
     *
     * @property text Complete comment lines, ending with `\n`.
     * @property caretOffset Offset within [text] where the summary is typed.
     */
    data class EmptyComment(
        val text: String,
        val caretOffset: Int,
    )

    /** Builds an empty comment for [template], indented by [indent]. */
    fun emptyComment(indent: String, template: CommentTemplate, syntax: CommentSyntax): EmptyComment = when (template) {
        CommentTemplate.BLOCK_DOC_LINE -> {
            val beforeCaret = "$indent/**\n$indent${template.prefix}"
            EmptyComment("$beforeCaret\n$indent */\n", beforeCaret.length)
        }
        CommentTemplate.DOCSTRING -> {
            val beforeCaret = "$indent$TRIPLE_QUOTE"
            EmptyComment("$beforeCaret$TRIPLE_QUOTE\n", beforeCaret.length)
        }
        else -> {
            val (prefix, suffix) = lineDelimiters(template, syntax)
            val beforeCaret = "$indent$prefix"
            EmptyComment("$beforeCaret$suffix\n", beforeCaret.length)
        }
    }

    /**
     * Formats plain text [lines] (summary first) as a comment for [template], indented by [indent] and ending
     * with `\n`. Text that would end the comment early is escaped. Returns an empty string for no lines.
     */
    fun format(lines: List<String>, indent: String, template: CommentTemplate, syntax: CommentSyntax): String {
        if (lines.isEmpty()) return ""
        return when (template) {
            CommentTemplate.BLOCK_DOC_LINE -> {
                val body = lines.joinToString("\n") { "$indent${template.prefix}${escape(it, syntax, isBlock = true)}" }
                "$indent/**\n$body\n$indent */\n"
            }
            CommentTemplate.DOCSTRING -> formatDocstring(lines.map(::escapeDocstring), indent)
            else -> {
                val (prefix, suffix) = lineDelimiters(template, syntax)
                lines.joinToString("") { line ->
                    val text = escape(line, syntax, isBlock = suffix.isNotEmpty())
                    "$indent$prefix$text$suffix\n"
                }
            }
        }
    }

    /** PEP 257: a one-liner stays on one line; otherwise the summary is followed by a blank line. */
    private fun formatDocstring(escapedLines: List<String>, indent: String): String {
        val summary = escapedLines.first()
        if (escapedLines.size == 1) {
            // A quote right before the closing delimiter would be read as part of it
            val text = summary.replace(trailingQuote) { it.groupValues[1] + "\\\"" }
            return "$indent$TRIPLE_QUOTE$text$TRIPLE_QUOTE\n"
        }
        val details = escapedLines.drop(1).joinToString("") { "$indent$it\n" }
        return "$indent$TRIPLE_QUOTE$summary\n\n$details$indent$TRIPLE_QUOTE\n"
    }

    private fun escapeDocstring(text: String): String =
        text.replace("\\", "\\\\").replace(TRIPLE_QUOTE, "\\\"\\\"\\\"")

    /**
     * Keeps [text] from having an effect beyond the comment around it, which is delimited on both sides if [isBlock].
     * Block comments nest in Rust and Kotlin, so an opening delimiter is as harmful as a closing one.
     */
    fun escape(text: String, syntax: CommentSyntax, isBlock: Boolean): String {
        val withoutEscapes = if (syntax.unicodeEscapes) text.replace("\\u", "\\ u") else text
        return when {
            isBlock -> withoutEscapes.replace("*/", "* /").replace("/*", "/ *")
            // In C and C++, a backslash at the end continues the comment on the next line, and older versions read ??/ as one
            lineContinuation.containsMatchIn(withoutEscapes) -> withoutEscapes.trimEnd() + "."
            else -> withoutEscapes
        }
    }

    /** Text around a single-line comment. Plain line comments follow the language, not the template's `//`. */
    private fun lineDelimiters(template: CommentTemplate, syntax: CommentSyntax): Pair<String, String> = when (template) {
        CommentTemplate.LINE_COMMENT ->
            "${syntax.linePrefix} " to (if (syntax.lineSuffix.isEmpty()) "" else " ${syntax.lineSuffix}")
        CommentTemplate.JSX_COMMENT -> template.prefix to " */}"
        else -> template.prefix to ""
    }
}
