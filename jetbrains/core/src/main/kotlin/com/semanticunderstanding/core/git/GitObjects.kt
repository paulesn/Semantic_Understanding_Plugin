package com.semanticunderstanding.core.git

import java.nio.file.Path

/**
 * Files read from the history.
 *
 * @property contents Content of each file in the order asked for, `null` for those that do not exist. Empty if git failed.
 */
class GitObjects private constructor(val result: GitResult, val contents: List<ByteArray?>) {

    companion object {
        private const val LINE_FEED = '\n'.code.toByte()

        /**
         * Environment that keeps git from downloading what is missing in a partial clone, for which it would execute programs that
         * the repository chooses. It only allows a protocol that no url or command in a configuration file can be named after.
         * The variable made for this, `GIT_NO_LAZY_FETCH`, lets recent versions of git take such files for nonexistent.
         */
        val OFFLINE = mapOf("GIT_ALLOW_PROTOCOL" to "\n")

        private val headerRegex = Regex("([0-9a-f]{40,}) ([a-z]+) ([0-9]+)")

        /**
         * Reads files from the history. Their [names] are those of git: the hash of a blob, or `HEAD:./a.rs` for a path
         * relative to [directory].
         *
         * Returns the bytes in the repository, which may differ from those of an unchanged file on disk: git can be configured
         * to convert line breaks, or to keep large files elsewhere, and of a symbolic link it only knows the target. Asking for
         * the converted content (`--filters`) would execute programs that the repository chooses.
         *
         * Fails if one of the files is not available locally, which is possible in a partial clone.
         */
        fun read(git: GitProcess, directory: Path, names: List<String>): GitObjects {
            // Git reads one name per line and calls an empty one missing
            val input = names.joinToString("") { (if ('\n' in it) "" else it) + "\n" }
            val result = git.run(directory, listOf("cat-file", "--batch"), input.toByteArray(), OFFLINE)
            val isSuccessful = result is GitResult.Finished && result.isSuccessful
            return GitObjects(result, if (isSuccessful) parse(result.output) else emptyList())
        }

        /** Parses the output of `git cat-file --batch`. */
        internal fun parse(output: ByteArray): List<ByteArray?> {
            val contents = mutableListOf<ByteArray?>()
            var position = 0
            while (position < output.size) {
                var lineEnd = position
                while (lineEnd < output.size && output[lineEnd] != LINE_FEED) lineEnd++
                val header = headerRegex.matchEntire(output.decodeToString(position, lineEnd))
                position = minOf(lineEnd + 1, output.size)
                if (header == null) {
                    contents += null
                    continue
                }
                val end = minOf(position + header.groupValues[3].toInt(), output.size)
                contents += if (header.groupValues[2] == "blob") output.copyOfRange(position, end) else null
                position = end + 1
            }
            return contents
        }
    }
}
