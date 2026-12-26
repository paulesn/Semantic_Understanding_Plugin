package com.semanticunderstanding.core.editor

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.concurrency.AppExecutorUtil
import com.semanticunderstanding.core.changes.TextVersion
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.git.BranchPoint
import com.semanticunderstanding.core.git.FormerVersion
import com.semanticunderstanding.core.git.FormerVersions
import com.semanticunderstanding.core.git.GitProcess
import com.semanticunderstanding.core.git.GitText
import com.semanticunderstanding.core.lang.SemanticLanguageRegistry
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import com.semanticunderstanding.core.ui.EditorMessage
import java.nio.file.Path
import java.util.concurrent.Callable

/**
 * Collapses all blocks but those that have changed since the last commit, or since the last one shared with the main branch if
 * the file was not touched after the last commit. Performed again, it brings the former cards back.
 *
 * @param showMessage Tells the user about the outcome.
 */
class CollapseUnchangedAction internal constructor(private val showMessage: (Editor, String) -> Unit) : CardsAction() {

    constructor() : this(EditorMessage::show)

    override fun perform(editor: Editor) {
        val project = editor.project?.takeUnless { it.isDisposed } ?: return
        val controller = SemanticFoldingController.attachTo(editor) ?: return
        if (!controller.restoreFormerCards()) compare(project, editor)
    }

    private fun compare(project: Project, editor: Editor) {
        val file = FileDocumentManager.getInstance().getFile(editor.document)
        val paths = file?.let { SemanticFreshnessService.getInstance(project).gitPathsOf(it) }
        val language = SemanticLanguageRegistry.forEditor(editor)
        if (file == null || paths == null || language == null) {
            showMessage(editor, "Git is only used for files of trusted projects.")
            return
        }
        ProgressManager.getInstance().run(Comparison(project, editor, file, paths, language))
    }

    /** What the current text is to be compared with, or an [obstacle] for the user. */
    private class Outcome(val former: TextVersion? = null, val base: String = "", val obstacle: String = "")

    private inner class Comparison(
        project: Project,
        private val editor: Editor,
        private val file: VirtualFile,
        paths: List<Path>,
        private val language: SemanticLanguageSupport,
    ) : Task.Backgroundable(project, "Comparing with the last commit", true) {

        private val git = GitProcess()
        private val versions = FormerVersions(git, paths)
        private val text = editor.document.immutableCharSequence.toString()
        private val stamp = editor.document.modificationStamp
        private var outcome: Outcome? = null

        override fun run(indicator: ProgressIndicator) {
            indicator.isIndeterminate = true
            outcome = compare(indicator)
        }

        private fun compare(indicator: ProgressIndicator): Outcome {
            val committed = when (val version = awaitGit { versions.read() }) {
                is FormerVersion.Found -> GitText.decode(version.content, file)
                is FormerVersion.Missing -> return Outcome(obstacle = version.message)
            }
            if (isDifferent(committed)) return prepare(committed, "the last commit", indicator)

            // Whoever has written the changes, such as an agent, may already have committed them
            val nothing = "No code or comment has changed since the last commit"
            val branch = when (val point = awaitGit { versions.findBranchPoint() }) {
                is BranchPoint.Found -> point
                is BranchPoint.None -> return Outcome(obstacle = "$nothing. ${point.explanation}".trimEnd())
            }
            val main = branch.mainBranch
            return when (val version = awaitGit { versions.read(branch.commit) }) {
                is FormerVersion.Found -> {
                    val original = GitText.decode(version.content, file)
                    if (isDifferent(original)) {
                        prepare(original, "the last commit shared with $main", indicator)
                    } else {
                        Outcome(obstacle = "$nothing shared with $main.")
                    }
                }
                FormerVersion.New -> Outcome(obstacle = "$nothing, and all of this file is new since the last commit shared with $main.")
                is FormerVersion.Missing -> Outcome(obstacle = "$nothing. The version shared with $main could not be read.")
            }
        }

        private fun isDifferent(former: String): Boolean = former != text && !linesOf(former).hasSameLinesAs(linesOf(text))

        private fun linesOf(text: String): TextVersion = TextVersion.of(text.split("\n"), emptyList(), language.commentSyntax)

        private fun prepare(former: String, base: String, indicator: ProgressIndicator): Outcome {
            val version = ReadAction
                .nonBlocking(
                    Callable {
                        val psiFile = PsiDocumentManager.getInstance(project).getPsiFile(editor.document)
                        psiFile?.let { BlockExtraction.Copy.of(it, language, former) }?.version()
                    },
                )
                .expireWith(SemanticFreshnessService.getInstance(project))
                .wrapProgress(indicator)
                .executeSynchronously()
            return if (version == null) Outcome(obstacle = "The former version could not be analyzed.") else Outcome(version, base)
        }

        /** Runs [ask] elsewhere, so that git is ended if the user cancels the task. */
        private fun <T> awaitGit(ask: () -> T): T {
            val answer = AppExecutorUtil.getAppExecutorService().submit(Callable(ask))
            try {
                return ProgressIndicatorUtils.awaitWithCheckCanceled(answer)
            } catch (e: ProcessCanceledException) {
                git.abort()
                throw e
            }
        }

        override fun onSuccess() {
            val outcome = outcome ?: return
            // Whoever has gone on to another file would neither see the message nor know what has happened when they return
            if (editor.isDisposed || isInHiddenTab(project, editor)) return
            val controller = editor.getUserData(SemanticFoldingController.CONTROLLER_KEY) ?: return
            if (editor.document.modificationStamp != stamp) return compare(project, editor)
            val message = outcome.former?.let { controller.collapseUnchanged(it, outcome.base) } ?: outcome.obstacle
            showMessage(editor, message)
        }
    }

    companion object {
        /** Whether [editor] belongs to a tab that is not in front. */
        internal fun isInHiddenTab(project: Project, editor: Editor): Boolean {
            val manager = FileEditorManager.getInstance(project)
            fun isAmong(editors: Array<FileEditor>) = editors.any { it is TextEditor && it.editor === editor }
            return isAmong(manager.allEditors) && !isAmong(manager.selectedEditors)
        }
    }
}
