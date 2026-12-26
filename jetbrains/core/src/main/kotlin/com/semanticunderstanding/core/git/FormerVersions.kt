package com.semanticunderstanding.core.git

import java.nio.file.Files
import java.nio.file.Path

/** What git knows about a file in one commit. */
sealed interface FormerVersion {

    /** The commit contains the file. */
    class Found(val content: ByteArray) : FormerVersion

    /** Why the file cannot be compared with the last commit, as a [message] for the user. */
    sealed class Missing(val message: String) : FormerVersion

    /** The commit does not contain the file. */
    data object New : Missing("This file is new since the last commit, so there is nothing to collapse.")

    /** The repository does not have any commit yet. */
    data object NoCommit : Missing("There is no commit to compare with yet.")

    data object NoRepository : Missing("This file is not in a Git repository.")

    data object NoGit : Missing("Git was not found.")

    /** Git has failed for the given [reason]. */
    class Failed(val reason: String) : Missing("Git could not read the last commit: $reason.")

    /** See [GitProcess.abort]. */
    data object Aborted : Missing("")
}

/** Where a branch has left the main one. */
sealed interface BranchPoint {

    /**
     * @property commit Hash of the last commit that both have in common.
     * @property mainBranch Name of the main branch, for example `main`.
     */
    data class Found(val commit: String, val mainBranch: String) : BranchPoint

    /** There is no such commit, or it is not known. The [explanation] for the user is empty if there is nothing to explain. */
    data class None(val explanation: String) : BranchPoint
}

/** What git tells about the history of a file. */
sealed interface FileHistory {

    /**
     * @property versions Empty if git does not know the file. A merge may list the same version several times.
     * @property isComplete Whether these are all versions. Otherwise, git has taken too long.
     */
    data class Found(val versions: List<FileVersion>, val isComplete: Boolean = true) : FileHistory

    /** Git has failed for the given [reason]. */
    data class Failed(val reason: String) : FileHistory
}

/**
 * Finds the versions a file can be compared with.
 *
 * @param paths Its current path, followed by those it had before it was renamed, see
 *   [SemanticFreshnessService.gitPathsOf][com.semanticunderstanding.core.freshness.SemanticFreshnessService.gitPathsOf].
 */
class FormerVersions(private val git: GitProcess, private val paths: List<Path>) {

    // Must not be looked for on the UI thread
    private val directory by lazy { GitLocation.of(paths.first()).directory }

    /** Reads the file as of [commit], by default the last one. */
    fun read(commit: String = "HEAD"): FormerVersion {
        val check = run("rev-parse", "--verify", "--quiet", "$commit^{commit}")
        if (!check.isSuccessful) return explain(check)
        for (path in paths) {
            val location = GitLocation.of(path)
            val objects = GitObjects.read(git, location.directory, listOf("$commit:./${location.relativePath}"))
            objects.contents.firstOrNull()?.let { return FormerVersion.Found(it) }
            // A former directory may not exist anymore, and the one around it may not belong to a repository
            if (path == paths.first() && !objects.result.isSuccessful) return failure(objects.result)
        }
        // Git also calls files missing whose content is not available
        for (path in paths) {
            val location = GitLocation.of(path)
            val listing = git.run(
                location.directory,
                listOf("ls-tree", "--name-only", "-z", commit, "--", "./${location.relativePath}"),
                environment = ENVIRONMENT,
            )
            if (!listing.isSuccessful && path == paths.first()) return failure(listing)
            val isListed = listing is GitResult.Finished && listing.isSuccessful && listing.output.isNotEmpty()
            if (isListed) return FormerVersion.Failed("the file is missing in the repository")
        }
        return FormerVersion.New
    }

    /**
     * Finds the last commit that the branch checked out has in common with the main branch: the one that `origin` names as
     * such, or else `main` or `master`.
     */
    fun findBranchPoint(): BranchPoint {
        val remoteHead = linesOf(run("for-each-ref", "--format=%(symref)", "refs/remotes/origin/HEAD")) ?: return UNREADABLE
        val names = remoteHead.firstOrNull()?.takeIf { it.startsWith(REMOTE) }?.let { listOf(it.removePrefix(REMOTE)) } ?: listOf("main", "master")
        // What was fetched last may be older than the local branch, or newer
        fun refsOf(name: String) = listOf(REMOTE + name, LOCAL + name)
        // Begins with a star if it is checked out, or else with a space
        val existing = linesOf(run("for-each-ref", "--format=%(HEAD)%(refname)", *names.flatMap(::refsOf).toTypedArray())) ?: return UNREADABLE
        fun existingRefsOf(name: String) = refsOf(name).filter { ref -> existing.any { it.drop(1) == ref } }
        val mainBranch = names.firstOrNull { existingRefsOf(it).isNotEmpty() }
            ?: return BranchPoint.None("There is no main branch to compare with.")
        if ("*$LOCAL$mainBranch" in existing) return BranchPoint.None("")
        // Of several common commits, this is the one closest to the branch
        val result = run("merge-base", "HEAD", *existingRefsOf(mainBranch).toTypedArray())
        val commit = linesOf(result)?.firstOrNull()
        return when {
            commit != null -> BranchPoint.Found(commit, mainBranch)
            result is GitResult.Finished && result.errors.isBlank() -> BranchPoint.None("No commit shared with $mainBranch was found.")
            else -> UNREADABLE
        }
    }

