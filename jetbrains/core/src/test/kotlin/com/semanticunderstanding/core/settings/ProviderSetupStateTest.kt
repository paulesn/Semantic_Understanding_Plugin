package com.semanticunderstanding.core.settings

import com.semanticunderstanding.core.llm.LlmConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the transitions and validation of the provider setup wizard.
 */
class ProviderSetupStateTest {

    private val claude = ProviderSetupState(preset = ProviderPreset.ANTHROPIC, apiKey = "key")

    @Test
    fun `starts with Ollama unless a connection is configured`() {
        val fresh = ProviderSetupState.initial(LlmProviderType.OPENAI_COMPATIBLE, "", "")
        assertEquals(ProviderPreset.OLLAMA, fresh.preset)
        assertEquals("http://localhost:11434/v1", fresh.baseUrl)

        val configured = ProviderSetupState.initial(LlmProviderType.ANTHROPIC, "https://proxy.example.com", "claude-opus-5-6")
        assertEquals(ProviderPreset.ANTHROPIC, configured.preset)
        assertEquals("https://proxy.example.com", configured.baseUrl)
        assertEquals("claude-opus-5-6", configured.modelName)
        assertEquals("the stored key has to be looked up", SetupTask.Pending, configured.keyLookup)
    }

    @Test
    fun `walks through all steps and back`() {
        var state = claude.withModel("claude-haiku-5-5")
        assertTrue(state.isFirstStep)
        assertSame(state, state.back())

        val visited = mutableListOf(state.step)
        while (!state.isLastStep) {
            state = state.next()
            visited += state.step
        }
        assertEquals(ProviderSetupStep.entries, visited)
        assertSame(state, state.next())
        assertEquals(ProviderSetupStep.MODEL, state.back().step)
    }

    @Test
    fun `selecting another preset resets the connection`() {
        val gemini = claude.withModel("claude-haiku-5-5").withPreset(ProviderPreset.GEMINI)
        assertEquals(ProviderPreset.GEMINI.baseUrl, gemini.baseUrl)
        assertEquals("a key must not be sent to another provider", "", gemini.apiKey)
        assertEquals("", gemini.modelName)

        assertSame(claude, claude.withPreset(ProviderPreset.ANTHROPIC))
    }

    @Test
    fun `a key stays with its server while the URL is edited`() {
        val otherPath = claude.withBaseUrl("https://api.anthropic.com/v1")
        assertEquals("key", otherPath.apiKey)
        // Replacing the text of a field empties it first
        assertEquals("key", claude.withBaseUrl("").withBaseUrl("https://api.anthropic.com/v1").apiKey)

        for (url in listOf("https://api.anthropic.co", "http://api.anthropic.com", "https://api.anthropic.com:8443", "http://localhost:1234/v1")) {
            for (state in listOf(claude.withBaseUrl(url), claude.withBaseUrl("").withBaseUrl(url))) {
                assertEquals(url, "", state.apiKey)
                assertNull(url, state.config.apiKey)
                assertEquals(url, SetupTask.Pending, state.keyLookup)
            }
        }
    }

    @Test
    fun `the stored key is shown unless another one was entered or another server chosen`() {
        val looking = ProviderSetupState(preset = ProviderPreset.ANTHROPIC, step = ProviderSetupStep.CONNECTION).keyLookupStarted()
        val origin = checkNotNull(looking.keyOrigin)
        assertTrue(looking.validationError().orEmpty().startsWith("Still looking for a stored API key."))

        assertEquals("stored", looking.keyLookupFinished(origin, "stored").apiKey)
        assertEquals("typed", looking.withApiKey("typed").keyLookupFinished(origin, "stored").apiKey)
        assertEquals("Enter your Anthropic API key.", looking.keyLookupFinished(origin, null).validationError())

        val moved = looking.withBaseUrl("https://proxy.example.com").keyLookupStarted()
        assertSame(moved, moved.keyLookupFinished(origin, "stored"))
        val otherPreset = looking.withPreset(ProviderPreset.OPENAI).keyLookupStarted()
        assertSame(otherPreset, otherPreset.keyLookupFinished(origin, "stored"))

        // The user may delete the stored key, and an earlier lookup must not bring it back
        val cleared = looking.keyLookupFinished(origin, "stored").withApiKey("")
        assertSame(cleared, cleared.keyLookupFinished(origin, "stored"))
    }

    @Test
    fun `a key found late invalidates what was learned without it`() {
        val local = ProviderSetupState(step = ProviderSetupStep.MODEL).keyLookupStarted().discoveryStarted()
        val found = local.keyLookupFinished(checkNotNull(local.keyOrigin), "stored")
        assertEquals(SetupTask.Pending, found.discovery)
        assertEquals(SetupTask.Running, local.keyLookupFinished(checkNotNull(local.keyOrigin), null).discovery)
    }

