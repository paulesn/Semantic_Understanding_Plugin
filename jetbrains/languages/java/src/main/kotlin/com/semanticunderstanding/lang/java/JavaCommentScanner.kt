package com.semanticunderstanding.lang.java

import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.DocMarkup

/**
 * Pure, line-based reader for the comments describing a Java construct.
 *
 * Java PSI binds plain comments, trailing comments, and Javadoc *into* the following declaration, so the
 * extractor works with the first line of actual code and asks this scanner for the comments around it.
 */
internal object JavaCommentScanner {

    private val NONE = ExtractedComments(emptyList(), null)

    private val fallThroughRegex = Regex("""\bfall(s|ing)?[\s-]?thr(ough|u)\b""", RegexOption.IGNORE_CASE)

    /**
     * Reads the prose of a Javadoc comment (classic or `///` Markdown) with source [text] starting on [startLine].
     * Block tags and a bare `{@inheritDoc}` are not a description.
     */
    fun javadoc(text: String, startLine: Int): ExtractedComments {
        val docLines = text.lines().map { it.trim() }
        val prose = if (isMarkdown(docLines.first())) {
            DocMarkup.toPlainLines(docLines.map { it.removePrefix(MARKDOWN_PREFIX).trim() }.takeWhile { !it.startsWith("@") })
        } else {
            BlockDocCommentHelper.extractLeadingCommentsFromLines(docLines, 0, docLines.lastIndex).lines
        }
        return withoutInheritedDoc(ExtractedComments(prose, startLine))
    }

    /**
     * Reads the comment directly above [line]: contiguous `//` (or `///`) lines, or a `/** ... */` block,
     * which may be separated from [line] by annotation lines. A bare `{@inheritDoc}` is not a description here either.
     */
    fun above(lines: List<String>, line: Int): ExtractedComments {
        val lastLine = line - 1
        if (lastLine >= 0 && isMarkdown(lines[lastLine])) {
            val firstLine = (lastLine downTo 0).takeWhile { isMarkdown(lines[it]) }.last()
            return javadoc(lines.subList(firstLine, line).joinToString("\n"), firstLine)
        }
        // Limited to one line so that comments of members behind a leading `@Annotation class A {` are not read
        return withoutInheritedDoc(BlockDocCommentHelper.extractLeadingCommentsFromLines(lines, line, line))
    }

    private fun withoutInheritedDoc(comments: ExtractedComments): ExtractedComments {
        val prose = comments.lines.filter { it != INHERITED_DOC }
        return if (prose.isEmpty()) NONE else comments.copy(lines = prose)
    }

    /** Whether [comments] end with the conventional "fall through" remark belonging to the *previous* `case`. */
    fun isFallThroughRemark(comments: ExtractedComments): Boolean =
        comments.lines.lastOrNull()?.let { fallThroughRegex.containsMatchIn(it) } == true

    /** `/// text`, as opposed to a `//////////` separator. */
    private fun isMarkdown(line: String): Boolean =
        line.trimStart().let { it.startsWith(MARKDOWN_PREFIX) && !it.startsWith("$MARKDOWN_PREFIX/") }

    private const val MARKDOWN_PREFIX = "///"
    private const val INHERITED_DOC = "{@inheritDoc}"
}
