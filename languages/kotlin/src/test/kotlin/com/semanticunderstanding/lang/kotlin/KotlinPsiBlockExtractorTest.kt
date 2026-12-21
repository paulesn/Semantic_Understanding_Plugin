package com.semanticunderstanding.lang.kotlin

import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KotlinPsiBlockExtractorTest {

    @Test
    fun extractsKDocInsideFunctionRangeAndSkipsAnnotations() {
        val lines = """
            class PaymentProcessor {
                /**
                 * Charges the customer's active payment method.
                 * Emits a receipt event on success.
                 *
                 * @param amountCents amount in minor currency units
                 */
                @JvmOverloads
                suspend fun charge(amountCents: Long, currency: String = "EUR"): Boolean {
                    return amountCents > 0
                }
            }
        """.trimIndent().lines()

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(
            lines = lines,
            elementStartLine = 1,
            endLine = 10,
        )
        assertEquals(1, extracted.firstCommentLine)
        assertEquals(
            listOf("Charges the customer's active payment method.", "Emits a receipt event on success."),
            extracted.lines,
        )

        val header = BlockDocCommentHelper.extractDeclarationHeaderFromLines(
            lines = lines,
            elementStartLine = 1,
            endLine = 10,
        )
        assertEquals("suspend fun charge(amountCents: Long, currency: String = \"EUR\"): Boolean", header)
    }

    @Test
    fun extractsSingleLineKDocComment() {
        val lines = """
            /** Holds immutable connection settings. */
            data class EndpointConfig(
                val url: String,
                val timeoutMs: Long,
            )
        """.trimIndent().lines()

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(
            lines = lines,
            elementStartLine = 0,
            endLine = 4,
        )
        assertEquals(0, extracted.firstCommentLine)
        assertEquals(listOf("Holds immutable connection settings."), extracted.lines)
    }

    @Test
    fun languageSupportMetadataMatchesKotlin() {
        val support = KotlinSemanticLanguageSupport()
        assertEquals("kotlin", support.id)
        assertEquals("Kotlin", support.displayName)
        assertTrue("kt" in support.fileExtensions)
        assertTrue("kts" in support.fileExtensions)
    }
}
