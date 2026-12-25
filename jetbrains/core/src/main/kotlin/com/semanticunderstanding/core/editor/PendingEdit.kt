package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.Document
import com.intellij.openapi.util.TextRange
import com.intellij.util.DocumentUtil

/** What an edit puts in place of the text it removes. */
internal enum class Replacement { NOTHING, LINE_BREAK, TEXT }

/**
 * An edit a key is about to make.
 *
 * @property range The text to be removed or changed; empty for a mere insertion.
 * @property mayContainCards Whether cards completely inside of [range] are meant to be edited, because the user selected
 *   them, or because they are moved as a whole.
 */
internal data class PendingEdit(
    val range: TextRange,
    val replacement: Replacement = Replacement.NOTHING,
    val mayContainCards: Boolean = false,
) {

    /**
     * Whether the edit removes or changes code hidden by a card spanning [card], which consists of complete lines of
     * [document]. That includes joining the first or last hidden line with the one next to it.
     */
    fun damages(card: TextRange, document: Document): Boolean = when {
        range.endOffset < card.startOffset || range.startOffset > card.endOffset -> false
        mayContainCards && range.contains(card) -> false
        range.endOffset == card.startOffset -> joinsLines(DocumentUtil.isAtLineStart(range.startOffset, document))
        range.startOffset == card.endOffset -> joinsLines(DocumentUtil.isAtLineEnd(range.endOffset, document))
        else -> true
    }

    private fun joinsLines(removesWholeLines: Boolean): Boolean = when (replacement) {
        Replacement.NOTHING -> !removesWholeLines
        Replacement.LINE_BREAK -> false
        Replacement.TEXT -> true
    }

    companion object {
        /** Combines edits of several carets that touch each other, as together they can join lines that each of them spares. */
        fun combine(edits: List<PendingEdit>): List<PendingEdit> {
            val combined = mutableListOf<PendingEdit>()
            for (edit in edits.filter { it.replacement != Replacement.LINE_BREAK }.sortedBy { it.range.startOffset }) {
                val last = combined.lastOrNull()
                if (last == null || last.range.endOffset < edit.range.startOffset) {
                    combined += edit
                    continue
                }
                combined[combined.lastIndex] = PendingEdit(
                    range = last.range.union(edit.range),
                    replacement = maxOf(last.replacement, edit.replacement),
                    mayContainCards = last.mayContainCards || edit.mayContainCards,
                )
            }
            return combined
        }
    }
}
