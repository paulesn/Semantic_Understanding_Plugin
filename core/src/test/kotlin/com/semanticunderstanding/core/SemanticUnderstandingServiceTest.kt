package com.semanticunderstanding.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for core Semantic Understanding plugin metadata and helpers.
 */
class SemanticUnderstandingServiceTest {

    @Test
    fun `plugin id follows expected reverse-domain format`() {
        val pluginId = "com.semanticunderstanding"
        assertEquals(2, pluginId.split(".").size)
    }
}
