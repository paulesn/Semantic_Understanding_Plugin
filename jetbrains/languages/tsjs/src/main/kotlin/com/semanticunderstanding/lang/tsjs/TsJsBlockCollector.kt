package com.semanticunderstanding.lang.tsjs

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.BodyComment
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.ToolDirectives

/**
 * What a construct contributes to its block, before position and comments are attached.
 *
 * @property label Summary shown while the block has no description of its own.
 * @property header Declaration text of a two-line card, or `null` for expressions and statements.
 * @property bodyStart Offset of the bracket opening the body. A block that cannot be described from above is
 *   described on the line after it.
 */
internal class BlockSpec(
    val kind: SemanticBlockKind,
    val label: String,
    val header: String? = null,
    val symbolName: String? = null,
    val annotations: List<ExtractedAnnotation> = emptyList(),
    val details: List<String> = emptyList(),
    val bodyStart: Int? = null,
)

/**
 * Accumulates the blocks of one file, deciding which lines each covers and which comment describes it.
 *
 * Constructs must be added in pre-order (enclosing ones first): the outermost construct wins when several cover the
 * same lines, and owns the comment above when several start on the same line.
 */
internal class TsJsBlockCollector(private val file: PsiFile, private val document: Document) {

    private val lines = SemanticBlockFactory.readLines(document)
    private val blocks = mutableListOf<SemanticBlock>()
    private val coveredSpans = HashSet<Pair<Int, Int>>()
    private val ownedStartLines = HashSet<Int>()

    /** End of the last JSX element visited; whatever starts behind it is not nested in JSX. */
    private var jsxEndOffset = 0

    /** The collected blocks ordered by start line, enclosing blocks first. */
    fun result(): List<SemanticBlock> {
        val endLineByStart = HashMap<Int, Int>()
        for (block in blocks) endLineByStart.merge(block.annotationTargetLine, block.endLine, ::maxOf)

        val result = blocks
            // `} catch (e) {` ends one block and starts the next. Cards replace whole lines, so only one of them
            // can have it: the block it opens.
            .map { block ->
                val isShared = (endLineByStart[block.endLine] ?: 0) > block.endLine
                if (isShared) block.copy(endLine = block.endLine - 1) else block
            }
            .filter { it.endLine > it.annotationTargetLine }
            .distinctBy { it.annotationTargetLine to it.endLine }
            .sortedWith(compareBy({ it.startLine }, { -it.endLine }))
        return SemanticBlockFactory.describeFromInside(result, lines) { firstLine, _ -> commentsInside(firstLine) }
    }

    /** Whether [element] covers at least [minLines] lines. */
    fun spansLines(element: PsiElement, minLines: Int): Boolean =
        lineOf(element.endOffset - 1) - lineOf(element.startOffset) + 1 >= minLines

    /** Notes that the traversal reached [element], so blocks inside of it may start between JSX tags. */
    fun enterJsx(element: PsiElement) {
        jsxEndOffset = maxOf(jsxEndOffset, element.endOffset)
    }

    /**
     * Adds a block for the lines from the first token of [first] to the end of [last], unless an enclosing
     * construct already covers exactly these lines.
     *
     * It is described by the comment above it. When that place belongs to other code (`} catch (e) {`, or a callback
     * inside an already described call), the first comment in its body is used instead, see
     * [SemanticBlockFactory.describeFromInside].
     */
    fun add(first: PsiElement, spec: BlockSpec, last: PsiElement = first) {
        val firstCode = first.firstCode() ?: return
        val keyword = first.firstCode(skip = ::isDecorator) ?: firstCode
        val startLine = lineOf(firstCode.startOffset)
        val keywordLine = lineOf(keyword.startOffset)
        val endLine = lineOf(last.endOffset - 1)
        // A decorated one-liner is not worth folding: the code itself must span several lines.
        if (endLine <= keywordLine || !coveredSpans.add(keywordLine to endLine)) return
        coveredSpans.add(startLine to endLine)

        val ownsLineAbove = ownLineAbove(startLine)
        val firstBodyLine = spec.bodyStart?.let { lineOf(it) + 1 }?.takeIf { !ownsLineAbove && it <= endLine }
        val isJsxChild = startsInJsxChildren(startLine)
        val jsDoc = spec.header?.let { JsDocReader.find(lines, startLine, keywordLine) }?.let(lines::slice)
        val comments = when {
            !ownsLineAbove -> NO_COMMENTS
            isJsxChild -> jsxCommentsAbove(startLine)
            else -> commentsAbove(startLine, keywordLine)
        }
        val block = SemanticBlockFactory.create(
            lines = lines,
            elementStartLine = startLine,
            endLine = endLine,
            kind = spec.kind,
            fallbackSummary = spec.label,
            template = when {
                firstBodyLine != null -> CommentTemplate.LINE_COMMENT
                isJsxChild -> CommentTemplate.JSX_COMMENT
                spec.header == null -> CommentTemplate.LINE_COMMENT
                // A second JSDoc would detach an existing one that only holds tags such as `@param`.
                jsDoc != null && !JsDocReader.hasProse(jsDoc) -> CommentTemplate.LINE_COMMENT
                else -> CommentTemplate.BLOCK_DOC_LINE
            },
            header = spec.header,
            symbolName = spec.symbolName,
            annotations = spec.annotations,
            details = jsDoc?.let(JsDocReader::facts).orEmpty() + spec.details,
            comments = { _, _, _ -> comments },
        ) ?: return
        blocks.add(
            if (firstBodyLine == null) {
                block
            } else {
                block.copy(
                    insertionLine = firstBodyLine,
                    insertionIndent = SemanticBlockFactory.bodyIndent(lines, startLine, firstBodyLine, endLine),
                )
            },
        )
    }

