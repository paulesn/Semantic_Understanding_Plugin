package com.semanticunderstanding.core.settings

import com.intellij.credentialStore.ACCESS_TO_KEY_CHAIN_DENIED
import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.util.ProgressIndicatorUtils
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.ThreadingAssertions
import org.jetbrains.annotations.TestOnly
import java.net.URI
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores and retrieves LLM API keys securely using IntelliJ's [PasswordSafe].
 *
 * Every key belongs to the origin (scheme, host, and port) of the endpoint it was entered for. Pointing the Base URL to
 * another server therefore never sends the key of the previous one there. API keys are never persisted in XML
 * configuration files or project directories.
 *
 * [PasswordSafe] may open the system keychain and must not be used on the EDT. Keys are therefore cached in memory once
 * read; every access to [PasswordSafe] happens in the background.
 */
object LlmCredentialStore {

    private const val SUBSYSTEM = "SemanticUnderstanding"
    private const val KEY_NAME = "LlmApiKey"

    /**
     * Application property with the origin of the single key stored by earlier versions, until that key has been moved.
     * Empty if there is nothing (left) to be moved.
     */
    internal const val LEGACY_KEY_ORIGIN = "com.semanticunderstanding.legacyApiKeyOrigin"

    private class CachedKey(val value: String?)

    /** Keys by origin, as far as they are known. */
    private val cache = ConcurrentHashMap<String, CachedKey>()

    /** A single worker keeps reads behind the writes issued before them. */
    private val worker = AppExecutorUtil.createBoundedApplicationPoolExecutor("Semantic Understanding API Key", 1)

    /**
     * Returns scheme, host, and port of an endpoint, e.g. `https://example.com:8443`, or `null` if [baseUrl] is not a
     * valid HTTP URL.
     */
    fun originOf(baseUrl: String): String? {
        val uri = runCatching { URI(baseUrl.trim()) }.getOrNull() ?: return null
        val defaultPort = when (uri.scheme) {
            "http" -> 80
            "https" -> 443
            else -> return null
        }
        val origin = "${uri.scheme}://${uri.host?.lowercase() ?: return null}"
        return if (uri.port == -1 || uri.port == defaultPort) origin else "$origin:${uri.port}"
    }

    /**
     * Returns the key stored for the endpoint at [baseUrl], or `null` if there is none.
     *
     * Must be called in the background unless the key is known to have been read before. The wait for the credential
     * store ends when the current progress is cancelled.
     */
    fun getApiKey(baseUrl: String): String? {
        val origin = originOf(baseUrl) ?: return null
        cache[origin]?.let { return it.value }
        ThreadingAssertions.assertBackgroundThread()
        val key = worker.submit(Callable { readAndCache(origin, known = null) })
        return ProgressIndicatorUtils.awaitWithCheckCanceled(key)
    }

    /**
     * Returns `true` if a key is stored for the endpoint at [baseUrl].
     *
     * Safe to call from any thread. The EDT does not wait for a key that has not been read yet but assumes that there
     * is one; whoever needs the key finds out in the background.
     */
    fun hasApiKey(baseUrl: String): Boolean {
        val origin = originOf(baseUrl) ?: return false
        val isUnknown = !cache.containsKey(origin)
        return (isUnknown && ApplicationManager.getApplication().isDispatchThread) || getApiKey(baseUrl) != null
    }

    /**
     * Reads the key for the endpoint at [baseUrl] afresh from [PasswordSafe] and passes it to [onLoaded] on a
     * background thread.
     */
    fun loadApiKeyInBackground(baseUrl: String, onLoaded: (String?) -> Unit = {}) {
        val origin = originOf(baseUrl)
        val known = origin?.let(cache::get)
        worker.execute { onLoaded(origin?.let { readAndCache(it, known) }) }
    }

    /**
     * Saves [apiKey] in [PasswordSafe] for the endpoint at [baseUrl], which has to be a valid URL, or clears the stored
     * entry if [apiKey] is blank.
     *
     * The new key is visible to [getApiKey] immediately; writing it to [PasswordSafe] happens in the background.
     */
    fun saveApiKey(baseUrl: String, apiKey: String) {
        val origin = requireNotNull(originOf(baseUrl)) { "An API key can only be stored for a valid Base URL." }
        val trimmed = apiKey.trim().ifEmpty { null }
        cache[origin] = CachedKey(trimmed)
        worker.execute {
            runCatching {
                moveLegacyKey()
                PasswordSafe.instance.set(attributes(origin), trimmed?.let { Credentials(KEY_NAME, it) })
            }.onFailure { logger<LlmCredentialStore>().warn("Cannot store the LLM API key", it) }
        }
    }

    /**
     * Remembers that the single key stored by earlier versions belongs to the endpoint at [configuredBaseUrl]. Must be
     * called with the settings as they were loaded, before the user can change them; later calls have no effect.
     *
     * The key itself is moved when a key is needed for the first time, because reading it may prompt the user.
     */
    internal fun assignLegacyKey(configuredBaseUrl: String) {
        val properties = PropertiesComponent.getInstance()
        if (!properties.isValueSet(LEGACY_KEY_ORIGIN)) {
            properties.setValue(LEGACY_KEY_ORIGIN, originOf(configuredBaseUrl).orEmpty())
        }
    }

    /** Forgets the keys held in memory, as after an IDE restart. */
    @TestOnly
    internal fun dropCachedKeys() = cache.clear()

    private fun attributes(origin: String) = CredentialAttributes(generateServiceName(SUBSYSTEM, "$KEY_NAME $origin"))

    /** @param known The cached key when reading was requested. */
    private fun readAndCache(origin: String, known: CachedKey?): String? {
        val stored = runCatching {
            moveLegacyKey()
            PasswordSafe.instance.getPassword(attributes(origin))
        }
            .onFailure { logger<LlmCredentialStore>().warn("Cannot read the LLM API key", it) }
            .getOrNull()
            ?.takeIf { it.isNotBlank() }
        // Loses against a key saved since the request, which may not have been written yet.
        val current = cache.compute(origin) { _, now -> if (now === known) CachedKey(stored) else now }
        return current?.value
    }

    /** Moves the single key of earlier versions to its origin. It stays where it is if that is not known. */
    private fun moveLegacyKey() {
        val properties = PropertiesComponent.getInstance()
        val origin = properties.getValue(LEGACY_KEY_ORIGIN)?.ifEmpty { null } ?: return
        val passwordSafe = PasswordSafe.instance
        val source = CredentialAttributes(generateServiceName(SUBSYSTEM, KEY_NAME))
        val target = attributes(origin)

        val credentials = passwordSafe.get(source)
        if (credentials === ACCESS_TO_KEY_CHAIN_DENIED) return
        val apiKey = credentials?.getPasswordAsString()
        if (!apiKey.isNullOrBlank()) {
            // A key stored for the origin itself is newer
            if (passwordSafe.getPassword(target).isNullOrBlank()) {
                passwordSafe.set(target, Credentials(KEY_NAME, apiKey))
                // Keep the old entry if the new one could not be written
                if (passwordSafe.getPassword(target).isNullOrBlank()) return
            }
            passwordSafe.set(source, null)
        }
        properties.setValue(LEGACY_KEY_ORIGIN, "")
    }
}
