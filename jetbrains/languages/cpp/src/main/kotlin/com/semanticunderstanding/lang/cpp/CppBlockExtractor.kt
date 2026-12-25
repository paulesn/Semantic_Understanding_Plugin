package com.semanticunderstanding.lang.cpp

import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.SemanticBlockFactory

/** Turns the constructs found by [CppStructureScanner] into described semantic blocks. */
internal object CppBlockExtractor {

    private const val CLOSING_BRACKETS = "})]"
    private val sectionRegex = Regex("""^#\s*el""")
    private val fallThroughRegex = Regex("""\bfall(?:s|ing)?[\s-]?thr(?:ough|u)\b""", RegexOption.IGNORE_CASE)

    /**
     * Returns the multi-line blocks of a file ordered by start line, enclosing ones first.
     *
     * @param lines The file's lines.
     * @param headerDocs Source of descriptions for undocumented function definitions, or `null` to do without.
     */
    fun extract(
        structure: CppStructure,
        lines: List<String>,
        headerDocs: CppHeaderDocs? = null,
    ): List<SemanticBlock> {
        val docs = CppDocComments(structure.stream.comments, lines)
        val spans = spans(structure.constructs)
        val sharedLines = spans.filter { it.endLine < it.construct.endLine }.mapTo(HashSet()) { it.construct.endLine }
        val describedLines = HashSet<Int>()
        val blocks = spans
            .mapNotNull { span ->
                // A comment describes the outermost construct starting below it. In front of `} catch (...) {` or `#else`
                // it would be the last line of the preceding block.
                val startLine = span.construct.startLine
                val code = lines[startLine].trimStart()
                val isContinuation = startLine in sharedLines || CLOSING_BRACKETS.any(code::startsWith) ||
                    sectionRegex.containsMatchIn(code)
                val ownsCommentAbove = describedLines.add(startLine) && !isContinuation
                block(span, lines, docs, ownsCommentAbove, headerDocs)
            }
            .sortedWith(compareBy({ it.startLine }, { -it.endLine }))
        return SemanticBlockFactory.describeFromInside(blocks, lines, docs::inside)
    }

    /** A construct and the last line it does not share with a following construct. */
    private class Span(val construct: CppConstruct, val endLine: Int)

    /** Constructs covering at least two lines, without duplicates; the outermost one wins. */
    private fun spans(constructs: List<CppConstruct>): List<Span> {
        val multiLine = constructs.filter { it.endLine > it.startLine }
        val endLineByStart = HashMap<Int, Int>()
        for (construct in multiLine) endLineByStart.merge(construct.startLine, construct.endLine, ::maxOf)
        return multiLine
            .map { construct ->
                // `} catch (...) {` and `}, [&] {` close one block and open the next. Only whole lines can be folded,
                // so such a line belongs to the block it opens.
                val isShared = (endLineByStart[construct.endLine] ?: 0) > construct.endLine
                Span(construct, if (isShared) construct.endLine - 1 else construct.endLine)
            }
            .filter { it.endLine > it.construct.startLine }
            .distinctBy { it.construct.startLine to it.endLine }
    }

    private fun block(
        span: Span,
        lines: List<String>,
        docs: CppDocComments,
        ownsCommentAbove: Boolean,
        headerDocs: CppHeaderDocs?,
    ): SemanticBlock? {
        val construct = span.construct
        val above = if (ownsCommentAbove) docs.above(construct.startLine) else null
        val doc = above?.takeUnless { isFallThrough(construct, it) }
        val prose = construct.explicitName?.let(::listOf) ?: doc?.prose.orEmpty()

        val block = SemanticBlockFactory.create(
            lines = lines,
            elementStartLine = construct.startLine,
            endLine = span.endLine,
            kind = construct.kind,
            fallbackSummary = construct.label,
            template = if (construct.isDeclaration) CommentTemplate.DOC_COMMENT else CommentTemplate.LINE_COMMENT,
            header = construct.header,
            symbolName = construct.symbolName,
            annotations = construct.attributes.map(::badge),
            details = construct.details + doc?.details.orEmpty(),
            comments = { _, _, _ ->
                ExtractedComments(prose, if (construct.explicitName == null) above?.lines?.first else null)
            },
        ) ?: return null

        val firstBodyLine = construct.bodyLine?.plus(1)?.takeIf { !ownsCommentAbove && it <= span.endLine }
        if (firstBodyLine != null) {
            return block.copy(
                insertionLine = firstBodyLine,
                insertionIndent = SemanticBlockFactory.bodyIndent(lines, construct.startLine, firstBodyLine, span.endLine),
            )
        }
        if (block.hasExplicitDescription) return block
        // Below `/// @param size ...`, a description would be read as part of the last command.
        val undescribed = if (above == null || doc !== above) block else describedAbove(block, above, lines)
        return withHeaderDoc(undescribed, construct, headerDocs)
    }

    private fun describedAbove(block: SemanticBlock, doc: CppDoc, lines: List<String>): SemanticBlock =
        block.copy(
            insertionLine = doc.lines.first,
            insertionIndent = lines[doc.lines.first].takeWhile { it.isWhitespace() },
        )

    private fun isFallThrough(construct: CppConstruct, doc: CppDoc): Boolean =
        construct.isCaseGroup && doc.prose.lastOrNull()?.let(fallThroughRegex::containsMatchIn) == true

    private fun badge(attribute: String) =
        ExtractedAnnotation(compact = "[[${attribute.substringBefore('(').trim()}]]", full = "[[$attribute]]")

    private fun withHeaderDoc(
        block: SemanticBlock,
        construct: CppConstruct,
        headerDocs: CppHeaderDocs?,
    ): SemanticBlock {
        val found = construct.function?.let { headerDocs?.find(it) } ?: return block
        return block.copy(
            summary = found.doc.prose.first(),
            description = found.doc.prose.drop(1).joinToString("\n"),
            externalDescriptionSource = found.fileName,
            details = (block.details + found.doc.details).distinct(),
        )
    }
}
