package com.semanticunderstanding.core.llm

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.semanticunderstanding.core.settings.LlmProviderType
import com.semanticunderstanding.core.settings.SemanticUnderstandingSettings
import java.io.IOException
import java.net.ConnectException
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runtime configuration for an LLM HTTP request.
 */
data class LlmConfig(
    val providerType: LlmProviderType,
    val baseUrl: String,
    val modelName: String,
    val apiKey: String?,
    val sessionId: String? = null,
) {
    /** Omits [apiKey] so that a logged config never exposes the secret. */
    override fun toString(): String =
        "LlmConfig(providerType=$providerType, baseUrl=$baseUrl, modelName=$modelName, hasApiKey=${!apiKey.isNullOrBlank()})"
}

/**
 * Failed LLM request whose [message] is safe and readable enough to be shown to the user as is.
 */
class LlmRequestException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * One page of a provider's model catalog.
 *
 * @property models Usable chat model IDs, in the provider's order.
 * @property nextCursor Pagination cursor of the following page, or `null` on the last page.
 */
data class ModelsPage(
    val models: List<String>,
    val nextCursor: String?,
)

/**
 * Lightweight HTTP client supporting OpenCode Go, OpenAI-compatible (including Ollama/LM Studio),
 * Anthropic, and Google Gemini chat/generation endpoints using Java 21's [HttpClient].
 *
 * Requests block the calling thread, so they must be made in the background and outside of read actions. They end with
 * a [ProcessCanceledException] as soon as the progress they run under is cancelled.
 */
object LlmClient {

    /**
     * Upper bound for one description. The visible answer needs about 100 tokens, but reasoning models spend
     * hidden thinking tokens from the same budget and return no text at all when it runs out.
     */
    private const val MAX_OUTPUT_TOKENS = 4096

    private const val ANTHROPIC_VERSION = "2026-10-21"
    private const val CLOUD_TIMEOUT_SECONDS = 60L

    /** Local servers load the model into memory on the first request, which can take minutes. */
    private const val LOCAL_TIMEOUT_SECONDS = 180L
    private const val MODELS_TIMEOUT_SECONDS = 15L
    private const val MODELS_PAGE_SIZE = 1000
    private const val MAX_MODEL_PAGES = 20
    private const val MAX_ERROR_LENGTH = 300

    /** Far more than any answer or model catalog takes, so only broken servers send more. */
    private const val MAX_RESPONSE_BYTES = 16L * 1024 * 1024

    /** Interval at which a waiting request notices that it was cancelled. */
    private const val CANCELLATION_CHECK_NANOS = 50_000_000L

    /** Name segments identifying models that cannot answer a chat prompt with text. */
    private val nonChatSegments = setOf(
        "embed", "embedding", "embeddings", "rerank", "reranker", "tts", "whisper", "transcribe", "translate",
        "audio", "realtime", "image", "dall", "imagen", "sora", "veo", "moderation",
    )

    /** Further segments that are only unambiguous in OpenAI's own catalog (completion-only and voice models). */
    private val openAiNonChatSegments = setOf("instruct", "davinci", "babbage", "live")

    private val claudeVersion = Regex("""claude-(?:opus|sonnet|haiku|fable|mythos)-(\d+)(?:-(\d{1,2}))?(?!\d)""")
    private val leadingThinkBlock = Regex("""^\s*<think>.*?(?:</think>|\z)""", RegexOption.DOT_MATCHES_ALL)
    private val keyLikeToken = Regex("""\b(?:sk-[\w*-]{4,}|AIza[\w-]{10,})""")

