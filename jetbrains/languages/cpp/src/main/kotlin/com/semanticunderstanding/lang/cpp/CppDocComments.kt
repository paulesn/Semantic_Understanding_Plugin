package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.BodyComment
import com.semanticunderstanding.core.lang.DocMarkup
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * Description taken from a comment.
 *
 * @property prose Free text; the first line serves as the summary.
 * @property details Rendered documentation commands such as `Parameter size: ...` and `Returns ...`.
 * @property lines 0-based lines of the comment.
 */
internal class CppDoc(val prose: List<String>, val details: List<String>, val lines: IntRange)

/**
 * Finds the comments describing code and interprets their Doxygen commands.
 *
 * @param comments All comments of the file.
 * @param sourceLines The file's lines, used to look past export macros on a line of their own.
 */
internal class CppDocComments(comments: List<CppComment>, private val sourceLines: List<String>) {

    private enum class Style { DOC_LINE, PLAIN_LINE, BLOCK }

    /** Comments with their lines to themselves, by last line. Others belong to the code they share a line with. */
    private val commentByEndLine = comments.filter { it.ownsLines }.associateBy { it.endLine }

    /** Trailing member documentation (`int size(); ///< Number of items`), by first line. */
    private val trailingDocs = comments.filter { isTrailingDoc(it.text) }.associateBy { it.line }

    /**
     * Returns the description ending directly above [line]: Doxygen (`///`, `//!`, and block comments) or ordinary
     * comments. A comment that says nothing about the code, such as `// NOLINTNEXTLINE`, is looked past.
     */
    fun above(line: Int): CppDoc? {
        var last = line - 1
        while (last >= 0 && exportMacroRegex.matches(sourceLines.getOrElse(last) { "" })) last--
        val skippedDetails = ArrayList<String>()
        var firstTextLine = line
        while (true) {
            val group = commentByEndLine[last]?.let(::groupEndingWith)
                ?: return docWithoutProse(skippedDetails, firstTextLine until line)
            val (prose, details) = CppDoxygen.interpret(group.content)
            if (prose.isNotEmpty()) return CppDoc(prose, details + skippedDetails, group.firstTextLine until line)
            skippedDetails.addAll(0, details)
            if (group.content.any { it.isNotEmpty() }) firstTextLine = group.firstTextLine
            last = group.firstLine - 1
        }
    }

    /** Returns the `//` comment starting exactly on [firstLine] in a body that ends on [endLine]. */
    fun inside(firstLine: Int, endLine: Int): BodyComment? {
        val content = ArrayList<String>()
        var line = firstLine
        while (line <= endLine) {
            val comment = commentByEndLine[line]?.takeIf { it.line == line && styleOf(it.text) == Style.PLAIN_LINE } ?: break
            val body = comment.text.removePrefix("//").trim()
            if (SemanticBlockParser.isMarker(body)) break
            content.add(body)
            line++
        }
        val (prose, details) = CppDoxygen.interpret(content.filter(::isMeaningful))
        return if (prose.isEmpty()) null else BodyComment(prose, firstLine until line, details)
    }

    /** Returns the documentation written behind the declaration covering [lines]. */
    fun trailing(lines: IntRange): CppDoc? {
        val comment = lines.firstNotNullOfOrNull(trailingDocs::get) ?: return null
        val (prose, details) = CppDoxygen.interpret(contentOf(comment).map { it.removePrefix("<").trim() })
        return if (prose.isEmpty()) null else CppDoc(prose, details, comment.line..comment.endLine)
    }

    /** @property firstTextLine Where the text begins, below any rulers and tool directives. */
    private class Group(val firstLine: Int, val firstTextLine: Int, val content: List<String>)

    /** Collects the comment lines that belong together with [last]; `null` if they do not describe the code below. */
    private fun groupEndingWith(last: CppComment): Group? {
        val style = styleOf(last.text)
        if (isTrailingDoc(last.text)) return null
        if (style == Style.BLOCK) return group(last.line, last.line, contentOf(last))

        val content = ArrayDeque<String>()
        var comment: CppComment? = last
        var firstLine = last.line
        var firstTextLine = last.line
        while (comment != null && styleOf(comment.text) == style && !isTrailingDoc(comment.text)) {
            val lines = contentOf(comment)
            if (style == Style.PLAIN_LINE && SemanticBlockParser.isMarker(lines.first())) {
                // The lines below an opening marker already describe that step.
                if (SemanticBlockParser.opensDescription(lines.first())) return null
                break
            }
            for (text in lines.asReversed()) content.addFirst(text)
            firstLine = comment.line
            if (lines.any { it.isNotEmpty() && isMeaningful(it) }) firstTextLine = firstLine
            comment = commentByEndLine[firstLine - 1]
        }
        return group(firstLine, firstTextLine, content)
    }

    private fun group(firstLine: Int, firstTextLine: Int, content: List<String>): Group? = when {
        content.isEmpty() || content.any { legalNoticeRegex.containsMatchIn(it) } -> null
        else -> Group(firstLine, firstTextLine, content.filter(::isMeaningful))
    }

    private fun docWithoutProse(details: List<String>, lines: IntRange): CppDoc? {
        // `/// @return The number of items` alone still tells what the function is for.
        val summary = details.firstOrNull { it.startsWith("Returns ") }
        return when {
            lines.isEmpty() -> null
            summary == null -> CppDoc(emptyList(), details, lines)
            else -> CppDoc(listOf(summary), details - summary, lines)
        }
    }

