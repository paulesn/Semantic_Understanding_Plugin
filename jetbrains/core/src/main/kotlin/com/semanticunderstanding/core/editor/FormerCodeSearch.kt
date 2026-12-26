package com.semanticunderstanding.core.editor

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.semanticunderstanding.core.freshness.Baseline
import com.semanticunderstanding.core.freshness.BaselineSearch
import com.semanticunderstanding.core.freshness.OutdatedBlock
import com.semanticunderstanding.core.freshness.SearchOutcome
import com.semanticunderstanding.core.freshness.SemanticFreshnessService
import com.semanticunderstanding.core.git.FileHistory
import com.semanticunderstanding.core.git.FormerVersions
import com.semanticunderstanding.core.git.GitProcess
import com.semanticunderstanding.core.git.GitText
import com.semanticunderstanding.core.git.awaitCancellable
import com.semanticunderstanding.core.lang.SemanticLanguageSupport
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * Looks for the code that an outdated description in [file] did match, first among the copies on this computer and then in the
 * history.
 *
 * @param paths See [SemanticFreshnessService.gitPathsOf]. Without any, git is not asked.
 * @param maxSeconds How long to read versions from the history.
 */
internal class FormerCodeSearch(
    private val project: Project,
    private val file: VirtualFile,
    private val language: SemanticLanguageSupport,
    private val paths: List<Path>?,
    private val maxSeconds: Int = SearchOutcome.SEARCH_SECONDS,
) {
    private val service = SemanticFreshnessService.getInstance(project)
    private val git = GitProcess()

    /** Searches for the code of [baseline]. Must be called on a background thread, and can be cancelled with [indicator]. */
    fun find(baseline: Baseline, outdated: OutdatedBlock, indicator: ProgressIndicator): SearchOutcome {
        val copy = (baseline as? Baseline.Verified)?.let { service.verifiedCode(outdated.key, it.bodyHash, language.commentSyntax) }
        if (copy != null) return SearchOutcome.Found(copy, version = null)
        if (paths == null) {
            val isTrusted = TrustedProjects.isProjectTrusted(project)
            return SearchOutcome.Missing(
                if (isTrusted) "nothing is recorded about files outside of the project" else "Git is only used for files of trusted projects",
            )
        }
        val formerVersions = FormerVersions(git, paths)
        val history = when (val history = git.awaitCancellable { formerVersions.list() }) {
            is FileHistory.Failed -> return SearchOutcome.Missing("Git could not read the history of ${file.name}: ${history.reason}")
            is FileHistory.Found -> history
        }
        val versions = BaselineSearch.versionsToSearch(history.versions, baseline)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(maxSeconds.toLong())
        var unreadable = 0
        for ((index, version) in versions.withIndex()) {
            if (System.nanoTime() > deadline) {
                return SearchOutcome.Missing(unfinished = versions.size, searched = index - unreadable, unreadable = unreadable)
            }
            val content = git.awaitCancellable { formerVersions.read(version) }
            if (content == null) {
                unreadable++
                continue
            }
            val code = findIn(GitText.decode(content, file), baseline, outdated, indicator)
            if (code != null) return SearchOutcome.Found(code, version)
        }
        if (!history.isComplete) return SearchOutcome.Missing("Git has taken too long to find all versions of ${file.name}")
        return SearchOutcome.Missing(searched = versions.size - unreadable, unreadable = unreadable)
    }

    private fun findIn(text: String, baseline: Baseline, outdated: OutdatedBlock, indicator: ProgressIndicator): List<String>? =
        ReadAction
            .nonBlocking(
                Callable {
                    // The file may have been deleted in the meantime
                    val psiFile = file.takeIf { it.isValid }?.let(PsiManager.getInstance(project)::findFile)
                    psiFile?.let { BlockExtraction.Copy.of(it, language, text) }?.find(baseline, outdated)
                },
            )
            .expireWith(service)
            .wrapProgress(indicator)
            .executeSynchronously()

    private fun BlockExtraction.Copy.find(baseline: Baseline, outdated: OutdatedBlock): List<String>? =
        BaselineSearch.findFormerBlock(lines, extract().blocks, language.commentSyntax, baseline, outdated)
            ?.let { lines.subList(it.startLine, it.endLine + 1) }
}
