package com.semanticunderstanding.core.settings

/**
 * Well-known LLM providers offered by the [ProviderSetupWizard].
 *
 * @property displayName Provider name shown in the wizard.
 * @property description One-line explanation helping the user to choose.
 * @property providerType Wire format spoken by the provider.
 * @property baseUrl Prefilled Base URL, or an empty string if the user has to provide one.
 * @property helpUrl Page where the user gets an API key or, for local providers, the server itself.
 * @property modelPreferences Model IDs or ID fragments suited to short summaries, best first. The first entry is
 *   suggested as is when the model catalog cannot be read.
 */
enum class ProviderPreset(
    val displayName: String,
    val description: String,
    val providerType: LlmProviderType,
    val baseUrl: String,
    val helpUrl: String?,
    val modelPreferences: List<String>,
) {
    OLLAMA(
        displayName = "Ollama",
        description = "Runs open models on this machine. Free, and your code never leaves it.",
        providerType = LlmProviderType.OPENAI_COMPATIBLE,
        baseUrl = "http://localhost:11434/v1",
        helpUrl = "https://ollama.com/download",
        modelPreferences = listOf("qwen2.5-coder:7b", "coder", "code"),
    ),
    LM_STUDIO(
        displayName = "LM Studio",
        description = "Desktop app running open models on this machine. Start its local server first.",
        providerType = LlmProviderType.OPENAI_COMPATIBLE,
        baseUrl = "http://localhost:1234/v1",
        helpUrl = "https://lmstudio.ai/download",
        modelPreferences = listOf("qwen2.5-coder-7b-instruct", "coder", "code"),
    ),
    OPENAI(
        displayName = "OpenAI",
        description = "GPT models in the cloud. Needs an API key with billing enabled.",
        providerType = LlmProviderType.OPENAI_COMPATIBLE,
        baseUrl = "https://api.openai.com/v1",
        helpUrl = "https://platform.openai.com/api-keys",
        modelPreferences = listOf("gpt-6-luna", "luna", "nano", "mini"),
    ),
    ANTHROPIC(
        displayName = "Anthropic",
        description = "Claude models in the cloud. Needs an API key from the Claude Console.",
        providerType = LlmProviderType.ANTHROPIC,
        baseUrl = LlmProviderType.ANTHROPIC.defaultBaseUrl,
        helpUrl = "https://platform.claude.com/keys/api-keys",
        modelPreferences = listOf(LlmProviderType.ANTHROPIC.exampleModel, "haiku", "sonnet"),
    ),
    GEMINI(
        displayName = "Google Gemini",
        description = "Gemini models in the cloud. Needs an API key from Google AI Studio.",
        providerType = LlmProviderType.GEMINI,
        baseUrl = LlmProviderType.GEMINI.defaultBaseUrl,
        helpUrl = "https://aistudio.google.com/api-keys",
        modelPreferences = listOf(LlmProviderType.GEMINI.exampleModel, "flash-lite", "flash"),
    ),
    OPENCODE_GO(
        displayName = "OpenCode Go",
        description = "Subscription to open coding models. Reuses the key of an installed OpenCode CLI.",
        providerType = LlmProviderType.OPENCODE_GO,
        baseUrl = LlmProviderType.OPENCODE_GO.defaultBaseUrl,
        helpUrl = "https://opencode.ai/zen",
        modelPreferences = listOf(LlmProviderType.OPENCODE_GO.exampleModel, "flash"),
    ),
    CUSTOM(
        displayName = "Custom OpenAI-compatible endpoint",
        description = "Any other server or gateway offering /chat/completions, e.g. vLLM, llama.cpp, or LiteLLM.",
        providerType = LlmProviderType.OPENAI_COMPATIBLE,
        baseUrl = "",
        helpUrl = null,
        modelPreferences = emptyList(),
    );

    /** Whether the provider runs on the user's machine and works without an API key. */
    val isLocal: Boolean
        get() = SemanticUnderstandingSettings.isLocalEndpoint(baseUrl)

    /** Model suggested when the catalog is unavailable, or an empty string if there is no sensible guess. */
    val defaultModel: String
        get() = modelPreferences.firstOrNull().orEmpty()

    /**
     * Picks the model to preselect from the discovered [models]: [current] if it is offered, otherwise the best
     * match of [modelPreferences] (exact ID before fragment), otherwise the first model.
     */
    fun pickModel(models: List<String>, current: String): String {
        if (current in models) return current
        return modelPreferences.firstNotNullOfOrNull { preference ->
            models.firstOrNull { it == preference } ?: models.firstOrNull { preference in it.lowercase() }
        } ?: models.firstOrNull().orEmpty()
    }

    companion object {
        /**
         * Returns the preset a stored connection was most likely created from, or [CUSTOM] if none matches.
         */
        fun matching(providerType: LlmProviderType, baseUrl: String): ProviderPreset {
            val url = baseUrl.trim().trimEnd('/')
            return entries.firstOrNull { it != CUSTOM && it.providerType == providerType && it.baseUrl == url }
                ?: entries.firstOrNull { providerType != LlmProviderType.OPENAI_COMPATIBLE && it.providerType == providerType }
                ?: CUSTOM
        }
    }
}
