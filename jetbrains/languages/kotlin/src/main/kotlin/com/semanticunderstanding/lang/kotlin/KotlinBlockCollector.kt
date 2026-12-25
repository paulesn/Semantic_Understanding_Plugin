package com.semanticunderstanding.lang.kotlin

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiWhiteSpace
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtAnnotation
import org.jetbrains.kotlin.psi.KtAnnotationEntry
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtModifierList

/**
 * Accumulates the blocks of one Kotlin file, deciding which lines each covers and which comment describes it.
 *
 * Elements must be added in pre-order (enclosing constructs first): the outermost construct wins when several
 * cover the same lines, and owns the comment above when several start on the same line.
 */
internal class KotlinBlockCollector(val document: Document) {

    private val lines = SemanticBlockFactory.readLines(document)
    private val blocks = mutableListOf<SemanticBlock>()
    private val coveredSpans = mutableSetOf<Pair<Int, Int>>()
    private val ownedStartLines = mutableSetOf<Int>()

    /** The collected blocks ordered by start line, enclosing blocks first. */
    fun result(): List<SemanticBlock> {
        val endLineByStart = mutableMapOf<Int, Int>()
        for (block in blocks) endLineByStart.merge(block.annotationTargetLine, block.endLine, ::maxOf)

        val result = blocks
            // `} catch (...) {` ends one block and starts the next. Cards replace whole lines, so only one of them
            // can have it: the block it opens.
            .map { block ->
                val isShared = (endLineByStart[block.endLine] ?: 0) > block.endLine
                if (isShared) block.copy(endLine = block.endLine - 1) else block
            }
            .filter { it.endLine > it.annotationTargetLine }
            .distinctBy { it.annotationTargetLine to it.endLine }
            .sortedWith(compareBy({ it.startLine }, { -it.endLine }))
        return SemanticBlockFactory.describeFromInside(result, lines)
    }

