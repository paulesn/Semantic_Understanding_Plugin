package com.semanticunderstanding.core.freshness

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import java.time.Instant

/**
 * Persisted hash record for a single semantic block.
 */
data class StoredBlockHash(
    val bodyHash: String,
    val updatedAtEpochSec: Long,
)

/** Modifies the entries by identity key and returns whether that had an effect. */
private typealias Change = (entries: MutableMap<String, StoredBlockHash>) -> Boolean

/**
 * Verified code hashes of one project by identity key, persisted in its `.idea/semantic-hashes.json`.
 *
 * The file may be under version control and be changed by others at any time. It is therefore merged with the current
 * content on disk whenever new entries are written, and it is not created before there is something to write.
 *
 * Thread-safe. [refresh] and [flush] access the file, everything else answers from memory and may be used on the UI
 * thread.
 *
 * @property path Location of the file. Its directory is created if necessary, but not the project containing it.
 * @param warn Receives a message when the file cannot be read or written.
 */
class SemanticHashStore(val path: Path, private val warn: (String) -> Unit) {

    /** Identifies one version of the file. */
    private data class FileVersion(val key: Any?, val modifiedAt: FileTime, val size: Long)

    /** Held while accessing the file. */
    private val ioLock = Any()

    /** Guards [entries] and [unwritten]. Never held for long, as the UI thread may be waiting. */
    private val lock = Any()

    /** Content of the file with the unwritten changes. */
    private val entries = mutableMapOf<String, StoredBlockHash>()

    /** Changes since the last write, to be repeated if someone else changes the file. */
    private val unwritten = mutableListOf<Change>()

    /** Version of the file that [entries] was read from, `null` if there is none. */
    private var version: FileVersion? = null

    /** Whether the file has a content that must not be overwritten because it cannot be understood. */
    @Volatile
    var isUnreadable = false
        private set

    /** Whether the file was read, without which nothing is known about blocks not recorded yet. */
    @Volatile
    var isLoaded = false
        private set

    /** Whether entries were changed since the last write. */
    val hasUnwrittenEntries: Boolean get() = synchronized(lock) { unwritten.isNotEmpty() }

    /** Code hash against which the description with the given identity [key] was last verified. */
    fun verifiedHash(key: String): String? = synchronized(lock) { entries[key]?.bodyHash }

    /** What is recorded about the description with the given identity [key]. */
    fun entry(key: String): StoredBlockHash? = synchronized(lock) { entries[key] }

    /** All verified code hashes in the file at the relative [path] by identity key. */
    fun verifiedHashes(path: String): Map<String, String> = synchronized(lock) {
        entries.filterKeys { it.startsWith("$path::") }.mapValues { it.value.bodyHash }
    }

    /**
     * Remembers that the description with the given identity [key] matches the code hashed to [bodyHash], or forgets which
     * code it matches if that is `null`, until [flush] writes it.
     */
    fun record(key: String, bodyHash: String?) {
        if (verifiedHash(key) == bodyHash) return
        val entry = bodyHash?.let { StoredBlockHash(it, Instant.now().epochSecond) }
        change { entries ->
            val isNew = entries[key]?.bodyHash != bodyHash
            if (isNew) if (entry != null) entries[key] = entry else entries -= key
            isNew
        }
    }

    /**
     * Moves what is known about the file or directory [from] to the path [to], where it replaces what is known about files
     * that were there before. The paths are those used in identity keys.
     */
    fun rename(from: String, to: String) = change { entries ->
        val moved = takeEntries(entries, from)
        val replaced = takeEntries(entries, to)
        moved.mapKeysTo(entries) { BlockIdentityKey.renameFile(it.key, from, to) }
        moved.isNotEmpty() || replaced.isNotEmpty()
    }

    /** Removes the [entries] of [path], a file or directory, and returns them. */
    private fun takeEntries(entries: MutableMap<String, StoredBlockHash>, path: String): Map<String, StoredBlockHash> {
        val taken = entries.filterKeys { FileRenames.isWithin(BlockIdentityKey.filePathOf(it), path) }
        entries -= taken.keys
        return taken
    }

    private fun change(change: Change) = synchronized(lock) {
        // Whether it has an effect on a content that is unknown for now will only turn out later
        if (change(entries) || !isLoaded || isUnreadable) unwritten += change
    }

    /** Reads the file if that has not happened yet or it was changed by someone else, and returns whether it did. */
    fun refresh(): Boolean = synchronized(ioLock) {
        val current = versionOf(path)
        if (isLoaded && current == version) return false
        version = current
        val content = if (current == null) emptyMap() else read()
        synchronized(lock) {
            isUnreadable = content == null
            isLoaded = true
            entries.clear()
            entries += content.orEmpty()
            val changes = unwritten.toList()
            unwritten.clear()
            changes.forEach(::change)
        }
        true
    }

