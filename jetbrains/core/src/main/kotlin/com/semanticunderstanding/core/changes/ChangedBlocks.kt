package com.semanticunderstanding.core.changes

import com.semanticunderstanding.core.blocks.SemanticBlock

/** Compares the blocks of two versions of a file. */
object ChangedBlocks {
    /** Up to this number of lines, the card of a block says less than its code, unless it has a description or a signature. */
    private const val MAX_PLAIN_LINES = 5

    /**
     * Finds out which blocks of the [current] version were not in the [former] one, or were different.
     *
     * Blocks are compared as a whole rather than line by line: a deleted annotation leaves no line behind that has changed,
     * but the block is another one without it.
     */
    fun find(former: TextVersion, current: TextVersion): BlockChanges {
        val formerCounts = former.blocks.groupingBy(former::codeOf).eachCount()
        val codes = current.blocks.map(current::codeOf)
        val counts = codes.groupingBy { it }.eachCount()

        val changed = LinkedHashSet<SemanticBlock>()
        var knownEnd = -1
        for ((block, code) in current.blocks.zip(codes)) {
            // Of several copies, nobody can tell which one is new
            if (counts.getValue(code) <= (formerCounts[code] ?: 0)) knownEnd = maxOf(knownEnd, block.endLine)
            // Blocks around this one come first, and nothing inside of an unchanged one has changed
            if (block.endLine > knownEnd) changed += block
        }

        // For example `}, |error| {` in Rust, which belongs to two blocks
        fun isEntangled(block: SemanticBlock) = changed.any { overlaps(block, it) && !contains(it, block) }
        val cards = current.blocks.filter { it !in changed && it.startLine < it.endLine && isWorthACard(it) && !isEntangled(it) }
        val hunks = Hunks.between(former.lines, current.lines)
        val owners = ownersIn(current)
        val formerOwners = ownersIn(former)
        // Without the code of the blocks inside, it shows whether a block has changed itself, also if it has only lost a line
        val ownCode = ownCodeOf(current, owners)
        val ownCounts = ownCode.values.groupingBy { it }.eachCount()
        val formerOwnCounts = ownCodeOf(former, formerOwners).values.groupingBy { it }.eachCount()
        fun isChangedItself(block: SemanticBlock) =
            ownCode.getValue(block).let { ownCounts.getValue(it) > (formerOwnCounts[it] ?: 0) }
        val missing = MissingBlocks(former, current, hunks) { it in changed }
        return BlockChanges(
            changed = changed.toList(),
            cards = cards,
            openLines = findOpenLines(hunks, current, changed, cards),
            changeCount = changed.count { block -> isChangedItself(block) || changed.none { it != block && contains(block, it) } },
            isOtherCodeChanged = hunks.any {
                null in formerOwners.subList(it.formerStart, it.formerEnd) || null in owners.subList(it.start, it.end)
            },
            removed = missing.removed,
            isRearranged = missing.isRearranged,
        )
    }

    /** Whether the card of [block] says more than its code. */
    private fun isWorthACard(block: SemanticBlock): Boolean =
        block.hasExplicitDescription || block.externalDescriptionSource != null || block.isTwoLineCard ||
            block.lineCount > MAX_PLAIN_LINES

    /** The innermost block around each of the lines that count. */
    private fun ownersIn(version: TextVersion): List<SemanticBlock?> {
        val owners = arrayOfNulls<SemanticBlock>(version.keys.size)
        // Blocks inside of others come later
        version.blocks.forEach { owners.fill(it, it.startLine, it.endLine + 1) }
        return version.lineNumbers.map { owners[it] }
    }

    /** The code directly in each block, without that of blocks inside of it. */
    private fun ownCodeOf(version: TextVersion, owners: List<SemanticBlock?>): Map<SemanticBlock, String> {
        val lines = version.lines.indices.groupBy { owners[it] }
        return version.blocks.associateWith { block -> lines[block].orEmpty().joinToString("\n") { version.lines[it] } }
    }

    /** See [BlockChanges.openLines]. */
    private fun findOpenLines(
        hunks: List<Hunk>,
        current: TextVersion,
        changed: Collection<SemanticBlock>,
        cards: List<SemanticBlock>,
    ): List<Int> {
        val isOpen = BooleanArray(current.keys.size)
        changed.forEach { isOpen.fill(true, it.startLine, it.endLine + 1) }
        for (hunk in hunks) {
            // Next to a place where lines were deleted
            val lines = if (hunk.start == hunk.end) hunk.start - 1..hunk.start else hunk.start until hunk.end
            lines.mapNotNull(current.lineNumbers::getOrNull).forEach { isOpen[it] = true }
        }
        cards.forEach { isOpen.fill(false, it.startLine, it.endLine + 1) }
        return isOpen.indices.filter { isOpen[it] }
    }

    /** Whether all lines of [inner] belong to [outer] as well. */
    private fun contains(outer: SemanticBlock, inner: SemanticBlock): Boolean =
        outer.startLine <= inner.startLine && inner.endLine <= outer.endLine

    private fun overlaps(a: SemanticBlock, b: SemanticBlock): Boolean = a.startLine <= b.endLine && b.startLine <= a.endLine
}
