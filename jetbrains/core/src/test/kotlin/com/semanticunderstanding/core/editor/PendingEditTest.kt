package com.semanticunderstanding.core.editor

import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.util.TextRange
import org.junit.Assert.assertEquals
import org.junit.Test

class PendingEditTest {

    private val text = "a\n\nfn {\n}\n\nb"
    private val document = DocumentImpl(text)
    private val card = TextRange(text.indexOf("fn"), text.indexOf("}") + 1)

    private fun damages(start: Int, end: Int, replacement: Replacement = Replacement.NOTHING, mayContainCards: Boolean = false) =
        PendingEdit(TextRange(start, end), replacement, mayContainCards).damages(card, document)

    @Test
    fun `edits elsewhere are harmless`() {
        assertEquals(false, damages(0, card.startOffset - 1, Replacement.TEXT))
        assertEquals(false, damages(card.endOffset + 1, text.length, Replacement.TEXT))
    }

    @Test
    fun `edits of hidden code are not`() {
        assertEquals(true, damages(card.startOffset, card.startOffset + 1))
        assertEquals(true, damages(card.endOffset - 1, text.length))
        assertEquals(true, damages(card.startOffset + 1, card.startOffset + 1, Replacement.LINE_BREAK))
    }

    @Test
    fun `lines next to the card can be removed or added but not joined with it`() {
        val blankAbove = card.startOffset - 1
        assertEquals(false, damages(blankAbove, card.startOffset))
        assertEquals(true, damages(blankAbove - 1, card.startOffset))
        assertEquals(false, damages(card.startOffset, card.startOffset, Replacement.LINE_BREAK))
        assertEquals(true, damages(card.startOffset, card.startOffset, Replacement.TEXT))

        assertEquals(false, damages(card.endOffset, card.endOffset + 1))
        assertEquals(true, damages(card.endOffset, card.endOffset + 2))
        assertEquals(false, damages(card.endOffset, card.endOffset, Replacement.LINE_BREAK))
        assertEquals(true, damages(card.endOffset, card.endOffset, Replacement.TEXT))
    }

    @Test
    fun `complete cards may be edited on purpose only`() {
        assertEquals(true, damages(0, text.length))
        assertEquals(false, damages(0, text.length, mayContainCards = true))
        assertEquals(false, damages(card.startOffset, card.endOffset, mayContainCards = true))
        assertEquals(true, damages(card.startOffset, card.endOffset - 1, mayContainCards = true))
    }

    @Test
    fun `edits touching each other are combined`() {
        fun removal(start: Int, end: Int) = PendingEdit(TextRange(start, end))
        assertEquals(listOf(removal(0, 3), removal(5, 6)), PendingEdit.combine(listOf(removal(5, 6), removal(0, 2), removal(2, 3))))
        val insertion = PendingEdit(TextRange(2, 2), Replacement.TEXT)
        assertEquals(listOf(PendingEdit(TextRange(0, 2), Replacement.TEXT)), PendingEdit.combine(listOf(removal(0, 2), insertion)))
        assertEquals(emptyList<PendingEdit>(), PendingEdit.combine(listOf(PendingEdit(TextRange(0, 0), Replacement.LINE_BREAK))))
    }
}