    private val gson = Gson()
    private val defaultSessionId: String = "ses_${UUID.randomUUID().toString().replace("-", "")}"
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
                headers["anthropic-version"] = ANTHROPIC_VERSION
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
     *
     * Failures carry an [LlmRequestException] whose message can be shown to the user.
     */
    fun generate(
        config: LlmConfig,
        prompt: PromptMessages,
        timeoutSeconds: Long = defaultTimeoutSeconds(config.baseUrl),
    ): Result<String> = request(config) {
        val uri = buildEndpointUri(config)
        val timeout = Duration.ofSeconds(timeoutSeconds)
        val usesOpenAiParameters = isOpenAiApi(config.baseUrl)

        var response = post(config, uri, buildRequestBody(config, prompt, usesOpenAiParameters), timeout)
        // Gateways in front of OpenAI models (LiteLLM, Azure, ...) enforce OpenAI's rules under a different host.
        if (config.providerType.isOpenAiFormat && !usesOpenAiParameters && rejectsClassicParameters(response)) {
            response = post(config, uri, buildRequestBody(config, prompt, openAiParameters = true), timeout)
        }

        val json = parseObject(successBody(response, config))
        refusalReason(config.providerType, json)?.let {
            throw LlmRequestException(quote("The model declined to answer: $it", config.apiKey))
        }
        val text = responseText(config.providerType, json)
        if (text.isBlank()) {
            throw LlmRequestException(quote(emptyResponseReason(config.providerType, json), config.apiKey))
        }
        text
    }

    /**
     * Fetches the chat model IDs offered by [config]'s endpoint, following the provider's pagination.
     * Models that obviously cannot chat (embeddings, speech, images, ...) are left out.
     */
    fun fetchModels(config: LlmConfig): Result<List<String>> = request(config) {
        val models = linkedSetOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val response = get(config, buildModelsUri(config, cursor), Duration.ofSeconds(MODELS_TIMEOUT_SECONDS))
            val page = parseModelsPage(config.providerType, successBody(response, config))
            page.models.filterTo(models) { isLikelyChatModel(it, config.baseUrl) }
            val previousCursor = cursor
            cursor = page.nextCursor
            pages++
        } while (cursor != null && cursor != previousCursor && pages < MAX_MODEL_PAGES)

