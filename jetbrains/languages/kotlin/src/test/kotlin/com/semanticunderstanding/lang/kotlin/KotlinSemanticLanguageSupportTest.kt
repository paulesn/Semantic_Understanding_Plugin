package com.semanticunderstanding.lang.kotlin

import com.semanticunderstanding.core.lang.CommentSyntax
import org.junit.Assert.assertEquals
import org.junit.Test

class KotlinSemanticLanguageSupportTest {

    @Test
    fun metadataMatchesKotlin() {
        val support = KotlinSemanticLanguageSupport()
        assertEquals("kotlin", support.id)
        assertEquals("Kotlin", support.displayName)
        assertEquals(setOf("kt", "kts"), support.fileExtensions)
        assertEquals(CommentSyntax.JVM_STYLE, support.commentSyntax)
    }
}
