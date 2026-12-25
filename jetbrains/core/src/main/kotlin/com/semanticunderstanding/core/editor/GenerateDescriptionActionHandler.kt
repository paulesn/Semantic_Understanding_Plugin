package com.semanticunderstanding.core.editor

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.RangeMarker
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.ReadonlyStatusHandler
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.lang.CommentSyntax
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.llm.BlockContextExtractor
import com.semanticunderstanding.core.llm.LlmPromptBuilder
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import com.semanticunderstanding.core.ui.PluginNotifications
import com.semanticunderstanding.core.ui.SemanticCardFoldRenderer
import kotlin.math.abs

/**
 * Generates a semantic summary and hover description for an unannotated block using the
 * configured LLM connection, writes the resulting comments into the source file,
 * and keeps the block collapsed with the refreshed card.
 */
object GenerateDescriptionActionHandler {

    /** Blocks of an editor waiting for their description. */
    private val WAITING_KEY: Key<Set<GenerationTarget>> = Key.create("semantic.understanding.generation.targets")

    /**
     * Triggers background LLM generation for [block] and updates [editor] while keeping
     * the block collapsed in place.
     */
    fun generateAndInsert(editor: Editor, block: SemanticBlock, region: CustomFoldRegion) {
        val project = editor.project ?: return
        val document = editor.document
        if (editor.isDisposed || document.lineCount == 0 || !region.isValid) return
        if ((region.renderer as? SemanticCardFoldRenderer)?.isGenerating != false) return

        val (startLine, endLine) = region.liveLines()
        val blocks = SemanticFoldingController.currentBlocks(editor)
        val target = GenerationTarget(document, block, startLine, endLine, blocks)
        val located = target.locate(blocks)
        val current = located?.block
        val problem = when {
            current == null -> REMOVED
            current.hasExplicitDescription -> "This block already has a description."
            waitingIn(editor).any { it.locate(blocks)?.block == current } ->
                "The description of this block is already being generated."
            else -> (findPlace(editor, located) as? CommentObstacle)?.ofDescription
        }
        if (problem != null) {
            target.dispose()
            PluginNotifications.warn(project, problem)
            return
        }

        val settings = SemanticUnderstandingSettings.getInstance()
        val language = SemanticLanguageRegistry.forEditor(editor)
        val context = BlockContextExtractor.extract(
            document = document,
            block = block,
            startLine = startLine,
            endLine = endLine,
            linesBefore = settings.contextLinesBefore,
            linesAfter = settings.contextLinesAfter,
            languageDisplayName = language?.displayName ?: "source",
            markdownFenceTag = language?.markdownFenceTag ?: "",
        )
        val prompt = LlmPromptBuilder.buildPrompt(context)

        editor.putUserData(WAITING_KEY, waitingIn(editor) + target)
        showProgress(editor)
        ProgressManager.getInstance().run(
            object : DescriptionTask(project, "Generating Semantic Description", editor, prompt) {
                override fun insert(editor: Editor, response: String): String? =
                    insertGeneratedDescription(project, editor, target, response)

                override fun onFinished() {
                    editor.putUserData(WAITING_KEY, waitingIn(editor) - target)
                    target.dispose()
                    if (!editor.isDisposed) showProgress(editor)
                }
            },
        )
    }

    private fun waitingIn(editor: Editor): Set<GenerationTarget> = editor.getUserData(WAITING_KEY).orEmpty()

    /**
     * Shows on every card of [editor] whether its description is being generated. Cards are replaced whenever the text
     * changes, so the one the user has clicked on may be gone and its successor may start on another line.
     */
    private fun showProgress(editor: Editor) {
        val blocks = SemanticFoldingController.currentBlocks(editor)
        val waiting = waitingIn(editor)
            .mapNotNull { it.locate(blocks)?.block }
            .mapNotNullTo(HashSet()) { findCard(editor, it, blocks) }
        for (card in SemanticFoldingController.collapsedCards(editor)) {
            val renderer = card.renderer as SemanticCardFoldRenderer
            if (renderer.isGenerating != (card in waiting)) {
                renderer.isGenerating = card in waiting
                card.repaint()
            }
        }
    }

