package com.semanticunderstanding.core.freshness

/**
 * A description whose block cannot be found because its code is incomplete for the moment.
 *
 * @property known What is known about it. The text may be only a part of the comment.
 * @property siblingKey Name and wording, see [BlockIdentityKey.siblingKeyOf], `null` if the block has never been found.
 * @property count How many comments with this text describe no block of this name. As soon as there are fewer, it has
 *   reappeared.
 */
data class HiddenDescription(val known: KnownDescription, val siblingKey: String?, val count: Int)

/**
 * Keeps track of the hidden descriptions of a file. Their comments are still there.
 *
 * @param hidden Those of the last version of the file.
 * @param lines Lines of the file.
 * @param found Descriptions of all blocks of the file.
 */
internal class HiddenDescriptions(
    private var hidden: List<HiddenDescription>,
    lines: List<String>,
    private val found: List<BlockDescription>,
) {
    private val file = lines.joinToString("\n") { it.trim() }

    /** Adds what is [known] about the description with the given identity [key], which was removed or is hidden now. */
    fun add(key: String, known: KnownDescription) {
        hidden += HiddenDescription(known, BlockIdentityKey.siblingKeyOf(key), count = 0)
    }

    /**
     * Returns what is known about a new [description] if it was hidden until now, but only once.
     *
     * @param known What is known about it anyway. Otherwise, it could be any of those with the same text.
     */
    fun take(description: BlockDescription, known: KnownDescription? = null): KnownDescription? {
        val candidates = hidden.filter { isSame(it, description) }
        val taken = candidates.firstOrNull { known == null || it.known.verifiedHash == known.verifiedHash }
        if (taken == null || count(taken) >= taken.count) return null
        hidden = hidden.filter { it !== taken }.map { if (it in candidates) it.copy(count = it.count - 1) else it }
        return taken.known
    }

    /** Those that are hidden in the current version of the file. */
    fun remaining(): List<HiddenDescription> = hidden.map { it.copy(count = count(it)) }.filter { it.count > 0 }

    private fun count(hidden: HiddenDescription): Int {
        val text = hidden.known.text
        return if (text.isEmpty()) 0 else countLines(file, text) - found.count { isSame(hidden, it) }
    }

    private fun isSame(hidden: HiddenDescription, description: BlockDescription): Boolean {
        val siblingKey = BlockIdentityKey.siblingKeyOf(description.key)
        return (hidden.siblingKey ?: siblingKey) == siblingKey && countLines(description.commentText, hidden.known.text) > 0
    }

    /** How often [text] contains the given [lines]. */
    private fun countLines(text: String, lines: String): Int = "\n$text\n".split("\n$lines\n").size - 1
}
