package com.semanticunderstanding.core.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [SemanticUnderstandingSettings] configuration validation helpers.
 */
class SemanticUnderstandingSettingsTest {

    @Test
    fun `detects localhost and loopback URLs as local endpoints`() {
        assertTrue(SemanticUnderstandingSettings.isLocalEndpoint("http://localhost:11434/v1"))
        assertTrue(SemanticUnderstandingSettings.isLocalEndpoint("http://127.0.0.1:1234/v1"))
        assertTrue(SemanticUnderstandingSettings.isLocalEndpoint("http://[::1]:8080/v1"))
        assertFalse(SemanticUnderstandingSettings.isLocalEndpoint("https://api.openai.com/v1"))
        assertFalse(SemanticUnderstandingSettings.isLocalEndpoint("not a url"))
    }

    @Test
    fun `local endpoint is configured without an API key`() {
        assertTrue(
            SemanticUnderstandingSettings.isModelConfigured(
                baseUrl = "http://localhost:11434/v1",
                modelName = "qwen2.5-coder:7b",
                hasApiKey = false,
            )
        )
    }

    @Test
    fun `cloud endpoint requires an API key`() {
        assertFalse(
            SemanticUnderstandingSettings.isModelConfigured(
                baseUrl = "https://api.openai.com/v1",
                modelName = "gpt-4o-mini",
                hasApiKey = false,
            )
        )
        assertTrue(
            SemanticUnderstandingSettings.isModelConfigured(
                baseUrl = "https://api.openai.com/v1",
                modelName = "gpt-4o-mini",
                hasApiKey = true,
            )
        )
    }

    @Test
    fun `missing url or model is never configured`() {
        assertFalse(SemanticUnderstandingSettings.isModelConfigured("", "gpt-4o-mini", true))
        assertFalse(SemanticUnderstandingSettings.isModelConfigured("http://localhost:11434/v1", "", false))
    }

    @Test
    fun `parses OpenCode Go API key from auth json formats`() {
        val goJson = """{"opencode-go":{"type":"api","key":"oc_sk_test_123"}}"""
        assertEquals("oc_sk_test_123", OpenCodeAuthDetector.parseApiKeyFromAuthJson(goJson))

        val genericJson = """{"opencode":{"apiKey":"oc_sk_generic"}}"""
        assertEquals("oc_sk_generic", OpenCodeAuthDetector.parseApiKeyFromAuthJson(genericJson))

        val emptyJson = """{"other":{"key":"abc"}}"""
        assertNull(OpenCodeAuthDetector.parseApiKeyFromAuthJson(emptyJson))
    }
}
