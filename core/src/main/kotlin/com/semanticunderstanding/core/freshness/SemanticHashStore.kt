package com.semanticunderstanding.core.freshness

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/**
 * Persisted hash record for a single semantic block.
 */
data class StoredBlockHash(
    val bodyHash: String,
    val updatedAtEpochSec: Long,
)

/**
 * Project-level JSON store persisting verified normalized body hashes in
 * `<project>/.idea/semantic-hashes.json`.
 */
@Service(Service.Level.PROJECT)
class SemanticHashStore(private val project: Project) {

    private val entries = ConcurrentHashMap<String, StoredBlockHash>()
    @Volatile
    private var loaded = false
    private val ioLock = Any()

    /**
     * Returns the last verified normalized body hash for [key], or `null` if none is stored yet.
     */
    fun getExpectedBodyHash(key: BlockIdentityKey): String? {
        ensureLoaded()
        return entries[key.toStorageKey()]?.bodyHash
    }

    /**
     * Records [bodyHash] as the verified fresh hash for [key] and flushes asynchronously to disk.
     */
    fun markFresh(key: BlockIdentityKey, bodyHash: String) {
        ensureLoaded()
        entries[key.toStorageKey()] = StoredBlockHash(
            bodyHash = bodyHash,
            updatedAtEpochSec = Instant.now().epochSecond,
        )
        flushAsync()
    }

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(ioLock) {
            if (loaded) return
            val file = storePath()
            if (file != null && Files.isRegularFile(file)) {
                runCatching {
                    val content = Files.readString(file, StandardCharsets.UTF_8)
                    entries.putAll(deserialize(content))
                }
            }
            loaded = true
        }
    }

    private fun flushAsync() {
        val file = storePath() ?: return
        val snapshot = HashMap(entries)
        ApplicationManager.getApplication().executeOnPooledThread {
            synchronized(ioLock) {
                runCatching {
                    Files.createDirectories(file.parent)
                    val tmp = file.resolveSibling("${file.fileName}.tmp")
                    Files.writeString(tmp, serialize(snapshot), StandardCharsets.UTF_8)
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                }.onFailure {
                    runCatching {
                        Files.createDirectories(file.parent)
                        Files.writeString(file, serialize(snapshot), StandardCharsets.UTF_8)
                    }
                }
            }
        }
    }

    private fun storePath(): Path? {
        val basePath = project.basePath ?: return null
        return Path.of(basePath, ".idea", FILE_NAME)
    }

    companion object {
        const val FILE_NAME = "semantic-hashes.json"
        private const val FORMAT_VERSION = 1
        private val gson = GsonBuilder().setPrettyPrinting().create()

        /**
         * Returns the project-scoped [SemanticHashStore] service.
         */
        fun getInstance(project: Project): SemanticHashStore =
            project.getService(SemanticHashStore::class.java)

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
            root.add("entries", entriesObj)
            return gson.toJson(root) + "\n"
        }

        /**
         * Deserializes `.idea/semantic-hashes.json` content into a map of storage keys to [StoredBlockHash].
         */
        fun deserialize(jsonText: String): Map<String, StoredBlockHash> {
            return runCatching {
                val root = JsonParser.parseString(jsonText).asJsonObject
                val entriesObj = root.getAsJsonObject("entries") ?: return@runCatching emptyMap()
                val result = LinkedHashMap<String, StoredBlockHash>()
                for ((k, el) in entriesObj.entrySet()) {
                    val obj = el.asJsonObject ?: continue
                    val bodyHash = obj.get("bodyHash")?.asString?.takeIf { it.isNotBlank() } ?: continue
                    val updatedAt = obj.get("updatedAtEpochSec")?.asLong ?: 0L
                    result[k] = StoredBlockHash(bodyHash = bodyHash, updatedAtEpochSec = updatedAt)
                }
                result
            }.getOrDefault(emptyMap())
        }
    }
}
