package com.semanticunderstanding.core.settings

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path

/**
 * Result of attempting to locate an existing OpenCode Go API key locally.
 */
data class DetectedOpenCodeKey(
    val apiKey: String,
    val sourceDescription: String,
)

/**
 * Detects an existing OpenCode Go / Zen API key from environment variables or
 * the local OpenCode CLI `auth.json` store so users can connect in one click.
 */
object OpenCodeAuthDetector {

    private val candidateProviderKeys = listOf("opencode-go", "opencode", "opencode-zen", "zen")

    /** Whether the key belongs to the server at [baseUrl], so that it may be sent there. */
    fun isKeyFor(baseUrl: String): Boolean =
        LlmCredentialStore.originOf(baseUrl) == LlmCredentialStore.originOf(LlmProviderType.OPENCODE_GO.defaultBaseUrl)

    /**
     * Attempts to locate an OpenCode API key from environment variables or local CLI auth files.
     * Never logs or exposes the key value in error messages.
     */
    fun detect(): DetectedOpenCodeKey? {
        System.getenv("OPENCODE_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return DetectedOpenCodeKey(it, "OPENCODE_API_KEY environment variable")
        }
        System.getenv("OPENCODE_ZEN_API_KEY")?.trim()?.takeIf { it.isNotEmpty() }?.let {
            return DetectedOpenCodeKey(it, "OPENCODE_ZEN_API_KEY environment variable")
        }

        for (path in candidateAuthPaths()) {
            if (!Files.isRegularFile(path)) continue
            val content = runCatching { Files.readString(path) }.getOrNull() ?: continue
            val key = parseApiKeyFromAuthJson(content) ?: continue
            return DetectedOpenCodeKey(key, "OpenCode CLI (${path.fileName})")
        }
        return null
    }

    /**
     * Parses an OpenCode API key from the JSON contents of OpenCode CLI's `auth.json`.
     */
    fun parseApiKeyFromAuthJson(jsonText: String): String? {
        return runCatching {
            val root = JsonParser.parseString(jsonText).asJsonObject
            for (providerKey in candidateProviderKeys) {
                val entry = root.get(providerKey) ?: continue
                if (entry.isJsonObject) {
                    val obj = entry.asJsonObject
                    val key = obj.get("key")?.asString
                        ?: obj.get("apiKey")?.asString
                        ?: obj.get("access")?.asString
                    if (!key.isNullOrBlank()) return@runCatching key.trim()
                } else if (entry.isJsonPrimitive) {
                    val raw = entry.asString
                    if (raw.isNotBlank()) return@runCatching raw.trim()
                }
            }
            null
        }.getOrNull()
    }

    private fun candidateAuthPaths(): List<Path> {
        val paths = mutableListOf<Path>()
        val xdgData = System.getenv("XDG_DATA_HOME")?.trim()?.takeIf { it.isNotEmpty() }
        if (xdgData != null) {
            paths.add(Path.of(xdgData, "opencode", "auth.json"))
        }
        val home = System.getProperty("user.home")
        if (!home.isNullOrBlank()) {
            paths.add(Path.of(home, ".local", "share", "opencode", "auth.json"))
            paths.add(Path.of(home, ".config", "opencode", "auth.json"))
        }
        return paths.distinct()
    }
}
