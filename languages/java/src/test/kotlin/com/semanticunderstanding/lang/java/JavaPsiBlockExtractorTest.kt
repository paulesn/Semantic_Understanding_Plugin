package com.semanticunderstanding.lang.java

import com.semanticunderstanding.core.lang.BlockDocCommentHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JavaPsiBlockExtractorTest {

    @Test
    fun extractsJavaDocInsideMethodRangeAndSkipsTags() {
        val lines = """
            public class OrderService {
                /**
                 * Validates and persists an incoming order.
                 * Applies tax rules before saving.
                 *
                 * @param order the order to save
                 * @return true if persisted
                 */
                @Override
                public boolean saveOrder(Order order) {
                    return true;
                }
            }
        """.trimIndent().lines()

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(
            lines = lines,
            elementStartLine = 1,
            endLine = 11,
        )
        assertEquals(1, extracted.firstCommentLine)
        assertEquals(
            listOf("Validates and persists an incoming order.", "Applies tax rules before saving."),
            extracted.lines,
        )

        val header = BlockDocCommentHelper.extractDeclarationHeaderFromLines(
            lines = lines,
            elementStartLine = 1,
            endLine = 11,
        )
        assertEquals("public boolean saveOrder(Order order)", header)
    }

    @Test
    fun extractsLineCommentsAboveControlFlow() {
        val lines = """
            // Retry transient network failures
            try {
                send();
            } catch (IOException e) {
                log(e);
            }
        """.trimIndent().lines()

        val extracted = BlockDocCommentHelper.extractLeadingCommentsFromLines(
            lines = lines,
            elementStartLine = 1,
            endLine = 5,
        )
        assertEquals(0, extracted.firstCommentLine)
        assertEquals(listOf("Retry transient network failures"), extracted.lines)
    }

    @Test
    fun languageSupportMetadataMatchesJava() {
        val support = JavaSemanticLanguageSupport()
        assertEquals("java", support.id)
        assertEquals("Java", support.displayName)
        assertTrue("java" in support.fileExtensions)
    }
}
