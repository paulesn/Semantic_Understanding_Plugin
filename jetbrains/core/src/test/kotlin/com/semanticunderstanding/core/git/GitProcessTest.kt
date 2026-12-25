package com.semanticunderstanding.core.git

import com.intellij.openapi.util.SystemInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

/** Runs [GitProcess], [GitLocation], and [GitObjects] in a repository on disk. */
class GitProcessTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var root: Path

    @Before
    fun setUp() {
        root = temporaryFolder.root.toPath()
    }

    @Test
    fun `returns the output of git and what went wrong`() {
        val failure = finished(listOf("rev-parse", "HEAD"))
        assertFalse(failure.isSuccessful)
        assertTrue(failure.errors, failure.errors.startsWith("fatal: not a git repository"))
        git("init", "-q")
        assertEquals("true\n", finished(listOf("rev-parse", "--is-inside-work-tree")).output.decodeToString())
        val hash = finished(listOf("hash-object", "--stdin"), "hello\n".toByteArray()).output.decodeToString()
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a\n", hash)
    }

    @Test
    fun `neither waits for others nor asks the user`() {
        assumeTrue(SystemInfo.isUnix)
        git("init", "-q")
        git("config", "alias.show-environment", "!echo \$GIT_OPTIONAL_LOCKS \$GIT_TERMINAL_PROMPT \$LC_ALL")
        assertEquals("0 0 C\n", finished(listOf("show-environment")).output.decodeToString())
    }

    @Test
    fun `tells why git did not come to its end`() {
        assertSame(GitResult.NotFound, GitProcess(executable = "no-such-git").run(root, listOf("version")))
        val file = root.resolve("file").apply { writeText("") }
        assertSame(GitResult.NotFound, GitProcess().run(file, listOf("version")))
        assumeTrue(SystemInfo.isUnix)
        git("init", "-q")
        git("config", "alias.hang", "!touch started; exec sleep 60")
        val impatient = GitProcess(timeoutMs = 2000)
        assertSame(GitResult.TimedOut, impatient.run(root, listOf("hang")))
        assertTrue("Only the one command", (impatient.run(root, listOf("version")) as GitResult.Finished).isSuccessful)

        val started = root.resolve("started").apply { toFile().delete() }
        val git = GitProcess()
        val result = CompletableFuture.supplyAsync { git.run(root, listOf("hang")) }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!started.exists() && System.nanoTime() < end) Thread.sleep(10)
        git.abort()
        assertSame(GitResult.Aborted, result.get(5, TimeUnit.SECONDS))
        assertSame("Git is not even started", GitResult.Aborted, git.run(root, listOf("version")))
    }

    @Test
    fun `does not wait for commands that outlive git`() {
        assumeTrue(SystemInfo.isUnix)
        git("init", "-q")
        git("config", "alias.fail", "!(sleep 10 >/dev/null &); echo Oops >&2; sleep 0.3; exit 3")
        git("config", "alias.hang", "!(sleep 10 >/dev/null &); touch started; exec sleep 60")
        val start = System.nanoTime()
        val failure = finished(listOf("fail"))
        assertEquals(3, failure.exitCode)
        assertTrue(failure.errors, failure.errors.startsWith("Oops"))
        assertSame(GitResult.TimedOut, GitProcess(timeoutMs = 1000).run(root, listOf("hang")))

        val git = GitProcess()
        val started = root.resolve("started").apply { toFile().delete() }
        val result = CompletableFuture.supplyAsync { git.run(root, listOf("hang")) }
        while (!started.exists() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(8)) Thread.sleep(10)
        git.abort()
        assertSame(GitResult.Aborted, result.get(2, TimeUnit.SECONDS))
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 9)
    }

    @Test
    fun `reads files from the history`() {
        val directory = root.resolve("src/in ner").createDirectories()
        val bytes = byteArrayOf(0, -1, 13, 10, 10)
        directory.resolve("a b[1].bin").writeBytes(bytes)
        directory.resolve("empty.txt").writeText("")
        git("init", "-q")
        assertEquals("no commit", listOf(null), contentsOf(directory, "HEAD:./empty.txt"))
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        directory.resolve("empty.txt").writeText("changed")

        val names = arrayOf(
            "HEAD:./a b[1].bin", "HEAD:./gone.txt", "HEAD:./a\nb", "HEAD:./empty.txt", "HEAD^{tree}", "HEAD:src/in ner/a b[1].bin",
        )
        val expected = listOf(bytes.toList(), null, null, emptyList(), null, bytes.toList())
        assertEquals(expected, contentsOf(directory, *names))
        assertEquals(emptyList<Any>(), contentsOf(directory))
    }

    @Test
    fun `answers that are longer than git waits for do not block it`() {
        root.resolve("large.txt").writeText("x".repeat(1_000_000))
        git("init", "-q")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        val names = Array(3000) { if (it % 1000 == 0) "HEAD:./large.txt" else "HEAD:./there-is-no-file-with-this-name.txt" }
        assertEquals(listOf(1_000_000, 1_000_000, 1_000_000), contentsOf(root, *names).mapNotNull { it?.size })
        // Makes git write a warning for each name
        git("update-ref", "refs/heads/HEAD", "HEAD")
        assertEquals(3000, contentsOf(root, *names).size)
    }

    @Test
    fun `reading files does not run what the repository configures`() {
        assumeTrue(SystemInfo.isUnix)
        val trace = root.resolve("trace")
        root.resolve(".gitattributes").writeText("*.txt filter=spy diff=spy text\n")
        root.resolve("a.txt").writeText("a\n")
        git("init", "-q")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
        for (key in listOf("filter.spy.smudge", "filter.spy.clean", "filter.spy.process", "diff.spy.textconv", "core.fsmonitor")) {
            git("config", key, "touch '$trace'; cat")
        }
        assertEquals(listOf("a\n".toByteArray().toList()), contentsOf(root, "HEAD:./a.txt"))
        assertFalse(trace.exists())
    }

    @Test
    fun `files missing in a partial clone are not downloaded`() {
        assumeTrue(SystemInfo.isUnix)
        val trace = root.resolve("trace")
        val origin = root.resolve("origin")
        git("init", "-q", "origin")
        git("-C", "origin", "config", "uploadpack.allowFilter", "true")
        for (content in listOf("old\n", "new\n")) {
            origin.resolve("a.txt").writeText(content)
            git("-C", "origin", "add", ".")
            git("-C", "origin", "commit", "-q", "-m", "Change")
        }
        git("clone", "-q", "--filter=blob:none", "file://$origin", "clone")
        val clone = root.resolve("clone")
        fun readMissing() {
            val missing = GitObjects.read(GitProcess(), clone, listOf("HEAD^:./a.txt"))
            assertFalse((missing.result as GitResult.Finished).isSuccessful)
            assertEquals(emptyList<Any>(), missing.contents)
            assertFalse(trace.exists())
            assertEquals("What is there can be read", listOf("new\n".toByteArray().toList()), contentsOf(clone, "HEAD:./a.txt"))
        }
        git("-C", "clone", "config", "remote.origin.uploadpack", "touch '$trace'; git-upload-pack")
        readMissing()
        // An alias can take the place of the program for an unknown protocol
        git("-C", "clone", "config", "remote.origin.url", "none::x")
        git("-C", "clone", "config", "alias.remote-none", "!touch '$trace'")
        readMissing()
        git("-C", "clone", "config", "remote.origin.vcs", "\n")
        readMissing()
    }

    @Test
    fun `failing git reads nothing`() {
        val objects = GitObjects.read(GitProcess(), root, listOf("HEAD:./a.txt"))
        assertFalse((objects.result as GitResult.Finished).isSuccessful)
        assertEquals(emptyList<Any>(), objects.contents)
        assertNull("Cut off", GitObjects.parse("HEAD:./a.txt mis".toByteArray()).single())
    }

    @Test
    fun `locates files that do not exist`() {
        val directory = root.resolve("src").createDirectories()
        val location = GitLocation.of(directory.resolve("gone").resolve("too").resolve("a.txt"))
        assertEquals(directory to "gone/too/a.txt", location.directory to location.relativePath)
        assumeTrue(SystemInfo.isUnix)
        assertEquals("a\\b.txt", GitLocation.of(directory.resolve("a\\b.txt")).relativePath)
    }

    private fun contentsOf(directory: Path, vararg names: String): List<List<Byte>?> =
        GitObjects.read(GitProcess(), directory, names.asList()).contents.map { it?.toList() }

    private fun finished(arguments: List<String>, input: ByteArray = ByteArray(0)) =
        GitProcess().run(root, arguments, input) as GitResult.Finished

    private fun git(vararg arguments: String) {
        val identity = listOf("-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false")
        // Whatever the developer has configured for all repositories
        val defaults = listOf("core.autocrlf=false", "core.safecrlf=false", "core.excludesFile=", "core.hooksPath=")
        val result = finished(identity + defaults.flatMap { listOf("-c", it) } + arguments)
        assertTrue(result.errors, result.isSuccessful)
    }
}
