package com.semanticunderstanding.core.lang

import com.semanticunderstanding.core.blocks.SemanticBlockParser

/**
 * Pure line-based helper for languages using `/** ... */` doc comments (JavaDoc, KDoc, JSDoc, Doxygen)
 * and `@Annotation` decorators (Java, Kotlin, TypeScript).
 */
object BlockDocCommentHelper {

    /** Openers of line comments, longest first; `///<` is Doxygen's trailing form. */
    private val LINE_COMMENT_PREFIXES = listOf("///<", "///", "//!", "//")

    private val rulerRegex = Regex("""([-=*_#+])\1{2,}""")

    /** What opens and closes a doc comment. The number of asterisks varies, above all in banners. */
    private val openingRegex = Regex("""^/\*[*!]*""")
    private val closingRegex = Regex("""(?:(?<=^|\s)\*+)?\*/\s*$""")

    /** What the other lines start with, as opposed to `**strong**` text. */
    private val leaderRegex = Regex("""^(?:\*+(?=\s|$)|\*(?!\*))""")

    /**
     * Extracted prose comment lines together with the 0-based line index of the first comment line.
     */
    data class ExtractedComments(
        val lines: List<String>,
        val firstCommentLine: Int?,
    )

    /**
     * The comment at the beginning of a body.
     *
     * @property lines 0-based lines of the comment.
     * @property details Facts mentioned besides the [prose], listed in the hover popup.
     */
    class BodyComment(val prose: List<String>, val lines: IntRange, val details: List<String> = emptyList())

    /**
     * Extracts the prose of leading `/** ... */` doc comments, freed from [inline markup][DocMarkup], or `//` line
     * comments associated with a PSI element spanning [elementStartLine]..[endLine].
     *
     * Handles:
     * 1. `/** ... */` doc blocks starting inside [elementStartLine]..[endLine] (in Java and Kotlin
     *    PSI, doc comments and `@Annotations` are children inside declaration text ranges).
     * 2. Immediately preceding `/** ... */` doc blocks above [elementStartLine] (skipping `@Annotations` and
     *    [directives for the code below][ToolDirectives.isForCodeBelow]).
     * 3. Contiguous `//` line comments immediately above [elementStartLine], see [extractLineCommentsAbove].
     *
     * @param syntax Tells whether block comments can be nested.
     */
    fun extractLeadingCommentsFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
    ): ExtractedComments {
        if (elementStartLine !in lines.indices) return ExtractedComments(emptyList(), null)

        // 1. Leading /** ... */ doc comment inside the element's own range
        val maxForward = endLine.coerceAtMost(lines.lastIndex)
        var forwardLine = elementStartLine
        while (forwardLine <= maxForward) {
            val trimmed = lines[forwardLine].trim()
            when {
                opensDocBlock(trimmed) -> {
                    val parsed = parseDocBlockForward(lines, forwardLine, maxForward, syntax)
                    if (parsed.lines.isNotEmpty()) return parsed
                    break
                }
                trimmed.isEmpty() || AnnotationBadgeHelper.isAnnotationsOnly(trimmed) -> forwardLine++
                else -> break
            }
        }

        // 2. Immediately preceding /** ... */ doc block above elementStartLine
        var backLine = elementStartLine - 1
        while (backLine >= 0 && isAnnotationOrDirective(lines[backLine])) backLine--
        if (backLine >= 0 && lines[backLine].trim().endsWith("*/")) {
            val docStart = findDocCommentStart(lines, backLine, syntax)
            if (docStart != null) {
                val parsed = parseDocBlockForward(lines, docStart, backLine, syntax)
                if (parsed.lines.isNotEmpty()) return parsed
            }
        }

        return extractLineCommentsAbove(lines, elementStartLine)
    }

    private fun isAnnotationOrDirective(line: String): Boolean =
        AnnotationBadgeHelper.isAnnotationsOnly(line) || ToolDirectives.isForCodeBelow(line)

    /**
     * Collects the contiguous `//` (or `///`) comments immediately above [elementStartLine].
     *
     * Decorative separators and tool directives are skipped. Comments directly below a `@step` marker are that
     * step's description, so they are not claimed a second time for the element.
     */
    private fun extractLineCommentsAbove(lines: List<String>, elementStartLine: Int): ExtractedComments {
        val prose = ArrayDeque<String>()
        var firstProseLine: Int? = null
        var line = elementStartLine - 1
        while (line >= 0 && ToolDirectives.isForCodeBelow(lines[line])) line--
        while (line >= 0) {
            val trimmed = lines[line].trim()
            if (!trimmed.startsWith("//")) break
            val body = LINE_COMMENT_PREFIXES.first { trimmed.startsWith(it) }.let { trimmed.removePrefix(it).trim() }
            if (!ToolDirectives.matches(body)) {
                if (SemanticBlockParser.opensDescription(body)) return ExtractedComments(emptyList(), null)
                if (body.startsWith("@") || SemanticBlockParser.isMarker(body)) break
                if (body.any { it.isLetterOrDigit() }) {
                    prose.addFirst(body)
                    firstProseLine = line
                }
            }
            line--
        }
        return ExtractedComments(prose.toList(), firstProseLine)
    }

    /**
     * Reads the prose in the contiguous `//` lines starting exactly on [firstLine] and ending before [endLine], e.g. those
     * at the top of a body. They end at a marker. There is one line in the result for each one from the first to the last
     * line of prose; decorative separators and tool directives between them are blank.
     */
    fun extractLineCommentsInside(lines: List<String>, firstLine: Int, endLine: Int): BodyComment? {
        val comments = lines.subList(firstLine, endLine)
            .map { it.trim() }
            .takeWhile { it.startsWith("//") }
            .map { it.trimStart('/').trim() }
            .takeWhile { ToolDirectives.matches(it) || !(it.startsWith("@") || SemanticBlockParser.isMarker(it)) }
            .map { body -> body.takeIf { it.any(Char::isLetterOrDigit) && !ToolDirectives.matches(it) }.orEmpty() }
        val prose = comments.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
        if (prose.isEmpty()) return null
        val start = firstLine + comments.indexOf(prose.first())
        return BodyComment(prose, start until start + prose.size)
    }

    /** `/** ... */`, or Doxygen's Qt style. */
    private fun opensDocBlock(trimmedLine: String): Boolean =
        (trimmedLine.startsWith("/**") && !trimmedLine.startsWith("/**/")) || trimmedLine.startsWith("/*!")

    /**
     * Returns the first line of the doc comment ending on [endLine], or `null` if that is a plain comment or one behind
     * code (`int a; /* note */`).
     */
    fun findDocCommentStart(lines: List<String>, endLine: Int, syntax: CommentSyntax = CommentSyntax.C_STYLE): Int? {
        var openComments = 0
        for (line in endLine downTo 0) {
            val trimmed = lines[line].trim()
            if (syntax.nestedBlockComments) {
                openComments += trimmed.split("*/").size - trimmed.split("/*").size
                if (openComments <= 0) return line.takeIf { opensDocBlock(trimmed) }
            } else {
                // The end of an earlier comment. A `/*` on the way there may as well be text of the comment.
                if (line < endLine && "*/" in trimmed) return null
                if (opensDocBlock(trimmed)) return line
            }
        }
        return null
    }

    private fun parseDocBlockForward(
        lines: List<String>,
        startLine: Int,
        maxLine: Int,
        syntax: CommentSyntax,
    ): ExtractedComments {
        val content = contentOfDocComment(lines.subList(startLine, maxLine + 1), syntax)
        // Block tags (@param, @return, @throws, etc.) follow the prose
        val prose = DocMarkup.toPlainLines(content.takeWhile { !it.startsWith("@") }.filter { it.isNotEmpty() })
        return ExtractedComments(prose, if (prose.isNotEmpty()) startLine else null)
    }

    /**
     * Returns the text of the doc comment starting on the first of the [lines], line by line and without delimiters.
     * [Decorative][isDecorative] lines are blank.
     */
    fun contentOfDocComment(lines: List<String>, syntax: CommentSyntax = CommentSyntax.C_STYLE): List<String> {
        val source = CommentScanner.blockCommentAt(lines, 0, syntax)
        return source.mapIndexed { index, line ->
            val code = if (index == source.lastIndex) line.replaceFirst(closingRegex, "") else line
            val text = if (index == 0) code.replaceFirst(openingRegex, "") else code.trim().replaceFirst(leaderRegex, "")
            text.trim().takeUnless(::isDecorative).orEmpty()
        }
    }

    /** Whether a trimmed [line] of prose is a ruler. Others without letters are Markdown, such as code fences and tables. */
    fun isDecorative(line: String): Boolean = rulerRegex.matches(line)
}