    /**
     * Reserves the comment above [startLine] for the block starting there. Fails when an enclosing block starts on the
     * same line, or when the line first closes other code, whose last line that comment would be.
     */
    private fun ownLineAbove(startLine: Int): Boolean =
        ownedStartLines.add(startLine) && lines[startLine].trimStart().firstOrNull() !in CLOSING_BRACKETS

    private fun commentsAbove(startLine: Int, keywordLine: Int): ExtractedComments {
        val comments = BlockDocCommentHelper.extractLeadingCommentsFromLines(lines, startLine, keywordLine)
        // The conventional "falls through" remark above a `case` belongs to the previous one.
        val isFallThroughRemark = comments.lines.lastOrNull()?.let(fallThroughRegex::containsMatchIn) == true
        return if (isFallThroughRemark) NO_COMMENTS else comments
    }

    /** Contiguous single-line `{/* ... */}` comments above [startLine], read like `//` comments. */
    private fun jsxCommentsAbove(startLine: Int): ExtractedComments {
        val bodies = ArrayDeque<String>()
        for (line in startLine - 1 downTo 0) {
            val (body) = jsxCommentRegex.matchEntire(lines[line])?.destructured ?: break
            bodies.addFirst("// $body")
        }
        return proseOf(bodies, startLine - bodies.size)
    }

    /** Contiguous `//` lines starting on [firstLine]. */
    private fun commentsInside(firstLine: Int): BodyComment? {
        val lineAfter = lineAfterComments(firstLine)
        val comments = proseOf(lines.subList(firstLine, lineAfter), firstLine)
        return comments.firstCommentLine?.let { BodyComment(comments.lines, it until lineAfter) }
    }

    /** Reads consecutive `//` [comments], the first of which is on [firstLine]. */
    private fun proseOf(comments: List<String>, firstLine: Int): ExtractedComments {
        val prose = BlockDocCommentHelper.extractLeadingCommentsFromLines(comments + "", comments.size, comments.size)
        return prose.firstCommentLine?.let { prose.copy(firstCommentLine = firstLine + it) } ?: NO_COMMENTS
    }

    /** The first line from [firstLine] on without a `//` comment, or with one opening a `@step` or region. */
    private fun lineAfterComments(firstLine: Int): Int {
        var line = firstLine
        while (line < lines.size && isPlainComment(lines[line].trim())) line++
        return line
    }

    private fun isPlainComment(trimmedLine: String): Boolean {
        val body = trimmedLine.removePrefix("//").trim()
        val isMarker = SemanticBlockParser.isMarker(body) || body.startsWith("@") && !ToolDirectives.matches(body)
        return trimmedLine.startsWith("//") && !isMarker
    }

    private fun startsInJsxChildren(line: Int): Boolean {
        val firstCharOffset = document.getLineStartOffset(line) + lines[line].indexOfFirst { !it.isWhitespace() }
        return firstCharOffset < jsxEndOffset && JsxContext.isInChildren(file, firstCharOffset)
    }

    private fun lineOf(offset: Int): Int = document.getLineNumber(offset)

    private companion object {
        val NO_COMMENTS = ExtractedComments(emptyList(), null)
        val CLOSING_BRACKETS = setOf('}', ')', ']')
        val jsxCommentRegex = Regex("""\s*\{/\*+\s*(.*?)\s*\*/}\s*""")
        val fallThroughRegex = Regex("""\bfall(s|ing)?[\s-]?thr(ough|u)\b""", RegexOption.IGNORE_CASE)
    }
}
