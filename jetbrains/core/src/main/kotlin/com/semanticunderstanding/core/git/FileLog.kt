package com.semanticunderstanding.core.git

/**
 * A version of a file in the history.
 *
 * @property commit Hash of the commit.
 * @property time When its author has made the commit, in seconds since the epoch. Unlike the time of the commit, a rebase keeps it.
 * @property blob Hash of the content.
 */
data class FileVersion(val commit: String, val time: Long, val blob: String)

/**
 * What `git log` tells about a file.
 *
 * @property versions The versions of the file. A merge may list the same one several times.
 * @property names Paths that the file has or had, relative to the root of the repository.
 */
internal class FileLog private constructor(val versions: List<FileVersion>, val names: Set<String>) {

    companion object {
        /**
         * Arguments that make git tell about a file what [parse] reads, no matter what a user or a repository has configured. Some
         * settings would hide versions without any error.
         */
        val ARGUMENTS: List<String> = listOf(
            "log.showRoot=true",
            "log.diffMerges=separate",
            "diff.relative=false",
            "diff.orderFile=/dev/null",
            "i18n.logOutputEncoding=UTF-8",
            // Beyond, only the files changed in the same commit are taken for possible former names of a file, rather than all files
            "diff.renameLimit=100",
        ).flatMap { listOf("-c", it) } +
            listOf("log", "-m", "--raw", "-z", "--no-abbrev", "--max-count=10000", "--format=%H %at", "--no-color") +
            // Would start programs that the repository chooses
            listOf("--no-show-signature", "--no-ext-diff", "--no-textconv")

        private val headerRegex = Regex("([0-9a-f]{40,}) (-?[0-9]*)")

        // The first change of a commit begins with a line break
        private val changeRegex = Regex("\\n?:[0-9]+ ([0-9]+) [0-9a-f]+ ([0-9a-f]+) ([A-Z])[0-9]*")

        /**
         * Parses the output of git with [ARGUMENTS]. Commits in which the file was deleted, or was something else than a file, such
         * as a symbolic link, are no versions of it.
         */
        fun parse(output: String): FileLog {
            val versions = mutableListOf<FileVersion>()
            val names = linkedSetOf<String>()
            var commit = ""
            var time = 0L
            val parts = output.split('\u0000').iterator()
            while (parts.hasNext()) {
                val part = parts.next()
                val header = headerRegex.matchEntire(part)
                val change = changeRegex.matchEntire(part)
                if (header != null) {
                    commit = header.groupValues[1]
                    time = header.groupValues[2].toLongOrNull() ?: 0
                } else if (change != null) {
                    val (mode, blob, status) = change.destructured
                    if (mode.startsWith("100")) versions += FileVersion(commit, time, blob)
                    // A file that was renamed or copied has two names
                    repeat(if (status == "R" || status == "C") 2 else 1) { if (parts.hasNext()) names += parts.next() }
                }
            }
            return FileLog(versions, names)
        }
    }
}
