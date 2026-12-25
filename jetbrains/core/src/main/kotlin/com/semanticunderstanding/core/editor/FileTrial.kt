package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.editor.DescriptionPlacement.InsertionPoint
import com.semanticunderstanding.core.lang.DescriptionCommentFormatter
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport

/** Tries out changes to the text of [file] on copies of it, to refuse those that would not have the intended effect. */
class FileTrial(private val file: PsiFile, private val language: SemanticLanguageSupport) {

    /**
     * Plans moving the block on the lines [moved], one of the [blocks] of the file consisting of [lines], to [target].
     *
     * In addition to the rules of [BlockMovement.planDrop], there must not be more syntax errors than before, as far as the
     * IDE can tell (it does not parse C++ in-process), and all blocks have to be found again: an enum constant that ends
     * up in a function, for example, looks like a call.
     */
    fun planDrop(lines: List<String>, blocks: List<SemanticBlock>, moved: IntRange, target: DropTarget): MoveOutcome? {
        val source = MovableSource(lines, language.id, language.commentSyntax, blocks)
        val outcome = BlockMovement.planDrop(source, moved, target)
        return if (outcome is BlockMovePlan && !isIntactAfter(outcome, lines, moved)) MoveObstacle.UNSUITABLE else outcome
    }

    private fun isIntactAfter(move: BlockMovePlan, lines: List<String>, moved: IntRange): Boolean {
        val original = parse(lines) ?: return true
        val result = parse(move.applyTo(lines)) ?: return true
        if (countErrors(result) > countErrors(original)) return false

        val before = CodeLines(lines, language.id, language.commentSyntax)
        val after = CodeLines(move.applyTo(lines), language.id, language.commentSyntax)
        // A label left without statements is merged with the next one
        val mergedLabel = before.nextCodeLine(moved.last + 1)?.takeIf { ScopeKinds.isCaseLabel(before, it) }
        val found = blocksIn(result).groupBy { it.annotationTargetLine }
        return blocksIn(original)
            .filter { it.annotationTargetLine != mergedLabel }
            // Those around the moved block can lose so many lines that they are no blocks anymore
            .filter { it.startLine > moved.first || it.endLine < moved.last || it.startLine..it.endLine == moved }
            .all { block ->
                val start = move.lineAfterMove(block.annotationTargetLine)
                val end = move.lineAfterMove(block.endLine)
                // Moved into the end of a body, the block makes it longer
                val canGrow = end < move.moved.first && (end + 1 until move.moved.first).all(after::hasNoCode)
                val isAround = start < move.moved.first && move.moved.last < end
                found[start].orEmpty().any {
                    (isAround || isSameConstruct(block, it)) && (it.endLine == end || (canGrow && it.endLine > end))
                }
            }
    }

    /** Whether [one] and [other] are the same, although the kind of a call can depend on what is around and inside of it. */
    private fun isSameConstruct(one: SemanticBlock, other: SemanticBlock): Boolean =
        one.symbolName == other.symbolName &&
            (one.kind == other.kind || (one.summary == other.summary && one.kind in CALLS && other.kind in CALLS))

    /**
     * Returns where a new description of [block], which now starts on [liveStartLine] of [lines], is inserted:
     * at [preferred] or at the [DescriptionPlacement.nearestPossible] place, but
     * [above directives][DescriptionPlacement.aboveDirectives].
     */
    fun findDescriptionPlace(
        block: SemanticBlock,
        liveStartLine: Int,
        lines: List<String>,
        preferred: InsertionPoint = DescriptionPlacement.insertionPoint(block, liveStartLine, lines),
    ): DescriptionPlace {
        if (!block.isDescribable) return CommentObstacle.SHARED_LINE
        val (template, syntax) = block.commentTemplate to language.commentSyntax
        val place = DescriptionPlacement.nearestPossible(preferred, lines, syntax) { point ->
            val separator = DescriptionPlacement.separatorBefore(point.line, template, lines, syntax)
            val description = DescriptionCommentFormatter.format(listOf(PLACEHOLDER), point.indent, template, syntax)
            val comment = (separator + description + block.insertionSuffix).removeSuffix("\n").lines()
            val codeLine = block.annotationTargetLine + liveStartLine - block.startLine + comment.size
            parse(lines.take(point.line) + comment + lines.drop(point.line))?.let(::blocksIn).orEmpty()
                .any { it.summary == PLACEHOLDER && it.kind == block.kind && it.annotationTargetLine == codeLine }
        }
        return if (place is InsertionPoint) DescriptionPlacement.aboveDirectives(place, template, lines, syntax) else place
    }

    private fun blocksIn(copy: PsiFile): List<SemanticBlock> =
        language.extractPsiBlocks(copy, EditorFactory.getInstance().createDocument(copy.text))

    private fun countErrors(copy: PsiFile): Int = PsiTreeUtil.findChildrenOfType(copy, PsiErrorElement::class.java).size

    private fun parse(lines: List<String>): PsiFile? =
        PsiFileFactory.getInstance(file.project).createFileFromText(file.name, file.language, lines.joinToString("\n"))

    companion object {
        private const val PLACEHOLDER = "Placeholder"
        private val CALLS = setOf(SemanticBlockKind.CLOSURE, SemanticBlockKind.DSL)

        /** Returns a trial of the file open in [editor], or `null` if its language is not supported. */
        fun of(editor: Editor): FileTrial? {
            val language = SemanticLanguageRegistry.forEditor(editor) ?: return null
            val project = editor.project?.takeUnless { it.isDisposed } ?: return null
            return PsiDocumentManager.getInstance(project).getPsiFile(editor.document)?.let { FileTrial(it, language) }
        }

        /** Finds the place for a description in the current text of [editor]. */
        fun findDescriptionPlace(
            editor: Editor,
            block: SemanticBlock,
            liveStartLine: Int,
            preferred: InsertionPoint,
        ): DescriptionPlace {
            val lines = SemanticBlockFactory.readLines(editor.document)
            return of(editor)?.findDescriptionPlace(block, liveStartLine, lines, preferred) ?: preferred
        }
    }
}
