package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Document
import com.semanticunderstanding.core.blocks.SemanticBlock

/**
 * Remembers the collapsed blocks of one editor while its text is being edited.
 *
 * Code that is being typed often breaks the syntax of everything below it, or turns it into a comment. The blocks there
 * cannot be found until it is complete, but the user has not expanded them.
 */
internal class CardMemory(private val document: Document) {

    /**
     * @property key Identity of the block within its file, see [com.semanticunderstanding.core.freshness.BlockIdentityKey].
     * @property codeHash `null` if the code is not known, because the block was collapsed in an earlier session.
     * @property isEdited Whether the block has been found with other code since it was lost.
     */
    private class Card(val key: String, val codeHash: Int?, var isEdited: Boolean = false)

    private val cards = LinkedHashMap<CustomFoldRegion, Card>()

    /** Collapsed blocks that are not in the text anymore, and neither is a copy of them. */
    private var lost: List<Card> = emptyList()

    /** All blocks found by the last analysis. */
    private var present: Set<String> = emptySet()
    private var isIncomplete = false

    /** Text of the file without whitespace when it was opened, and at the last analysis, as long as blocks are awaited. */
    private var openedCode = ""
    private var analyzedCode = ""

    /** Whether there is nothing an analysis could change. */
    val isEmpty: Boolean get() = cards.isEmpty() && lost.isEmpty()

    /** Whether an edit has removed cards since the last analysis, some of which may return with it. */
    val hasDeletedCards: Boolean get() = cards.keys.any { !it.isValid }

    /** Blocks to be collapsed when the file is opened again. */
    val collapsedKeys: Set<String>
        get() = (cards.values + if (isIncomplete) lost.filterNot { it.isEdited } else emptyList()).mapTo(LinkedHashSet()) { it.key }

    /**
     * Whether [region] has got another block, because its own was moved to another place of the text without it. Some
     * actions do that, such as "Move Statement" in Python.
     *
     * @param blocks All blocks found by a new analysis by their keys.
     */
    fun hasLostItsBlock(region: CustomFoldRegion, blocks: Map<String, SemanticBlock>): Boolean {
        val card = cards[region] ?: return false
        val block = blocks[card.key] ?: return false
        return hashOfCode(region) != card.codeHash && hashOfCode(block) == card.codeHash
    }

    /**
     * Finds out what happened to collapsed blocks.
     *
     * @param blocks All blocks found by a new analysis by their keys.
     * @param missing Cards whose block is not among them, or that have [lost it][hasLostItsBlock].
     * @param hasErrors Whether the text could only be parsed in part.
     */
    fun onAnalyzed(blocks: Map<String, SemanticBlock>, missing: List<CustomFoldRegion>, hasErrors: () -> Boolean): Outcome {
        val deleted = cards.filterKeys { !it.isValid }.values
        isIncomplete = (missing.isNotEmpty() || deleted.isNotEmpty() || lost.isNotEmpty()) && hasErrors()
        val kept = keepable(missing, isIncomplete)
        val vanished = deleted + (missing - kept).mapNotNull(cards::get)
        val returned = if (lost.isEmpty() && vanished.isEmpty()) emptySet() else findReturned(blocks, vanished)
        present = blocks.keys
        return Outcome(kept, returned)
    }

    /** Looks for the [lost] cards and for those that [vanished] since, although their block may still be there. */
    private fun findReturned(blocks: Map<String, SemanticBlock>, vanished: List<Card>): Set<String> {
        val keysByLabel = blocks.keys.groupBy(::labelOf)
        val hashes = HashMap<String, Int>()
        fun sameBlocks(card: Card): List<String> = when (card.codeHash) {
            null -> listOf(card.key).filter { it in blocks && it !in present && !wasEdited(blocks.getValue(it)) }
            else -> keysByLabel[labelOf(card.key)].orEmpty()
                .filter { key -> hashes.getOrPut(key) { hashOfCode(blocks.getValue(key)) } == card.codeHash }
        }

        val returned = mutableSetOf<String>()
        val stillLost = lost.filter { card ->
            val candidates = sameBlocks(card)
            candidates.firstOrNull { it !in returned }?.let(returned::add)
            candidates.isEmpty() && (card.codeHash != null || isAwaited(card, blocks))
        }
        val labelsOfRemovedBlocks = (present - blocks.keys).mapTo(HashSet(), ::labelOf)
        val newlyLost = vanished.filter { card ->
            val candidates = sameBlocks(card)
            // If a block with the same label is gone, this may be an expanded copy of the one that was collapsed
            if (card.key in candidates && labelOf(card.key) !in labelsOfRemovedBlocks) returned.add(card.key)
            candidates.isEmpty()
        }
        lost = (stillLost + newlyLost).takeLast(MAX_LOST)
        lost.filter { it.key in blocks }.forEach { it.isEdited = true }
        if (lost.any { it.codeHash == null }) analyzedCode = codeOf(0, document.textLength)
        return returned
    }

