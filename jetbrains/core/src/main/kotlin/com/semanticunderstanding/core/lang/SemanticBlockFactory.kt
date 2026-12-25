package com.semanticunderstanding.core.lang

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger

/**
 * Shared, language-neutral builder turning a PSI element's line span into a [SemanticBlock].
 *
 * Language modules decide *what* is a block (kind, fallback label, symbol name); this factory decides
 * how leading comments, declaration headers, and annotations are attached so every language behaves alike.
 */
object SemanticBlockFactory {

    private val whitespaceRegex = Regex("\\s+")
    private val closingBracketRegex = Regex("""\s*[})\]].*""")
    private val commentStartRegex = Regex("""\s*/[/*].*""")

    /** What may stand between a comment and the code it describes: attributes in Rust and export macros in C++. */
    private val attributeRegex = Regex("""\s*(?:#\[.*|_*[A-Z][A-Z0-9_]+\s*)""")

    /** Strategy extracting the comments that describe a block spanning `(lines, startLine, endLine)`. */
    fun interface CommentExtractor {
        fun extract(lines: List<String>, startLine: Int, endLine: Int): BlockDocCommentHelper.ExtractedComments
    }

    /** Reads every line of [document] once, for repeated use across blocks of the same file. */
    fun readLines(document: Document): List<String> = List(document.lineCount) { line ->
        document.charsSequence.subSequence(
            document.getLineStartOffset(line),
            document.getLineEndOffset(line),
        ).toString()
    }

    /** Converts [range] to its inclusive 0-based `(startLine, endLine)` in [document]. */
    fun lineSpan(document: Document, range: TextRange): Pair<Int, Int> {
        val startLine = document.getLineNumber(range.startOffset)
        val endLine = document.getLineNumber((range.endOffset - 1).coerceAtLeast(range.startOffset))
        return startLine to endLine
    }

    /** Collapses whitespace in [source] and clips it to [maxLength] characters for a card label. */
    fun compactLabel(source: String?, maxLength: Int, fallback: String = "..."): String =
        source?.replace(whitespaceRegex, " ")?.trim()?.let { startOf(it, maxLength) }?.trimEnd()?.ifEmpty { null } ?: fallback

    /** Clips [text] to [maxLength] characters, marking what is missing with an ellipsis. */
    fun ellipsized(text: String, maxLength: Int): String =
        if (text.length <= maxLength) text else startOf(text, maxLength - 1).trimEnd() + "…"

    /** The first [length] characters of [text], or one less if an emoji or the like would be torn apart. */
    private fun startOf(text: String, length: Int): String =
        text.take(if (length < text.length && text[length - 1].isHighSurrogate()) length - 1 else length)

    /**
     * Returns the whitespace in front of a comment inserted on [firstBodyLine] of a block spanning
     * [startLine]..[endLine]: that of its first statement, or one step more than the block's own if it has none.
     */
    fun bodyIndent(lines: List<String>, startLine: Int, firstBodyLine: Int, endLine: Int): String {
        val bodyLine = (firstBodyLine until endLine).firstOrNull { lines[it].isNotBlank() }
        if (bodyLine != null) return lines[bodyLine].takeWhile { it.isWhitespace() }
        val indent = lines[startLine].takeWhile { it.isWhitespace() }
        return indent + if ('\t' in indent) "\t" else "    "
    }

