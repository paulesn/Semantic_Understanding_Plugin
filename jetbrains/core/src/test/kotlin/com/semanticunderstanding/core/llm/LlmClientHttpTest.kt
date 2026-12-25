package com.semanticunderstanding.core.llm

import com.semanticunderstanding.core.settings.LlmProviderType
import com.semanticunderstanding.core.testing.FakeLlmServer
import com.semanticunderstanding.core.testing.StallingServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Tests [LlmClient] end to end against a local HTTP server speaking each provider's format.
 */
class LlmClientHttpTest {

    private val server = FakeLlmServer()
    private val prompt = PromptMessages("System rule", "Summarize this")

    @After
    fun stopServer() = server.close()

    @Test
    fun `generates text with an OpenAI-compatible server`() {
        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":" Sort users "},"finish_reason":"stop"}]}""")

        assertEquals("Sort users", LlmClient.generate(openAi(), prompt).getOrThrow())

        val request = server.requests.single()
        assertEquals("POST", request.method)
        assertEquals("Bearer secret", request.header("Authorization"))
        assertEquals("application/json", request.header("Content-Type"))
        assertNull(request.header("x-opencode-session"))
        assertTrue(request.body.contains("\"max_tokens\""))
    }

    @Test
    fun `retries with OpenAI parameters behind gateways rejecting the classic ones`() {
        server.handle("/v1/chat/completions") { request ->
            if ("max_completion_tokens" in request.body) {
                200 to """{"choices":[{"message":{"content":"Sort users"}}]}"""
            } else {
                400 to """{"error":{"message":"Unsupported parameter: 'max_tokens' is not supported with this model."}}"""
            }
        }

        assertEquals("Sort users", LlmClient.generate(openAi(), prompt).getOrThrow())
        assertEquals(2, server.requests.size)
        assertFalse(server.requests.last().body.contains("temperature"))
    }

    @Test
    fun `does not retry unrelated errors`() {
        server.reply("/v1/chat/completions", """{"error":{"message":"model 'm' not found"}}""", status = 400)

        assertEquals("HTTP 400: model 'm' not found", failure { generate(openAi(), prompt) })
        assertEquals(1, server.requests.size)
    }

    @Test
    fun `generates text with Anthropic`() {
        server.reply(
            "/v1/messages",
            """{"content":[{"type":"thinking","thinking":"","signature":"x"},{"type":"text","text":"Sort users"}],"stop_reason":"end_turn"}""",
        )

        assertEquals("Sort users", LlmClient.generate(anthropic(), prompt).getOrThrow())

        val request = server.requests.single()
        assertEquals("secret", request.header("x-api-key"))
        assertEquals("2026-10-21", request.header("anthropic-version"))
        assertNull(request.header("Authorization"))
    }

    @Test
    fun `generates text with Gemini`() {
        server.reply(
            "/v1beta/models/gemini-3.5-flash-lite:generateContent",
            """{"candidates":[{"content":{"parts":[{"text":"Sort users"}]},"finishReason":"STOP"}]}""",
        )

        assertEquals("Sort users", LlmClient.generate(gemini(), prompt).getOrThrow())
        assertEquals("secret", server.requests.single().header("x-goog-api-key"))
    }

    @Test
    fun `explains refused and truncated answers`() {
        server.reply(
            "/v1/messages",
            """{"content":[{"type":"text","text":"Half an"}],"stop_reason":"refusal","stop_details":{"type":"refusal","category":"cyber","explanation":null}}""",
        )
        assertEquals("The model declined to answer: cyber", failure { generate(anthropic(), prompt) })

        server.reply("/v1/messages", """{"content":[{"type":"thinking","thinking":""}],"stop_reason":"max_tokens"}""")
        assertTrue(failure { generate(anthropic(), prompt) }.contains("output budget"))

        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":null},"finish_reason":"length"}]}""")
        assertTrue(failure { generate(openAi(), prompt) }.contains("output budget"))

        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":null,"refusal":"I cannot help."}}]}""")
        assertEquals("The model declined to answer: I cannot help.", failure { generate(openAi(), prompt) })

        server.reply("/v1beta/models/gemini-3.5-flash-lite:generateContent", """{"promptFeedback":{"blockReason":"SAFETY"}}""")
        assertEquals("The model declined to answer: SAFETY", failure { generate(gemini(), prompt) })

        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":""},"finish_reason":"stop"}]}""")
        assertEquals("The model returned an empty response.", failure { generate(openAi(), prompt) })
    }

    @Test
    fun `masks the API key in answers that report success`() {
        server.reply("/v1/chat/completions", """{"error":{"message":"Incorrect API key provided: secret."}}""")
        assertEquals("Incorrect API key provided: ***.", failure { generate(openAi(), prompt) })

        server.reply("/v1/chat/completions", """{"choices":[{"message":{"content":null,"refusal":"Not with secret"}}]}""")
        assertEquals("The model declined to answer: Not with ***", failure { generate(openAi(), prompt) })
    }

    @Test
    fun `lists models of OpenAI-compatible servers without embedding models`() {
        server.reply("/v1/models", """{"data":[{"id":"qwen2.5-coder:7b"},{"id":"nomic-embed-text"},{"id":"llama3:latest"}]}""")

        assertEquals(listOf("qwen2.5-coder:7b", "llama3:latest"), LlmClient.fetchModels(openAi()).getOrThrow())
        assertEquals("GET", server.requests.single().method)
        assertEquals("Bearer secret", server.requests.single().header("Authorization"))
    }

    @Test
    fun `sends the session header when listing OpenCode models`() {
        server.reply("/v1/models", """{"data":[{"id":"glm-5.3"}]}""")
        val config = LlmConfig(LlmProviderType.OPENCODE_GO, "${server.url}/v1", "", "secret", sessionId = "ses_1")

        assertEquals(listOf("glm-5.3"), LlmClient.fetchModels(config).getOrThrow())
        assertEquals("ses_1", server.requests.single().header("x-opencode-session"))
    }

    @Test
    fun `follows Anthropic pagination`() {
        server.handle("/v1/models") { request ->
            when (request.query("after_id")) {
                null -> 200 to """{"data":[{"id":"claude-opus-5-6"},{"id":"claude-sonnet-5-6"}],"has_more":true,"last_id":"claude-sonnet-5-6"}"""
                "claude-sonnet-5-6" -> 200 to """{"data":[{"id":"claude-haiku-5-5"}],"has_more":false,"last_id":"claude-haiku-5-5"}"""
                else -> 400 to """{"error":{"message":"unexpected cursor"}}"""
            }
        }

        assertEquals(
            listOf("claude-opus-5-6", "claude-sonnet-5-6", "claude-haiku-5-5"),
            LlmClient.fetchModels(anthropic()).getOrThrow(),
        )
        assertEquals(listOf("secret", "secret"), server.requests.map { it.header("x-api-key") })
    }

    @Test
    fun `follows Gemini pagination`() {
        server.handle("/v1beta/models") { request ->
            if (request.query("pageToken") == null) {
                200 to """{"models":[
                    {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},
                    {"name":"models/gemini-3.8-flash-image","supportedGenerationMethods":["generateContent"]}],
                    "nextPageToken":"two"}"""
            } else {
                200 to """{"models":[{"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]}]}"""
            }
        }

        assertEquals(listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"), LlmClient.fetchModels(gemini()).getOrThrow())
        assertEquals("two", server.requests.last().query("pageToken"))
    }

    @Test
    fun `stops when a server repeats the same page forever`() {
        server.reply("/v1/models", """{"data":[{"id":"claude-haiku-5-5"}],"has_more":true,"last_id":"claude-haiku-5-5"}""")

        assertEquals(listOf("claude-haiku-5-5"), LlmClient.fetchModels(anthropic()).getOrThrow())
        assertEquals(2, server.requests.size)
    }

    @Test
    fun `reports catalogs without chat models and failing catalogs`() {
        server.reply("/v1/models", """{"data":[{"id":"nomic-embed-text"}]}""")
        assertEquals("The endpoint offers no chat models.", failure { fetchModels(openAi()) })

        server.reply("/v1/models", """{"error":{"type":"authentication_error","message":"invalid x-api-key: secret"}}""", status = 401)
        assertEquals("HTTP 401: invalid x-api-key: ***", failure { fetchModels(anthropic()) })
    }

    @Test
    fun `explains endpoints that are not an API`() {
        server.reply("/v1/models", "<!doctype html><html></html>")
        assertTrue(failure { fetchModels(openAi()) }.startsWith("The endpoint did not return JSON."))

        server.reply("/v1/models", "[1, 2]")
        assertTrue(failure { fetchModels(openAi()) }.startsWith("The endpoint returned an unexpected response."))
    }

    @Test
    fun `explains connection problems without leaking the key`() {
        val stopped = openAi()
        server.close()
        assertTrue(failure { generate(stopped, prompt) }.startsWith("Cannot connect to ${stopped.baseUrl}."))

        for (url in listOf("localhost:11434/v1", "ftp://localhost/v1", "")) {
            assertEquals(
                "The Base URL must start with http:// or https://.",
                failure { generate(stopped.copy(baseUrl = url), prompt) },
            )
        }
        assertEquals("The Base URL is not a valid URL.", failure { generate(stopped.copy(baseUrl = "http://my host/v1"), prompt) })

        val message = failure { generate(stopped.copy(apiKey = "sec\nret"), prompt) }
        assertTrue(message.startsWith("The API key contains characters"))
        assertFalse(message.contains("ret\""))
    }

    @Test
    fun `does not repeat secrets in the Base URL`() {
        val path = "/v1beta/models/gemini-3.8-flash:generateContent"
        val withKey = gemini().copy(baseUrl = "${server.url}$path?key=my.secret")
        val withPassword = openAi().copy(baseUrl = server.url.replace("//", "//me:my.secret@"))
        server.close()
        assertTrue(failure { generate(withKey, prompt) }.startsWith("Cannot connect to ${server.url}$path. "))
        assertEquals("The Base URL must not contain a user name or password.", failure { generate(withPassword, prompt) })
    }

    @Test(timeout = 10_000)
    fun `gives up on endless answers`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { socket ->
            val sender = thread(isDaemon = true) {
                socket.accept().use { connection ->
                    val output = connection.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    val chunk = ByteArray(1 shl 20) { ' '.code.toByte() }
                    runCatching { while (true) output.write(chunk) }
                }
            }
            val endless = openAi().copy(baseUrl = "http://127.0.0.1:${socket.localPort}")
            val message = failure { generate(endless, prompt, timeoutSeconds = 5) }
            assertTrue(message, message.startsWith("The answer of the endpoint is too long."))
            sender.join()
        }
    }

    @Test
    fun `gives up on servers that do not respond in time`() {
        server.handle("/v1/chat/completions") {
            Thread.sleep(3000)
            200 to "{}"
        }
        assertTrue(failure { generate(openAi(), prompt, timeoutSeconds = 1) }.endsWith("did not respond in time."))
    }

    @Test(timeout = 10_000)
    fun `gives up on answers that are not completed in time and closes the connection`() {
        for (partialAnswer in listOf("", StallingServer.PARTIAL_BODY)) {
            StallingServer(partialAnswer).use { stalling ->
                val config = openAi().copy(baseUrl = stalling.url)
                assertEquals("${stalling.url} did not respond in time.", failure { generate(config, prompt, timeoutSeconds = 1) })
                assertTrue("still connected after '$partialAnswer'", stalling.awaitDisconnection(millis = 1000))
            }
        }
    }

    @Test
    fun `explains connections that are lost during the answer`() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { socket ->
            thread(isDaemon = true) {
                socket.accept().use {
                    it.getInputStream().read(ByteArray(1 shl 16))
                    it.getOutputStream().write(StallingServer.PARTIAL_BODY.toByteArray())
                }
            }
            val url = "http://127.0.0.1:${socket.localPort}"
            val message = failure { generate(openAi().copy(baseUrl = url), prompt) }
            assertTrue(message, message.startsWith("The connection to $url failed: "))
        }
    }

    @Test
    fun `tells whether a server is running`() {
        server.reply("/v1/models", """{"data":[]}""")
        assertTrue(LlmClient.isServerRunning("${server.url}/v1"))
        assertFalse(LlmClient.isServerRunning("${server.url}/other"))
        val url = server.url
        server.close()
        assertFalse(LlmClient.isServerRunning("$url/v1"))
    }

    private fun openAi() = LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, "${server.url}/v1", "m", "secret")
    private fun anthropic() = LlmConfig(LlmProviderType.ANTHROPIC, server.url, "claude-haiku-5-5", "secret")
    private fun gemini() = LlmConfig(LlmProviderType.GEMINI, server.url, "gemini-3.5-flash-lite", "secret")

    private fun failure(call: LlmClient.() -> Result<*>): String {
        val error = LlmClient.call().exceptionOrNull()
        assertTrue("expected a readable failure but got $error", error is LlmRequestException)
        return error?.message.orEmpty()
    }
}