    private fun styleOf(text: String): Style = when {
        text.startsWith("/*") -> Style.BLOCK
        text.startsWith("//!") || text.startsWith("///") && !text.startsWith("////") -> Style.DOC_LINE
        else -> Style.PLAIN_LINE
    }

    private fun isTrailingDoc(text: String): Boolean = trailingDocPrefixes.any(text::startsWith)

    /** Comment text without delimiters, line by line. */
    private fun contentOf(comment: CppComment): List<String> = when (styleOf(comment.text)) {
        Style.DOC_LINE -> comment.text.lines().map { it.removePrefix("///").removePrefix("//!").trim() }
        Style.PLAIN_LINE -> comment.text.lines().map { it.removePrefix("//").trim() }
        Style.BLOCK -> comment.text.removeSuffix("*/").lines().mapIndexed { index, line ->
            if (index == 0) line.replace(blockOpeningRegex, "").trim() else line.trim().trimStart('*').trim()
        }
    }

    /** Keeps blank lines, which separate paragraphs, but no rulers and tool directives. */
    private fun isMeaningful(line: String): Boolean =
        line.isEmpty() || line.any { it.isLetterOrDigit() } && !ToolDirectives.matches(line)

    private companion object {
        val exportMacroRegex = Regex("""\s*_*[A-Z][A-Z0-9_]+\s*""")
        val blockOpeningRegex = Regex("""^/\*[*!]*""")
        val legalNoticeRegex =
            Regex("""\bSPDX-License-Identifier|\bCopyright\s+(?:\(c\)|©|\d{4})""", RegexOption.IGNORE_CASE)
        val trailingDocPrefixes = listOf("///<", "//!<", "/**<", "/*!<")
    }
}

/** Interprets the commands (`\param`, `@brief`, ...) of Doxygen comments. */
internal object CppDoxygen {

    private val commandRegex = Regex("""^[@\\]([A-Za-z]+)(?:\[[^\]]*])?\s*(.*)$""")
    private val argumentRegex = Regex("""^(\S+)\s*(?:[-:]\s+)?(.*)$""")

    /** Commands whose text is part of the description. */
    private val proseCommands = setOf("brief", "short", "details")

    /** Commands with a named subject, e.g. a parameter. */
    private val subjectCommands = mapOf(
        "param" to "Parameter ", "tparam" to "Type parameter ", "retval" to "Returns ",
        "throw" to "Throws ", "throws" to "Throws ", "exception" to "Throws ",
    )
    private val labelledCommands = mapOf(
        "return" to "Returns ", "returns" to "Returns ", "result" to "Returns ",
        "note" to "Note: ", "warning" to "Warning: ", "attention" to "Attention: ", "remark" to "Remark: ",
        "remarks" to "Remark: ", "pre" to "Precondition: ", "post" to "Postcondition: ", "invariant" to "Invariant: ",
        "see" to "See: ", "sa" to "See: ", "since" to "Since: ", "deprecated" to "Deprecated: ", "todo" to "Todo: ",
        "bug" to "Bug: ",
    )

    /** Commands that organize the generated documentation; their arguments mean nothing to a reader of the code. */
    private val structuralCommands = setOf(
        "file", "class", "struct", "union", "enum", "fn", "var", "def", "typedef", "namespace", "name", "ingroup",
        "defgroup", "addtogroup", "weakgroup", "author", "authors", "date", "version", "copyright", "internal",
        "endinternal", "cond", "endcond", "callgraph", "callergraph", "overload", "nosubgrouping", "par",
        "headerfile", "relates", "relatesalso", "memberof", "private", "protected", "public",
    )
    private val codeCommands = mapOf("code" to "endcode", "verbatim" to "endverbatim")

    /**
     * Separates comment [lines] into prose and details. A command's text continues until a blank line or the next
     * command. Code examples are left out, and inline markup is replaced by [DocMarkup].
     */
    fun interpret(lines: List<String>): Pair<List<String>, List<String>> {
        val prose = ArrayList<String>()
        val details = ArrayList<String>()
        var isDetail = false
        var codeEnd: String? = null

        for (line in lines) {
            val match = commandRegex.matchEntire(line)
            val command = match?.groupValues?.get(1)
            val rest = match?.groupValues?.get(2).orEmpty()
            when {
                codeEnd != null -> if (command == codeEnd) codeEnd = null
                line.isEmpty() -> isDetail = false
                command in codeCommands -> {
                    codeEnd = codeCommands[command]
                    isDetail = false
                }
                command in structuralCommands -> isDetail = false
                command in proseCommands -> {
                    isDetail = false
                    if (rest.isNotEmpty()) prose.add(rest)
                }
                command in subjectCommands -> {
                    isDetail = true
                    details.add(subjectCommands.getValue(command!!) + subjectOf(rest))
                }
                command in labelledCommands -> {
                    isDetail = true
                    details.add(labelledCommands.getValue(command!!) + DocMarkup.toPlainText(rest))
                }
                isDetail -> details[details.lastIndex] = "${details.last().trimEnd()} ${DocMarkup.toPlainText(line)}"
                else -> prose.add(line)
            }
        }
        return DocMarkup.toPlainLines(prose) to details.map { it.trim().removeSuffix(":") }
    }

    /** `size: Number of bytes` for `size Number of bytes`. */
    private fun subjectOf(text: String): String {
        val (name, description) = argumentRegex.matchEntire(DocMarkup.toPlainText(text))?.destructured ?: return text
        val subject = name.trimEnd(':')
        return if (description.isEmpty()) "$subject:" else "$subject: $description"
    }
}
