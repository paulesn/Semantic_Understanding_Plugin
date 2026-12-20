package com.semanticunderstanding.rustrover.llm

import com.semanticunderstanding.rustrover.settings.LlmProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [LlmClient] endpoint resolution, JSON request construction, and response parsing.
 */
class LlmClientTest {

    @Test
    fun `builds provider-specific endpoint URIs`() {
        val openai = LlmClient.buildEndpointUri(
            LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, "http://localhost:11434/v1/", "qwen2.5-coder", null)
        )
        assertEquals("http://localhost:11434/v1/chat/completions", openai.toString())

        val anthropic = LlmClient.buildEndpointUri(
            LlmConfig(LlmProviderType.ANTHROPIC, "https://api.anthropic.com", "claude-3-5-haiku-latest", "key")
        )
        assertEquals("https://api.anthropic.com/v1/messages", anthropic.toString())

        val gemini = LlmClient.buildEndpointUri(
            LlmConfig(LlmProviderType.GEMINI, "https://generativelanguage.googleapis.com", "gemini-2.5-flash", "key")
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent",
            gemini.toString(),
        )
    }

    @Test
    fun `parses OpenAI, Anthropic, and Gemini JSON responses`() {
        val openaiJson = """{"choices":[{"message":{"content":"Validate request header"}}]}"""
        assertEquals(
            "Validate request header",
            LlmClient.parseResponseText(LlmProviderType.OPENAI_COMPATIBLE, openaiJson),
        )

        val anthropicJson = """{"content":[{"type":"text","text":"Handle empty input"}]}"""
        assertEquals(
            "Handle empty input",
            LlmClient.parseResponseText(LlmProviderType.ANTHROPIC, anthropicJson),
        )

        val geminiJson = """{"candidates":[{"content":{"parts":[{"text":"Parse QASM file"}]}}]}"""
        assertEquals(
            "Parse QASM file",
            LlmClient.parseResponseText(LlmProviderType.GEMINI, geminiJson),
        )
    }

    @Test
    fun `builds valid JSON request payloads for all providers`() {
        val prompt = PromptMessages("System rule", "Summarize this")

        val openaiBody = LlmClient.buildRequestBody(
            LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, "http://localhost:11434/v1", "llama3", null),
            prompt,
        )
        assertTrue(openaiBody.contains("\"model\":\"llama3\""))
        assertTrue(openaiBody.contains("\"messages\""))

        val anthropicBody = LlmClient.buildRequestBody(
            LlmConfig(LlmProviderType.ANTHROPIC, "https://api.anthropic.com", "claude-3-5-haiku-latest", "k"),
            prompt,
        )
        assertTrue(anthropicBody.contains("\"system\":\"System rule\""))

        val geminiBody = LlmClient.buildRequestBody(
            LlmConfig(LlmProviderType.GEMINI, "https://generativelanguage.googleapis.com", "gemini-2.5-flash", "k"),
            prompt,
        )
        assertTrue(geminiBody.contains("\"systemInstruction\""))
        assertTrue(geminiBody.contains("\"contents\""))
    }

    @Test
    fun `builds OpenCode Go chat and models URIs, headers, and parses model catalog`() {
        val cfg = LlmConfig(
            LlmProviderType.OPENCODE_GO,
            "https://opencode.ai/zen/go/v1",
            "deepseek-v4.1-flash",
            "oc_sk_key",
        )
        assertEquals("https://opencode.ai/zen/go/v1/chat/completions", LlmClient.buildEndpointUri(cfg).toString())
        assertEquals("https://opencode.ai/zen/go/v1/models", LlmClient.buildModelsUri(cfg).toString())

        val headers = LlmClient.buildHeaders(cfg)
        assertEquals("Bearer oc_sk_key", headers["Authorization"])
        assertTrue(headers["x-opencode-session"].orEmpty().startsWith("ses_"))

        val catalogJson = """{"object":"list","data":[{"id":"deepseek-v4.1-flash"},{"id":"glm-5.3"}]}"""
        assertEquals(listOf("deepseek-v4.1-flash", "glm-5.3"), LlmClient.parseModelsList(catalogJson))
    }
}