    /**
     * Adds a single-line card for a statement or expression.
     *
     * It is described by the comment above it. When that place belongs to other code (`} catch (...) {`, or a lambda
     * inside an already described call), the first comment behind [bodyOpening] is used instead, see
     * [SemanticBlockFactory.describeFromInside].
     *
     * @param bodyOpening Element after which the body begins, e.g. the opening brace.
     */
    fun addExpression(
        element: PsiElement,
        kind: SemanticBlockKind,
        fallbackSummary: String,
        bodyOpening: PsiElement? = null,
        details: List<String> = emptyList(),
        badges: List<ExtractedAnnotation> = emptyList(),
    ) {
        val (startLine, endLine) = SemanticBlockFactory.lineSpan(document, element.textRange)
        if (!cover(startLine, endLine)) return

        val ownsLineAbove = ownLineAbove(startLine)
        val firstBodyLine = if (ownsLineAbove) {
            null
        } else {
            bodyOpening?.let { lineOf(it) + 1 }?.takeIf { it <= endLine }
        }
        val comments = if (ownsLineAbove) commentsAbove(startLine) else NO_COMMENTS
        val block = SemanticBlockFactory.create(
            lines = lines,
            elementStartLine = startLine,
            endLine = endLine,
            kind = kind,
            fallbackSummary = fallbackSummary,
            template = CommentTemplate.LINE_COMMENT,
            annotations = badges,
            details = details,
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

    /** Adds the card of a call or call chain described by [KotlinCallCards]. */
    fun addCard(element: PsiElement, card: KotlinCallCards.Card, bodyOpening: PsiElement? = null) =
        addExpression(element, card.kind, card.label, bodyOpening, card.details, card.badges)

    /**
     * Adds a two-line card for [element], described by its KDoc or the `//` comment above it.
     *
     * @param absorbed Child expression that never gets a card of its own because this block represents it.
     * @param endOffset End of the code to cover if it is not the end of [element].
     */
    fun addDeclaration(
        element: KtDeclaration,
        kind: SemanticBlockKind,
        fallbackSummary: String,
        header: String,
        symbolName: String?,
        template: CommentTemplate = CommentTemplate.BLOCK_DOC_LINE,
        extraBadges: List<ExtractedAnnotation> = emptyList(),
        extraDetails: List<String> = emptyList(),
        absorbed: PsiElement? = null,
        endOffset: Int = element.textRange.endOffset,
    ) {
        // Kotlin PSI attaches preceding `//` comments and KDoc to the declaration; its code starts behind them.
        val firstCode = codeChildren(element).firstOrNull() ?: return
        val startLine = lineOf(firstCode)
        val keywordLine = lineOf(keywordOf(firstCode))
        val endLine = document.getLineNumber((endOffset - 1).coerceAtLeast(0))
        // An annotated one-liner is not worth folding: the code itself must span several lines.
        if (!cover(keywordLine, endLine)) return
        coveredSpans.add(startLine to endLine)
        absorbed?.let { coveredSpans.add(lineOf(it) to endLine) }

        val ownsLineAbove = ownLineAbove(startLine)
        val docComment = element.docComment
        val prose = docComment?.let(::kdocProse) ?: NO_COMMENTS
        val hasProse = prose.firstCommentLine != null
        val comments = when {
            hasProse -> prose
            ownsLineAbove -> commentsAbove(startLine)
            else -> NO_COMMENTS
        }
        val block = SemanticBlockFactory.create(
            lines = lines,
            elementStartLine = startLine,
            endLine = endLine,
            kind = kind,
            fallbackSummary = fallbackSummary,
            // A second KDoc would detach an existing one that only holds tags such as `@param`.
            template = if (docComment == null || hasProse) template else CommentTemplate.LINE_COMMENT,
            header = header,
            symbolName = symbolName,
            annotations = (annotationsOf(element) + extraBadges).distinctBy { it.full },
            details = docComment?.let { KotlinKDocTags.parse(it.text) }.orEmpty() + extraDetails,
            comments = { _, _, _ -> comments },
        )
        block?.let(blocks::add)
    }

    /** Claims the span, returning `false` if it is a single line or an enclosing block already has it. */
    private fun cover(startLine: Int, endLine: Int): Boolean =
        endLine > startLine && coveredSpans.add(startLine to endLine)

    /**
     * Reserves the comment above [startLine] for the block starting there. Fails when an enclosing block starts on the
     * same line, or when the line first closes other code, whose last line that comment would be.
     */
    private fun ownLineAbove(startLine: Int): Boolean =
        ownedStartLines.add(startLine) && lines[startLine].trimStart().firstOrNull() !in CLOSING_BRACKETS

    private fun commentsAbove(startLine: Int): ExtractedComments =
        BlockDocCommentHelper.extractLeadingCommentsFromLines(lines, startLine, startLine, CommentSyntax.JVM_STYLE)

    private fun kdocProse(kdoc: KDoc): ExtractedComments {
        val source = kdoc.text.lines()
        val prose = BlockDocCommentHelper
            .extractLeadingCommentsFromLines(source, 0, source.lastIndex, CommentSyntax.JVM_STYLE).lines
        return if (prose.isEmpty()) NO_COMMENTS else ExtractedComments(prose, lineOf(kdoc))
    }

    private fun lineOf(element: PsiElement): Int = document.getLineNumber(element.textRange.startOffset)

    /** First token of the declaration that is not an annotation, e.g. `suspend` or `class`. */
    private fun keywordOf(firstCode: PsiElement): PsiElement {
        if (firstCode !is KtModifierList) return firstCode
        return codeChildren(firstCode).firstOrNull { it !is KtAnnotationEntry && it !is KtAnnotation }
            ?: generateSequence(firstCode.nextSibling) { it.nextSibling }.firstOrNull(::isCode)
            ?: firstCode
    }

    private fun codeChildren(element: PsiElement): Sequence<PsiElement> =
        generateSequence(element.firstChild) { it.nextSibling }.filter(::isCode)

    private fun isCode(element: PsiElement): Boolean = element !is PsiWhiteSpace && element !is PsiComment

    private companion object {
        val NO_COMMENTS = ExtractedComments(emptyList(), null)
        val CLOSING_BRACKETS = setOf('}', ')', ']')
    }
}

/** The annotations of [declaration] as badges, whether written `@A @B` or `@[A B]`. */
internal fun annotationsOf(declaration: KtDeclaration): List<ExtractedAnnotation> =
    declaration.annotationEntries.mapNotNull { entry ->
        val name = entry.shortName?.asString() ?: return@mapNotNull null
        // Entries inside `@[A B]` lack their own `@`.
        val full = "@" + SemanticBlockFactory.compactLabel(entry.text, Int.MAX_VALUE).removePrefix("@")
        ExtractedAnnotation(compact = "@$name", full = full)
    }
