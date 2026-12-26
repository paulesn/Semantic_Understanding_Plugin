package com.semanticunderstanding.core.git

import com.google.gson.JsonParser
import com.intellij.openapi.util.SystemInfo
import com.semanticunderstanding.testing.ParityFixtures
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
import kotlin.io.path.moveTo
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Lists versions of files in repositories on disk. The counterpart of `fileHistory.test.ts` in the VS Code extension. */
class FileHistoryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var root: Path

    @Before
    fun setUp() {
        root = temporaryFolder.root.toPath()
        git("init", "-q", "--initial-branch=main")
    }

    @Test
    fun `reads the output of git`() {
        val file = ParityFixtures.root().resolve("history").resolve("log.json")
        for ((name, element) in JsonParser.parseString(file.readText()).asJsonObject.entrySet()) {
            fun linesOf(field: String) = element.asJsonObject.getAsJsonArray(field).map { it.asString }
            // Split at the null characters
            val log = FileLog.parse(linesOf("log").joinToString("\u0000"))
            assertEquals(name, linesOf("versions"), log.versions.map { "${it.commit} ${it.time} ${it.blob}" })
            assertEquals(name, linesOf("names"), log.names.toList())
        }
    }

    @Test
    fun `finds files that were renamed, also without git knowing`() {
        commit("[a].ts", versionOf("1"))
        commit("a.ts", "another file")
        commit("[a].ts", versionOf("2"))
        root.resolve("src").createDirectories()
        git("mv", "[a].ts", "src/ü b.ts")
        commit("src/ü b.ts", versionOf("3"))
        assertEquals("1 2 3", contentsOf(root, "src/ü b.ts"))
        root.resolve("src").moveTo(root.resolve("lib"))
        root.resolve("lib/ü b.ts").moveTo(root.resolve("lib/c.ts"))
        assertEquals("", contentsOf(root, "lib/c.ts"))
        assertEquals("1 2 3", contentsOf(root, "lib/c.ts", "lib/ü b.ts", "src/ü b.ts"))
    }

    @Test
    fun `copes with branches that did not know the new name yet`() {
        commit("a.ts", versionOf("1"))
        git("checkout", "-q", "-b", "side")
        commit("other.ts", "x")
        git("checkout", "-q", "main")
        git("mv", "a.ts", "b.ts")
        commit("b.ts", versionOf("2"))
        commit("b.ts", versionOf("3"))
        git("merge", "-q", "--no-edit", "side")
        git("commit", "-q", "--amend", "--no-edit", "--date=@1000 +0000")
        commit("b.ts", versionOf("4"))
        assertEquals("1 2 3 4", contentsOf(root, "b.ts"))

        // The result of a merge may be neither of both versions
        git("checkout", "-q", "-b", "topic")
        commit("b.ts", versionOf("5"))
        git("checkout", "-q", "main")
        commit("b.ts", versionOf("6"))
        git("merge", "-q", "--no-commit", "--strategy=ours", "topic")
        commit("b.ts", versionOf("7"))
        assertEquals("1 2 3 4 5 6 7", contentsOf(root, "b.ts"))
    }

    @Test
    fun `finds edits under several former names in branches`() {
        fun merge(branch: String) {
            git("merge", "-q", "--no-edit", "--strategy=ours", branch)
            git("commit", "-q", "--amend", "--no-edit", "--date=@1000 +0000")
        }
        listOf("one", "two", "three").forEach { root.resolve(it).createDirectories() }
        commit("one/a.ts", versionOf("1"))
        git("branch", "first")
        git("mv", "one/a.ts", "two/b.ts")
        commit("two/b.ts", versionOf("2"))
        git("branch", "second")
        git("mv", "two/b.ts", "three/c.ts")
        commit("three/c.ts", versionOf("3"))
        git("checkout", "-q", "first")
        commit("one/a.ts", versionOf("4"))
        git("checkout", "-q", "main")
        merge("first")
        git("checkout", "-q", "second")
        commit("two/b.ts", versionOf("5"))
        git("checkout", "-q", "main")
        merge("second")
        assertEquals("1 2 3 4 5", contentsOf(root, "three/c.ts"))
    }

    @Test
    fun `does not depend on settings`() {
        commit("a.ts", versionOf("1"))
        git("checkout", "-q", "-b", "side")
        commit("a.ts", versionOf("2"))
        git("checkout", "-q", "main")
        git("merge", "-q", "--no-ff", "--no-commit", "side")
        commit("a.ts", versionOf("3"))
        root.resolve("moved").createDirectories()
        git("mv", "a.ts", "moved/b.ts")
        commit("moved/b.ts", versionOf("4"))
        val settings = mapOf(
            "log.showRoot" to "false",
            "log.diffMerges" to "off",
            "diff.relative" to "true",
            "diff.orderFile" to "/missing",
            "diff.renames" to "false",
            "i18n.logOutputEncoding" to "UTF-16",
            "color.ui" to "always",
            "format.pretty" to "oneline",
            "log.date" to "relative",
        )
        settings.forEach { (name, value) -> git("config", name, value) }
        assertEquals("1 2 3 4", contentsOf(root, "moved/b.ts"))
    }

    @Test
    fun `starts no program that the repository chooses`() {
        assumeTrue(SystemInfo.isUnix)
        val marker = root.resolve("executed")
        // Pretends to sign something
        val signature = "printf -- '-----BEGIN PGP SIGNATURE-----\\n\\nx\\n-----END PGP SIGNATURE-----\\n'"
        val program = root.resolve("program")
        program.writeText("#!/bin/sh\ncat > /dev/null\ntouch '$marker'\necho '[GNUPG:] SIG_CREATED ' >&2\n$signature\n")
        program.toFile().setExecutable(true)
        git("config", "gpg.program", "$program")
        commit("a.ts", versionOf("1"))
        git("commit", "-q", "--amend", "--no-edit", "-S")
        listOf("core.fsmonitor", "core.pager", "diff.external", "diff.x.command", "diff.x.textconv", "filter.x.clean", "filter.x.smudge")
            .forEach { git("config", it, "$program") }
        git("config", "pager.log", "true")
        git("config", "log.showSignature", "true")
        root.resolve(".gitattributes").writeText("*.ts diff=x filter=x\n")
        marker.deleteExisting()
        assertEquals("1", contentsOf(root, "a.ts"))
        assertFalse(marker.exists())
        git("log")
        assertTrue("The trap must work", marker.exists())
    }

    @Test
    fun `reads what there is of a partial clone`() {
        assumeTrue(SystemInfo.isUnix)
        commit("b.ts", "another file")
        commit("a.ts", versionOf("1"))
        commit("a.ts", versionOf("2"))
        commit("a.ts", versionOf("3"))
        git("config", "uploadpack.allowFilter", "true")
        git("clone", "-q", "--filter=blob:none", "file://$root", "blobless")
        // The one checked out is there
        assertEquals("3 ?", contentsOf(root.resolve("blobless"), "a.ts"))
        git("clone", "-q", "--filter=tree:0", "--no-checkout", "file://$root", "treeless")
        assertEquals(FileHistory.Failed("parts of the repository were not downloaded yet"), list(root.resolve("treeless/a.ts")))
    }

    @Test
    fun `finds all versions of a file that was changed very often`() {
        val commits = List(1200) { index ->
            "commit refs/heads/main\ncommitter T <t@example.com> ${index + 1} +0000\ndata 0\nM 644 inline a.ts\ndata ${"$index".length}\n$index\n"
        }
        val result = GitProcess().run(root, listOf("fast-import", "--quiet"), commits.joinToString("").toByteArray())
        assertTrue((result as GitResult.Finished).isSuccessful)
        assertEquals(1200, (list(root.resolve("a.ts")) as FileHistory.Found).versions.distinctBy { it.time }.size)
    }

    @Test
    fun `says if git has taken too long`() {
        assumeTrue(SystemInfo.isUnix)
        commit("a.ts", versionOf("1"))
        // Only looking for former names takes long
        val slow = root.resolve("slow").apply { writeText("#!/bin/sh\ncase \"$*\" in *--follow*) exec sleep 30;; esac\nexec git \"$@\"\n") }
        slow.toFile().setExecutable(true)
        val history = FormerVersions(GitProcess(timeoutMs = 500, executable = "$slow"), listOf(root.resolve("a.ts"))).list()
        assertEquals(1 to false, (history as FileHistory.Found).let { it.versions.size to it.isComplete })
    }

    @Test
    fun `there may be nothing to be told`() {
        val path = root.resolve("a.ts").apply { writeText("x") }
        assertEquals(FileHistory.Found(emptyList()), list(path))
        git("commit", "-q", "--allow-empty", "-m", "Start")
        assertEquals(FileHistory.Found(emptyList()), list(path))
        assertEquals(FileHistory.Failed("it was not found"), FormerVersions(GitProcess(executable = "no-such-git"), listOf(path)).list())
        val elsewhere = root.resolve("other").createDirectories().resolve("a.ts")
        root.resolve(".git").moveTo(root.resolve("moved"))
        assertEquals("not in a repository", FileHistory.Found(emptyList()), list(elsewhere))
        root.resolve("moved").moveTo(root.resolve(".git"))
        root.resolve(".git/config").writeText("[core")
        assertTrue((list(path) as FileHistory.Failed).reason.startsWith("bad config line"))
    }

    private fun list(vararg paths: Path): FileHistory = FormerVersions(GitProcess(), paths.asList()).list()

    /**
     * Content of each version of the first of the files called [names], with its time unless that is 1000. Without duplicates and in
     * alphabetical order.
     */
    private fun contentsOf(directory: Path, vararg names: String): String {
        val versions = FormerVersions(GitProcess(), names.map(directory::resolve))
        return (versions.list() as FileHistory.Found).versions
            .map { version ->
                val content = versions.read(version)?.decodeToString()?.substringAfterLast('\n') ?: "?"
                content + if (version.time == 1000L) "" else "@${version.time}"
            }
            .distinct().sorted().joinToString(" ")
    }

    /** Lines that let git recognize a file under another name, with [version] at the end. */
    private fun versionOf(version: String): String = List(20) { "line $it" }.joinToString("\n") + "\n$version"

    private fun commit(name: String, content: String) {
        root.resolve(name).apply { parent.createDirectories() }.writeText(content)
        git("add", name)
        git("commit", "-q", "-m", "Change", "--date=@1000 +0000")
    }

    private fun git(vararg arguments: String) {
        runGit(root, *arguments)
    }
}
