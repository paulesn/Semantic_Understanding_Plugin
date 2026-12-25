package com.semanticunderstanding.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the providers offered by the setup wizard.
 */
class ProviderPresetTest {

    @Test
    fun `only Ollama and LM Studio run locally`() {
        assertEquals(listOf(ProviderPreset.OLLAMA, ProviderPreset.LM_STUDIO), ProviderPreset.entries.filter { it.isLocal })
    }

    @Test
    fun `every known provider offers a help page and a default model`() {
        for (preset in ProviderPreset.entries - ProviderPreset.CUSTOM) {
            assertNotNull(preset.name, preset.helpUrl)
            assertTrue(preset.name, preset.defaultModel.isNotEmpty())
            assertTrue(preset.name, preset.description.isNotEmpty())
        }
        assertEquals("claude-haiku-5-5", ProviderPreset.ANTHROPIC.defaultModel)
    }

    @Test
    fun `picks a model suited to short summaries`() {
        val claude = listOf("claude-opus-5-6", "claude-sonnet-5-6", "claude-haiku-5-5")
        assertEquals("claude-haiku-5-5", ProviderPreset.ANTHROPIC.pickModel(claude, current = ""))
        assertEquals("claude-haiku-6", ProviderPreset.ANTHROPIC.pickModel(listOf("claude-opus-6", "claude-haiku-6"), current = ""))
        assertEquals(
            "a coder model beats the first one",
            "qwen3-coder:30b",
            ProviderPreset.OLLAMA.pickModel(listOf("llama3:latest", "qwen3-coder:30b"), current = ""),
        )
        assertEquals("llama3:latest", ProviderPreset.OLLAMA.pickModel(listOf("llama3:latest"), current = ""))
        assertEquals("first", ProviderPreset.CUSTOM.pickModel(listOf("first", "second"), current = ""))
        assertEquals("", ProviderPreset.CUSTOM.pickModel(emptyList(), current = "gone"))
    }

    @Test
    fun `keeps the current model while it is offered`() {
        val models = listOf("claude-opus-5-6", "claude-haiku-5-5")
        assertEquals("claude-opus-5-6", ProviderPreset.ANTHROPIC.pickModel(models, current = "claude-opus-5-6"))
        assertEquals("claude-haiku-5-5", ProviderPreset.ANTHROPIC.pickModel(models, current = "retired"))
    }

    @Test
    fun `recognizes the preset of a stored connection`() {
        fun matching(type: LlmProviderType, url: String) = ProviderPreset.matching(type, url)
        val compatible = LlmProviderType.OPENAI_COMPATIBLE

        assertEquals(ProviderPreset.OLLAMA, matching(compatible, "http://localhost:11434/v1/"))
        assertEquals(ProviderPreset.LM_STUDIO, matching(compatible, "http://localhost:1234/v1"))
        assertEquals(ProviderPreset.OPENAI, matching(compatible, "https://api.openai.com/v1"))
        assertEquals(ProviderPreset.CUSTOM, matching(compatible, "https://llm.example.com/v1"))
        assertEquals(ProviderPreset.ANTHROPIC, matching(LlmProviderType.ANTHROPIC, "https://proxy.example.com"))
        assertEquals(ProviderPreset.GEMINI, matching(LlmProviderType.GEMINI, "https://generativelanguage.googleapis.com"))
        assertEquals(ProviderPreset.OPENCODE_GO, matching(LlmProviderType.OPENCODE_GO, "https://opencode.ai/zen/go/v1"))
    }
}
