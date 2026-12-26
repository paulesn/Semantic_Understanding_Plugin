package com.semanticunderstanding.core.git

import com.intellij.util.concurrency.AppExecutorUtil
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.invariantSeparatorsPathString

/** What became of a git command. */
sealed interface GitResult {

    /**
     * Git came to its end by itself.
     *
     * @property errors What it wrote to its error output, in English. Empty if it succeeded.
     */
    class Finished(val exitCode: Int, val output: ByteArray, val errors: String) : GitResult {
        /** Whether the [output] can be relied on. */
        val isSuccessful: Boolean get() = exitCode == 0
    }

    /** Git could not be started, usually because it is not installed. */
    data object NotFound : GitResult

    /** See [GitProcess.abort]. */
    data object Aborted : GitResult

    /** Git was ended because it took too long. */
    data object TimedOut : GitResult
}

/**
 * Runs git, one command after the other.
 *
 * Git executes what is configured in the repository, so it must only be run for files of projects the user trusts, see
 * [SemanticFreshnessService.gitPathsOf][com.semanticunderstanding.core.freshness.SemanticFreshnessService.gitPathsOf].
 *
 * @param timeoutMs How long each of the commands may take.
 */
class GitProcess(private val timeoutMs: Long = 8000, private val executable: String = "git") {

    private var process: Process? = null
    private var isAborted = false
    private var isTimedOut = false

    /**
     * Runs git with [arguments] in [directory] and lets it read [input]. Blocks until git has ended, so it must not be called
     * on the UI thread. What a failure means is up to the caller.
     *
     * @param environment Additional environment variables.
     */
    fun run(
        directory: Path,
        arguments: List<String>,
        input: ByteArray = ByteArray(0),
        environment: Map<String, String> = emptyMap(),
    ): GitResult {
        val errorFile = try {
            Files.createTempFile("semantic-understanding-git", ".txt")
        } catch (_: IOException) {
            return GitResult.NotFound
        }
        try {
            val git = start(directory, arguments, environment, errorFile) ?: return GitResult.Aborted
            return communicate(git, input, errorFile)
        } catch (_: IOException) {
            return GitResult.NotFound
        } finally {
            // On Windows, commands started by git may keep it open
            runCatching { Files.deleteIfExists(errorFile) }
        }
    }

    private fun communicate(git: Process, input: ByteArray, errorFile: Path): GitResult {
        // Also ends the blocking calls below
        val timeout = AppExecutorUtil.getAppScheduledExecutorService()
            .schedule({ timeOut(git) }, timeoutMs, TimeUnit.MILLISECONDS)
        try {
            // Git may answer before it has read everything, and waits until its answer is read
            AppExecutorUtil.getAppExecutorService().execute {
                try {
                    git.outputStream.use { it.write(input) }
                } catch (_: IOException) {
                    // Git does not read its input if it fails early, e.g. outside of a repository
                }
            }
            val output = git.inputStream.use { it.readBytes() }
            val exitCode = git.waitFor()
            val errors = if (exitCode == 0) "" else Files.readAllBytes(errorFile).decodeToString()
            return failure() ?: GitResult.Finished(exitCode, output, errors)
        } catch (e: IOException) {
            // The output was closed by killing git
            return failure() ?: GitResult.Finished(-1, ByteArray(0), e.message.orEmpty())
        } finally {
            timeout.cancel(false)
        }
    }

    /** Kills git if it is running and keeps it from being started otherwise. May be called on any thread. */
    @Synchronized
    fun abort() {
        isAborted = true
        process?.let(::kill)
    }

    @Synchronized
    private fun timeOut(git: Process) {
        // The next command may be running by now
        if (process !== git) return
        isTimedOut = true
        kill(git)
    }

    private fun kill(git: Process) {
        // Commands started by git would keep its output open. They cannot be found anymore once git is gone.
        git.descendants().forEach { it.destroyForcibly() }
        git.destroyForcibly()
    }

    @Synchronized
    private fun start(directory: Path, arguments: List<String>, environment: Map<String, String>, errorFile: Path): Process? {
        if (isAborted) return null
        isTimedOut = false
        // Neither waits for somebody to read the errors, nor for commands started by git that keep the output open
        val builder = ProcessBuilder(listOf(executable) + arguments).directory(directory.toFile()).redirectError(errorFile.toFile())
        val variables = builder.environment()
        // Git sets them for an editor it has started. Unless they name the root of the files, it would take each directory for that.
        if (!File(variables["GIT_WORK_TREE"].orEmpty()).isAbsolute) variables -= setOf("GIT_DIR", "GIT_INDEX_FILE", "GIT_WORK_TREE")
        variables += ENVIRONMENT + environment
        return builder.start().also { process = it }
    }

    /** Why git has not come to its end by itself, if so. */
    @Synchronized
    private fun failure(): GitResult? {
        process = null
        return if (isAborted) GitResult.Aborted else GitResult.TimedOut.takeIf { isTimedOut }
    }

    private companion object {
        val ENVIRONMENT = mapOf(
            // Nothing here is worth keeping others from working with the repository
            "GIT_OPTIONAL_LOCKS" to "0",
            "GIT_TERMINAL_PROMPT" to "0",
            // Keeps the errors in English
            "LC_ALL" to "C",
        )
    }
}

/**
 * Where to ask git about a file.
 *
 * @property directory The innermost existing directory. The repository may be another one than that of the project, e.g. a
 *   submodule.
 * @property relativePath Path of the file from there, with forward slashes.
 */
class GitLocation private constructor(val directory: Path, val relativePath: String) {

    companion object {
        /** Locates the file at [path], which does not have to exist anymore. */
        fun of(path: Path): GitLocation {
            val directory = parentsOf(path).firstOrNull(Files::isDirectory) ?: path.parent
            return GitLocation(directory, directory.relativize(path).invariantSeparatorsPathString)
        }

        /** The directories containing [path], the innermost first. */
        fun parentsOf(path: Path): Sequence<Path> = generateSequence(path.parent) { it.parent }
    }
}
