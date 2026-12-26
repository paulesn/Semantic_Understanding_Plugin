package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.lang.CommentSyntax
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name

/**
 * Code that a description was verified against.
 *
 * @property key Identity key of the block, or `null` if the block was not found yet.
 * @property bodyHash Hash of the code.
 * @property lines Lines of the block.
 */
class VerifiedCode(val key: String?, val bodyHash: String, val lines: List<String>)

/**
 * Copies of the code that descriptions were verified against, as code that was never committed is lost with the first edit.
 *
 * Each file is named after the description and the code, so that there is nothing to keep in step with the files of the user. The
 * code alone would not do: blocks with the same code have different comments. The copies are only of use on this computer. They
 * must not be stored in the project, where they would be committed.
 *
 * Accesses files, so it must not be used on the UI thread. Thread-safe.
 *
 * @param directory Where to keep the files. Created when there is something to be kept.
 */
class CodeCopies(private val directory: Path) {

    /**
     * Keeps the code of [blocks]. The oldest files are deleted if there are too many.
     *
     * @throws IOException if they cannot be written.
     */
    @Synchronized
    fun save(blocks: List<VerifiedCode>) {
        val files = blocks
            .map { nameOf(it.key, it.bodyHash) to it.lines.joinToString("\n") }
            .filter { (_, text) -> text.length <= MAX_SIZE }
        if (files.isEmpty()) return
        Files.createDirectories(directory)
        for ((name, text) in files) {
            // Nobody ever sees half of a file, not even after a crash
            val temporary = directory.resolve("$name.${ProcessHandle.current().pid()}.tmp")
            // Unlike `writeString`, this also accepts half of an emoji, which is hashed as "?" as well
            Files.write(temporary, text.toByteArray())
            Files.move(temporary, directory.resolve(name), StandardCopyOption.REPLACE_EXISTING)
        }
        deleteOldest()
    }

    /**
     * Returns the lines of the block with the given identity [key] when its code was the one hashed to [bodyHash], or `null` if
     * there is no copy. The description may have had another wording then.
     */
    @Synchronized
    fun read(key: String, bodyHash: String, syntax: CommentSyntax): List<String>? = try {
        filesIn(directory)
            .filter { it.name.endsWith(nameOf(null, bodyHash)) }
            .sortedByDescending { it.name == nameOf(key, bodyHash) }
            .map { Files.readString(it).split("\n") }
            // The file may be damaged or from a version that computed other hashes
            .firstOrNull { BlockContentHasher.computeBodyHash(it, it.indices, syntax) == bodyHash }
    } catch (_: IOException) {
        null
    }

    private fun deleteOldest() {
        val files = filesIn(directory)
        if (files.size > MAX_COPIES) files.sortedBy { it.getLastModifiedTime() }.dropLast(MAX_COPIES).forEach(Files::deleteIfExists)
    }

    private fun filesIn(directory: Path): List<Path> = Files.list(directory).use { it.toList() }

    private fun nameOf(key: String?, bodyHash: String): String = "${key?.let(BlockIdentityKey::summaryHashOf).orEmpty()}-$bodyHash.txt"

    companion object {
        private const val MAX_COPIES = 500
        private const val MAX_SIZE = 100_000

        /**
         * Finds the descriptions that did match their code in the [former] version of a file, but have other code or none in the
         * [current] one. Takes the judgements of both by identity key and returns the keys.
         *
         * It does not matter whether the description counts as outdated already: while somebody is typing, the block often cannot
         * be found for a moment, and by the time it is back, the former code would be gone.
         */
        fun findAbandonedCode(former: Map<String, Judgement>, current: Map<String, Judgement>): Set<String> {
            val descriptions = current.keys.mapTo(HashSet(), BlockIdentityKey::siblingKeyOf)
            val newlyDescribed = (current - former.keys).values.filter { it.status != FreshnessStatus.STALE }.mapTo(HashSet()) { it.bodyHash }
            return former.filter { (key, last) ->
                // Otherwise there would be a copy for every pause while typing a description
                val isReworded = BlockIdentityKey.siblingKeyOf(key) !in descriptions && last.bodyHash in newlyDescribed
                last.status == FreshnessStatus.FRESH && current[key]?.bodyHash != last.bodyHash && !isReworded
            }.keys
        }
    }
}