    /** Lists the versions of the file in the history of the last commit, including those under former names. */
    fun list(): FileHistory {
        val check = run("rev-parse", "--verify", "--quiet", "HEAD^{commit}")
        if (!check.isSuccessful) {
            return when (val reason = explain(check)) {
                FormerVersion.NoCommit, FormerVersion.NoRepository -> FileHistory.Found(emptyList())
                FormerVersion.NoGit -> FileHistory.Failed("it was not found")
                else -> FileHistory.Failed((reason as? FormerVersion.Failed)?.reason.orEmpty())
            }
        }
        val versions = mutableListOf<FileVersion>()
        var isComplete = true
        for (path in paths) {
            val location = GitLocation.of(path)
            var isTimedOut = false
            fun run(arguments: List<String>) =
                git.run(location.directory, arguments, environment = ENVIRONMENT).also { if (it == GitResult.TimedOut) isTimedOut = true }
            fun outputOf(result: GitResult) = (result as? GitResult.Finished)?.output?.decodeToString().orEmpty()
            // Fails in a partial clone where the file was added, since git compares it with others then. What it has told is right.
            val followed = FileLog.parse(outputOf(run(FileLog.ARGUMENTS + listOf("--follow", "-M", "HEAD", "--", location.relativePath))))
            // Git follows one name at a time, and loses versions where a branch was merged that did not know a new name yet
            val parents = outputOf(run(listOf("rev-parse", "--show-cdup"))).trimEnd()
            val names = setOf(location.relativePath) + followed.names.map { parents + it }
            val all = run(FileLog.ARGUMENTS + listOf("--full-history", "--no-renames", "HEAD", "--") + names)
            if (path == paths.first() && !all.isSuccessful && !isTimedOut) {
                return FileHistory.Failed((failure(all) as? FormerVersion.Failed)?.reason.orEmpty())
            }
            isComplete = isComplete && !isTimedOut
            versions += followed.versions + FileLog.parse(outputOf(all)).versions
        }
        return FileHistory.Found(versions, isComplete)
    }

    /** Reads a [version] of the file, or returns `null` if that is not possible, for example because it was not downloaded. */
    fun read(version: FileVersion): ByteArray? = GitObjects.read(git, directory, listOf(version.blob)).contents.firstOrNull()

    private fun run(vararg arguments: String): GitResult = git.run(directory, arguments.asList(), environment = ENVIRONMENT)

    /** Lines printed by git, `null` if it failed. */
    private fun linesOf(result: GitResult): List<String>? =
        if (result.isSuccessful) (result as GitResult.Finished).output.decodeToString().split('\n').filter { it.isNotEmpty() } else null

    private val GitResult.isSuccessful: Boolean get() = this is GitResult.Finished && exitCode == 0

    /** Why there is no commit to read the file from. */
    private fun explain(result: GitResult): FormerVersion.Missing = when {
        // Worktrees and submodules have a file instead of a directory
        result == GitResult.NotFound ->
            if (GitLocation.parentsOf(paths.first()).any { Files.exists(it.resolve(".git")) }) FormerVersion.NoGit else FormerVersion.NoRepository
        result is GitResult.Finished && noRepositoryRegex.containsMatchIn(result.errors) -> FormerVersion.NoRepository
        // Without a message, git only says that there is no such commit
        result is GitResult.Finished && result.errors.isBlank() -> FormerVersion.NoCommit
        else -> failure(result)
    }

    private fun failure(result: GitResult): FormerVersion.Missing = when (result) {
        GitResult.Aborted -> FormerVersion.Aborted
        GitResult.TimedOut -> FormerVersion.Failed("it took too long")
        GitResult.NotFound -> FormerVersion.Failed("it could not be run")
        is GitResult.Finished -> FormerVersion.Failed(
            if ("promisor remote" in result.errors) {
                "parts of the repository were not downloaded yet"
            } else {
                errorRegex.find(result.errors)?.groupValues?.get(1) ?: "exit code ${result.exitCode}"
            },
        )
    }

    private companion object {
        const val REMOTE = "refs/remotes/origin/"
        const val LOCAL = "refs/heads/"
        val UNREADABLE = BranchPoint.None("Git could not read the main branch.")

        /** Takes names of files literally, which may look like patterns. */
        val ENVIRONMENT = GitObjects.OFFLINE + ("GIT_LITERAL_PATHSPECS" to "1")

        /** Without the end, this is also said about worktrees whose repository was moved. */
        val noRepositoryRegex = Regex("^fatal: not a git repository \\(or any ", RegexOption.MULTILINE)
        val errorRegex = Regex("^(?:fatal|error): (.*)$", RegexOption.MULTILINE)
    }
}
