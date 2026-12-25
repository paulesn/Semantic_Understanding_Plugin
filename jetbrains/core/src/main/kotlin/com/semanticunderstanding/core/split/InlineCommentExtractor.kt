package com.semanticunderstanding.core.split

import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.DescriptionCommentFormatter
import com.semanticunderstanding.core.lang.LineContext
import com.semanticunderstanding.core.lang.ScannedLine
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * Extracts trailing (and optionally standalone) line comments for the Split-View Comment Pane.
 *
 * [CommentScanner] keeps string contents from being mistaken for comments. Not extracted are doc comments
 * (`///`, `//!`), semantic block markers (`@step`, `@end`, `region`, ...), tool directives (`noqa`,
 * `eslint-disable`, ...), and Python's shebang and encoding lines: hiding those would mislead the reader.
 *
 * In files embedding several comment syntaxes, a delimiter only starts a comment where its syntax is in effect.
 * Functions therefore accept `syntaxAt`, answering which one that is at an offset of the text (see
 * [com.semanticunderstanding.core.lang.SemanticLanguageSupport.commentSyntaxAt]). It is only asked about candidates.
 */
object InlineCommentExtractor {

    /** PEP 263 source encoding declaration, only meaningful on the first two lines. */
    private val encodingRegex = Regex("""coding[:=][ \t]*[-_.a-zA-Z0-9]+""")

    /** Characters that end a line, and hence a comment, in some language. JavaScript and TypeScript have the last two. */
    private val lineBreakRegex = Regex("[\\r\\n\\u0085\\u2028\\u2029]")

    /**
     * Scans [text] and returns all extractable [InlineCommentEntry] items in ascending line order.
     *
     * @param text Full document text.
     * @param syntax Comment delimiter syntax for the active language.
     * @param includeStandaloneComments When `true`, standalone comment-only lines are included
     *   in addition to trailing inline comments.
     * @param syntaxAt Syntax in effect at an offset of [text]; `null` accepts [syntax] and its alternates everywhere.
     */
    fun extract(
        text: CharSequence,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        includeStandaloneComments: Boolean = false,
        syntaxAt: ((Int) -> CommentSyntax)? = null,
    ): List<InlineCommentEntry> {
        if (text.isEmpty() || syntax.linePrefix.isEmpty()) return emptyList()

        val lines = text.split('\n')
        val lineStarts = lineStarts(lines)
        val scanned = scan(lines.map { it.removeSuffix("\r") }, lineStarts, syntax, syntaxAt)
        return lines.mapIndexedNotNull { index, line ->
            toEntry(line.removeSuffix("\r"), scanned[index], index, lineStarts[index], includeStandaloneComments)
        }
    }

    private fun lineStarts(lines: List<String>): IntArray {
        val starts = IntArray(lines.size)
        for (line in 1..lines.lastIndex) starts[line] = starts[line - 1] + lines[line - 1].length + 1
        return starts
    }

    private fun scan(
        lines: List<String>,
        lineStarts: IntArray,
        syntax: CommentSyntax,
        syntaxAt: ((Int) -> CommentSyntax)?,
    ): List<ScannedLine> =
        CommentScanner.scan(lines, syntax, syntaxAt?.let { at -> { line, column -> at(lineStarts[line] + column) } })

    /**
     * Extracts a single [InlineCommentEntry] from [lineText], or returns `null` if the line
     * has no eligible comment.
     *
     * The line is judged on its own: the caller must know that it does not begin inside a multi-line literal.
     */
    fun extractFromLine(
        lineText: String,
        lineIndex: Int,
        lineStartOffset: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        includeStandaloneComments: Boolean = false,
    ): InlineCommentEntry? =
        toEntry(lineText, CommentScanner.scanLine(lineText, syntax), lineIndex, lineStartOffset, includeStandaloneComments)

    /**
     * Returns `true` when a trailing comment can be appended to [line] of [text] without changing the program:
     * not inside a multi-line string or comment, not after a line-continuation backslash, and not in the middle of
     * JSX text, where it would remove the space between the words before and after the line break.
     */
    fun canAppendComment(
        text: CharSequence,
        line: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        syntaxAt: ((Int) -> CommentSyntax)? = null,
    ): Boolean {
        val lines = text.split('\n')
        if (line !in lines.indices) return false
        val lineStarts = lineStarts(lines)
        val code = lines[line].trimEnd()
        if (scan(lines, lineStarts, syntax, syntaxAt)[line].end != LineContext.CODE || code.endsWith('\\')) return false
        val isBetweenTags = syntaxAt != null && syntaxAt(lineStarts[line] + code.length).lineSuffix.isNotEmpty()
        return !(isBetweenTags && splitsMarkupText(lines, line))
    }

    /** Returns `true` when [line] of [text] has a comment, including those [extract] leaves out such as `noqa`. */
    fun hasComment(
        text: CharSequence,
        line: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        syntaxAt: ((Int) -> CommentSyntax)? = null,
    ): Boolean {
        val lines = text.split('\n')
        return scan(lines, lineStarts(lines), syntax, syntaxAt).getOrNull(line)?.commentColumn != null
    }

