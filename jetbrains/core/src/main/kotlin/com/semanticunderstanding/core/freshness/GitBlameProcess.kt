package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.git.GitLocation
import com.semanticunderstanding.core.git.GitProcess
import com.semanticunderstanding.core.git.GitResult
import java.nio.file.Files
import java.nio.file.Path

/**
 * Asks `git blame` once about [file]. Its [formerPaths] are those it had before it was renamed, which git may not know
 * about. See [GitProcess] for when git may be run.
 */
internal class GitBlameProcess(
    private val file: Path,
    private val formerPaths: List<Path> = emptyList(),
    timeoutMs: Long = 8000,
    executable: String = "git",
) {

    private val git = GitProcess(timeoutMs, executable)

    /**
     * Determines when each 1-based line of the file was last changed, see
     * [GitBlameFreshnessProvider.parsePorcelainTimestamps]. [content] is its current content, which may not be saved
     * yet. Blocks until git has answered.
     *
     * Returns an empty map for files without a history: untracked ones, or because there is no repository. Returns `null`
     * when nothing is known about the history because git was not found, was aborted, took too long, or failed.
     */
    fun run(content: ByteArray): Map<Int, Long>? {
        var result = blame(file, content) ?: return null
        for (path in formerPaths) {
            val candidate = blame(path, content) ?: return null
            // The history at each of the paths may be that of another file
            if (countCommitted(candidate) > countCommitted(result)) result = candidate
        }
        return result
    }

    private fun countCommitted(timestamps: Map<Int, Long>): Int = timestamps.values.count { it != Long.MAX_VALUE }

    /** Compares [content] with the history of the file at [path], which does not have to exist anymore. */
    private fun blame(path: Path, content: ByteArray): Map<Int, Long>? {
        val location = GitLocation.of(path)
        val arguments = listOf("blame", "--porcelain", "--contents", "-", "--", location.relativePath)
        return when (val result = git.run(location.directory, arguments, content)) {
            // Worktrees and submodules have a file instead of a directory
            GitResult.NotFound ->
                if (GitLocation.parentsOf(path).any { Files.exists(it.resolve(".git")) }) null else emptyMap()
            GitResult.Aborted, GitResult.TimedOut -> null
            is GitResult.Finished -> when {
                result.isSuccessful -> GitBlameFreshnessProvider.parsePorcelainTimestamps(result.output.decodeToString())
                noHistoryRegex.containsMatchIn(result.errors) -> emptyMap()
                else -> null
            }
        }
    }

    /** Kills git if it is running and keeps it from being started otherwise. */
    fun abort() = git.abort()

    private companion object {
        /**
         * Errors for files outside of repositories, untracked ones, and those in repositories without a commit. All others,
         * such as a missing `blame.ignoreRevsFile`, say nothing about the file.
         */
        val noHistoryRegex = Regex("^fatal: (?:not a git repository \\(or any |no such path .* in HEAD|no such ref: HEAD)", RegexOption.MULTILINE)
    }
}
