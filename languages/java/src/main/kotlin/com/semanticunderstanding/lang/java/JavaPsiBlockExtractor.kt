package com.semanticunderstanding.lang.java

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiAnonymousClass
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiCodeBlock
import com.intellij.psi.PsiDoWhileStatement
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiForStatement
import com.intellij.psi.PsiForeachStatement
import com.intellij.psi.PsiIfStatement
import com.intellij.psi.PsiLambdaExpression
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiSwitchExpression
import com.intellij.psi.PsiSwitchLabeledRuleStatement
import com.intellij.psi.PsiSwitchStatement
import com.intellij.psi.PsiSynchronizedStatement
import com.intellij.psi.PsiTryStatement
import com.intellij.psi.PsiTypeParameter
import com.intellij.psi.PsiWhileStatement
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.blocks.SemanticBlockMerger
import com.semanticunderstanding.core.lang.BlockDocCommentHelper

/**
 * Extracts foldable semantic blocks from Java PSI nodes (classes, interfaces, enums, records,
 * methods, constructors, `if`, `switch` and its multi-line arrow rules, `try`/`catch`,
 * `for`/`while`/`do-while`, `synchronized`, and multi-line lambdas).
 */
object JavaPsiBlockExtractor {

    /**
     * Extracts multi-line Java PSI blocks from [psiFile] using line offsets from [document].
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
            is PsiMethod -> {
                if (element.body == null) return null
                val name = element.name
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.FUNCTION,
                    fallbackSummary = "$name(...)",
                    template = CommentTemplate.BLOCK_DOC_LINE,
                    includeHeader = true,
                    symbolName = name,
                )
            }
            is PsiClass -> {
                if (element is PsiAnonymousClass || element is PsiTypeParameter) return null
                val name = element.name ?: "<class>"
                val keyword = when {
                    element.isInterface -> "interface"
                    element.isEnum -> "enum"
                    element.isRecord -> "record"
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
            is PsiIfStatement -> {
                // Skip `else if` branch as a separate fold when handled by outer `if`
                val parentIf = element.parent as? PsiIfStatement
                if (parentIf != null && parentIf.elseBranch == element) return null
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
            is PsiSwitchStatement -> {
                val expr = element.expression?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = "switch ($expr)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is PsiSwitchExpression -> {
                val expr = element.expression?.text?.trim()?.take(40) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CONTROL_FLOW,
                    fallbackSummary = "switch ($expr)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is PsiSwitchLabeledRuleStatement -> {
                val label = if (element.isDefaultCase) {
                    "default -> ..."
                } else {
                    val values = element.caseLabelElementList?.text?.trim()?.replace(Regex("\\s+"), " ")?.take(36) ?: "..."
                    "case $values -> ..."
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
            is PsiTryStatement -> {
                val hasResources = element.resourceList != null
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = if (hasResources) SemanticBlockKind.RESOURCE else SemanticBlockKind.ERROR,
                    fallbackSummary = if (hasResources) "try-with-resources" else "try / catch",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is PsiForStatement -> {
                val cond = element.condition?.text?.trim()?.take(36) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "for ($cond)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is PsiForeachStatement -> {
                val param = element.iterationParameter.name
                val iter = element.iteratedValue?.text?.trim()?.take(32) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.LOOP,
                    fallbackSummary = "for ($param : $iter)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is PsiWhileStatement -> {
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
            is PsiDoWhileStatement -> {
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
            is PsiSynchronizedStatement -> {
                val lock = element.lockExpression?.text?.trim()?.take(32) ?: "..."
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.RESOURCE,
                    fallbackSummary = "synchronized ($lock)",
                    template = CommentTemplate.LINE_COMMENT,
                )
            }
            is PsiLambdaExpression -> {
                if (element.body !is PsiCodeBlock) return null
                val params = element.parameterList.text.trim().take(36)
                buildBlock(
                    element = element,
                    document = document,
                    lines = lines,
                    kind = SemanticBlockKind.CLOSURE,
                    fallbackSummary = "$params -> { ... }",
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
