package com.semanticunderstanding.core.settings

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.credentialStore.generateServiceName
import com.intellij.ide.passwordSafe.PasswordSafe
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.replaceService
import com.semanticunderstanding.core.testing.SlowPasswordSafe
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Tests that API keys belong to one server each, are available on any thread, and survive in the password safe. */
class LlmCredentialStoreTest : BasePlatformTestCase() {

    private val legacyAttributes = CredentialAttributes(generateServiceName("SemanticUnderstanding", "LlmApiKey"))

    override fun tearDown() {
        try {
            listOf(OPENAI, ANTHROPIC, LOCAL).forEach {
                LlmCredentialStore.saveApiKey(it, "")
                readFromPasswordSafe(it)
            }
            PasswordSafe.instance.set(legacyAttributes, null)
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    fun testOriginIsSchemeHostAndPort() {
        val origins = listOf(
            "https://api.openai.com/v1" to "https://api.openai.com",
            " https://API.OpenAI.com:443/v1/chat/completions " to "https://api.openai.com",
            "http://localhost:80" to "http://localhost",
            "http://localhost:11434/v1" to "http://localhost:11434",
            "https://localhost:11434/v1" to "https://localhost:11434",
            "http://[::1]:1234/v1" to "http://[::1]:1234",
            "https://api.openai.com@evil.example/v1" to "https://evil.example",
            "https://evil.example?https://api.openai.com" to "https://evil.example",
            "" to null,
            "https://" to null,
            "api.openai.com" to null,
            "localhost:11434" to null,
            "ftp://localhost" to null,
            "https://my host" to null,
        )
        for ((url, origin) in origins) assertEquals(url, origin, LlmCredentialStore.originOf(url))
    }

    fun testSavedKeyIsVisibleImmediatelyAndPersisted() {
        LlmCredentialStore.saveApiKey(OPENAI, " secret ")
        assertEquals("secret", LlmCredentialStore.getApiKey(OPENAI))
        assertTrue(LlmCredentialStore.hasApiKey(OPENAI))
        assertEquals("secret", readFromPasswordSafe(OPENAI))
        assertEquals("secret", inBackground { LlmCredentialStore.getApiKey(OPENAI) })
    }

    fun testKeysAreOnlyKnownForTheServerTheyWereSavedFor() {
        LlmCredentialStore.saveApiKey(OPENAI, "openai-key")
        LlmCredentialStore.saveApiKey(LOCAL, "local-key")
        LlmCredentialStore.dropCachedKeys()

        assertEquals("openai-key", inBackground { LlmCredentialStore.getApiKey("https://api.openai.com/other/path") })
        assertEquals("local-key", inBackground { LlmCredentialStore.getApiKey(LOCAL) })
        for (other in listOf(ANTHROPIC, "http://api.openai.com/v1", "https://api.openai.com:8443/v1", "http://localhost:1234/v1", "")) {
            assertNull(other, inBackground { LlmCredentialStore.getApiKey(other) })
            assertFalse(other, inBackground { LlmCredentialStore.hasApiKey(other) })
        }
    }

    fun testTheEdtDoesNotWaitForTheKey() {
        LlmCredentialStore.saveApiKey(OPENAI, "secret")
        readFromPasswordSafe(OPENAI)
        LlmCredentialStore.dropCachedKeys()
        val passwordSafe = SlowPasswordSafe(PasswordSafe.instance)
        ApplicationManager.getApplication().replaceService(PasswordSafe::class.java, passwordSafe, testRootDisposable)

        assertTrue(ApplicationManager.getApplication().isDispatchThread)
        assertTrue("assumed until the key has been read", LlmCredentialStore.hasApiKey(OPENAI))
        val loaded = ApplicationManager.getApplication().executeOnPooledThread<String?> { LlmCredentialStore.getApiKey(OPENAI) }
        assertFalse(loaded.isDone)
        passwordSafe.answer()
        assertEquals("secret", loaded.get(10, TimeUnit.SECONDS))
    }

    fun testASavedKeyIsNotReplacedByAReadRequestedBefore() {
        val passwordSafe = SlowPasswordSafe(PasswordSafe.instance)
        ApplicationManager.getApplication().replaceService(PasswordSafe::class.java, passwordSafe, testRootDisposable)
        // Keeps the store busy, so that the next read only starts after the key was saved
        LlmCredentialStore.loadApiKeyInBackground(ANTHROPIC)
        LlmCredentialStore.loadApiKeyInBackground(OPENAI)
        LlmCredentialStore.saveApiKey(OPENAI, "secret")
        passwordSafe.answer()
        readFromPasswordSafe(ANTHROPIC)
        assertEquals("secret", LlmCredentialStore.getApiKey(OPENAI))
    }

    fun testBlankKeyClearsTheStore() {
        LlmCredentialStore.saveApiKey(OPENAI, "secret")
        LlmCredentialStore.saveApiKey(ANTHROPIC, "other")
        LlmCredentialStore.saveApiKey(OPENAI, "  ")
        assertNull(LlmCredentialStore.getApiKey(OPENAI))
        assertFalse(LlmCredentialStore.hasApiKey(OPENAI))
        assertNull(readFromPasswordSafe(OPENAI))
        assertEquals("other", readFromPasswordSafe(ANTHROPIC))
    }

    fun testModelConfigurationConsidersTheStoredKey() {
        val settings = SemanticUnderstandingSettings()
        assertFalse(settings.isModelConfigured())

        settings.baseUrl = ANTHROPIC
        settings.modelName = "claude-haiku-5-5"
        LlmCredentialStore.saveApiKey(ANTHROPIC, "")
        LlmCredentialStore.saveApiKey(OPENAI, "other")
        assertFalse(settings.isModelConfigured())
        LlmCredentialStore.saveApiKey(ANTHROPIC, "secret")
        assertTrue(settings.isModelConfigured())

        settings.baseUrl = "http://localhost:11434/v1"
        assertTrue(settings.isModelConfigured())
    }

    fun testKeyOfAnEarlierVersionMovesToTheServerConfiguredThen() {
        startAfterUpdate(legacyKey = "old-key", configured = OPENAI)
        // The user may choose another server before any key has been read
        assertNull(inBackground { LlmCredentialStore.getApiKey(ANTHROPIC) })
        assertEquals("old-key", inBackground { LlmCredentialStore.getApiKey(OPENAI) })
        assertNull("The old entry has to go", PasswordSafe.instance.getPassword(legacyAttributes))

        // From the second start on, the configured server says nothing about where an old key belongs
        PasswordSafe.instance.set(legacyAttributes, Credentials("LlmApiKey", "key-of-another-ide"))
        LlmCredentialStore.assignLegacyKey(ANTHROPIC)
        LlmCredentialStore.dropCachedKeys()
        assertNull(inBackground { LlmCredentialStore.getApiKey(ANTHROPIC) })
        assertEquals("old-key", inBackground { LlmCredentialStore.getApiKey(OPENAI) })
    }

    fun testKeyOfAnEarlierVersionWithoutAServerIsNeverSentToANewOne() {
        startAfterUpdate(legacyKey = "old-key", configured = "")
        LlmCredentialStore.assignLegacyKey(ANTHROPIC)
        assertNull(inBackground { LlmCredentialStore.getApiKey(ANTHROPIC) })
    }

    fun testKeyOfAnEarlierVersionDoesNotReplaceANewerOne() {
        startAfterUpdate(legacyKey = "old-key", configured = OPENAI)
        LlmCredentialStore.saveApiKey(OPENAI, "new-key")
        assertEquals("new-key", readFromPasswordSafe(OPENAI))
        assertNull(PasswordSafe.instance.getPassword(legacyAttributes))
    }

    private fun startAfterUpdate(legacyKey: String, configured: String) {
        PasswordSafe.instance.set(legacyAttributes, Credentials("LlmApiKey", legacyKey))
        PropertiesComponent.getInstance().unsetValue(LlmCredentialStore.LEGACY_KEY_ORIGIN)
        LlmCredentialStore.dropCachedKeys()
        LlmCredentialStore.assignLegacyKey(configured)
    }

    private fun <T> inBackground(compute: () -> T): T =
        ApplicationManager.getApplication().executeOnPooledThread(compute).get(10, TimeUnit.SECONDS)

    /** Reads the key past the in-memory cache; reads are queued behind pending writes. */
    private fun readFromPasswordSafe(baseUrl: String): String? {
        val loaded = AtomicReference<Result<String?>>()
        LlmCredentialStore.loadApiKeyInBackground(baseUrl) { loaded.set(Result.success(it)) }
        PlatformTestUtil.waitWithEventsDispatching("API key was not loaded", { loaded.get() != null }, 10)
        return loaded.get().getOrThrow()
    }

    private companion object {
        const val OPENAI = "https://api.openai.com/v1"
        const val ANTHROPIC = "https://api.anthropic.com"
        const val LOCAL = "http://localhost:11434/v1"
    }
}
