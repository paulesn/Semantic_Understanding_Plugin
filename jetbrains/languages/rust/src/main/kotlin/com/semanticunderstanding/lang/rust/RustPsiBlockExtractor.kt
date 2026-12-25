package com.semanticunderstanding.lang.rust

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockParser
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper
import com.semanticunderstanding.core.lang.AnnotationBadgeHelper.ExtractedAnnotation
import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.BodyComment
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.CommentScanner
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticBlockFactory.CommentExtractor
import com.semanticunderstanding.core.lang.ToolDirectives
import com.semanticunderstanding.core.split.InlineCommentExtractor
import org.rust.lang.core.psi.RsExprStmt
import org.rust.lang.core.psi.RsOuterAttr
import org.rust.lang.doc.psi.RsDocComment

/**
 * Extracts foldable semantic blocks from Rust PSI: items (`fn`, `struct`, `union`, `enum`, `trait`, `impl`,
 * `mod`, `type`, `extern` blocks, `macro_rules!`), control flow (`match` and its arms, `if`, `let ... else`,
 * `unsafe`), loops, closures, `async` blocks, and iterator pipelines.
 *
 * [RustBlockDescriber] decides what is a block; this object finds the comments, attributes, and lines
 * belonging to it.
 */
object RustPsiBlockExtractor {

    private val noComments = ExtractedComments(emptyList(), null)
    private val markerBodyRegex = Regex("""@.*|region(?:\s.*)?|endregion\b.*""")
    private val whitespaceRegex = Regex("\\s+")
    private val CLOSING_BRACKETS = setOf('}', ')', ']')

