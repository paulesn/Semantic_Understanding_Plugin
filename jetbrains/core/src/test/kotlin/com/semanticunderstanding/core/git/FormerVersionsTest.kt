package com.semanticunderstanding.core.git

import com.intellij.openapi.util.SystemInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.writeText

/** Looks for versions to compare with in repositories on disk. */
class FormerVersionsTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var root: Path

    @Before
    fun setUp() {
        root = temporaryFolder.root.toPath()
    }

    @Test
    fun `the last commit counts, not what is staged`() {
        val directory = root.resolve("src").createDirectories()
        val path = directory.resolve("a file [1].ts").apply { writeText("one\r\ntwo") }
        git("init", "-q")
        assertEquals("NoCommit", read(path))
        git("add", ".")
        assertEquals("NoCommit", read(path))
        git("commit", "-q", "-m", "Add")
        path.writeText("three")
        git("add", ".")
        path.writeText("four")
        assertEquals("one\r\ntwo", read(path))

        git("checkout", "-q", "--detach")
        assertEquals("one\r\ntwo", read(path))
        // Not only the file is gone, but its directory as well
        directory.toFile().deleteRecursively()
        assertEquals("one\r\ntwo", read(path))
    }

    @Test
    fun `tells why there is none`() {
        val path = root.resolve("new.ts").apply { writeText("new") }
        assertEquals("NoRepository", read(path))
        assertEquals("NoRepository", read(path, git = GitProcess(executable = "no-such-git")))
        git("init", "-q")
        git("commit", "-q", "--allow-empty", "-m", "Start")
        assertEquals("New", read(path))
        assertEquals("NoGit", read(path, git = GitProcess(executable = "no-such-git")))
        assertEquals("Aborted", read(path, git = GitProcess().apply { abort() }))
        root.resolve(".git/config").writeText("[core")
        val failure = FormerVersions(GitProcess(), listOf(path)).read() as FormerVersion.Failed
        assertTrue(failure.message, failure.message.startsWith("Git could not read the last commit: bad config line "))
    }

    @Test
    fun `follows files that were renamed since`() {
        val directory = root.resolve("old").createDirectories()
        val first = directory.resolve("a.ts").apply { writeText("text") }
        git("init", "-q")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        directory.toFile().deleteRecursively()
        val now = root.resolve("c.ts").apply { writeText("text") }
        assertEquals("New", read(now))
        assertEquals("text", read(now, root.resolve("b.ts"), first))
    }

    @Test
    fun `says that a file missing in a partial clone cannot be read`() {
        assumeTrue(SystemInfo.isUnix)
        root.resolve("a.ts").writeText("text")
        git("init", "-q")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        git("config", "uploadpack.allowFilter", "true")
        git("clone", "-q", "--no-checkout", "--filter=blob:none", "file://$root", "clone")
        assertEquals("Failed", read(root.resolve("clone/a.ts")))
    }

    @Test
    fun `a file whose content is lost is not new`() {
        assumeTrue(SystemInfo.isUnix)
        val path = root.resolve("a.ts").apply { writeText("text") }
        val strange = root.resolve("new\nline.ts").apply { writeText("text 2") }
        git("init", "-q")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        assertEquals("Failed", read(strange))
        assertEquals("the name is no pattern", "New", read(root.resolve("[a].ts")))
        val hash = git("rev-parse", "HEAD:./a.ts").trim()
        root.resolve(".git/objects/${hash.take(2)}/${hash.drop(2)}").deleteExisting()
        val failure = FormerVersions(GitProcess(), listOf(path)).read() as FormerVersion.Failed
        assertEquals("the file is missing in the repository", failure.reason)
        assertEquals("Failed", read(root.resolve("renamed.ts"), path))
        assertEquals("New", read(root.resolve("renamed.ts"), root.resolve("gone/b.ts")))
    }

    @Test
    fun `a repository that was moved is not taken for none`() {
        val path = root.resolve("a.ts").apply { writeText("text") }
        root.resolve(".git").writeText("gitdir: /gone/worktrees/a\n")
        val failure = FormerVersions(GitProcess(), listOf(path)).read() as FormerVersion.Failed
        assertTrue(failure.reason, failure.reason.startsWith("not a git repository: "))
    }

    @Test
    fun `nothing is downloaded or executed`() {
        assumeTrue(SystemInfo.isUnix)
        root.resolve("a.ts").writeText("text")
        git("init", "-q", "--initial-branch=main")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        git("config", "uploadpack.allowFilter", "true")
        git("clone", "-q", "--filter=blob:none", "file://$root", "clone")
        val clone = root.resolve("clone")
        val trace = root.resolve("trace")
        git("-C", "clone", "config", "remote.origin.uploadpack", "touch '$trace'; git-upload-pack")
        // Commits that are not there
        clone.resolve(".git/HEAD").writeText("1".repeat(40) + "\n")
        clone.resolve(".git/refs/heads/main").writeText("2".repeat(40) + "\n")
        val versions = FormerVersions(GitProcess(), listOf(clone.resolve("a.ts")))
        assertFalse(versions.read() is FormerVersion.Found)
        assertTrue(versions.findBranchPoint() is BranchPoint.None)
        assertFalse(trace.exists())
    }

    @Test
    fun `finds out where a branch has left the main one`() {
        assertEquals(BranchPoint.None("Git could not read the main branch."), findBranchPoint())
        git("init", "-q", "--initial-branch=master")
        assertEquals(BranchPoint.None("There is no main branch to compare with."), findBranchPoint())
        val first = commitFile("a.ts")
        assertEquals("the main branch itself", BranchPoint.None(""), findBranchPoint())

        git("checkout", "-q", "-b", "feature")
        assertEquals(BranchPoint.Found(first, "master"), findBranchPoint())
        commitFile("b.ts")
        git("checkout", "-q", "master")
        commitFile("c.ts")
        git("checkout", "-q", "feature")
        assertEquals(BranchPoint.Found(first, "master"), findBranchPoint())
        git("checkout", "-q", "--detach")
        assertEquals(BranchPoint.Found(first, "master"), findBranchPoint())

        git("checkout", "-q", "feature")
        git("branch", "main/old", "feature")
        assertEquals("a branch that only begins like the main one", BranchPoint.Found(first, "master"), findBranchPoint())
        git("checkout", "-q", "master")
        git("merge", "-q", "-m", "Merge", "feature")
        git("checkout", "-q", "feature")
        val last = git("rev-parse", "HEAD").trim()
        assertEquals("merged", BranchPoint.Found(last, "master"), findBranchPoint())
        commitFile("e.ts")
        assertEquals("continued after merging", BranchPoint.Found(last, "master"), findBranchPoint())
        git("checkout", "-q", "--orphan", "other")
        commitFile("d.ts")
        assertEquals(BranchPoint.None("No commit shared with master was found."), findBranchPoint())
    }

    @Test
    fun `the remote repository decides on the main branch`() {
        git("init", "-q", "--initial-branch=main")
        val first = commitFile("a.ts")
        git("checkout", "-q", "-b", "develop")
        val second = commitFile("b.ts")
        git("update-ref", "refs/remotes/origin/develop", second)
        git("checkout", "-q", "-b", "feature")
        commitFile("c.ts")
        assertEquals(BranchPoint.Found(first, "main"), findBranchPoint())
        git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/develop")
        assertEquals(BranchPoint.Found(second, "develop"), findBranchPoint())

        // Either of the two may be behind
        git("update-ref", "refs/remotes/origin/develop", first)
        assertEquals(BranchPoint.Found(second, "develop"), findBranchPoint())
        git("update-ref", "refs/remotes/origin/develop", second)
        git("branch", "-q", "-f", "develop", first)
        assertEquals(BranchPoint.Found(second, "develop"), findBranchPoint())
        git("branch", "-q", "-D", "develop")
        assertEquals(BranchPoint.Found(second, "develop"), findBranchPoint())

        git("checkout", "-q", "-b", "develop", second)
        assertEquals("the main branch itself", BranchPoint.None(""), findBranchPoint())
    }

    private fun findBranchPoint(): BranchPoint = FormerVersions(GitProcess(), listOf(root.resolve("a.ts"))).findBranchPoint()

    /** What git knows about the first of [paths], as its text or the kind of reason why there is none. */
    private fun read(vararg paths: Path, git: GitProcess = GitProcess()): String =
        when (val version = FormerVersions(git, paths.asList()).read()) {
            is FormerVersion.Found -> version.content.decodeToString()
            is FormerVersion.Missing -> version.javaClass.simpleName
        }

    /** Creates a commit with an empty file called [name] and returns its hash. */
    private fun commitFile(name: String): String {
        root.resolve(name).writeText("")
        git("add", ".")
        git("commit", "-q", "-m", name)
        return git("rev-parse", "HEAD").trim()
    }

    private fun git(vararg arguments: String): String = runGit(root, *arguments)
}
