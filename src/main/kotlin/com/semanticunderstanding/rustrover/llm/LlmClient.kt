package com.semanticunderstanding.rustrover.llm

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.semanticunderstanding.rustrover.settings.LlmProviderType
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Runtime configuration for an LLM HTTP request.
 */
data class LlmConfig(
    val providerType: LlmProviderType,
    val baseUrl: String,
    val modelName: String,
    val apiKey: String?,
    val sessionId: String? = null,
)

/**
 * Lightweight HTTP client supporting OpenCode Go, OpenAI-compatible (including Ollama/LM Studio),
 * Anthropic, and Google Gemini chat/generation endpoints using Java 21's [HttpClient].
 */
object LlmClient {

    private val gson = Gson()
    private val defaultSessionId: String = "ses_${java.util.UUID.randomUUID().toString().replace("-", "")}"
    private val httpClient: HttpClient = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(10))
        .build()

    /**
     * Builds the HTTP headers required for [config], including `x-opencode-session` for OpenCode Go.
     */
    fun buildHeaders(config: LlmConfig): Map<String, String> {
        val headers = linkedMapOf("Content-Type" to "application/json")
        val apiKey = config.apiKey?.trim().orEmpty()
        when (config.providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> {
                if (apiKey.isNotEmpty()) {
                    headers["Authorization"] = "Bearer $apiKey"
                }
            }
            LlmProviderType.ANTHROPIC -> {
                if (apiKey.isNotEmpty()) {
                    headers["x-api-key"] = apiKey
                }
                headers["anthropic-version"] = "2023-06-01"
            }
            LlmProviderType.GEMINI -> {
                if (apiKey.isNotEmpty()) {
                    headers["x-goog-api-key"] = apiKey
                }
            }
        }
        if (config.providerType == LlmProviderType.OPENCODE_GO ||
            config.baseUrl.contains("opencode.ai", ignoreCase = true)
        ) {
            headers["x-opencode-session"] = config.sessionId?.trim()?.takeIf { it.isNotEmpty() } ?: defaultSessionId
        }
        return headers
    }

    /**
     * Calls the configured LLM endpoint with [prompt] and returns the raw generated text.
     */
    fun generate(
        config: LlmConfig,
        prompt: PromptMessages,
        timeoutSeconds: Long = 60,
    ): Result<String> = runCatching {
        val uri = buildEndpointUri(config)
        val body = buildRequestBody(config, prompt)

        val requestBuilder = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(timeoutSeconds))
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))

        buildHeaders(config).forEach { (name, value) ->
            requestBuilder.header(name, value)
        }

        val response = httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() !in 200..299) {
            val snippet = response.body().trim().take(200)
            error("HTTP ${response.statusCode()}: ${snippet.ifEmpty { "Request failed" }}")
        }

        val text = parseResponseText(config.providerType, response.body())
        if (text.isBlank()) {
            error("Model returned an empty response.")
        }
        text
    }

    /**
     * Fetches the available model IDs from an OpenAI-compatible or OpenCode Go `/models` endpoint.
     */
    fun fetchModels(config: LlmConfig): Result<List<String>> = runCatching {
        val uri = buildModelsUri(config)
        val requestBuilder = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(15))
            .GET()

        val apiKey = config.apiKey?.trim().orEmpty()
        if (apiKey.isNotEmpty()) {
            requestBuilder.header("Authorization", "Bearer $apiKey")
        }

        val response = httpClient.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
        if (response.statusCode() !in 200..299) {
            val snippet = response.body().trim().take(200)
            error("HTTP ${response.statusCode()}: ${snippet.ifEmpty { "Failed to fetch models" }}")
        }

        val models = parseModelsList(response.body())
        if (models.isEmpty()) {
            error("No models returned by endpoint.")
        }
        models
    }

    /**
     * Runs a minimal prompt to verify endpoint reachability, model ID, and credentials.
     */
    fun testConnection(config: LlmConfig): Result<Unit> =
        generate(
            config = config,
            prompt = PromptMessages(
                systemPrompt = "Reply with OK.",
                userPrompt = "Ping",
            ),
        ).map { Unit }

    /**
     * Builds the target REST endpoint [URI] for [config].
     */
    fun buildEndpointUri(config: LlmConfig): URI {
        val base = config.baseUrl.trim().trimEnd('/')
        val fullUrl = when (config.providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> {
                if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
            }
            LlmProviderType.ANTHROPIC -> {
                when {
                    base.endsWith("/v1/messages") -> base
                    base.endsWith("/v1") -> "$base/messages"
                    else -> "$base/v1/messages"
                }
            }
            LlmProviderType.GEMINI -> {
                val encodedModel = URLEncoder.encode(config.modelName.trim(), StandardCharsets.UTF_8)
                when {
                    base.contains(":generateContent") -> base
                    base.endsWith("/v1beta") -> "$base/models/$encodedModel:generateContent"
                    else -> "$base/v1beta/models/$encodedModel:generateContent"
                }
            }
        }
        return URI.create(fullUrl)
    }

    /**
     * Builds the `/models` catalog [URI] for OpenCode Go / OpenAI-compatible endpoints.
     */
    fun buildModelsUri(config: LlmConfig): URI {
        val base = config.baseUrl.trim().trimEnd('/').removeSuffix("/chat/completions")
        val fullUrl = if (base.endsWith("/models")) base else "$base/models"
        return URI.create(fullUrl)
    }

    /**
     * Parses model IDs from a standard OpenAI/OpenCode `{"data": [{"id": "..."}]}` JSON payload.
     */
    fun parseModelsList(responseBody: String): List<String> {
        val json = JsonParser.parseString(responseBody).asJsonObject
        val data = json.getAsJsonArray("data") ?: return emptyList()
        return data.mapNotNull { el ->
            el.asJsonObject?.get("id")?.asString?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
    }

    /**
     * Builds the provider-specific JSON request payload for [config] and [prompt].
     */
    fun buildRequestBody(config: LlmConfig, prompt: PromptMessages): String {
        val root = JsonObject()
        when (config.providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> {
                root.addProperty("model", config.modelName.trim())
                root.addProperty("temperature", 0.2)
                root.addProperty("max_tokens", 160)
                val messages = JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("role", "system")
                            addProperty("content", prompt.systemPrompt)
                        }
                    )
                    add(
                        JsonObject().apply {
                            addProperty("role", "user")
                            addProperty("content", prompt.userPrompt)
                        }
                    )
                }
                root.add("messages", messages)
            }
            LlmProviderType.ANTHROPIC -> {
                root.addProperty("model", config.modelName.trim())
                root.addProperty("max_tokens", 160)
                root.addProperty("system", prompt.systemPrompt)
                val messages = JsonArray().apply {
                    add(
                        JsonObject().apply {
                            addProperty("role", "user")
                            addProperty("content", prompt.userPrompt)
                        }
                    )
                }
                root.add("messages", messages)
            }
            LlmProviderType.GEMINI -> {
                root.add(
                    "systemInstruction",
                    JsonObject().apply {
                        add(
                            "parts",
                            JsonArray().apply {
                                add(JsonObject().apply { addProperty("text", prompt.systemPrompt) })
                            }
                        )
                    }
                )
                root.add(
                    "contents",
                    JsonArray().apply {
                        add(
                            JsonObject().apply {
                                addProperty("role", "user")
                                add(
                                    "parts",
                                    JsonArray().apply {
                                        add(JsonObject().apply { addProperty("text", prompt.userPrompt) })
                                    }
                                )
                            }
                        )
                    }
                )
            }
        }
        return gson.toJson(root)
    }

    /**
     * Extracts the generated text from a provider's JSON [responseBody].
     */
    fun parseResponseText(providerType: LlmProviderType, responseBody: String): String {
        val json = JsonParser.parseString(responseBody).asJsonObject
        return when (providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> {
                json.getAsJsonArray("choices")
                    ?.firstOrNull()
                    ?.asJsonObject
                    ?.getAsJsonObject("message")
                    ?.get("content")
                    ?.asString
                    .orEmpty()
                    .trim()
            }
            LlmProviderType.ANTHROPIC -> {
                json.getAsJsonArray("content")
                    ?.firstOrNull()
                    ?.asJsonObject
                    ?.get("text")
                    ?.asString
                    .orEmpty()
                    .trim()
            }
            LlmProviderType.GEMINI -> {
                json.getAsJsonArray("candidates")
                    ?.firstOrNull()
                    ?.asJsonObject
                    ?.getAsJsonObject("content")
                    ?.getAsJsonArray("parts")
                    ?.firstOrNull()
                    ?.asJsonObject
                    ?.get("text")
                    ?.asString
                    .orEmpty()
                    .trim()
            }
        }
    }
}
