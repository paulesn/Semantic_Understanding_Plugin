package com.semanticunderstanding.core.editor

import com.intellij.diff.DiffDialogHints
import com.intellij.diff.DiffManager
import com.intellij.diff.chains.DiffRequestChain
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.semanticunderstanding.core.freshness.Baseline
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.freshness.FreshnessStatus
import com.semanticunderstanding.core.freshness.OutdatedBlock
import com.semanticunderstanding.core.freshness.SearchOutcome
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.ui.EditorMessage

/** Compares the block at the caret with the code that its description did match. Only available if the description is outdated. */
class ShowChangesAction internal constructor(private val output: Output) : AnAction(), DumbAware {

    constructor() : this(Output())

    /** Shows the outcome to the user. */
    internal open class Output {
        open fun show(editor: Editor, message: String, link: EditorMessage.Link? = null) = EditorMessage.show(editor, message, link)

        open fun show(project: Project, comparison: DiffRequestChain) =
            DiffManager.getInstance().showDiff(project, comparison, DiffDialogHints.DEFAULT)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible = editor != null && outdatedBlockAtCaret(editor) != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val project = editor.project?.takeUnless { it.isDisposed } ?: return
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val language = SemanticLanguageRegistry.forEditor(editor) ?: return
        val outdated = outdatedBlockAtCaret(editor) ?: return
        val range = outdated.liveLines ?: return
        val service = SemanticFreshnessService.getInstance(project)
        val baseline = service.baselineOf(editor.document, outdated.block)
        if (baseline == null) {
            output.show(editor, "It is not known which code this description was about.")
            return
        }
        val code = SemanticBlockFactory.readLines(editor.document).slice(range)
        val siblingCount = ReviewedDescription.countSiblings(AnalyzedBlocks.of(editor).map { it.key }, outdated.key)
        val description = ReviewedDescription(project, editor.document, language, outdated.key, siblingCount)
        val search = FormerCodeSearch(project, file, language, service.gitPathsOf(file))
        val task = SearchTask(project, editor, file, language, search, baseline, OutdatedBlock(outdated.key, code), description)
        ProgressManager.getInstance().run(task)
    }

    private inner class SearchTask(
        project: Project,
        private val editor: Editor,
        private val file: VirtualFile,
        private val language: SemanticLanguageSupport,
        private val search: FormerCodeSearch,
        private val baseline: Baseline,
        private val outdated: OutdatedBlock,
        private val description: ReviewedDescription,
    ) : Task.Backgroundable(project, "Looking for the code this description was about", true) {

        private var outcome: SearchOutcome? = null

        override fun run(indicator: ProgressIndicator) {
            indicator.isIndeterminate = true
            outcome = search.find(baseline, outdated, indicator)
        }

        override fun onSuccess() {
            // Whoever has gone on to another file does not want to be interrupted
            if (editor.isDisposed || CollapseUnchangedAction.isInHiddenTab(project, editor)) return
            when (val outcome = outcome) {
                is SearchOutcome.Missing -> output.show(editor, outcome.describe(baseline, file.name))
                is SearchOutcome.Found -> compare(outcome)
                null -> Unit
            }
        }

        private fun compare(found: SearchOutcome.Found) {
            // The user may have edited the file in the meantime
            val block = description.locate()
            if (block == null) {
                output.show(editor, CodeComparison.CHANGED)
                return
            }
            val range = block.startLine..block.endLine
            fun hashOf(code: List<String>) = BlockContentHasher.computeBodyHash(code, code.indices, language.commentSyntax)
            if (hashOf(SemanticBlockFactory.readLines(editor.document).slice(range)) == hashOf(found.code)) {
                val link = EditorMessage.Link("Mark as accurate") { description.markAccurate() }
                output.show(editor, "Only the formatting or the comments of this block have changed since it was described.", link)
                return
            }
            val name = StringUtil.shortenTextWithEllipsis(block.symbolName ?: block.summary, MAX_NAME_LENGTH, 0)
            val origin = SearchOutcome.describeOrigin(baseline, found.version)
            output.show(project, CodeComparison.create(file, description, range, found.code, "${file.name}: $name", origin))
        }
    }

    private companion object {
        const val MAX_NAME_LENGTH = 50

        /** The block with an outdated description that the user means: that of the card at the caret, or else the innermost. */
        fun outdatedBlockAtCaret(editor: Editor): AnalyzedBlock? {
            val outdated = AnalyzedBlocks.of(editor)
                .filter { it.block.hasExplicitDescription && it.block.freshness == FreshnessStatus.STALE }
            if (outdated.isEmpty()) return null
            val offset = editor.caretModel.offset
            // Clicking on a card leads to its start, where blocks hidden in it may begin as well
            val card = SemanticFoldingController.visibleCards(editor).firstOrNull { it.startOffset == offset }?.liveLines()
            val line = editor.document.getLineNumber(offset)
            return outdated.firstOrNull { block -> card != null && block.liveLines?.let { it.first to it.last } == card }
                ?: outdated.lastOrNull { block -> block.liveLines?.contains(line) == true }
        }
    }
}