    /** Returns `null` if the content of the file cannot be understood. */
    private fun read(): Map<String, StoredBlockHash>? = try {
        deserialize(Files.readString(path)) ?: throw IOException("It is not valid JSON or from a newer version.")
    } catch (e: IOException) {
        warn("$path is ignored until it is repaired or deleted: $e")
        null
    }

    /**
     * Applies the changes since the last write to the current content of the file. Returns whether someone else had
     * changed the file, see [refresh].
     */
    fun flush(): Boolean = synchronized(ioLock) {
        val isChanged = refresh()
        if (!isUnreadable) writeChanges()
        isChanged
    }

    private fun writeChanges() {
        val (content, changeCount) = synchronized(lock) { entries.toMap() to unwritten.size }
        if (changeCount == 0) return
        try {
            version = replaceFile(serialize(content))
        } catch (e: IOException) {
            warn("Cannot write $path: $e")
            return
        }
        // Keeps what was changed in the meantime
        synchronized(lock) { unwritten.subList(0, changeCount).clear() }
    }

    /**
     * Replaces the file atomically, so that neither a crash nor a concurrent reader ever sees half of it, and returns
     * its new version.
     */
    private fun replaceFile(content: String): FileVersion? {
        // Does not create parents: a project directory deleted in the meantime must not come back
        if (!Files.isDirectory(path.parent)) Files.createDirectory(path.parent)
        val temporary = path.resolveSibling("${path.fileName}.${ProcessHandle.current().pid()}.tmp")
        try {
            Files.writeString(temporary, content)
            // Determined before moving, as someone else may replace the file right after that
            val newVersion = versionOf(temporary)
            try {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                return newVersion
            } catch (_: IOException) {
                // Windows refuses to replace a file that another program has open
                Files.writeString(path, content)
                return versionOf(path)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun versionOf(file: Path): FileVersion? = try {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java)
        FileVersion(attributes.fileKey(), attributes.lastModifiedTime(), attributes.size())
    } catch (_: IOException) {
        null
    }

    companion object {
        const val FILE_NAME = "semantic-hashes.json"

        /** To be raised whenever hashes of the same code change, as the recorded ones would make descriptions stale. */
        private const val FORMAT_VERSION = 2

        /** Name of the object with the entries. Version 1 used `entries`, and would not check the version of this one. */
        private const val ENTRIES = "verified"
        private val gson = GsonBuilder().setPrettyPrinting().create()

        /**
         * Serializes [map] into the JSON format stored in `.idea/semantic-hashes.json`.
         */
        fun serialize(map: Map<String, StoredBlockHash>): String {
            val root = JsonObject()
            root.addProperty("version", FORMAT_VERSION)
            val entriesObj = JsonObject()
            for ((k, v) in map.toSortedMap()) {
                val entryObj = JsonObject().apply {
                    addProperty("bodyHash", v.bodyHash)
                    addProperty("updatedAtEpochSec", v.updatedAtEpochSec)
                }
                entriesObj.add(k, entryObj)
            }
            root.add(ENTRIES, entriesObj)
            return gson.toJson(root) + "\n"
        }

        /**
         * Deserializes `.idea/semantic-hashes.json` content into a map of storage keys to [StoredBlockHash], skipping
         * malformed entries and those of older versions, whose hashes were computed differently. Returns `null` if it
         * cannot be understood, e.g. because it contains merge conflict markers or was written by a newer version.
         */
        fun deserialize(jsonText: String): Map<String, StoredBlockHash>? {
            val root = parseStrictly(jsonText) ?: return null
            val version = numberIn(root, "version")
            if (version > FORMAT_VERSION) return null
            val entries = (root[ENTRIES] as? JsonObject).takeIf { version == FORMAT_VERSION.toDouble() }
            val result = LinkedHashMap<String, StoredBlockHash>()
            for ((key, entry) in entries?.entrySet().orEmpty()) {
                val fields = entry as? JsonObject ?: continue
                val bodyHash = (fields["bodyHash"] as? JsonPrimitive)?.takeIf { it.isString }?.asString.orEmpty()
                val updatedAt = numberIn(fields, "updatedAtEpochSec").toLong()
                if (bodyHash.isNotBlank()) result[key] = StoredBlockHash(bodyHash, updatedAt)
            }
            return result
        }

        private fun numberIn(json: JsonObject, name: String): Double =
            (json[name] as? JsonPrimitive)?.takeIf { it.isNumber }?.asDouble ?: 0.0

        /** The object [json] consists of. Gson would by default also accept much that is no JSON. */
        private fun parseStrictly(json: String): JsonObject? = try {
            val reader = JsonReader(StringReader(json)).apply { strictness = Strictness.STRICT }
            (JsonParser.parseReader(reader) as? JsonObject)?.takeIf { reader.peek() == JsonToken.END_DOCUMENT }
        } catch (_: JsonParseException) {
            null
        } catch (_: IOException) {
            null
        }
    }
}
