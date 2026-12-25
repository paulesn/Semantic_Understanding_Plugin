package com.semanticunderstanding.core.freshness

import com.intellij.util.concurrency.AppExecutorUtil
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/**
 * Asks `git blame` once about [file]. Its [formerPaths] are those it had before it was renamed, which git may not know
 * about.
 *
 * Git executes commands configured in the repository, so it must only be run in projects the user trusts.
 */
internal class GitBlameProcess(
    private val file: Path,
    private val formerPaths: List<Path> = emptyList(),
    private val timeoutMs: Long = 8000,
    private val executable: String = "git",
) {

    private var process: Process? = null
    private var isAborted = false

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
        val git = try {
            start(path) ?: return null
        } catch (_: IOException) {
            // Worktrees and submodules have a file instead of a directory
            val isInRepository = parentsOf(path).any { Files.exists(it.resolve(".git")) }
            return if (isInRepository) null else emptyMap()
        }
        // Also ends the blocking calls below
        val timeout = AppExecutorUtil.getAppScheduledExecutorService()
            .schedule(::abort, timeoutMs, TimeUnit.MILLISECONDS)
        try {
            try {
                git.outputStream.use { it.write(content) }
            } catch (_: IOException) {
                // Git does not read its input if it fails early, e.g. outside of a repository
            }
            val output = git.inputStream.use { it.readBytes() }
            val isSuccessful = git.waitFor() == 0
            val errors = if (isSuccessful) "" else git.errorReader().use { it.readText() }
            return when {
                !finish() -> null
                isSuccessful -> GitBlameFreshnessProvider.parsePorcelainTimestamps(output.decodeToString())
                noHistoryRegex.containsMatchIn(errors) -> emptyMap()
                else -> null
            }
        } catch (_: IOException) {
            // The output was closed by killing git
            return null
        } finally {
            timeout.cancel(false)
        }
    }

    /** Kills git if it is running and keeps it from being started otherwise. */
    @Synchronized
    fun abort() {
        isAborted = true
        process?.run {
            // Commands started by git would keep its output open. They cannot be found anymore once git is gone.
            descendants().forEach { it.destroyForcibly() }
            destroyForcibly()
        }
    }

    @Synchronized
    private fun start(path: Path): Process? {
        if (isAborted) return null
        // The repository may be another one than that of the project, e.g. a submodule
        val directory = parentsOf(path).firstOrNull(Files::isDirectory) ?: path.parent
        val relativePath = directory.relativize(path).toString()
        val command = listOf(executable, "blame", "--porcelain", "--contents", "-", "--", relativePath)
        val builder = ProcessBuilder(command).directory(directory.toFile())
        builder.environment()["GIT_TERMINAL_PROMPT"] = "0"
        // Keeps the errors in English
        builder.environment()["LC_ALL"] = "C"
        return builder.start().also { process = it }
    }

    /** The directories containing [path], the innermost first. */
    private fun parentsOf(path: Path): Sequence<Path> = generateSequence(path.parent) { it.parent }

    /** Returns whether git came to its end by itself. */
    @Synchronized
    private fun finish(): Boolean {
        process = null
        return !isAborted
    }

    private companion object {
        /**
         * Errors for files outside of repositories, untracked ones, and those in repositories without a commit. All others,
         * such as a missing `blame.ignoreRevsFile`, say nothing about the file.
         */
        val noHistoryRegex = Regex("^fatal: (?:not a git repository \\(or any |no such path .* in HEAD|no such ref: HEAD)", RegexOption.MULTILINE)
    }
}
