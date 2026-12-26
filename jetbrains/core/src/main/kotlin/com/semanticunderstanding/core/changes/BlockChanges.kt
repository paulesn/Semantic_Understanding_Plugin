package com.semanticunderstanding.core.changes

import com.semanticunderstanding.core.blocks.SemanticBlock

/**
 * What has become of the blocks of a file.
 *
 * @property changed Blocks that were added or changed, and all blocks around them.
 * @property cards Unchanged blocks that can be shown as cards without hiding a change.
 * @property openLines Lines on which something has changed, including all lines of the [changed] blocks that are not in one of
 *   the [cards]. If lines were deleted, these are the ones that were next to them.
 * @property changeCount Number of the [changed] blocks that are not only changed because of a block inside of them.
 * @property isOtherCodeChanged Whether code outside of all blocks has changed.
 * @property removed Names of the functions and types that are not in the file anymore, except for those inside of one that is
 *   not either.
 * @property isRearranged Whether unchanged blocks are in another order, or blocks without a name are gone, which nothing else
 *   tells.
 */
class BlockChanges internal constructor(
    val changed: List<SemanticBlock>,
    val cards: List<SemanticBlock>,
    val openLines: List<Int>,
    val changeCount: Int,
    val isOtherCodeChanged: Boolean,
    val removed: List<String>,
    val isRearranged: Boolean,
) {

    /**
     * Tells the user what changes there were since the former version. Nothing in the editor shows what is not there anymore, so
     * this has to mention it.
     *
     * @param base Completes "since", for example `the last commit`.
     */
    fun describe(base: String): String {
        val blocks = if (changeCount == 1) "1 block" else "$changeCount blocks"
        val what = when {
            changeCount > 0 && isOtherCodeChanged -> "$blocks and other code changed"
            changeCount > 0 -> "$blocks changed"
            isOtherCodeChanged -> "Code outside of blocks changed"
            else -> "No block changed"
        }
        val sentences = mutableListOf("$what since $base.")
        if (removed.isNotEmpty()) {
            val names = if (removed.size > MAX_NAMES) removed.take(MAX_NAMES - 1) + "${removed.size - MAX_NAMES + 1} more" else removed
            val list = if (names.size > 1) "${names.dropLast(1).joinToString(", ")} and ${names.last()}" else names.single()
            sentences += "Removed: $list."
        }
        if (isRearranged) {
            sentences += "${if (changeCount > 0 || removed.isNotEmpty()) "Other" else "Some"} blocks were moved or removed."
        }
        return sentences.joinToString(" ")
    }

    private companion object {
        /** Up to this number of removed functions and types, all of them are named in the message. */
        const val MAX_NAMES = 4
    }
}