    /** Whether the block of [card] is still hidden by syntax errors. A file without any blocks is not in its usual state either. */
    private fun isAwaited(card: Card, blocks: Map<String, SemanticBlock>): Boolean =
        blocks.isEmpty() || isIncomplete && card.key !in blocks

    /** Whether [block] has been edited since the file was opened, unless that has just completed it. */
    private fun wasEdited(block: SemanticBlock): Boolean {
        val code = codeOf(document.getLineStartOffset(block.startLine), document.getLineEndOffset(block.endLine))
        return code !in openedCode && code in analyzedCode
    }

    /** Returns those of the cards without a block that stay: the ones for untouched code while the text [hasErrors]. */
    fun keepable(missing: List<CustomFoldRegion>, hasErrors: Boolean): Set<CustomFoldRegion> =
        if (hasErrors) missing.filterTo(HashSet()) { cards[it]?.codeHash == hashOfCode(it) } else emptySet()

    /**
     * Takes note of all current cards. Others are forgotten, so an analysis has to come first if it [hasDeletedCards].
     *
     * @param keys The block each of them stands for, or `null` to leave it as it was if that cannot be found at the moment.
     * @param allKeys The keys of all blocks, not needed without any cards.
     */
    fun record(keys: Map<CustomFoldRegion, String?>, allKeys: Set<String>) {
        if (keys.isNotEmpty()) present = allKeys
        val current = keys.mapNotNull { (region, key) ->
            (key?.let { Card(it, hashOfCode(region)) } ?: cards[region])?.let { region to it }
        }
        cards.clear()
        cards.putAll(current)
    }

    /** Takes note of cards that were expanded. */
    fun forget(expanded: List<CustomFoldRegion>) {
        cards.keys.removeAll(expanded.toSet())
    }

    /** Waits for blocks that were collapsed when the file was closed, but cannot be found because of syntax errors. */
    fun awaitBlocks(keys: Set<String>) {
        lost = lost + (keys - cards.values.map { it.key }.toSet()).map { Card(it, codeHash = null) }
        present = present - keys
        isIncomplete = true
        openedCode = codeOf(0, document.textLength)
        analyzedCode = openedCode
    }

    /** Forgets blocks that disappeared, because the user decided about the state of all blocks. */
    fun forgetLost() {
        lost = emptyList()
    }

    /** The key without its last part, the position among blocks that are the same otherwise. */
    private fun labelOf(key: String): String = key.substringBeforeLast('#')

    private fun hashOfCode(region: CustomFoldRegion): Int = hashOfCode(region.startOffset, region.endOffset)

    private fun hashOfCode(block: SemanticBlock): Int =
        hashOfCode(document.getLineStartOffset(block.startLine), document.getLineEndOffset(block.endLine))

    /** Whitespace does not count, because code is indented again where it is pasted. */
    private fun hashOfCode(startOffset: Int, endOffset: Int): Int {
        val text = document.charsSequence
        var hash = 0
        for (offset in startOffset until endOffset) {
            if (!text[offset].isWhitespace()) hash = 31 * hash + text[offset].code
        }
        return hash
    }

    private fun codeOf(startOffset: Int, endOffset: Int): String =
        document.charsSequence.subSequence(startOffset, endOffset).filterNot(Char::isWhitespace).toString()

    /**
     * @property kept Cards to be left alone although their block is missing.
     * @property returned Blocks to be collapsed again.
     */
    class Outcome(val kept: Set<CustomFoldRegion>, val returned: Set<String>)

    private companion object {
        const val MAX_LOST = 200
    }
}