    @Test
    fun `requires a URL and a key for remote endpoints`() {
        val connection = claude.next()
        assertNull(connection.validationError())
        assertEquals("Enter your Anthropic API key.", connection.withApiKey(" ").validationError())

        for (url in listOf("", "localhost:11434", "ftp://localhost", "http://", "http://my host")) {
            val state = connection.withBaseUrl(url).withApiKey("key")
            assertEquals(url, "Enter a Base URL starting with http:// or https://.", state.validationError())
            assertSame(state, state.next())
        }
    }

    @Test
    fun `local servers need no key`() {
        val ollama = ProviderSetupState().next()
        assertNull(ollama.validationError())
        assertNull(ollama.config.apiKey)
        assertNotNull("moved to another machine", ollama.withBaseUrl("http://gpu-box:11434/v1").validationError())

        val custom = ProviderSetupState().withPreset(ProviderPreset.CUSTOM).next()
        assertNull(custom.withBaseUrl("http://127.0.0.1:8080/v1").validationError())
        assertTrue(custom.withBaseUrl("https://llm.example.com/v1").validationError().orEmpty().contains("placeholder"))
    }

    @Test
    fun `discovery preselects a model`() {
        val state = claude.next().next().discoveryStarted()
        assertEquals("Choose or enter a model ID.", state.validationError())

        val models = listOf("claude-opus-5-6", "claude-haiku-5-5")
        val finished = state.discoveryFinished(state.config, Result.success(models))
        assertEquals(SetupTask.Succeeded(models), finished.discovery)
        assertEquals(models, finished.models)
        assertEquals("claude-haiku-5-5", finished.modelName)
        assertNull(finished.validationError())
    }

    @Test
    fun `failed discovery suggests the default model and keeps the reason`() {
        val state = claude.next().next().discoveryStarted()

        val failed = state.discoveryFinished(state.config, Result.failure(IllegalStateException("HTTP 401: invalid key")))
        assertEquals(SetupTask.Failed("HTTP 401: invalid key"), failed.discovery)
        assertEquals("claude-haiku-5-5", failed.modelName)
        assertEquals(emptyList<String>(), failed.models)

        val custom = state.withModel("mine")
        assertEquals("mine", custom.discoveryFinished(custom.config, Result.failure(IllegalStateException("x"))).modelName)
    }

    @Test
    fun `drops results for an outdated connection or model`() {
        val state = claude.discoveryStarted()
        val outdated: LlmConfig = state.config
        val changed = state.withApiKey("other key")
        assertEquals(SetupTask.Pending, changed.discovery)
        assertSame(changed, changed.discoveryFinished(outdated, Result.success(listOf("claude-haiku-5-5"))))

        val testing = claude.withModel("a").testStarted()
        val otherModel = testing.withModel("b")
        assertEquals(SetupTask.Pending, otherModel.connectionTest)
        assertSame(otherModel, otherModel.testFinished(testing.config, Result.success(Unit)))
    }

    @Test
    fun `records the connection test`() {
        val state = claude.withModel("claude-haiku-5-5").testStarted()
        assertEquals(SetupTask.Running, state.connectionTest)
        assertEquals(SetupTask.Succeeded(Unit), state.testFinished(state.config, Result.success(Unit)).connectionTest)
        assertEquals(
            SetupTask.Failed("HTTP 404: not found"),
            state.testFinished(state.config, Result.failure(IllegalStateException("HTTP 404: not found"))).connectionTest,
        )
    }

    @Test
    fun `builds a trimmed configuration`() {
        val config = claude.withBaseUrl(" https://api.anthropic.com ").withApiKey(" key ").withModel(" claude-haiku-5-5 ").config
        assertEquals(LlmConfig(LlmProviderType.ANTHROPIC, "https://api.anthropic.com", "claude-haiku-5-5", "key"), config)
        assertFalse(claude.copy(apiKey = "top-secret").toString().contains("top-secret"))
    }

    @Test
    fun `filters models by all terms`() {
        val models = listOf("qwen2.5-coder:7b", "Qwen3-Coder:30b", "llama3:latest")
        assertEquals(models, ProviderSetupState.filterModels(models, "  "))
        assertEquals(models.take(2), ProviderSetupState.filterModels(models, "CODER qwen"))
        assertEquals(listOf("Qwen3-Coder:30b"), ProviderSetupState.filterModels(models, "coder 30"))
        assertEquals(emptyList<String>(), ProviderSetupState.filterModels(models, "gpt"))
    }
}
