package com.semanticunderstanding.core.freshness

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Tests [SemanticHashStore] and its file format. */
class SemanticHashStoreTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var path: Path
    private lateinit var store: SemanticHashStore
    private val warnings = mutableListOf<String>()

    @Before
    fun setUp() {
        path = temporaryFolder.newFolder("project").toPath().resolve(".idea").resolve(SemanticHashStore.FILE_NAME)
        store = SemanticHashStore(path, warnings::add)
    }

    @Test
    fun `serializes and deserializes hash store entries round-trip`() {
        val input = mapOf(
            KEY to StoredBlockHash("9f8e7d6c5b4a", 1797800000L),
            OTHER_KEY to StoredBlockHash("abcdef123456", 1797800123L),
        )

        val json = SemanticHashStore.serialize(input)
        val restored = SemanticHashStore.deserialize(json)

        assertEquals(input, restored)
    }

    @Test
    fun `skips malformed entries and rejects other files`() {
        val json = """{"version":2,"verified":{"a":{"bodyHash":"1"},"b":{"bodyHash":" "},"c":3,"d":{"updatedAtEpochSec":1}}}"""
        assertEquals(mapOf("a" to StoredBlockHash("1", 0)), SemanticHashStore.deserialize(json))
        assertEquals(emptyMap<String, StoredBlockHash>(), SemanticHashStore.deserialize("{}"))
        for (other in listOf("", "[]", "<<<<<<< HEAD\n{}", "{}\n=======\n{}", "{\"verified\":{\n<<<<<<< HEAD\n}}", "{verified:{}}")) {
            assertNull(other, SemanticHashStore.deserialize(other))
        }
    }

    @Test
    fun `entries of older versions count as not recorded, and newer files are not understood`() {
        val entries = """{"a":{"bodyHash":"1"}}"""
        assertEquals(emptyMap<String, StoredBlockHash>(), SemanticHashStore.deserialize("""{"version":1,"entries":$entries}"""))
        assertEquals(emptyMap<String, StoredBlockHash>(), SemanticHashStore.deserialize("""{"version":1,"verified":$entries}"""))
        assertNull(SemanticHashStore.deserialize("""{"version":3,"verified":$entries}"""))
        // Version 1 read these regardless of the version
        assertFalse("entries" in SemanticHashStore.serialize(emptyMap()))
    }

    @Test
    fun `replaces a file of an older version`() {
        path.parent.createDirectory()
        val old = """{"version":1,"entries":{"a":{"bodyHash":"1","updatedAtEpochSec":5}}}"""
        path.writeText(old)
        store.flush()
        assertNull(store.verifiedHash("a"))
        assertEquals("Nothing was recorded", old, path.readText())
        store.record(KEY, "one")
        store.flush()
        assertEquals(mapOf(KEY to "one"), hashesOnDisk())
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `never overwrites a file of a newer version`() {
        path.parent.createDirectory()
        val newer = """{"version":3,"verified":{}}"""
        path.writeText(newer)
        store.record(KEY, "one")
        store.flush()
        assertEquals(newer, path.readText())
        assertTrue(warnings.single().contains("newer version"))
    }

    @Test
    fun `creates the file only when there is something to store`() {
        assertFalse(store.isLoaded)
        store.flush()
        assertTrue(store.isLoaded)
        assertNull(store.verifiedHash(KEY))
        assertFalse(path.parent.exists())

        store.record(KEY, "one")
        assertEquals("one", store.verifiedHash(KEY))
        store.flush()
        assertFalse(store.hasUnwrittenEntries)
        assertEquals(mapOf(KEY to "one"), hashesOnDisk())
        assertEquals("No temporary file is left behind", listOf(path.name), path.parent.listDirectoryEntries().map { it.name })
        assertEquals("one", SemanticHashStore(path, warnings::add).apply { refresh() }.verifiedHash(KEY))
        assertEquals(emptyList<String>(), warnings)
    }

    @Test
    fun `lists and forgets entries of a file`() {
        store.record("a.rs::f::1#0", "one")
        store.record("a.rs::f::1#1", "two")
        store.record("a.rs2::f::1#0", "three")
        assertEquals(mapOf("a.rs::f::1#0" to "one", "a.rs::f::1#1" to "two"), store.verifiedHashes("a.rs"))
        store.flush()
        store.record("a.rs::f::1#0", null)
        store.record("a.rs::g::1#0", null)
        assertEquals(mapOf("a.rs::f::1#1" to "two"), store.verifiedHashes("a.rs"))
        store.flush()
        assertEquals(mapOf("a.rs2::f::1#0" to "three", "a.rs::f::1#1" to "two"), hashesOnDisk())
    }

    @Test
    fun `merges with entries written by others`() {
        store.record(KEY, "one")
        store.flush()
        val theirs = StoredBlockHash("theirs", 5)
        path.writeText(SemanticHashStore.serialize(mapOf(OTHER_KEY to theirs)))
        store.record(KEY, "two")
        assertTrue("The file was changed by someone else", store.flush())
        val entries = SemanticHashStore.deserialize(path.readText())!!
        assertEquals(theirs, entries[OTHER_KEY])
        assertEquals("two", entries[KEY]?.bodyHash)
        assertFalse(store.flush())
    }

    @Test
    fun `leaves entries alone that others have verified against the same code`() {
        path.parent.createDirectory()
        val content = SemanticHashStore.serialize(mapOf(KEY to StoredBlockHash("one", 5)))
        path.writeText(content)
        // Recorded before the file was read
        store.record(KEY, "one")
        store.flush()
        assertEquals(content, path.readText())
        assertFalse(store.hasUnwrittenEntries)
    }

    @Test
    fun `notices changes made by others`() {
        assertTrue("The first time, everything is new", store.refresh())
        assertFalse(store.refresh())
        path.parent.createDirectory()
        path.writeText(SemanticHashStore.serialize(mapOf(KEY to StoredBlockHash("theirs", 5))))
        assertTrue(store.refresh())
        assertFalse(store.refresh())
        assertEquals("theirs", store.verifiedHash(KEY))
        path.deleteExisting()
        assertTrue(store.refresh())
        assertNull(store.verifiedHash(KEY))
    }

    @Test
    fun `never overwrites a file it does not understand`() {
        path.parent.createDirectory()
        path.writeText("<<<<<<< HEAD")
        store.record(KEY, "one")
        store.flush()
        store.flush()
        assertEquals("<<<<<<< HEAD", path.readText())
        assertEquals("one", store.verifiedHash(KEY))
        assertEquals(1, warnings.size)

        path.writeText(SemanticHashStore.serialize(emptyMap()))
        store.flush()
        assertEquals(mapOf(KEY to "one"), hashesOnDisk())
    }

    @Test
    fun `reports failures and keeps the entries`() {
        path.parent.parent.deleteExisting()
        store.record(KEY, "one")
        store.flush()
        assertTrue(warnings.single().startsWith("Cannot write"))
        assertFalse("A deleted project directory must not come back", path.parent.parent.exists())
        assertEquals("one", store.verifiedHash(KEY))
        assertTrue(store.hasUnwrittenEntries)
    }

    @Test
    fun `entries follow renamed files and directories`() {
        store.refresh()
        store.record("src/a.rs::f::1#0", "one")
        store.record("src/a.rs::f::1#1", "two")
        store.record("src/a.rs2::f::1#0", "three")
        store.record("b.rs::f::1#0", "replaced")
        store.record("b.rs::g::1#0", "replaced")
        store.flush()
        store.rename("src/a.rs", "b.rs")
        assertNull(store.verifiedHash("src/a.rs::f::1#0"))
        assertNull(store.verifiedHash("b.rs::g::1#0"))
        store.rename("src", "lib/x")
        store.flush()
        assertEquals(mapOf("b.rs::f::1#0" to "one", "b.rs::f::1#1" to "two", "lib/x/a.rs2::f::1#0" to "three"), hashesOnDisk())
        assertFalse(store.hasUnwrittenEntries)
    }

    @Test
    fun `renaming files nothing is known about writes nothing`() {
        store.rename("a.rs", "b.rs")
        store.flush()
        store.rename("a.rs", "b.rs")
        assertFalse(store.hasUnwrittenEntries)
        assertFalse(path.exists())
    }

    @Test
    fun `renames also apply to entries read later`() {
        val entries = SemanticHashStore.serialize(mapOf("a.rs::f::1#0" to StoredBlockHash("theirs", 5)))
        path.parent.createDirectory()
        path.writeText("<<<<<<< HEAD\n$entries")
        store.rename("a.rs", "b.rs")
        store.record("b.rs::g::1#0", "mine")
        store.flush()
        store.rename("b.rs", "c.rs")
        path.writeText(entries)
        store.flush()
        assertEquals(mapOf("c.rs::f::1#0" to "theirs", "c.rs::g::1#0" to "mine"), hashesOnDisk())
    }

    private fun hashesOnDisk(): Map<String, String> =
        SemanticHashStore.deserialize(path.readText())!!.mapValues { it.value.bodyHash }

    private companion object {
        const val KEY = "src/main.rs::find_qasm_files::a1b2c3d4e5f6#0"
        const val OTHER_KEY = "src/lib.rs::STEP::112233445566#1"
    }
}