    /** Whether the text between two tags or `{expressions}` continues from [line] or above on a line below. */
    private fun splitsMarkupText(lines: List<String>, line: Int): Boolean {
        val before = lines.subList(0, line + 1).lastOrNull { it.isNotBlank() } ?: return false
        val after = lines.subList(line + 1, lines.size).firstOrNull { it.isNotBlank() } ?: return false
        return before.trimEnd().last() !in MARKUP_ENDS && after.trimStart().first() !in MARKUP_STARTS
    }

    private const val MARKUP_ENDS = ">}"
    private const val MARKUP_STARTS = "<{"

    private fun toEntry(
        lineText: String,
        scanned: ScannedLine,
        lineIndex: Int,
        lineStartOffset: Int,
        includeStandaloneComments: Boolean,
    ): InlineCommentEntry? {
        val commentColumn = scanned.commentColumn ?: return null
        val commentSyntax = scanned.commentSyntax ?: return null
        val rawComment = lineText.substring(commentColumn).trimEnd()

        val isDocComment = commentSyntax.linePrefix == "//" &&
            (rawComment.startsWith("///") || rawComment.startsWith("//!"))
        if (isDocComment || isPythonHeaderLine(rawComment, lineIndex)) return null

        val body = commentSyntax.extractCommentBody(rawComment)?.trim() ?: return null
        if (SemanticBlockParser.isMarker(body) || ToolDirectives.matches(body)) return null

        val codeBefore = lineText.substring(0, commentColumn)
        val isStandalone = codeBefore.isBlank()
        if (isStandalone && !includeStandaloneComments) return null

        val foldStartColumn = if (isStandalone) commentColumn else codeBefore.trimEnd(' ', '\t').length
        return InlineCommentEntry(
            line = lineIndex,
            foldStartOffset = lineStartOffset + foldStartColumn,
            commentStartOffset = lineStartOffset + commentColumn,
            commentEndOffset = lineStartOffset + lineText.length,
            text = body,
            isStandalone = isStandalone,
        )
    }

    private fun isPythonHeaderLine(rawComment: String, lineIndex: Int): Boolean =
        rawComment.startsWith("#") &&
            ((lineIndex == 0 && rawComment.startsWith("#!")) ||
                (lineIndex <= 1 && encodingRegex.containsMatchIn(rawComment)))

    /**
     * Computes a [CommentEditPlan] to update, delete, or append a comment on a line.
     *
     * - If [entry] is non-null and [newCommentText] is blank: removes the trailing comment
     *   (including preceding whitespace) or clears a standalone comment.
     * - If [entry] is non-null and [newCommentText] is non-blank: replaces the comment body in place, keeping
     *   the delimiters the comment already uses.
     * - If [entry] is null and [newCommentText] is non-blank: appends a new trailing comment using [syntax].
     * - If [entry] is null and [newCommentText] is blank: returns `null` (no-op).
     */
    fun computeCommentEdit(
        lineText: String,
        lineStartOffset: Int,
        entry: InlineCommentEntry?,
        newCommentText: String,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): CommentEditPlan? {
        val cleaned = newCommentText.replace(lineBreakRegex, " ").trim()

        if (entry != null) {
            return if (cleaned.isEmpty()) {
                val start = if (entry.isStandalone) entry.commentStartOffset else entry.foldStartOffset
                CommentEditPlan(
                    startOffset = start,
                    endOffset = entry.commentEndOffset,
                    replacement = "",
                )
            } else {
                val commentColumn = (entry.commentStartOffset - lineStartOffset).coerceIn(0, lineText.length)
                CommentEditPlan(
                    startOffset = entry.commentStartOffset,
                    endOffset = entry.commentEndOffset,
                    replacement = formatComment(cleaned, syntaxOf(lineText.substring(commentColumn), syntax)),
                )
            }
        }

        if (cleaned.isEmpty()) return null

        val trimmedEnd = lineText.trimEnd(' ', '\t')
        val formatted = formatComment(cleaned, syntax)
        return if (trimmedEnd.isEmpty()) {
            CommentEditPlan(
                startOffset = lineStartOffset + lineText.length,
                endOffset = lineStartOffset + lineText.length,
                replacement = formatted,
            )
        } else {
            CommentEditPlan(
                startOffset = lineStartOffset + trimmedEnd.length,
                endOffset = lineStartOffset + lineText.length,
                // Between tags, spaces in front of `{/* */}` would be rendered
                replacement = if (syntax.lineSuffix.isEmpty()) "  $formatted" else formatted,
            )
        }
    }

    /**
     * Formats [body] with [syntax]'s line prefix and optional suffix.
     */
    fun formatComment(body: String, syntax: CommentSyntax = CommentSyntax.C_STYLE): String {
        val isBlock = syntax.lineSuffix.isNotEmpty()
        val text = DescriptionCommentFormatter.escape(body, syntax, isBlock)
        return "${syntax.linePrefix} $text" + if (isBlock) " ${syntax.lineSuffix}" else ""
    }

    private fun syntaxOf(comment: String, syntax: CommentSyntax): CommentSyntax =
        (listOf(syntax) + syntax.alternates).firstOrNull { comment.startsWith(it.linePrefix) } ?: syntax
}
