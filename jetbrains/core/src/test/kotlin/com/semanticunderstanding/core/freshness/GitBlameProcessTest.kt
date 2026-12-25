package com.semanticunderstanding.core.freshness

import com.intellij.openapi.util.SystemInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText

class GitBlameProcessTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var file: Path

    /** Contains the ID of the process git waits for. */
    private val pidFile: Path get() = file.resolveSibling("pid")

    @Before
    fun setUp() {
        file = temporaryFolder.root.toPath().resolve("a b.txt").apply { writeText("one\ntwo\n") }
    }

    @Test
    fun `determines the age of the current lines`() {
        commit()
        val timestamps = GitBlameProcess(file).run("one\nnew\ntwo\n".toByteArray())
        assertEquals(mapOf(1 to 1700000000L, 2 to Long.MAX_VALUE, 3 to 1700000000L), timestamps)
    }

    @Test
    fun `files without a history have an empty one`() {
        assertEquals("no repository", emptyMap<Int, Long>(), GitBlameProcess(file).run(ByteArray(1_000_000)))
        git("init", "-q")
        assertEquals("no commit", emptyMap<Int, Long>(), GitBlameProcess(file).run(ByteArray(1_000_000)))
        commit()
        val untracked = file.resolveSibling("new.txt").apply { writeText("new") }
        assertEquals("not tracked", emptyMap<Int, Long>(), GitBlameProcess(untracked).run(ByteArray(1_000_000)))
        val missing = file.resolveSibling("missing").resolve("a.txt")
        assertEquals("no directory", emptyMap<Int, Long>(), GitBlameProcess(missing).run(ByteArray(0)))
    }

    @Test
    fun `knows nothing about the history when git fails`() {
        commit()
        val content = file.readText().toByteArray()
        git("config", "blame.ignoreRevsFile", ".git-blame-ignore-revs")
        assertNull(GitBlameProcess(file).run(content))
        file.resolveSibling(".git-blame-ignore-revs").writeText("")
        assertEquals(setOf(1700000000L), GitBlameProcess(file).run(content)?.values?.toSet())
        file.resolveSibling(".git").resolve("config").writeText("[broken")
        assertNull(GitBlameProcess(file).run(content))
    }

    @Test
    fun `knows nothing about files in repositories without git`() {
        val nested = temporaryFolder.newFolder("src", "nested").toPath().resolve("a.txt")
        fun blameWithoutGit() = GitBlameProcess(nested, executable = "no-such-git").run(ByteArray(0))
        assertEquals("no repository", emptyMap<Int, Long>(), blameWithoutGit())
        // As in worktrees and submodules
        val link = file.resolveSibling("src").resolve(".git").apply { writeText("gitdir: elsewhere") }
        assertNull(blameWithoutGit())
        link.deleteExisting()
        git("init", "-q")
        assertNull(blameWithoutGit())
    }

    @Test
    fun `finds the history of renamed files that git does not know about`() {
        val lines = listOf("// One", "a();", "b();", "c();", "d();")
        val root = temporaryFolder.root.toPath()
        val source = temporaryFolder.newFolder("src").toPath()
        source.resolve("a.txt").writeText(lines.joinToString("\n"))
        val other = root.resolve("other.txt").apply { writeText("unrelated\n") }
        commit()
        val target = root.resolve("lib")
        val renamed = target.resolve("b.txt")
        val former = listOf(target.resolve("a.txt"), source.resolve("a.txt"))
        source.moveTo(target)
        former[0].moveTo(renamed)

        fun ages(file: Path, content: List<String>, formerPaths: List<Path> = former) =
            GitBlameProcess(file, formerPaths).run(content.joinToString("\n").toByteArray())?.toSortedMap()?.values?.toList()
        val old = 1700000000L
        val new = Long.MAX_VALUE
        assertEquals(emptyList<Long>(), ages(renamed, lines, emptyList()))
        assertEquals(listOf(old, new, old, old, old), ages(renamed, listOf("// One", "z();") + lines.drop(2)))
        assertEquals("unknown to git", emptyList<Long>(), ages(renamed, lines, listOf(root.resolve("gone").resolve("x.txt"))))

        // Git does not find the origin of files that were changed a lot
        git("add", ".")
        val rewritten = listOf("// One", "z();") + List(20) { "new$it();" }
        renamed.writeText(rewritten.joinToString("\n"))
        assertEquals(listOf(old) + List(21) { new }, ages(renamed, rewritten))

        // A file taking the place of another one that is in the repository
        assertEquals(List(5) { old }, ages(other, lines))
    }

    @Test
    fun `gives up when git takes too long`() {
        commitAndHang()
        val start = System.nanoTime()
        assertNull(GitBlameProcess(file, timeoutMs = 1000).run(file.readText().toByteArray()))
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) < 10)
        waitUntil("the command to end") { !isCommandRunning() }
    }

    @Test
    fun `aborting ends git and everything it has started`() {
        commitAndHang()
        val blame = GitBlameProcess(file)
        val result = CompletableFuture.supplyAsync { blame.run(file.readText().toByteArray()) }
        waitUntil("git to run the command", ::isCommandRunning)
        blame.abort()
        assertNull(result.get(5, TimeUnit.SECONDS))
        waitUntil("the command to end") { !isCommandRunning() }
        assertNull("Git is not even started", blame.run(ByteArray(0)))
    }

    private fun commit() {
        git("init", "-q")
        git("add", ".")
        git("commit", "-q", "-m", "Add")
    }

    /** Commits the file and makes git wait for a command from then on. */
    private fun commitAndHang() {
        assumeTrue(SystemInfo.isUnix)
        commit()
        git("config", "core.fsmonitor", "echo $$ > '$pidFile'; exec sleep 60 #")
    }

    private fun isCommandRunning(): Boolean =
        pidFile.exists() && pidFile.readText().trim().toLongOrNull()?.let { ProcessHandle.of(it).isPresent } == true

    private fun waitUntil(expected: String, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            assertTrue("Waited in vain for $expected", System.nanoTime() < end)
            Thread.sleep(10)
        }
    }

    private fun git(vararg arguments: String) {
        val identity = listOf("-c", "user.name=Test", "-c", "user.email=test@example.com", "-c", "commit.gpgsign=false")
        val process = ProcessBuilder(listOf("git") + identity + arguments)
            .directory(temporaryFolder.root)
            .redirectErrorStream(true)
            .apply {
                environment()["GIT_AUTHOR_DATE"] = "1700000000 +0000"
                environment()["GIT_COMMITTER_DATE"] = "1700000000 +0000"
            }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
    }
}