    /**
     * Describes those of the [blocks] that cannot be described from above, because their first line ends other code, by the
     * comment on their [SemanticBlock.insertionLine]. This requires all blocks of the file, enclosing ones first: a comment
     * only describes one, and that is the block starting directly below it, if there is one. If several blocks share the
     * place for their comment, it describes the outermost one, and the others are not [SemanticBlock.isDescribable].
     *
     * @param read Finds the comment starting on a line in a block ending on another one.
     */
    fun describeFromInside(
        blocks: List<SemanticBlock>,
        lines: List<String>,
        read: (firstLine: Int, endLine: Int) -> BlockDocCommentHelper.BodyComment? = { firstLine, endLine ->
            BlockDocCommentHelper.extractLineCommentsInside(lines, firstLine, endLine + 1)
        },
    ): List<SemanticBlock> {
        val startLines = blocks.mapTo(HashSet()) { it.startLine }
        val codeLines = blocks.mapTo(HashSet()) { it.annotationTargetLine }
        val takenCodeLines = HashSet<Int>()
        val takenBodies = HashSet<Int>()
        return blocks.map { block ->
            val codeLine = block.annotationTargetLine
            val firstLine = block.insertionLine?.takeIf { it > codeLine }
            if (firstLine == null) {
                val isDescribable = takenCodeLines.add(codeLine) && !closingBracketRegex.matches(lines[codeLine])
                return@map block.copy(isDescribable = isDescribable)
            }
            if (!takenBodies.add(firstLine)) return@map block.copy(isDescribable = false)
            val comment = read(firstLine, block.endLine)
            if (comment != null && comment.lines.none { it in startLines }) {
                val (summary, description) = SemanticBlockMerger.splitSummaryAndDescription(comment.prose)
                block.copy(
                    summary = summary,
                    description = description,
                    hasExplicitDescription = true,
                    docLineRange = comment.lines,
                    details = block.details + comment.details,
                )
            } else {
                var describedLine = firstLine
                while (describedLine !in codeLines && isLookedPast(lines.getOrElse(describedLine) { "" })) describedLine++
                val isJoined = commentStartRegex.matches(lines[firstLine]) || describedLine in codeLines
                block.copy(insertionSuffix = if (isJoined) "\n" else "")
            }
        }
    }

    /** Whether a comment above [line] can describe the code below it. */
    private fun isLookedPast(line: String): Boolean = attributeRegex.matches(line) || ToolDirectives.isForCodeBelow(line)

    /**
     * Builds a block spanning [elementStartLine]..[endLine], or `null` when it covers a single line.
     *
     * Leading comments found by [comments] extend the block upwards and become its summary/description. Those found
     * below the first line, i.e. behind attributes or decorators, are recorded as [SemanticBlock.docLineRange].
     *
     * @param header Line 1 of a two-line structural card, or `null` for single-line cards.
     * @param annotations Annotations/attributes/decorators rendered as badges.
     * @param details Extra facts listed in the hover popup.
     * @param syntax Tells whether block comments can be nested.
     */
    fun create(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
        kind: SemanticBlockKind,
        fallbackSummary: String,
        template: CommentTemplate,
        header: String? = null,
        symbolName: String? = null,
        annotations: List<AnnotationBadgeHelper.ExtractedAnnotation> = emptyList(),
        details: List<String> = emptyList(),
        syntax: CommentSyntax = CommentSyntax.C_STYLE,
        comments: CommentExtractor = CommentExtractor { source, startLine, lastLine ->
            BlockDocCommentHelper.extractLeadingCommentsFromLines(source, startLine, lastLine, syntax)
        },
    ): SemanticBlock? {
        if (endLine <= elementStartLine) return null
        val extracted = comments.extract(lines, elementStartLine, endLine)
        val (summary, description) = SemanticBlockMerger.splitSummaryAndDescription(extracted.lines)
        val hasExplicit = summary.isNotEmpty()
        val firstCommentLine = extracted.firstCommentLine

        return SemanticBlock(
            startLine = if (hasExplicit && firstCommentLine != null) {
                minOf(elementStartLine, firstCommentLine)
            } else {
                elementStartLine
            },
            endLine = endLine,
            summary = if (hasExplicit) summary else fallbackSummary,
            description = description,
            kind = kind,
            depth = 0,
            hasExplicitDescription = hasExplicit,
            annotationTargetLine = elementStartLine,
            commentTemplate = template,
            badges = annotations.map { it.compact },
            rawAnnotations = annotations.map { it.full },
            header = header,
            symbolName = symbolName,
            details = details,
            docLineRange = firstCommentLine
                ?.takeIf { hasExplicit && it > elementStartLine }
                ?.let { it..lastCommentLine(lines, it, syntax) },
        )
    }

    /** Last line of the block comment or the run of line comments starting on [firstLine]. */
    private fun lastCommentLine(lines: List<String>, firstLine: Int, syntax: CommentSyntax): Int {
        if (lines[firstLine].trimStart().startsWith("/*")) {
            return firstLine + CommentScanner.blockCommentAt(lines, firstLine, syntax).lastIndex
        }
        return (firstLine..lines.lastIndex).takeWhile { lines[it].trimStart().startsWith("//") }.lastOrNull() ?: firstLine
    }
}