    /**
     * Extracts multi-line Rust PSI blocks from [psiFile] using line offsets from [document],
     * ordered by start line with enclosing blocks first.
     */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        val collector = BlockCollector(document)
        RustPsiWalker.processElements(psiFile) { element ->
            RustBlockDescriber.describe(element, document)?.let { collector.add(element, it) }
        }
        return collector.result()
    }

    /** Places described elements in the document. Must be fed in pre-order so that enclosing blocks come first. */
    private class BlockCollector(private val document: Document) {

        private val blocks = mutableListOf<SemanticBlock>()
        private val lines = SemanticBlockFactory.readLines(document)
        private val seenSpans = mutableSetOf<Pair<Int, Int>>()
        private val claimedLines = mutableSetOf<Int>()

        fun result(): List<SemanticBlock> {
            val result = blocks.sortedWith(compareBy({ it.startLine }, { -it.endLine }))
            return SemanticBlockFactory.describeFromInside(result, lines) { first, end -> findCommentsInside(lines, first, end) }
        }

        fun add(element: PsiElement, spec: RustBlockSpec) {
            val owner = attributeOwner(element)
            val codeStart = codeStartOffset(element)
            val codeLine = document.getLineNumber(codeStart)
            val endLine = document.getLineNumber(element.textRange.endOffset - 1)
            if (endLine - codeLine + 1 < spec.minCodeLines) return
            if (!seenSpans.add(codeLine to endLine)) return

            // A comment describes the outermost block starting below it, not every block opened on that line. In front
            // of `}, |x| {` it would be the last line of the preceding block.
            val ownsCommentAbove =
                claimedLines.add(codeLine) && lines[codeLine].trimStart().firstOrNull() !in CLOSING_BRACKETS
            val firstBodyLine = spec.bodyOpening
                ?.let { document.getLineNumber(it) + 1 }
                ?.takeIf { !ownsCommentAbove && it <= endLine }
            val block = SemanticBlockFactory.create(
                lines = lines,
                elementStartLine = document.getLineNumber(contentStartOffset(owner)),
                endLine = endLine,
                kind = spec.kind,
                fallbackSummary = spec.label,
                template = spec.template,
                header = spec.bodyStart?.let { headerOf(codeStart, it) ?: spec.label },
                symbolName = spec.symbolName,
                annotations = attributesOf(owner),
                syntax = CommentSyntax.RUST_STYLE,
                comments = if (ownsCommentAbove) {
                    CommentExtractor(::extractLeadingCommentsFromLines)
                } else {
                    CommentExtractor { _, _, _ -> noComments }
                },
            ) ?: return
            blocks.add(
                if (firstBodyLine == null) {
                    block
                } else {
                    block.copy(
                        insertionLine = firstBodyLine,
                        insertionIndent = SemanticBlockFactory.bodyIndent(lines, codeLine, firstBodyLine, endLine),
                    )
                },
            )
        }

        private fun headerOf(codeStart: Int, bodyStart: Int): String? {
            val signature = document.getText(TextRange(codeStart, bodyStart)).lines()
            return extractDeclarationHeaderFromLines(signature, 0, signature.lastIndex)
        }
    }

    /** Attributes on a statement (`#[allow(..)] unsafe { .. }`) belong to the statement, not to its expression. */
    private fun attributeOwner(element: PsiElement): PsiElement {
        val statement = element.parent as? RsExprStmt ?: return element
        return if (statement.outerAttrList.isEmpty()) element else statement
    }

    private fun attributesOf(owner: PsiElement): List<ExtractedAnnotation> =
        PsiTreeUtil.getChildrenOfTypeAsList(owner, RsOuterAttr::class.java).mapNotNull { attribute ->
            AnnotationBadgeHelper.rustAttribute(attribute.text.replace(whitespaceRegex, " "))
        }.distinct()

    /** Docs above the first code line of a declaration, and that line (`null` if there is only trivia). */
    private data class LeadingTrivia(val docs: ExtractedComments, val firstCodeLine: Int?)

    /**
     * Finds the comments describing a block spanning [elementStartLine]..[endLine]:
     *
     * 1. Outer docs (`///`, `/** ... */`) at the top of the block itself, above or between its `#[...]` attributes.
     * 2. Otherwise the contiguous `///` or `//` lines immediately above the block, skipping `#[...]` lines and
     *    [directives for the code below][ToolDirectives.isForCodeBelow]. They end at a
     *    `@step`/`@end`/`region`/`endregion` marker; lines directly below a `@step` marker already describe that step
     *    and are not used.
     *
     * Inner docs (`//!`) describe the enclosing module and rulers (`////`) nothing, so neither is a description.
     * Decorative lines and tool directives among the comments are skipped.
     */
    fun extractLeadingCommentsFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): ExtractedComments {
        if (elementStartLine !in lines.indices) return noComments
        val docs = scanLeadingTrivia(lines, elementStartLine, endLine.coerceAtMost(lines.lastIndex)).docs
        return if (docs.lines.isNotEmpty()) docs else findCommentsAbove(lines, elementStartLine)
    }

    /**
     * Extracts a single-line declaration header up to the opening `{`, skipping leading docs and `#[...]`
     * attributes and dropping `//` comments between parameters.
     */
    fun extractDeclarationHeaderFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): String? {
        if (elementStartLine !in lines.indices) return null
        val maxLine = endLine.coerceAtMost(lines.lastIndex)
        val firstCodeLine = scanLeadingTrivia(lines, elementStartLine, maxLine).firstCodeLine ?: return null

        val header = StringBuilder()
        for (line in firstCodeLine..maxLine) {
            val code = withoutLineComment(lines[line])
            header.append(code.substringBefore('{')).append(' ')
            if ('{' in code) break
        }
        return header.replace(whitespaceRegex, " ").trim().ifEmpty { null }
    }

    private fun scanLeadingTrivia(lines: List<String>, startLine: Int, maxLine: Int): LeadingTrivia {
        val docLines = mutableListOf<String>()
        var firstDocLine: Int? = null
        var line = startLine
        while (line <= maxLine) {
            val trimmed = lines[line].trim()
            when {
                isDocLine(trimmed) -> {
                    val body = trimmed.removePrefix("///").trim()
                    if (!BlockDocCommentHelper.isDecorative(body)) {
                        firstDocLine = firstDocLine ?: line
                        docLines.add(body)
                    }
                    line++
                }
                trimmed.startsWith("/*") -> {
                    val comment = CommentScanner.blockCommentAt(lines.subList(line, maxLine + 1), 0, CommentSyntax.RUST_STYLE)
                    if (isDocBlock(trimmed)) {
                        firstDocLine = firstDocLine ?: line
                        docLines.addAll(
                            BlockDocCommentHelper
                                .extractLeadingCommentsFromLines(comment, 0, comment.lastIndex, CommentSyntax.RUST_STYLE).lines,
                        )
                    }
                    line += comment.size
                }
                trimmed.startsWith("#[") -> line = lineAfterAttributes(lines, line, maxLine) ?: break
                trimmed.isEmpty() || trimmed.startsWith("//") -> line++
                else -> break
            }
        }
        val docs = if (docLines.isEmpty()) noComments else ExtractedComments(docLines, firstDocLine)
        return LeadingTrivia(docs, line.takeIf { it <= maxLine })
    }

    /**
     * Returns the line following the `#[...]` attributes that start on [startLine] and may wrap over several
     * lines, or `null` when code follows the last attribute on the same line.
     */
    private fun lineAfterAttributes(lines: List<String>, startLine: Int, maxLine: Int): Int? {
        var depth = 0
        var inString = false
        for (line in startLine..maxLine) {
            val text = lines[line]
            var column = 0
            while (column < text.length) {
                val char = text[column]
                when {
                    inString && char == '\\' -> column++
                    char == '"' -> inString = !inString
                    inString -> Unit
                    char == '[' -> depth++
                    char == ']' && --depth == 0 -> {
                        val rest = text.substring(column + 1).trim()
                        if (rest.isEmpty() || rest.startsWith("//")) return line + 1
                        if (!rest.startsWith("#[")) return null
                    }
                }
                column++
            }
        }
        return maxLine + 1
    }

    private fun findCommentsAbove(lines: List<String>, elementStartLine: Int): ExtractedComments {
        var line = elementStartLine - 1
        while (line >= 0 && (lines[line].trim().startsWith("#[") || ToolDirectives.isForCodeBelow(lines[line]))) line--
        if (line < 0) return noComments

        val isDoc = isDocLine(lines[line].trim())
        val belongs: (String) -> Boolean = if (isDoc) ::isDocLine else ::isPlainComment
        val comments = ArrayDeque<String>()
        var firstCommentLine: Int? = null
        while (line >= 0) {
            val trimmed = lines[line].trim()
            if (!belongs(trimmed)) break
            val body = trimmed.removePrefix(if (isDoc) "///" else "//").trim()
            if (!isDoc && isMarker(body)) {
                if (SemanticBlockParser.opensDescription(body)) return noComments
                break
            }
            if (if (isDoc) !BlockDocCommentHelper.isDecorative(body) else isProse(body)) {
                comments.addFirst(body)
                firstCommentLine = line
            }
            line--
        }
        return if (comments.isEmpty()) noComments else ExtractedComments(comments, firstCommentLine)
    }

    /**
     * Prose in the contiguous `//` lines starting exactly on [firstLine], up to a marker. There is one line in the result
     * for each one from the first to the last line of prose.
     */
    private fun findCommentsInside(lines: List<String>, firstLine: Int, endLine: Int): BodyComment? {
        val comments = lines.subList(firstLine, endLine)
            .map { it.trim() }
            .takeWhile(::isPlainComment)
            .map { it.removePrefix("//").trim() }
            .takeWhile { !isMarker(it) }
            .map { if (isProse(it)) it else "" }
        val prose = comments.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
        if (prose.isEmpty()) return null
        val start = firstLine + comments.indexOf(prose.first())
        return BodyComment(prose, start until start + prose.size)
    }

    /** `@step`, `@end`, and region markers, but not directives such as `@formatter:off`. */
    private fun isMarker(body: String): Boolean = markerBodyRegex.matches(body) && !ToolDirectives.matches(body)

    /** Whether the [body] of a `//` comment tells readers something, as opposed to rulers and tool directives. */
    private fun isProse(body: String): Boolean = body.any { it.isLetterOrDigit() } && !ToolDirectives.matches(body)

    private fun isDocLine(trimmed: String): Boolean = trimmed.startsWith("///") && !trimmed.startsWith("////")

    private fun isDocBlock(trimmed: String): Boolean =
        trimmed.startsWith("/**") && !trimmed.startsWith("/***") && !trimmed.startsWith("/**/")

    private fun isPlainComment(trimmed: String): Boolean =
        trimmed.startsWith("//") && !trimmed.startsWith("///") && !trimmed.startsWith("//!")

    private fun withoutLineComment(line: String): String =
        InlineCommentExtractor.extractFromLine(line, 0, 0, CommentSyntax.RUST_STYLE, includeStandaloneComments = true)
            ?.let { line.substring(0, it.foldStartOffset) }
            ?: line
}

/**
 * Offset of the first doc comment, attribute, or token of [element]. The Rust parser also attaches the plain
 * comments above an item to it, among them `@step` and `endregion` markers that are not part of the block.
 */
internal fun contentStartOffset(element: PsiElement): Int = startOfFirstChild(element) {
    it !is PsiWhiteSpace && (it !is PsiComment || isOuterDoc(it))
}

/** Whether [element] documents what follows, unlike `//!` and `/*! */`, which document the module they are in. */
internal fun isOuterDoc(element: PsiElement): Boolean =
    element is RsDocComment && !element.text.startsWith("//!") && !element.text.startsWith("/*!")

/** Offset of the first token of [element] after its docs and attributes. */
internal fun codeStartOffset(element: PsiElement): Int = startOfFirstChild(element) {
    it !is PsiWhiteSpace && it !is PsiComment && it !is RsOuterAttr
}

private inline fun startOfFirstChild(element: PsiElement, matches: (PsiElement) -> Boolean): Int {
    var child = element.firstChild
    while (child != null && !matches(child)) child = child.nextSibling
    return (child ?: element).textRange.startOffset
}