    /**
     * The card of [block], one of the current [blocks]. The first line of the block may have changed since the card was
     * created.
     */
    private fun findCard(editor: Editor, block: SemanticBlock, blocks: List<SemanticBlock>): CustomFoldRegion? {
        val linesOfOthers = blocks.filter { it != block }.mapTo(HashSet()) { it.startLine to it.endLine }
        return SemanticFoldingController.collapsedCards(editor)
            .filter { it.liveLines() !in linesOfOthers }
            .filter { card ->
                val cardBlock = (card.renderer as SemanticCardFoldRenderer).block
                SemanticFoldingController.rematchCard(cardBlock, card.liveLines(), listOf(block)) != null
            }
            .minByOrNull { abs(it.liveLines().first - block.startLine) }
    }

    /** A block of the current text and the place where its description goes, provided that a comment is possible there. */
    internal class LocatedBlock(val block: SemanticBlock, val insertionPoint: DescriptionPlacement.InsertionPoint)

    /**
     * The block a description is being generated for. Tracks the code rather than line numbers because the user
     * may keep editing while the model responds.
     *
     * @param block The block, which may come from an earlier version of the text.
     * @param startLine Line on which [block] starts now.
     * @param endLine Line on which [block] ends now.
     * @param blocks All blocks of the current text.
     */
    internal class GenerationTarget(
        private val document: Document,
        private val block: SemanticBlock,
        startLine: Int,
        endLine: Int,
        blocks: List<SemanticBlock>,
    ) {
        /** Number of comment lines above the code of the block. */
        private val leadingLines = (block.annotationTargetLine - block.startLine).coerceIn(0, endLine - startLine)
        private val code = TrackedCode(document, startLine + leadingLines, endLine)
        private val firstLine: String
        private val insertionPoint: DescriptionPlacement.InsertionPoint
        private val insertionLine: RangeMarker

        /** First lines of the surrounding and nested blocks, which must not be mistaken for this one. */
        private val otherBlocks: List<RangeMarker>

        init {
            val lines = SemanticBlockFactory.readLines(document)
            val firstCodeLine = startLine + leadingLines
            firstLine = lines[firstCodeLine].trim()
            insertionPoint = DescriptionPlacement.insertionPoint(block, startLine, lines)
            insertionLine = document.markLine(insertionPoint.line)
            otherBlocks = blocks
                .filter { it.startLine <= endLine && it.endLine >= startLine && it.annotationTargetLine != firstCodeLine }
                .map { document.markLine(it.annotationTargetLine) }
        }

        /** Finds the block among the current [blocks]. Returns `null` if it was removed or rewritten. */
        fun locate(blocks: List<SemanticBlock>): LocatedBlock? {
            val lines = SemanticBlockFactory.readLines(document)
            val codeLines = code.locate(lines) ?: return null
            val current = findAmong(blocks, codeLines) ?: return locateUnparsed(lines, codeLines)
            if (!code.isIn(lines, current.annotationTargetLine..current.endLine)) return null
            return LocatedBlock(current, DescriptionPlacement.insertionPoint(current, current.startLine, lines))
        }

        /** Hash of the code the model was shown. */
        fun originalHash(syntax: CommentSyntax): String = code.originalHash(syntax)

        /** Stops tracking. */
        fun dispose() {
            code.dispose()
            insertionLine.dispose()
            otherBlocks.forEach { it.dispose() }
        }

        private fun findAmong(blocks: List<SemanticBlock>, codeLines: IntRange): SemanticBlock? {
            val taken = otherBlocks.mapNotNullTo(HashSet()) { it.liveLines()?.first }
            return blocks
                .filter { it.annotationTargetLine !in taken && codeLines.first in it.startLine..it.endLine }
                // Its first line changes if, for example, an annotation is added
                .filter { it.annotationTargetLine == codeLines.first || it.kind == block.kind }
                .minWithOrNull(
                    compareBy(
                        { abs(it.annotationTargetLine - codeLines.first) },
                        { it.kind != block.kind },
                        { abs(it.endLine - codeLines.last) },
                    ),
                )
        }

        /** A bracket missing for the moment can hide the block although its code is still there. */
        private fun locateUnparsed(lines: List<String>, codeLines: IntRange): LocatedBlock? {
            val line = if (insertionLine.isValid) document.getLineNumber(insertionLine.startOffset) else return null
            if (lines[codeLines.first].trim() != firstLine || line !in codeLines) return null
            val moved = block.copy(
                startLine = (codeLines.first - leadingLines).coerceAtLeast(0),
                endLine = codeLines.last,
                annotationTargetLine = codeLines.first,
            )
            return LocatedBlock(moved, insertionPoint.copy(line = line))
        }
    }

