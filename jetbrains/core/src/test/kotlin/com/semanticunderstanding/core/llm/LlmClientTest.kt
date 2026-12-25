package com.semanticunderstanding.core.llm

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.semanticunderstanding.core.settings.LlmProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [LlmClient] endpoint resolution, JSON request construction, and response parsing.
 */
class LlmClientTest {

    private val prompt = PromptMessages("System rule", "Summarize this")

    @Test
    fun `builds provider-specific endpoint URIs`() {
        val openai = LlmClient.buildEndpointUri(
            LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, "http://localhost:11434/v1/", "qwen2.5-coder", null)
        )
        assertEquals("http://localhost:11434/v1/chat/completions", openai.toString())

        val anthropic = LlmClient.buildEndpointUri(
            LlmConfig(LlmProviderType.ANTHROPIC, "https://api.anthropic.com", "claude-haiku-5-5", "key")
        )
        assertEquals("https://api.anthropic.com/v1/messages", anthropic.toString())

        for (model in listOf("gemini-3.5-flash-lite", "models/gemini-3.5-flash-lite")) {
            val gemini = LlmClient.buildEndpointUri(
                LlmConfig(LlmProviderType.GEMINI, "https://generativelanguage.googleapis.com", model, "key")
            )
            assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent",
                gemini.toString(),
            )
        }
    }

    @Test
    fun `builds model catalog URIs from any accepted base URL`() {
        fun uri(type: LlmProviderType, base: String, cursor: String? = null) =
            LlmClient.buildModelsUri(LlmConfig(type, base, "m", null), cursor).toString()

        val local = "http://localhost:1234/v1"
        assertEquals("$local/models", uri(LlmProviderType.OPENAI_COMPATIBLE, "$local/"))
        assertEquals("$local/models", uri(LlmProviderType.OPENAI_COMPATIBLE, "$local/chat/completions"))

        val claude = "https://api.anthropic.com"
        for (base in listOf(claude, "$claude/v1", "$claude/v1/messages")) {
            assertEquals("$claude/v1/models?limit=1000", uri(LlmProviderType.ANTHROPIC, base))
        }
        assertEquals("$claude/v1/models?limit=1000&after_id=a%26b", uri(LlmProviderType.ANTHROPIC, claude, "a&b"))

        val gemini = "https://generativelanguage.googleapis.com"
        for (base in listOf(gemini, "$gemini/v1beta", "$gemini/v1beta/models/gemini-3.5-flash-lite:generateContent")) {
            assertEquals("$gemini/v1beta/models?pageSize=1000", uri(LlmProviderType.GEMINI, base))
        }
        assertEquals(
            "$gemini/v1beta/models?pageSize=1000&pageToken=t%3D1",
            uri(LlmProviderType.GEMINI, gemini, "t=1"),
        )
    }

    @Test
    fun `never takes the host for a part of the path`() {
        fun uri(type: LlmProviderType, base: String) = LlmClient.buildModelsUri(LlmConfig(type, base, "m", null))
        assertEquals("http://messages/v1/models?limit=1000", uri(LlmProviderType.ANTHROPIC, "http://messages").toString())
        assertEquals("v1beta.example.com", uri(LlmProviderType.GEMINI, "https://v1beta.example.com/gemini:generateContent").host)
    }

    private fun parseResponseText(provider: LlmProviderType, body: String): String =
        LlmClient.responseText(provider, JsonParser.parseString(body).asJsonObject)

    @Test
    fun `parses OpenAI, Anthropic, and Gemini JSON responses`() {
        assertEquals(
            "Validate request header",
            parseResponseText(
                LlmProviderType.OPENAI_COMPATIBLE,
                """{"choices":[{"message":{"content":"Validate request header"}}]}""",
            ),
        )
        assertEquals(
            "Handle empty input",
            parseResponseText(
                LlmProviderType.ANTHROPIC,
                """{"content":[{"type":"text","text":"Handle empty input"}]}""",
            ),
        )
        assertEquals(
            "Parse QASM file",
            parseResponseText(
                LlmProviderType.GEMINI,
                """{"candidates":[{"content":{"parts":[{"text":"Parse QASM file"}]}}]}""",
            ),
        )
    }

    @Test
    fun `skips reasoning content in responses`() {
        assertEquals(
            "Handle empty input",
            parseResponseText(
                LlmProviderType.ANTHROPIC,
                """{"content":[{"type":"thinking","thinking":"","signature":"s"},
                    {"type":"text","text":"Handle "},{"type":"text","text":"empty input"}]}""",
            ),
        )
        assertEquals(
            "Parse QASM file",
            parseResponseText(
                LlmProviderType.GEMINI,
                """{"candidates":[{"content":{"parts":[{"text":"Hm.","thought":true},{"text":"Parse QASM file"}]}}]}""",
            ),
        )
        assertEquals(
            "Sort users",
            parseResponseText(
                LlmProviderType.OPENAI_COMPATIBLE,
                """{"choices":[{"message":{"content":"<think>\nLooks like\na sort.</think>\n\nSort users"}}]}""",
            ),
        )
        assertEquals(
            "Sort users",
            parseResponseText(
                LlmProviderType.OPENAI_COMPATIBLE,
                """{"choices":[{"message":{"content":[{"type":"thinking","thinking":[]},{"type":"text","text":"Sort users"}]}}]}""",
            ),
        )
    }

    @Test
    fun `returns an empty string for responses without text`() {
        val openAi = LlmProviderType.OPENAI_COMPATIBLE
        assertEquals("", parseResponseText(openAi, """{"choices":[{"message":{"content":null}}]}"""))
        assertEquals("", parseResponseText(openAi, """{"choices":[]}"""))
        assertEquals("", parseResponseText(openAi, """{"choices":[{"message":{"content":"<think>cut off"}}]}"""))
        assertEquals("", parseResponseText(LlmProviderType.ANTHROPIC, """{"content":[]}"""))
        assertEquals("", parseResponseText(LlmProviderType.GEMINI, """{"candidates":[{"finishReason":"SAFETY"}]}"""))
    }

    @Test
    fun `keeps the classic parameters for local servers and OpenCode`() {
        for ((type, url) in listOf(
            LlmProviderType.OPENAI_COMPATIBLE to "http://localhost:11434/v1",
            LlmProviderType.OPENCODE_GO to "https://opencode.ai/zen/go/v1",
        )) {
            val body = requestBody(LlmConfig(type, url, "llama3", null))
            assertEquals("llama3", body.get("model").asString)
            assertEquals(0.2, body.get("temperature").asDouble, 0.0)
            assertEquals(4096, body.get("max_tokens").asInt)
            assertFalse(body.has("max_completion_tokens"))
            assertEquals(
                """[{"role":"system","content":"System rule"},{"role":"user","content":"Summarize this"}]""",
                body.get("messages").toString(),
            )
        }
    }

    @Test
    fun `sends only parameters accepted by current models to OpenAI`() {
        for (url in listOf("https://api.openai.com/v1", "https://eu.api.openai.com/v1")) {
            val body = requestBody(LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, url, "gpt-6-luna", "k"))
            assertEquals(setOf("model", "max_completion_tokens", "messages"), body.keySet())
            assertEquals(4096, body.get("max_completion_tokens").asInt)
        }
    }

    @Test
    fun `lowers the effort of Claude models supporting it`() {
        fun body(model: String) =
            requestBody(LlmConfig(LlmProviderType.ANTHROPIC, "https://api.anthropic.com", model, "k"))

        val body = body("claude-haiku-5-5")
        assertEquals("System rule", body.get("system").asString)
        assertEquals("""[{"role":"user","content":"Summarize this"}]""", body.get("messages").toString())
        assertEquals(4096, body.get("max_tokens").asInt)
        assertFalse(body.has("temperature"))
        assertFalse(body.has("thinking"))

        for (model in listOf("claude-haiku-5-5", "claude-sonnet-5-6", "claude-opus-5-6", "claude-sonnet-5", "claude-opus-4-6")) {
            assertEquals(model, """{"effort":"low"}""", body(model).get("output_config")?.toString())
        }
        for (model in listOf("claude-haiku-4-5", "claude-haiku-4-5-20251001", "claude-opus-4-20250514", "claude-3-5-haiku-latest", "my-model")) {
            assertFalse(model, body(model).has("output_config"))
        }
    }

    @Test
    fun `builds Gemini request payload`() {
        val body = requestBody(
            LlmConfig(LlmProviderType.GEMINI, "https://generativelanguage.googleapis.com", "gemini-3.5-flash-lite", "k"),
        )
        assertEquals("""{"parts":[{"text":"System rule"}]}""", body.get("systemInstruction").toString())
        assertEquals("""[{"role":"user","parts":[{"text":"Summarize this"}]}]""", body.get("contents").toString())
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
        assertEquals(listOf("deepseek-v4.1-flash", "glm-5.3"), LlmClient.parseModelsPage(LlmProviderType.OPENAI_COMPATIBLE, catalogJson).models)
    }

    @Test
    fun `parses paginated Anthropic and Gemini catalogs`() {
        val claude = """{"data":[{"type":"model","id":"claude-opus-5-6"}],"has_more":true,"last_id":"claude-opus-5-6"}"""
        assertEquals(
            ModelsPage(listOf("claude-opus-5-6"), nextCursor = "claude-opus-5-6"),
            LlmClient.parseModelsPage(LlmProviderType.ANTHROPIC, claude),
        )
        assertEquals(
            ModelsPage(listOf("claude-opus-5-6"), nextCursor = null),
            LlmClient.parseModelsPage(LlmProviderType.ANTHROPIC, claude.replace("true", "false")),
        )

        val gemini = """{"models":[
            {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent","countTokens"]},
            {"name":"models/gemini-embedding-001","supportedGenerationMethods":["embedContent"]},
            {"name":"models/aqa"}],"nextPageToken":"p2"}"""
        assertEquals(
            ModelsPage(listOf("gemini-3.8-flash"), nextCursor = "p2"),
            LlmClient.parseModelsPage(LlmProviderType.GEMINI, gemini),
        )
    }

    @Test
    fun `recognizes models that cannot chat`() {
        val openAi = "https://api.openai.com/v1"
        val local = "http://localhost:11434/v1"
        for (model in listOf(
            "text-embedding-3-small", "gpt-4o-mini-tts", "tts-1-hd", "whisper-1", "gpt-image-2.6-flare", "dall-e-3",
            "gpt-realtime-2.1", "gpt-transcribe", "gpt-audio-1.5", "omni-moderation-latest", "sora-2",
            "gpt-3.5-turbo-instruct", "davinci-002", "gpt-live-1.2",
        )) {
            assertFalse(model, LlmClient.isLikelyChatModel(model, openAi))
        }
        for (model in listOf("gpt-6-luna", "gpt-5.4-mini", "gpt-4.1", "chat-latest", "o3")) {
            assertTrue(model, LlmClient.isLikelyChatModel(model, openAi))
        }
        assertFalse(LlmClient.isLikelyChatModel("nomic-embed-text:latest", local))
        // "instruct" marks chat-tuned open models, but completion-only models at OpenAI.
        assertTrue(LlmClient.isLikelyChatModel("qwen2.5-coder-7b-instruct", local))
    }

    @Test
    fun `describes HTTP errors in one readable line`() {
        assertEquals(
            "HTTP 404: model 'x' not found",
            LlmClient.describeHttpError(404, """{"error":{"message":"model 'x'\n not found","type":"api_error"}}"""),
        )
        assertEquals(
            "HTTP 400: API key not valid.",
            LlmClient.describeHttpError(400, """[{"error":{"code":400,"message":"API key not valid."}}]"""),
        )
        assertEquals("HTTP 400: bad request", LlmClient.describeHttpError(400, """{"error":"bad request"}"""))
        assertEquals("HTTP 422: missing field", LlmClient.describeHttpError(422, """{"detail":"missing field"}"""))
        assertEquals(
            "HTTP 502: The server failed to handle the request. Try again later.",
            LlmClient.describeHttpError(502, "<html><body>Bad Gateway</body></html>"),
        )
        assertEquals("HTTP 401: Authentication failed. Check the API key.", LlmClient.describeHttpError(401, ""))
        assertTrue(LlmClient.describeHttpError(400, """{"message":"${"x".repeat(1000)}"}""").length <= 300)
    }

    @Test
    fun `never exposes the API key`() {
        assertEquals(
            "HTTP 401: Incorrect API key provided: ***",
            LlmClient.describeHttpError(401, """{"error":{"message":"Incorrect API key provided: my.secret"}}""", "my.secret"),
        )
        assertEquals(
            "HTTP 401: Incorrect API key provided: ***.",
            LlmClient.describeHttpError(401, """{"error":{"message":"Incorrect API key provided: sk-proj-ab********yz12."}}""", "other"),
        )
        val config = LlmConfig(LlmProviderType.ANTHROPIC, "https://api.anthropic.com", "claude-haiku-5-5", "top-secret")
        assertFalse(config.toString().contains("top-secret"))
    }

    private fun requestBody(config: LlmConfig): JsonObject =
        JsonParser.parseString(LlmClient.buildRequestBody(config, prompt)).asJsonObject
}
