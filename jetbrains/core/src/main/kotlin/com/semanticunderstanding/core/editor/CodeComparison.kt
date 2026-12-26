package com.semanticunderstanding.core.editor

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.chains.DiffRequestChain
import com.intellij.diff.chains.SimpleDiffRequestChain
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.diff.tools.util.DiffDataKeys
import com.intellij.diff.util.DiffUserDataKeys
import com.intellij.diff.util.Side
import com.intellij.icons.AllIcons
import com.intellij.ide.ActivityTracker
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vfs.VirtualFile
import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.freshness.BaselineSearch
import com.semanticunderstanding.core.freshness.BlockContentHasher
import com.semanticunderstanding.core.freshness.BlockIdentityKey
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.lang.SemanticBlockFactory
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.ui.EditorMessage

/**
 * A description in a [document], which is compared with its code by the user.
 *
 * @property key Identity key of its block without the path of the file, see [AnalyzedBlock.key].
 * @param siblingCount How many blocks have the same name and description. If one is added or removed, the key may belong to
 *   another block.
 */
internal class ReviewedDescription(
    val project: Project,
    val document: Document,
    private val language: SemanticLanguageSupport,
    val key: String,
    private val siblingCount: Int,
) {
    private val service = SemanticFreshnessService.getInstance(project)

    /** Whether there is still something to be marked, as far as that is known. */
    val mayBeOutdated: Boolean get() = service.mayBeOutdated(document, key)

    /**
     * Finds the block in the current text, which may just have been edited. Nobody else analyzes it if the file is not open in an
     * editor of its own.
     */
    fun locate(): SemanticBlock? {
        val blocks = BlockExtraction.extractCurrent(project, document, language).blocks
        val keys = BlockContentHasher.computeIdentityKeys("", blocks).map { it.toStorageKey() }
        return blocks.getOrNull(keys.indexOf(key)).takeIf { countSiblings(keys, key) == siblingCount }
    }

    /** Records that it matches the current code. Returns `false` if there is no such description anymore. */
    fun markAccurate(): Boolean {
        service.markFresh(document, locate() ?: return false)
        return true
    }

    /** Keeps track of whether it matches the code until [parent] is disposed. */
    fun track(parent: Disposable, onChange: () -> Unit) = service.subscribe(document, parent) {
        // What was marked can only be stored after the saved text was analyzed
        settle()
        onChange()
    }

    /** Lets the service notice what was edited where nobody has analyzed it, before it forgets the document. */
    fun settle() {
        if (!project.isDisposed) locate()
    }

    companion object {
        /** How many of the blocks with the given [keys] have the same name and description as the one with [key]. */
        fun countSiblings(keys: List<String>, key: String): Int =
            keys.count { BlockIdentityKey.siblingKeyOf(it) == BlockIdentityKey.siblingKeyOf(key) }
    }
}

/** Compares a block with the code that its description did match in the diff viewer of the IDE. */
internal object CodeComparison {

    /** Tells the user that nobody knows anymore which block was compared. */
    const val CHANGED = "The block or its description has changed in the meantime. Please compare it again."

    /**
     * Creates a comparison of the whole [file]. On the left, only the block is another one: other changes do not belong to it. On
     * the right is the [description]'s document itself, which can be edited.
     *
     * @param range Lines of the block.
     * @param formerCode Lines it had.
     * @param title Names the block.
     * @param origin Describes the [formerCode].
     */
    fun create(
        file: VirtualFile,
        description: ReviewedDescription,
        range: IntRange,
        formerCode: List<String>,
        title: String,
        origin: String,
    ): DiffRequestChain {
        val lines = SemanticBlockFactory.readLines(description.document)
        // Another kind of line breaks would be shown as a difference
        val lineSeparator = FileDocumentManager.getInstance().getLineSeparator(file, description.project)
        val formerText = BaselineSearch.withFormerCode(lines, range, formerCode).joinToString(lineSeparator)
        // If all lines are the same, something was removed behind them
        val firstChange = range.firstOrNull { lines[it] != formerCode.getOrNull(it - range.first) } ?: range.last
        val contents = DiffContentFactory.getInstance()
        val former = contents.create(description.project, formerText, file)
        val current = contents.create(description.project, description.document)
        val request = object : SimpleDiffRequest(title, former, current, origin, "Current code") {
            /** Set while the comparison is shown, which may be in several places. */
            private var lifetime: Disposable? = null
            private var viewCount = 0

            override fun onAssigned(isAssigned: Boolean) {
                super.onAssigned(isAssigned)
                viewCount += if (isAssigned) 1 else -1
                if (isAssigned && lifetime == null) {
                    // The buttons are only updated when the user does something
                    lifetime = Disposer.newDisposable("Comparison with verified code")
                        .also { description.track(it) { ActivityTracker.getInstance().inc() } }
                } else if (viewCount == 0) {
                    // It is assigned again at once if the user only chooses another kind of viewer
                    ApplicationManager.getApplication().invokeLater(::endUnlessShown)
                }
            }

            private fun endUnlessShown() {
                if (viewCount > 0) return
                lifetime?.let {
                    lifetime = null
                    description.settle()
                    Disposer.dispose(it)
                }
            }
        }
        request.putUserData(DiffUserDataKeys.SCROLL_TO_LINE, Pair.create(Side.RIGHT, firstChange))
        request.putUserData(DiffUserDataKeys.CONTEXT_ACTIONS, listOf<AnAction>(MarkAccurateAction(description)))
        // The viewer remembers its settings by the place, which it only takes from the chain
        return SimpleDiffRequestChain(request).apply { putUserData(DiffUserDataKeys.PLACE, "SemanticUnderstanding.VerifiedCode") }
    }

    /** Confirms that a description matches the code after the user has looked at the changes. */
    private class MarkAccurateAction(private val description: ReviewedDescription) :
        DumbAwareAction("Mark Description as Accurate", "The description still matches the code", AllIcons.Actions.Checked) {

        override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT

        override fun update(e: AnActionEvent) {
            e.presentation.isEnabled = description.mayBeOutdated
        }

        override fun actionPerformed(e: AnActionEvent) {
            if (!description.markAccurate()) {
                // The toolbar does not know the usual key for the editor
                e.getData(DiffDataKeys.CURRENT_EDITOR)?.let { EditorMessage.show(it, CHANGED) }
            }
        }
    }
}