    /**
     * Writes the description contained in [rawResponse] at [target] and, if its card is still collapsed, collapses
     * the grown block again.
     *
     * @return why nothing was inserted, or `null` if the description was inserted.
     */
    internal fun insertGeneratedDescription(
        project: Project,
        editor: Editor,
        target: GenerationTarget,
        rawResponse: String,
    ): String? {
        val document = editor.document
        val syntax = SemanticLanguageRegistry.forEditor(editor)?.commentSyntax ?: CommentSyntax.C_STYLE
        if (LlmPromptBuilder.cleanResponse(rawResponse, syntax).isEmpty()) return DescriptionTask.EMPTY_ANSWER
        // May reload the file, so the block has to be looked up afterwards
        if (!ReadonlyStatusHandler.ensureDocumentWritable(project, document)) return DescriptionTask.readOnly(document)

        val blocks = SemanticFoldingController.currentBlocks(editor)
        val located = target.locate(blocks) ?: return REMOVED
        val block = located.block
        if (block.hasExplicitDescription) return "The block has been described in the meantime."

        val (insertionLine, indent) = when (val place = findPlace(editor, located)) {
            is DescriptionPlacement.InsertionPoint -> place
            is CommentObstacle -> return place.ofDescription
        }
        val lines = SemanticBlockFactory.readLines(document)
        val description = LlmPromptBuilder.formatGeneratedComments(rawResponse, indent, block.commentTemplate, syntax) +
            block.insertionSuffix
        val separator = DescriptionPlacement.separatorBefore(insertionLine, block.commentTemplate, lines, syntax)
        val describedHash = target.originalHash(syntax)
        val isUpToDate = BlockContentHasher.computeBlockBodyHash(block, lines, syntax) == describedHash
        // The comment becomes part of the block: inserted above, it is where the block starts from now on (after a
        // separating blank line, if any). The block's last line moves down either way.
        val startLine = minOf(block.startLine, insertionLine) + separator.length
        val endLine = block.endLine + separator.length + description.count { it == '\n' }

        // Temporarily remove the old card so line insertion keeps fold boundaries clean
        val card = findCard(editor, block, blocks)
        if (card != null) SemanticFoldingController.expandRegion(editor, card)

        WriteCommandAction.runWriteCommandAction(project, "Generate Semantic Description", null, {
            document.insertString(document.getLineStartOffset(insertionLine), separator + description)
        })

        SemanticFoldingController.markDescribed(editor, startLine, endLine, description, describedHash, isUpToDate)
        if (card != null) SemanticFoldingController.collapseRange(editor, startLine, endLine)
        return null
    }

    private fun findPlace(editor: Editor, located: LocatedBlock): DescriptionPlace =
        FileTrial.findDescriptionPlace(editor, located.block, located.block.startLine, located.insertionPoint)

    private const val REMOVED = "The block was removed or rewritten before its description was ready."
}
