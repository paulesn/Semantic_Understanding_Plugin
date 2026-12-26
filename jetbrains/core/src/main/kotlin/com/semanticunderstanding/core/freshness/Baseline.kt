package com.semanticunderstanding.core.freshness

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.git.FileVersion
import com.semanticunderstanding.core.lang.CommentSyntax

/** The code that an outdated description did match. */
sealed interface Baseline {

    /**
     * Somebody has verified the description.
     *
     * @property bodyHash Hash of the code back then.
     * @property time When that was recorded, in seconds since the epoch, or `null` if it is not stored yet.
     */
    data class Verified(val bodyHash: String, val time: Long?) : Baseline

    /**
     * Nobody has, but its lines are older than the code. So it is about the code of the commit in which it was written.
     *
     * @property time When the author of that commit has made it, in seconds since the epoch.
     */
    data class Written(val time: Long) : Baseline
}

/**
 * A block whose description is outdated.
 *
 * @property key Its identity key without the path of the file.
 * @property code Its current lines.
 */
class OutdatedBlock(val key: String, val code: List<String>)

/** Looks for the code of a [Baseline] in the history of a file. */
object BaselineSearch {

    /**
     * Sorts [versions] of a file by how likely they contain the code of [baseline], and leaves out those that cannot.
     *
     * Verified code was in the working tree at the recorded time. So it is probably that of the last commit before, or of the
     * next one if it was not committed yet.
     */
    fun versionsToSearch(versions: List<FileVersion>, baseline: Baseline): List<FileVersion> {
        val newestFirst = versions.sortedByDescending { it.time }
        val sorted = when (baseline) {
            // Of several commits in the same second, the first one with the description is the one in which it was written
            is Baseline.Written -> newestFirst.filter { it.time == baseline.time }.asReversed()
            is Baseline.Verified -> {
                val (before, others) = newestFirst.partition { it.time <= (baseline.time ?: Long.MAX_VALUE) }
                val after = others.asReversed()
                (0 until maxOf(before.size, after.size)).flatMap { listOfNotNull(before.getOrNull(it), after.getOrNull(it)) }
            }
        }
        // Merges and reverted changes lead to the same content again
        return sorted.distinctBy { it.blob }
    }

    /**
     * Finds the block that the description of [outdated] did match in a former version of the file.
     *
     * @param lines Lines of that version.
     * @param blocks All of its blocks.
     */
    fun findFormerBlock(
        lines: List<String>,
        blocks: List<SemanticBlock>,
        syntax: CommentSyntax,
        baseline: Baseline,
        outdated: OutdatedBlock,
    ): SemanticBlock? {
        val collapsible = blocks.filter { it.startLine < it.endLine }
        val keys = BlockContentHasher.computeIdentityKeys("", collapsible).map { it.toStorageKey() }
        val candidates = collapsible.zip(keys)
        val siblings = candidates.filter { (_, key) -> BlockIdentityKey.siblingKeyOf(key) == BlockIdentityKey.siblingKeyOf(outdated.key) }
        if (baseline is Baseline.Verified) {
            // The code decides, whatever its description was back then
            fun isVerified(block: SemanticBlock) = BlockContentHasher.computeBlockBodyHash(block, lines, syntax) == baseline.bodyHash
            return (siblings.firstOrNull { isVerified(it.first) } ?: candidates.firstOrNull { isVerified(it.first) })?.first
        }
        // The block may have got another name since
        val summaryHash = BlockIdentityKey.summaryHashOf(outdated.key)
        return siblings.ifEmpty { candidates.filter { (_, key) -> BlockIdentityKey.summaryHashOf(key) == summaryHash } }
            .filter { (block, _) -> block.hasExplicitDescription }
            // Nothing but the code and the order tells apart several blocks with the same description
            .sortedByDescending { (_, key) -> key == outdated.key }
            .maxByOrNull { (block, _) -> countCommonLines(lines.subList(block.startLine, block.endLine + 1), outdated.code) }
            ?.first
    }

    /** How many of the lines occur in both texts, no matter how they are indented. */
    private fun countCommonLines(a: List<String>, b: List<String>): Int {
        val counts = a.groupingBy { it.trim() }.eachCountTo(HashMap())
        return b.map { it.trim() }.count { line ->
            val count = counts[line] ?: 0
            counts[line] = count - 1
            line.isNotEmpty() && count > 0
        }
    }

    /** The [lines] of a file with the [code] of a block in the place of those in [range]. */
    fun withFormerCode(lines: List<String>, range: IntRange, code: List<String>): List<String> =
        lines.take(range.first) + code + lines.drop(range.last + 1)
}
