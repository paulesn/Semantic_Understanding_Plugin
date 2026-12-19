package com.semanticunderstanding.rustrover.blocks

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import org.rust.lang.core.psi.RsBlockExpr
import org.rust.lang.core.psi.RsForExpr
import org.rust.lang.core.psi.RsFunction
import org.rust.lang.core.psi.RsIfExpr
import org.rust.lang.core.psi.RsImplItem
import org.rust.lang.core.psi.RsLambdaExpr
import org.rust.lang.core.psi.RsLoopExpr
import org.rust.lang.core.psi.RsMatchExpr
import org.rust.lang.core.psi.RsWhileExpr
import org.rust.lang.core.psi.ext.block

/**
 * Extracts foldable semantic blocks from Rust PSI nodes (`fn`, `impl`, `match`, `if`,
 * `loop`/`for`/`while`, and multi-line closures).
 */
object RustPsiBlockExtractor {

    /**
     * Extracts multi-line Rust PSI blocks from [psiFile] using line offsets from [document].
     */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        val blocks = mutableListOf<SemanticBlock>()
        val lineCount = document.lineCount
        if (lineCount == 0) return emptyList()

        PsiTreeUtil.processElements(psiFile) { element ->
            val block = toSemanticBlock(element, document)
            if (block != null && block.startLine in 0 until lineCount && block.endLine in (block.startLine + 1) until lineCount) {
                blocks.add(block)
            }
            true
        }

