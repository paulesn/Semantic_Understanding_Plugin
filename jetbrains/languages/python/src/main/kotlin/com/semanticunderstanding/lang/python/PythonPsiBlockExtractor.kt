package com.semanticunderstanding.lang.python

import com.intellij.openapi.editor.Document
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.CommentTemplate
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.lang.BlockDocCommentHelper.ExtractedComments
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.lang.python.PythonLineComments.Companion.indentationOf

/**
 * Extracts foldable semantic blocks from Python PSI: functions and classes, `if` chains, `match` and its cases,
 * loops, `try` and its clauses, `with`, comprehensions, lambdas, method chains, and large literals.
 *
 * [PythonBlockDescriber] decides what is a block; this object finds the lines, comments, and docstrings belonging
 * to it.
 */
object PythonPsiBlockExtractor {

    /**
     * Extracts multi-line Python PSI blocks from [psiFile] using line offsets from [document],
     * ordered by start line with enclosing blocks first.
     */
    fun extract(psiFile: PsiFile, document: Document): List<SemanticBlock> {
        val collector = BlockCollector(document)
        PsiTreeUtil.processElements(psiFile) { element ->
            collector.visit(element)
            true
        }
        return collector.blocks()
    }

    /** Must be fed in pre-order so that enclosing constructs come first. */
    private class BlockCollector(private val document: Document) {

        private val lines = SemanticBlockFactory.readLines(document)
        private val comments = PythonLineComments(lines)
        private val specs = mutableListOf<PythonBlockSpec>()
        private val claimedLines = HashSet<Int>()

        fun visit(element: PsiElement) {
            if (element is PsiComment) {
                val offset = element.textRange.startOffset
                val line = document.getLineNumber(offset)
                comments.add(line, offset - document.getLineStartOffset(line))
            } else {
                PythonBlockDescriber.describe(element, document)?.let(specs::add)
            }
        }

        fun blocks(): List<SemanticBlock> =
            withoutSharedLines(specs.mapNotNull(::toBlock))
                // Of constructs covering the same lines, the outermost one tells most.
                .distinctBy { it.annotationTargetLine to it.endLine }
                .sortedWith(compareBy({ it.startLine }, { -it.endLine }))

        /**
         * `) and all(` ends one expression and starts the next. Only one of them can fold the line, so it belongs to
         * the block it starts.
         */
        private fun withoutSharedLines(blocks: List<SemanticBlock>): List<SemanticBlock> {
            val endLineByStart = HashMap<Int, Int>()
            for (block in blocks) endLineByStart.merge(block.annotationTargetLine, block.endLine, ::maxOf)
            return blocks
                .map { block ->
                    val nextEndLine = endLineByStart[block.endLine] ?: block.endLine
                    if (nextEndLine > block.endLine) block.copy(endLine = block.endLine - 1) else block
                }
                .filter { it.endLine > it.annotationTargetLine }
        }

        private fun toBlock(spec: PythonBlockSpec): SemanticBlock? {
            val declaration = spec.declaration
            val startLine = document.getLineNumber(spec.range.startOffset)
            // Decorators alone do not make a one-line function worth folding.
            val codeLine = declaration?.let { document.getLineNumber(it.keywordOffset) } ?: startLine
            val codeEndLine = document.getLineNumber(spec.range.endOffset - 1)
            if (codeEndLine <= codeLine) return null

            val endLine = if (spec.ownsSuite) {
                comments.endOfSuite(codeEndLine, indentationOf(lines[codeLine]).length)
            } else {
                codeEndLine
            }

            // A comment describes the outermost block starting below it, not every block opened on that line.
            val ownsCommentAbove = claimedLines.add(startLine)
            val above = if (ownsCommentAbove) comments.describing(startLine) else PythonLineComments.NONE
            val block = if (declaration != null) {
                toBlock(spec, declaration, startLine, endLine, above)
            } else {
                toBlock(spec, startLine, endLine, above)
            }
            return block?.copy(isDescribable = ownsCommentAbove || block.insertionLine != null)
        }

        private fun toBlock(spec: PythonBlockSpec, startLine: Int, endLine: Int, above: ExtractedComments): SemanticBlock? =
            SemanticBlockFactory.create(
                lines = lines,
                elementStartLine = startLine,
                endLine = endLine,
                kind = spec.kind,
                fallbackSummary = spec.label,
                template = CommentTemplate.HASH_COMMENT,
                details = spec.details,
                comments = { _, _, _ -> above },
            )

        private fun toBlock(
            spec: PythonBlockSpec,
            declaration: PythonDeclaration,
            startLine: Int,
            endLine: Int,
            above: ExtractedComments,
        ): SemanticBlock? {
            val literal = declaration.docstring
            val docstring = literal?.let { PythonDocstringParser.parse(it.text) }
            val isDocumented = docstring != null && docstring.prose.isNotEmpty()
            // A second docstring would disable an existing one that only lists parameters.
            val insertion = if (literal == null || isDocumented) docstringInsertion(declaration) else null

            return SemanticBlockFactory.create(
                lines = lines,
                elementStartLine = startLine,
                endLine = endLine,
                kind = spec.kind,
                fallbackSummary = spec.label,
                template = if (insertion != null) CommentTemplate.DOCSTRING else CommentTemplate.HASH_COMMENT,
                header = declaration.header,
                symbolName = declaration.name,
                annotations = declaration.decorators,
                details = docstring?.facts.orEmpty(),
                comments = { _, _, _ -> if (isDocumented) ExtractedComments(docstring.prose, null) else above },
            )?.copy(
                docLineRange = literal?.takeIf { isDocumented }?.let {
                    val (first, last) = SemanticBlockFactory.lineSpan(document, it.textRange)
                    first..last
                },
                insertionLine = insertion?.line,
                insertionIndent = insertion?.indent,
            )
        }

        /**
         * Returns where a docstring is inserted, or `null` if the body has no line of its own. Comments above the
         * first statement describe that statement, so the docstring goes before them.
         */
        private fun docstringInsertion(declaration: PythonDeclaration): DocstringInsertion? {
            val colonLine = declaration.colon?.let { document.getLineNumber(it.textRange.startOffset) } ?: return null
            val firstStatement = declaration.body.statements.firstOrNull() ?: return null
            val statementLine = document.getLineNumber(firstStatement.textRange.startOffset)
            val line = (colonLine + 1..statementLine).firstOrNull { lines[it].isNotBlank() } ?: return null
            return DocstringInsertion(line, indentationOf(lines[statementLine]))
        }
    }

    private class DocstringInsertion(val line: Int, val indent: String)
}
