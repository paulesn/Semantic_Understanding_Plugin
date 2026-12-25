package com.semanticunderstanding.core.editor

import com.semanticunderstanding.core.blocks.SemanticBlock
import com.semanticunderstanding.core.blocks.SemanticBlockKind
import com.semanticunderstanding.core.freshness.BlockContentHasher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FoldStatePersistenceServiceTest {

    @Test
    fun persistsAndRestoresCollapsedBlocksEvenAfterLineShifts() {
        val service = FoldStatePersistenceService()
        val fileKey = "src/main.rs"

        val initialBlocks = listOf(
            SemanticBlock(0, 8, "Loads config", "", SemanticBlockKind.FUNCTION, 0, symbolName = "load_config"),
            SemanticBlock(10, 20, "Runs server", "", SemanticBlockKind.FUNCTION, 0, symbolName = "run_server"),
        )

        // Collapse only `run_server`
        val keyToSave = BlockContentHasher.computeIdentityKeys(fileKey, initialBlocks)[1].toStorageKey()
        service.setCollapsedKeys(fileKey, setOf(keyToSave))

        // Simulate reopening after 5 import lines were added at the top of the file
        val shiftedBlocks = listOf(
            SemanticBlock(5, 13, "Loads config", "", SemanticBlockKind.FUNCTION, 0, symbolName = "load_config"),
            SemanticBlock(15, 25, "Runs server", "", SemanticBlockKind.FUNCTION, 0, symbolName = "run_server"),
        )
        val restored = FoldStatePersistenceService.resolveCollapsedRanges(
            relativeFilePath = fileKey,
            blocks = shiftedBlocks,
            savedKeys = service.getCollapsedKeys(fileKey),
        )
        assertEquals(setOf(15 to 25), restored)
    }

    @Test
    fun clearingCollapsedKeysRemovesFileEntryFromState() {
        val service = FoldStatePersistenceService()
        service.setCollapsedKeys("src/lib.rs", setOf("src/lib.rs::foo::abc::0"))
        assertEquals(1, service.state.collapsedKeysByFile.size)

        service.setCollapsedKeys("src/lib.rs", emptySet())
        assertTrue(service.state.collapsedKeysByFile.isEmpty())
    }

    @Test
    fun resolvesRelativePathsCleanly() {
        assertEquals(
            "src/app/Main.kt",
            FoldStatePersistenceService.resolveRelativePath("/repo/my-app", "/repo/my-app/src/app/Main.kt"),
        )
    }
}
