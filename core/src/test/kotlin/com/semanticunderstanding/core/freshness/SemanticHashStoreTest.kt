package com.semanticunderstanding.core.freshness

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit tests for [SemanticHashStore] JSON serialization and deserialization.
 */
class SemanticHashStoreTest {

    @Test
    fun `serializes and deserializes hash store entries round-trip`() {
        val input = mapOf(
            "src/main.rs::find_qasm_files::a1b2c3d4e5f6#0" to StoredBlockHash("9f8e7d6c5b4a", 1797800000L),
            "src/lib.rs::STEP::112233445566#1" to StoredBlockHash("abcdef123456", 1797800123L),
        )

        val json = SemanticHashStore.serialize(input)
        val restored = SemanticHashStore.deserialize(json)

        assertEquals(input, restored)
    }
}