        return blocks.sortedBy { it.startLine }
    }

    /**
     * Merges virtual comment-delimited blocks with Rust PSI blocks, preferring virtual blocks
     * when both cover the exact same `(startLine, endLine)` range.
     */
    fun mergeBlocks(
        virtualBlocks: List<SemanticBlock>,
        psiBlocks: List<SemanticBlock>,
    ): List<SemanticBlock> {
        val occupiedRanges = virtualBlocks.mapTo(mutableSetOf()) { it.startLine to it.endLine }
        val filteredPsi = psiBlocks.filter { (it.startLine to it.endLine) !in occupiedRanges }
        return (virtualBlocks + filteredPsi).sortedWith(compareBy({ it.startLine }, { -it.endLine }))
    }

    /**
     * Splits raw comment lines into a one-line `summary` and an optional multi-line `description`.
     */
    fun splitSummaryAndDescription(commentLines: List<String>): Pair<String, String> {
        val cleaned = commentLines.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return "" to ""
        val summary = cleaned.first()
        val description = cleaned.drop(1).joinToString("\n")
        return summary to description
    }

    private fun toSemanticBlock(element: PsiElement, document: Document): SemanticBlock? {
        return when (element) {
            is RsFunction -> {
                if (element.block == null) return null
                val name = element.name ?: "<anonymous>"
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.FUNCTION,
                    fallbackSummary = "fn $name(...)",
                    template = CommentTemplate.DOC_COMMENT,
                )
            }
            is RsImplItem -> {
                if (element.members == null) return null
                val target = element.typeReference?.text?.trim() ?: "<type>"
                val traitName = element.traitRef?.text?.trim()
                val fallback = if (traitName != null) "impl $traitName for $target" else "impl $target"
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.IMPL,
                    fallbackSummary = fallback,
                    template = CommentTemplate.DOC_COMMENT,
                )
            }
            is RsMatchExpr -> {
                val scrutinee = element.scrutinee?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = "match $scrutinee",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is RsIfExpr -> {
                // Skip nested `else if` branch as its own separate fold if parent handles the whole chain
                if (element.parent?.node?.elementType?.toString()?.contains("ELSE") == true) return null
                val cond = element.condition?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = "if $cond",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is RsLoopExpr -> buildBlock(
                element = element,
                document = document,
                kind = SemanticBlockKind.LOOP,
                fallbackSummary = "loop",
                template = CommentTemplate.LINE_COMMENT,
            )
            is RsForExpr -> {
                val pat = element.pat?.text?.trim()?.take(24) ?: "_"
                val iter = element.expr?.text?.trim()?.take(32) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "for $pat in $iter",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is RsWhileExpr -> {
                val cond = element.condition?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "while $cond",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is RsLambdaExpr -> {
                if (element.expr !is RsBlockExpr) return null
                val params = element.valueParameterList.text.trim().take(36)
                buildBlock(
                    element = element,
                    document = document,
                    kind = SemanticBlockKind.CLOSURE,
                    fallbackSummary = "$params { ... }",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            else -> null
        }
    }

    /**
     * Extracted comment text lines together with the 0-based line index of the first comment line.
     */
    data class ExtractedComments(
        val lines: List<String>,
        val firstCommentLine: Int?,
    )

    private fun buildBlock(
        element: PsiElement,
        document: Document,
        kind: SemanticBlockKind,
        fallbackSummary: String,
        template: CommentTemplate,
    ): SemanticBlock? {
        val range = element.textRange ?: return null
        val elementStartLine = document.getLineNumber(range.startOffset)
        val endLine = document.getLineNumber((range.endOffset - 1).coerceAtLeast(range.startOffset))
        if (endLine <= elementStartLine) return null

        val extracted = extractLeadingComments(document, elementStartLine, endLine)
        val (summary, description) = splitSummaryAndDescription(extracted.lines)
        val hasExplicit = summary.isNotEmpty()
        val foldStartLine = if (hasExplicit && extracted.firstCommentLine != null) {
            minOf(elementStartLine, extracted.firstCommentLine)
        } else {
            elementStartLine
        }

        return SemanticBlock(
            startLine = foldStartLine,
            endLine = endLine,
            summary = if (hasExplicit) summary else fallbackSummary,
            description = description,
            kind = kind,
            depth = 0,
            hasExplicitDescription = hasExplicit,
            annotationTargetLine = elementStartLine,
            commentTemplate = template,
        )
    }

    /**
     * Extracts leading `///` doc comments (which in Rust PSI live inside [elementStartLine]..[endLine])
     * as well as contiguous `///` or `//` comments immediately preceding [elementStartLine].
     */
    fun extractLeadingComments(
        document: Document,
        elementStartLine: Int,
        endLine: Int,
    ): ExtractedComments {
        val lines = List(document.lineCount) { line -> getLineText(document, line) }
        return extractLeadingCommentsFromLines(lines, elementStartLine, endLine)
    }

    /**
     * Pure line-based comment extractor for unit testing and document scanning.
     *
     * Checks:
     * 1. Leading `///` doc comments starting at [elementStartLine] (Rust PSI includes outer
     *    doc comments and `#[...]` attributes inside `RsFunction` / `RsImplItem` text ranges).
     * 2. Contiguous `///` doc comments (skipping `#[...]` attributes) immediately above [elementStartLine].
     * 3. Contiguous `//` line comments immediately above [elementStartLine] (excluding `// @` markers).
     */
    fun extractLeadingCommentsFromLines(
        lines: List<String>,
        elementStartLine: Int,
        endLine: Int,
    ): ExtractedComments {
        if (elementStartLine !in lines.indices) return ExtractedComments(emptyList(), null)

        // 1. Leading /// doc comments inside the element's own range (e.g., RsFunction/RsImplItem)
        val insideDocLines = mutableListOf<String>()
        var firstInsideLine: Int? = null
        var forwardLine = elementStartLine
        val maxForward = endLine.coerceAtMost(lines.lastIndex)
        while (forwardLine <= maxForward) {
            val text = lines[forwardLine].trim()
            when {
                text.startsWith("///") -> {
                    if (firstInsideLine == null) firstInsideLine = forwardLine
                    insideDocLines.add(text.removePrefix("///").trim())
                    forwardLine++
                }
                text.startsWith("#[") -> {
                    forwardLine++
                }
                text.isEmpty() && insideDocLines.isNotEmpty() -> {
                    forwardLine++
                }
                else -> break
            }
        }
        if (insideDocLines.isNotEmpty()) {
            return ExtractedComments(insideDocLines, firstInsideLine)
        }

        // 2. Immediately preceding /// doc comments above elementStartLine
        val aboveDocLines = mutableListOf<String>()
        var firstAboveDocLine: Int? = null
        var backLine = elementStartLine - 1
        while (backLine >= 0) {
            val text = lines[backLine].trim()
            if (text.startsWith("///")) {
                firstAboveDocLine = backLine
                aboveDocLines.add(0, text.removePrefix("///").trim())
                backLine--
            } else if (text.startsWith("#[")) {
                backLine--
            } else {
                break
            }
        }
        if (aboveDocLines.isNotEmpty()) {
            return ExtractedComments(aboveDocLines, firstAboveDocLine)
        }

        // 3. Contiguous `//` line comments immediately above elementStartLine (excluding @step/@end)
        val lineComments = mutableListOf<String>()
        var firstLineComment: Int? = null
        backLine = elementStartLine - 1
        while (backLine >= 0) {
            val text = lines[backLine].trim()
            if (text.startsWith("//") && !text.startsWith("///") && !text.startsWith("// @")) {
                firstLineComment = backLine
                lineComments.add(0, text.removePrefix("//").trim())
                backLine--
            } else {
                break
            }
        }
        return ExtractedComments(lineComments, firstLineComment)
    }

    private fun getLineText(document: Document, line: Int): String {
        val start = document.getLineStartOffset(line)
        val end = document.getLineEndOffset(line)
        return document.charsSequence.subSequence(start, end).toString()
    }
}
