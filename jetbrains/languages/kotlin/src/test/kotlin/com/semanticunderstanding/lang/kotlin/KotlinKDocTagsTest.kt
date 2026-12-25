package com.semanticunderstanding.lang.kotlin

import org.junit.Assert.assertEquals
import org.junit.Test

class KotlinKDocTagsTest {

    @Test
    fun formatsEveryDescriptiveTagInSourceOrder() {
        val kdoc = """
            /**
             * Prose is the card's description, not a fact.
             *
             * @param id the user id
             * @property name display name
             * @return the user
             * @throws NotFoundException if there is none
             * @exception IOException on network errors
             */
        """.trimIndent()

        assertEquals(
            listOf(
                "Parameter id: the user id",
                "Property name: display name",
                "Returns the user",
                "Throws NotFoundException: if there is none",
                "Throws IOException: on network errors",
            ),
            KotlinKDocTags.parse(kdoc),
        )
    }

    @Test
    fun joinsContinuationLinesUntilTheNextTag() {
        val kdoc = """
            /**
             * @param id the user id,
             *   as issued by the server
             *
             * @return the user
             */
        """.trimIndent()

        assertEquals(listOf("Parameter id: the user id, as issued by the server", "Returns the user"), KotlinKDocTags.parse(kdoc))
    }

    @Test
    fun skipsOtherTagsTogetherWithTheirText() {
        val kdoc = """
            /**
             * @see Repository
             * for details
             * @param id the user id
             * @since 1.2
             */
        """.trimIndent()

        assertEquals(listOf("Parameter id: the user id"), KotlinKDocTags.parse(kdoc))
    }

    @Test
    fun acceptsBracketedSubjectsMissingTextAndSingleLineComments() {
        assertEquals(listOf("Parameter id: the user id"), KotlinKDocTags.parse("/** @param[id] the user id */"))
        assertEquals(listOf("Throws IOException"), KotlinKDocTags.parse("/** @throws IOException */"))
        assertEquals(emptyList<String>(), KotlinKDocTags.parse("/** @return */"))
        assertEquals(emptyList<String>(), KotlinKDocTags.parse("/** Mentions user@param in prose. */"))
    }
}
