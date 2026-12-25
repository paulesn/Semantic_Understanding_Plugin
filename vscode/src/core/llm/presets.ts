/** API formats a model can be reached through; the values of the `semanticUnderstanding.provider` setting. */
export type ProviderId = 'opencode-go' | 'openai-compatible' | 'anthropic' | 'gemini';

/** A well-known provider offered by the setup wizard. */
export interface ProviderPreset {
    readonly id: string;
    readonly displayName: string;
    /** One-line explanation helping the user to choose. */
    readonly description: string;
    readonly provider: ProviderId;
    /** Prefilled base URL, or an empty string if the user has to provide one. */
    readonly baseUrl: string;
    /** Page where the user gets an API key or, for local providers, the server itself. */
    readonly helpUrl?: string;
    /**
     * Model IDs or ID fragments suited to short summaries, best first. The first entry is suggested as is when the
     * model catalog cannot be read.
     */
    readonly modelPreferences: readonly string[];
}

/** Preset for servers the extension does not know. */
export const CUSTOM_PRESET: ProviderPreset = {
    id: 'custom',
    displayName: 'Custom OpenAI-compatible endpoint',
    description: 'Any other server or gateway offering /chat/completions, e.g. vLLM, llama.cpp, or LiteLLM.',
    provider: 'openai-compatible',
    baseUrl: '',
    modelPreferences: [],
};

/** All providers offered by the setup wizard, in display order. */
export const PROVIDER_PRESETS: readonly ProviderPreset[] = [
    {
        id: 'ollama',
        displayName: 'Ollama',
        description: 'Runs open models on this machine. Free, and your code never leaves it.',
        provider: 'openai-compatible',
        baseUrl: 'http://localhost:11434/v1',
        helpUrl: 'https://ollama.com/download',
        modelPreferences: ['qwen2.5-coder:7b', 'coder', 'code'],
    },
    {
        id: 'lm-studio',
        displayName: 'LM Studio',
        description: 'Desktop app running open models on this machine. Start its local server first.',
        provider: 'openai-compatible',
        baseUrl: 'http://localhost:1234/v1',
        helpUrl: 'https://lmstudio.ai/download',
        modelPreferences: ['qwen2.5-coder-7b-instruct', 'coder', 'code'],
    },
    {
        id: 'openai',
        displayName: 'OpenAI',
        description: 'GPT models in the cloud. Needs an API key with billing enabled.',
        provider: 'openai-compatible',
        baseUrl: 'https://api.openai.com/v1',
        helpUrl: 'https://platform.openai.com/api-keys',
        modelPreferences: ['gpt-6-luna', 'luna', 'nano', 'mini'],
    },
    {
        id: 'anthropic',
        displayName: 'Anthropic',
        description: 'Claude models in the cloud. Needs an API key from the Claude Console.',
        provider: 'anthropic',
        baseUrl: 'https://api.anthropic.com',
        helpUrl: 'https://platform.claude.com/keys/api-keys',
        modelPreferences: ['claude-haiku-5-5', 'haiku', 'sonnet'],
    },
    {
        id: 'gemini',
        displayName: 'Google Gemini',
        description: 'Gemini models in the cloud. Needs an API key from Google AI Studio.',
        provider: 'gemini',
        baseUrl: 'https://generativelanguage.googleapis.com',
        helpUrl: 'https://aistudio.google.com/api-keys',
        modelPreferences: ['gemini-3.5-flash-lite', 'flash-lite', 'flash'],
    },
    {
        id: 'opencode-go',
        displayName: 'OpenCode Go',
        description: 'Subscription to open coding models. Reuses the key of an installed OpenCode CLI.',
        provider: 'opencode-go',
        baseUrl: 'https://opencode.ai/zen/go/v1',
        helpUrl: 'https://opencode.ai/zen',
        modelPreferences: ['deepseek-v4.1-flash', 'flash'],
    },
    CUSTOM_PRESET,
];

/** The preset a stored connection was most likely created from, or the custom one if none matches. */
export function presetFor(provider: ProviderId, baseUrl: string): ProviderPreset {
    const url = baseUrl.trim().replace(/\/+$/, '');
    const candidates = PROVIDER_PRESETS.filter((preset) => preset !== CUSTOM_PRESET && preset.provider === provider);
    const fallback = provider === 'openai-compatible' ? undefined : candidates[0];
    return candidates.find((preset) => preset.baseUrl === url) ?? fallback ?? CUSTOM_PRESET;
}

/** Model suggested when the catalog is unavailable, or an empty string if there is no sensible guess. */
export function defaultModel(preset: ProviderPreset): string {
    return preset.modelPreferences[0] ?? '';
}

/**
 * Picks the model to preselect from the discovered `models`: `current` if it is offered, otherwise the best match of the
 * preset's preferences (exact ID before fragment), otherwise the first model.
 */
export function pickModel(preset: ProviderPreset, models: readonly string[], current: string): string {
    if (models.includes(current)) {
        return current;
    }
    for (const preference of preset.modelPreferences) {
        const match = models.find((model) => model === preference) ?? models.find((model) => model.toLowerCase().includes(preference));
        if (match !== undefined) {
            return match;
        }
    }
    return models[0] ?? '';
}

/** Parses an absolute `http` or `https` URL, or returns `undefined` if `url` is none. */
export function parseHttpUrl(url: string): URL | undefined {
    const trimmed = url.trim();
    // The URL parser is lenient: it would read "http:/path" as a host and escape spaces
    return /^https?:\/\/[^/?#\s][^\s]*$/.test(trimmed) && URL.canParse(trimmed) ? new URL(trimmed) : undefined;
}

/** Whether `url` points to a server on this machine, which needs no API key. */
export function isLocalEndpoint(url: string): boolean {
    const host = parseHttpUrl(url)?.hostname.toLowerCase();
    return host === 'localhost' || host === '127.0.0.1' || host === '[::1]' || host === '0.0.0.0';
}

/** Explains why a connection cannot be used, or returns `undefined` if nothing obvious is missing. */
export function connectionProblem(preset: ProviderPreset, baseUrl: string, apiKey: string): string | undefined {
    if (parseHttpUrl(baseUrl) === undefined) {
        return 'Enter a Base URL starting with http:// or https://.';
    }
    if (isLocalEndpoint(baseUrl) || apiKey.trim() !== '') {
        return undefined;
    }
    return preset === CUSTOM_PRESET
        ? 'Enter an API key. If the server does not check it, any placeholder will do.'
        : `Enter your ${preset.displayName} API key.`;
}

/** Whether the settings suffice to call a model. Servers on this machine do not need an API key. */
export function isModelConfigured(baseUrl: string, model: string, hasApiKey: boolean): boolean {
    return baseUrl.trim() !== '' && model.trim() !== '' && (hasApiKey || isLocalEndpoint(baseUrl));
}
