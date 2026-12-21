package com.semanticunderstanding.lang.kotlin

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtDoWhileExpression
import org.jetbrains.kotlin.psi.KtForExpression
import org.jetbrains.kotlin.psi.KtIfExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtSecondaryConstructor
import org.jetbrains.kotlin.psi.KtTryExpression
import org.jetbrains.kotlin.psi.KtWhenEntry
import org.jetbrains.kotlin.psi.KtWhenExpression
import org.jetbrains.kotlin.psi.KtWhileExpression

/**
 * Extracts foldable semantic blocks from Kotlin PSI nodes (`fun`, constructors, `class`,
 * `interface`, `object` / `companion object`, `when` and its multi-line branches, `if`, `try`,
 * `for`/`while`/`do-while`, and multi-line lambdas).
 */
object KotlinPsiBlockExtractor {

    /**
     * Extracts multi-line Kotlin PSI blocks from [psiFile] using line offsets from [document].
     */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        val lineCount = document.lineCount
        if (lineCount == 0) return emptyList()

        val lines = List(lineCount) { line -> getLineText(document, line) }
        val blocks = mutableListOf<SemanticBlock>()

        PsiTreeUtil.processElements(psiFile) { element ->
            val block = toSemanticBlock(element, document, lines)
            if (block != null && block.startLine in 0 until lineCount && block.endLine in (block.startLine + 1) until lineCount) {
                blocks.add(block)
            }
            true
        }

        return blocks.sortedBy { it.startLine }
    }

    private fun toSemanticBlock(
        element: PsiElement,
        document: Document,
        lines: List<String>,
    ): SemanticBlock? {
        return when (element) {
            is KtNamedFunction -> {
                if (!element.hasBody()) return null
                val name = element.name ?: "<anonymous>"
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.FUNCTION,
                    fallbackSummary = "fun $name(...)",
                    template = CommentTemplate.BLOCK_DOC_LINE,
                    includeHeader = true,
                    symbolName = element.name,
                )
            }
            is KtSecondaryConstructor -> {
                if (element.bodyBlockExpression == null) return null
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.FUNCTION,
                    fallbackSummary = "constructor(...)",
                    template = CommentTemplate.BLOCK_DOC_LINE,
                    includeHeader = true,
                    symbolName = "constructor",
                )
            }
            is KtClass -> {
                val name = element.name ?: "<class>"
                val keyword = when {
                    element.isInterface() -> "interface"
                    element.isEnum() -> "enum class"
                    element.isData() -> "data class"
                    element.isSealed() -> "sealed class"
                    else -> "class"
                }
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.TYPE,
                    fallbackSummary = "$keyword $name",
                    template = CommentTemplate.BLOCK_DOC_LINE,
                    includeHeader = true,
                    symbolName = element.name,
                )
            }
            is KtObjectDeclaration -> {
                if (element.isObjectLiteral()) return null
                val isCompanion = element.isCompanion()
                val name = element.name
                val fallback = when {
                    isCompanion && name != null -> "companion object $name"
                    isCompanion -> "companion object"
                    name != null -> "object $name"
                    else -> "object"
                }
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = if (isCompanion) SemanticBlockKind.IMPL else SemanticBlockKind.TYPE,
                    fallbackSummary = fallback,
                    template = CommentTemplate.BLOCK_DOC_LINE,
                    includeHeader = true,
                    symbolName = name ?: "companion",
                )
            }
            is KtWhenExpression -> {
                val subject = element.subjectExpression?.text?.trim()?.take(40)
                val fallback = if (subject != null) "when ($subject)" else "when"
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = fallback,
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is KtWhenEntry -> {
                val label = if (element.isElse) {
                    "else -> ..."
                } else {
                    val conds = element.conditions
                        .joinToString(", ") { it.text.trim().replace(Regex("\\s+"), " ") }
                        .take(40)
                    "$conds -> ..."
                }
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = label,
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is KtIfExpression -> {
                // Skip `else if` branch when handled by outer `if`
                val parentIf = element.parent?.parent as? KtIfExpression
                if (parentIf != null && parentIf.`else` == element) return null
                val cond = element.condition?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = "if ($cond)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is KtTryExpression -> buildBlock(
                element = element,
                document = document,
                lines = lines,
                kind = SemanticBlockKind.ERROR,
                fallbackSummary = "try / catch",
                template = CommentTemplate.LINE_COMMENT,
            )
            is KtForExpression -> {
                val param = element.loopParameter?.text?.trim()?.take(24) ?: "_"
                val range = element.loopRange?.text?.trim()?.take(32) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "for ($param in $range)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is KtWhileExpression -> {
                val cond = element.condition?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "while ($cond)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is KtDoWhileExpression -> {
                val cond = element.condition?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "do ... while ($cond)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is KtLambdaExpression -> {
                val params = element.valueParameters.joinToString(", ") { it.text.trim() }.take(32)
                val fallback = if (params.isNotEmpty()) "{ $params -> ... }" else "{ ... }"
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CLOSURE,
                    fallbackSummary = fallback,
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            else -> null
        }
    }

    private fun buildBlock(
        element: PsiElement,
        document: Document,
        lines: List<String>,
        kind: SemanticBlockKind,
        fallbackSummary: String,
        template: CommentTemplate,
        includeHeader: Boolean = false,
        symbolName: String? = null,
    ): SemanticBlock? {
        val range = element.textRange ?: return null
        val elementStartLine = document.getLineNumber(range.startOffset)
        val endLine = document.getLineNumber((range.endOffset - 1).coerceAtLeast(range.startOffset))
        if (endLine <= elementStartLine) return null

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(lines, elementStartLine, endLine)
        val (summary, description) = SemanticBlockMerger.splitSummaryAndDescription(extracted.lines)
        val hasExplicit = summary.isNotEmpty()
        val firstCommentLine = extracted.firstCommentLine
        val foldStartLine = if (hasExplicit && firstCommentLine != null) {
            minOf(elementStartLine, firstCommentLine)
        } else {
            elementStartLine
        }
        val header = if (includeHeader) {
            BlockDocCommentHelper.extractDeclarationHeaderFromLines(lines, elementStartLine, endLine)
                ?: fallbackSummary
        } else {
            null
        }
        val extractedAnnotations = if (includeHeader) {
            com.semanticunderstanding.core.lang.AnnotationBadgeHelper
                .extractAtAnnotationsDetailed(lines, elementStartLine, endLine)
        } else {
            emptyList()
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
            badges = extractedAnnotations.map { it.compact },
            rawAnnotations = extractedAnnotations.map { it.full },
            header = header,
            symbolName = symbolName,
        )
    }

    private fun getLineText(document: Document, line: Int): String {
        val start = document.getLineStartOffset(line)
        val end = document.getLineEndOffset(line)
        return document.charsSequence.subSequence(start, end).toString()
    }
}