        if (models.isEmpty()) {
            throw LlmRequestException("The endpoint offers no chat models.")
        }
        models.toList()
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
        ).map { }

    /**
     * Returns `true` if an OpenAI-compatible server answers at [baseUrl] within [timeoutMillis].
     */
    fun isServerRunning(baseUrl: String, timeoutMillis: Long = 1500): Boolean {
        val config = LlmConfig(LlmProviderType.OPENAI_COMPATIBLE, baseUrl, modelName = "", apiKey = null)
        return request(config) { get(config, buildModelsUri(config), Duration.ofMillis(timeoutMillis)) }
            .fold(onSuccess = { it.statusCode() in 200..299 }, onFailure = { false })
    }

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
                val encodedModel = encode(config.modelName.trim().removePrefix("models/"))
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
     * Builds the model catalog [URI] for [config], continuing after pagination [cursor] when given.
     */
    fun buildModelsUri(config: LlmConfig, cursor: String? = null): URI {
        val base = config.baseUrl.trim().trimEnd('/')
        val fullUrl = when (config.providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> {
                val root = withoutPathEnd(base, "chat/completions")
                if (root.endsWith("/models")) root else "$root/models"
            }
            LlmProviderType.ANTHROPIC -> {
                val root = withoutPathEnd(withoutPathEnd(base, "messages"), "v1")
                "$root/v1/models?limit=$MODELS_PAGE_SIZE" + cursor?.let { "&after_id=${encode(it)}" }.orEmpty()
            }
            LlmProviderType.GEMINI -> {
                val root = withoutPathEnd(base, if (base.contains(":generateContent")) "v1beta.*" else "v1beta")
                "$root/v1beta/models?pageSize=$MODELS_PAGE_SIZE" + cursor?.let { "&pageToken=${encode(it)}" }.orEmpty()
            }
        }
        return URI.create(fullUrl)
    }

    /**
     * Parses one page of [providerType]'s model catalog from [responseBody].
     */
    fun parseModelsPage(providerType: LlmProviderType, responseBody: String): ModelsPage {
        val json = parseObject(responseBody)
        return when (providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> ModelsPage(models = modelIds(json), nextCursor = null)
            LlmProviderType.ANTHROPIC -> ModelsPage(
                models = modelIds(json),
                nextCursor = if (json.bool("has_more")) json.string("last_id") else null,
            )
            LlmProviderType.GEMINI -> ModelsPage(
                models = json.objects("models")
                    .filter { model ->
                        model.array("supportedGenerationMethods").orEmpty().any { it.stringOrNull() == "generateContent" }
                    }
                    .mapNotNull { it.string("name")?.removePrefix("models/") }
                    .distinct(),
                nextCursor = json.string("nextPageToken"),
            )
        }
    }

    /**
     * Returns `false` for model IDs whose name marks them as embedding, speech, image, or similar models.
     */
    fun isLikelyChatModel(modelId: String, baseUrl: String): Boolean {
        val segments = modelId.lowercase().split('-', '_', '/', ':', '.', ' ')
        if (segments.any { it in nonChatSegments }) return false
        return !isOpenAiApi(baseUrl) || segments.none { it in openAiNonChatSegments }
    }

    /**
     * Builds the provider-specific JSON request payload for [config] and [prompt].
     *
     * @param openAiParameters Whether to send only what OpenAI's current models accept
     *   (`max_completion_tokens`, default temperature) instead of the classic parameters understood by local servers.
     */
    fun buildRequestBody(
        config: LlmConfig,
        prompt: PromptMessages,
        openAiParameters: Boolean = isOpenAiApi(config.baseUrl),
    ): String {
        val root = JsonObject()
        val model = config.modelName.trim()
        when (config.providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> {
                root.addProperty("model", model)
                if (openAiParameters) {
                    root.addProperty("max_completion_tokens", MAX_OUTPUT_TOKENS)
                } else {
                    root.addProperty("temperature", 0.2)
                    root.addProperty("max_tokens", MAX_OUTPUT_TOKENS)
                }
                root.add(
                    "messages",
                    jsonArrayOf(message("system", prompt.systemPrompt), message("user", prompt.userPrompt)),
                )
            }
            LlmProviderType.ANTHROPIC -> {
                root.addProperty("model", model)
                root.addProperty("max_tokens", MAX_OUTPUT_TOKENS)
                if (supportsClaudeEffort(model)) {
                    root.add("output_config", JsonObject().apply { addProperty("effort", "low") })
                }
                root.addProperty("system", prompt.systemPrompt)
                root.add("messages", jsonArrayOf(message("user", prompt.userPrompt)))
            }
            LlmProviderType.GEMINI -> {
                root.add("systemInstruction", JsonObject().apply { add("parts", textParts(prompt.systemPrompt)) })
                root.add(
                    "contents",
                    jsonArrayOf(
                        JsonObject().apply {
                            addProperty("role", "user")
                            add("parts", textParts(prompt.userPrompt))
                        },
                    ),
                )
            }
        }
        return gson.toJson(root)
    }

    /**
     * Turns an HTTP error response into one readable line, e.g. `HTTP 404: model 'x' not found`.
     * Any occurrence of [apiKey] echoed back by the server is masked.
     */
    fun describeHttpError(statusCode: Int, responseBody: String, apiKey: String? = null): String {
        val detail = errorMessage(responseBody) ?: when (statusCode) {
            401 -> "Authentication failed. Check the API key."
            403 -> "Access denied. Check the permissions of the API key."
            404 -> "Not found. Check the Base URL and the model ID."
            429 -> "Rate limit reached. Try again later."
            in 300..399 -> "The endpoint redirects elsewhere. Check the Base URL."
            in 500..599 -> "The server failed to handle the request. Try again later."
            else -> "Request failed."
        }
        return quote("HTTP $statusCode: $detail", apiKey)
    }

    /** Extracts the generated text from a response, skipping reasoning. Empty if the response contains no text. */
    internal fun responseText(providerType: LlmProviderType, json: JsonObject): String = when (providerType) {
        LlmProviderType.OPENCODE_GO,
        LlmProviderType.OPENAI_COMPATIBLE,
        -> {
            val content = json.objects("choices").firstOrNull()?.obj("message")?.get("content")
            // Mistral-style servers return typed content parts instead of a plain string.
            val text = content.stringOrNull() ?: joinTextBlocks((content as? JsonArray).objects())
            // Local reasoning models may print their thoughts inline ahead of the answer.
            text.replace(leadingThinkBlock, "")
        }
        LlmProviderType.ANTHROPIC -> joinTextBlocks(json.objects("content"))
        LlmProviderType.GEMINI ->
            json.objects("candidates").firstOrNull()?.obj("content")?.objects("parts").orEmpty()
                .filterNot { it.bool("thought") }
                .joinToString("") { it.string("text").orEmpty() }
    }.trim()

    private fun joinTextBlocks(blocks: List<JsonObject>): String =
        blocks.filter { it.string("type") == "text" }.joinToString("") { it.string("text").orEmpty() }

    /** Returns why the provider declined to answer, or `null` if it did answer. */
    private fun refusalReason(providerType: LlmProviderType, json: JsonObject): String? = when (providerType) {
        LlmProviderType.OPENCODE_GO,
        LlmProviderType.OPENAI_COMPATIBLE,
        -> {
            val choice = json.objects("choices").firstOrNull()
            choice?.obj("message")?.string("refusal")?.takeIf { it.isNotBlank() }
                ?: "content filter".takeIf { choice?.string("finish_reason") == "content_filter" }
        }
        LlmProviderType.ANTHROPIC ->
            if (json.string("stop_reason") == "refusal") {
                val details = json.obj("stop_details")
                details?.string("explanation") ?: details?.string("category") ?: "no reason given"
            } else {
                null
            }
        LlmProviderType.GEMINI -> json.obj("promptFeedback")?.string("blockReason")
    }

    private fun emptyResponseReason(providerType: LlmProviderType, json: JsonObject): String {
        errorMessage(json)?.let { return it }
        val stopReason = when (providerType) {
            LlmProviderType.OPENCODE_GO,
            LlmProviderType.OPENAI_COMPATIBLE,
            -> json.objects("choices").firstOrNull()?.string("finish_reason")
            LlmProviderType.ANTHROPIC -> json.string("stop_reason")
            LlmProviderType.GEMINI -> json.objects("candidates").firstOrNull()?.string("finishReason")
        }
        return when (stopReason?.lowercase()) {
            "length", "max_tokens" -> "The model used its whole output budget for reasoning. Choose a model that reasons less."
            null, "stop", "end_turn" -> "The model returned an empty response."
            else -> "The model returned an empty response ($stopReason)."
        }
    }

    /** Whether Claude [model] accepts `output_config.effort`; unknown IDs are treated as not supporting it. */
    private fun supportsClaudeEffort(model: String): Boolean {
        val (major, minor) = claudeVersion.find(model)?.destructured ?: return false
        return major.toInt() > 4 || (major.toInt() == 4 && (minor.toIntOrNull() ?: 0) >= 6)
    }

    private val LlmProviderType.isOpenAiFormat: Boolean
        get() = this == LlmProviderType.OPENAI_COMPATIBLE || this == LlmProviderType.OPENCODE_GO

    /** Whether [baseUrl] is OpenAI's own API, including its regional hosts such as `eu.api.openai.com`. */
    private fun isOpenAiApi(baseUrl: String): Boolean {
        val host = runCatching { URI(baseUrl.trim()).host }.getOrNull()?.lowercase() ?: return false
        return host == "api.openai.com" || host.endsWith(".api.openai.com")
    }

    private fun rejectsClassicParameters(response: HttpResponse<String>): Boolean {
        if (response.statusCode() != 400) return false
        val message = errorMessage(response.body()) ?: return false
        return "max_tokens" in message || "temperature" in message
    }

    private fun defaultTimeoutSeconds(baseUrl: String): Long =
        if (SemanticUnderstandingSettings.isLocalEndpoint(baseUrl)) LOCAL_TIMEOUT_SECONDS else CLOUD_TIMEOUT_SECONDS

    private fun post(config: LlmConfig, uri: URI, body: String, timeout: Duration): HttpResponse<String> =
        send(config, uri, timeout) { POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)) }

    private fun get(config: LlmConfig, uri: URI, timeout: Duration): HttpResponse<String> =
        send(config, uri, timeout) { GET() }

    private fun send(
        config: LlmConfig,
        uri: URI,
        timeout: Duration,
        method: HttpRequest.Builder.() -> HttpRequest.Builder,
    ): HttpResponse<String> {
        if (uri.scheme !in setOf("http", "https") || uri.host == null) {
            throw LlmRequestException("The Base URL must start with http:// or https://.")
        }
        // They would not be sent
        if (!uri.userInfo.isNullOrEmpty()) {
            throw LlmRequestException("The Base URL must not contain a user name or password.")
        }
        // The JDK would reject such a header with an exception message quoting the whole key.
        if (config.apiKey?.trim().orEmpty().any { it.code !in 0x21..0x7E }) {
            throw LlmRequestException("The API key contains characters that are not allowed. Paste it again.")
        }
        val builder = HttpRequest.newBuilder(uri).method()
        buildHeaders(config).forEach { (name, value) -> builder.header(name, value) }
        return exchange(builder.build(), timeout)
    }

    /**
     * Sends [request] and waits for the complete answer, but no longer than [timeout] and only until the current
     * progress is cancelled. ([HttpRequest.timeout] would not cover the body.)
     */
    private fun exchange(request: HttpRequest, timeout: Duration): HttpResponse<String> {
        val deadline = System.nanoTime() + timeout.toNanos()
        val response = httpClient.sendAsync(request) { LimitedTextSubscriber() }
        try {
            while (true) {
                ProgressManager.checkCanceled()
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw HttpTimeoutException("No complete answer within $timeout")
                try {
                    return response.get(minOf(remaining, CANCELLATION_CHECK_NANOS), TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                    // Not yet
                }
            }
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } finally {
            // Closes the connection if there is no complete answer
            response.cancel(true)
        }
    }

    /** Collects an answer of at most [MAX_RESPONSE_BYTES], while an endless one would fill the memory. */
    private class LimitedTextSubscriber(
        private val text: HttpResponse.BodySubscriber<String> = HttpResponse.BodySubscribers.ofString(StandardCharsets.UTF_8),
    ) : HttpResponse.BodySubscriber<String> by text {
        private var subscription: Flow.Subscription? = null
        private var size = 0L

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription = subscription
            text.onSubscribe(subscription)
        }

        override fun onNext(buffers: List<ByteBuffer>) {
            size += buffers.sumOf { it.remaining() }
            if (size <= MAX_RESPONSE_BYTES) return text.onNext(buffers)
            subscription?.cancel()
            text.onError(LlmRequestException("The answer of the endpoint is too long. Check that the Base URL points to the API."))
        }
    }

    private fun successBody(response: HttpResponse<String>, config: LlmConfig): String {
        if (response.statusCode() !in 200..299) {
            throw LlmRequestException(describeHttpError(response.statusCode(), response.body(), config.apiKey))
        }
        return response.body()
    }

    /** Runs [block], translating every failure but cancellation into an [LlmRequestException] with a readable message. */
    private inline fun <T> request(config: LlmConfig, block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: Exception) {
        if (e is InterruptedException) Thread.currentThread().interrupt()
        Result.failure(
            e as? LlmRequestException
                ?: LlmRequestException(quote(describeFailure(e, withoutSecrets(config.baseUrl)), config.apiKey), e),
        )
    }

    /** The Base URL as shown to the user. Google's documentation has URLs with the API key as a query parameter. */
    private fun withoutSecrets(baseUrl: String): String = baseUrl.trim().substringBefore('?').substringBefore('#')

    private fun describeFailure(error: Exception, url: String): String = when (error) {
        is InterruptedException -> "The request was cancelled."
        is HttpTimeoutException -> "$url did not respond in time."
        is ConnectException -> "Cannot connect to $url. Check that the server is running and the Base URL is correct."
        is IOException -> "The connection to $url failed: ${error.message ?: error.javaClass.simpleName}"
        is IllegalArgumentException -> "The Base URL is not a valid URL."
        else -> "The request failed unexpectedly (${error.javaClass.simpleName})."
    }

    private fun parseObject(body: String): JsonObject {
        val json = try {
            JsonParser.parseString(body)
        } catch (e: JsonParseException) {
            throw LlmRequestException("The endpoint did not return JSON. Check that the Base URL points to the API.", e)
        }
        return json as? JsonObject
            ?: throw LlmRequestException("The endpoint returned an unexpected response. Check that the Base URL points to the API.")
    }

    private fun errorMessage(body: String): String? {
        val json = runCatching { JsonParser.parseString(body) }.getOrNull()
        // Gemini wraps some errors in a one-element array.
        val root = (json as? JsonArray)?.firstOrNull() ?: json
        return (root as? JsonObject)?.let(::errorMessage)
    }

    private fun errorMessage(json: JsonObject): String? =
        listOf(json.obj("error")?.string("message"), json.string("error"), json.string("message"), json.string("detail"))
            .firstOrNull { !it.isNullOrBlank() }
            ?.replace(Regex("\\s+"), " ")
            ?.trim()

    /** Prepares a message with text of the server for being shown and logged. */
    private fun quote(message: String, apiKey: String?): String = clip(redact(message, apiKey))

    private fun redact(message: String, apiKey: String?): String {
        val key = apiKey?.trim().orEmpty()
        val withoutKey = if (key.isEmpty()) message else message.replace(key, "***")
        return withoutKey.replace(keyLikeToken, "***")
    }

    private fun clip(message: String): String =
        if (message.length <= MAX_ERROR_LENGTH) message else message.take(MAX_ERROR_LENGTH - 1).trimEnd() + "…"

    /** Removes `/<pattern>` from the end of [url], unless it is the host that matches: requests must not go to another one. */
    private fun withoutPathEnd(url: String, pattern: String): String = url.replace(Regex("(?<!/)/$pattern$"), "")

    private fun encode(value: String): String = URLEncoder.encode(value, StandardCharsets.UTF_8)

    private fun message(role: String, content: String): JsonObject = JsonObject().apply {
        addProperty("role", role)
        addProperty("content", content)
    }

    private fun textParts(text: String): JsonArray = jsonArrayOf(JsonObject().apply { addProperty("text", text) })

    private fun jsonArrayOf(vararg elements: JsonObject): JsonArray = JsonArray().apply { elements.forEach(::add) }

    private fun modelIds(json: JsonObject): List<String> =
        json.objects("data").mapNotNull { it.string("id")?.trim()?.takeIf(String::isNotEmpty) }.distinct()

    // Providers answer `null` or omit fields freely, so every access tolerates a missing or differently typed value.
    private fun JsonObject.obj(name: String): JsonObject? = get(name) as? JsonObject
    private fun JsonObject.array(name: String): JsonArray? = get(name) as? JsonArray
    private fun JsonObject.objects(name: String): List<JsonObject> = array(name).objects()
    private fun JsonObject.string(name: String): String? = get(name).stringOrNull()
    private fun JsonObject.bool(name: String): Boolean =
        (get(name) as? JsonPrimitive)?.takeIf { it.isBoolean }?.asBoolean ?: false

    private fun JsonArray?.objects(): List<JsonObject> = this?.filterIsInstance<JsonObject>().orEmpty()
    private fun JsonArray?.orEmpty(): Iterable<JsonElement> = this ?: emptyList()
    private fun JsonElement?.stringOrNull(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.asString
}
