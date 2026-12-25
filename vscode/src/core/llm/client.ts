import { randomUUID } from 'node:crypto';
import { isLocalEndpoint, parseHttpUrl, type ProviderId } from './presets.ts';
import type { PromptMessages } from './promptBuilder.ts';

/** Connection to a language model. Never log it: it contains the API key. */
export interface LlmConfig {
    readonly provider: ProviderId;
    readonly baseUrl: string;
    readonly model: string;
    readonly apiKey?: string;
    /** Value of the session header required by OpenCode; defaults to one per process. */
    readonly sessionId?: string;
}

/** Options shared by all requests. */
export interface RequestOptions {
    /** Cancels the request. */
    readonly signal?: AbortSignal;
    readonly timeoutMs?: number;
    /** Replaces the global `fetch`, for tests. */
    readonly fetch?: typeof fetch;
}

/** Failed request whose `message` is readable and safe enough to be shown to the user as is. */
export class LlmRequestError extends Error {
    override readonly name = 'LlmRequestError';
}

/** One page of a provider's model catalog. */
export interface ModelsPage {
    /** Usable model IDs in the provider's order. */
    readonly models: readonly string[];
    /** Pagination cursor of the following page; missing on the last one. */
    readonly nextCursor?: string;
}

/**
 * Upper bound for one description. The visible answer needs about 100 tokens, but reasoning models spend hidden
 * thinking tokens from the same budget and return no text at all when it runs out.
 */
const MAX_OUTPUT_TOKENS = 4096;

const ANTHROPIC_VERSION = '2026-10-21';
const CLOUD_TIMEOUT_MS = 60_000;

/** Local servers load the model into memory on the first request, which can take minutes. */
const LOCAL_TIMEOUT_MS = 180_000;
const MODELS_TIMEOUT_MS = 15_000;
const PROBE_TIMEOUT_MS = 1500;
const MODELS_PAGE_SIZE = 1000;
const MAX_MODEL_PAGES = 20;

/** Far more than any answer or model catalog takes, so only broken servers send more. */
const MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

const MAX_ERROR_LENGTH = 300;

/** Name segments identifying models that cannot answer a chat prompt with text. */
const NON_CHAT_SEGMENTS: ReadonlySet<string> = new Set([
    ...['embed', 'embedding', 'embeddings', 'rerank', 'reranker', 'tts', 'whisper', 'transcribe', 'translate'],
    ...['audio', 'realtime', 'image', 'dall', 'imagen', 'sora', 'veo', 'moderation'],
]);

/** Further segments that are only unambiguous in OpenAI's own catalog (completion-only and voice models). */
const OPENAI_NON_CHAT_SEGMENTS: ReadonlySet<string> = new Set(['instruct', 'davinci', 'babbage', 'live']);

const defaultSessionId = `ses_${randomUUID().replaceAll('-', '')}`;

/**
 * Sends `prompt` to the configured model and resolves to the generated text, without any reasoning. Rejects with an
 * `LlmRequestError`.
 */
export async function generateText(config: LlmConfig, prompt: PromptMessages, options: RequestOptions = {}): Promise<string> {
    const timeoutMs = options.timeoutMs ?? (isLocalEndpoint(config.baseUrl) ? LOCAL_TIMEOUT_MS : CLOUD_TIMEOUT_MS);
    const post = (openAiParameters: boolean): Promise<HttpResult> =>
        send(config, endpointUrl(config), { ...options, timeoutMs }, JSON.stringify(requestBody(config, prompt, openAiParameters)));

    const usesOpenAiParameters = isOpenAiApi(config.baseUrl);
    let response = await post(usesOpenAiParameters);
    // Gateways in front of OpenAI models (LiteLLM, Azure, ...) enforce OpenAI's rules under a different host
    if (isOpenAiFormat(config.provider) && !usesOpenAiParameters && rejectsClassicParameters(response)) {
        response = await post(true);
    }

    const json = parseObject(successBody(response, config));
    const refusal = refusalReason(config.provider, json);
    if (refusal !== undefined) {
        throw new LlmRequestError(quote(`The model declined to answer: ${refusal}`, config.apiKey));
    }
    const text = responseText(config.provider, json);
    if (text === '') {
        throw new LlmRequestError(emptyResponseReason(config, json));
    }
    return text;
}

/**
 * Lists the models offered by the endpoint, following the provider's pagination. Models that obviously cannot chat
 * (embeddings, speech, images, ...) are left out. Rejects with an `LlmRequestError`.
 */
export async function fetchModels(config: LlmConfig, options: RequestOptions = {}): Promise<string[]> {
    const models = new Set<string>();
    let cursor: string | undefined;
    for (let pages = 0; pages < MAX_MODEL_PAGES; pages++) {
        const response = await send(config, modelsUrl(config, cursor), { timeoutMs: MODELS_TIMEOUT_MS, ...options });
        const page = parseModelsPage(config.provider, successBody(response, config));
        for (const model of page.models.filter((id) => isLikelyChatModel(id, config.baseUrl))) {
            models.add(model);
        }
        if (page.nextCursor === undefined || page.nextCursor === cursor) {
            break;
        }
        cursor = page.nextCursor;
    }
    if (models.size === 0) {
        throw new LlmRequestError('The endpoint offers no chat models.');
    }
    return [...models];
}

/** Runs a minimal prompt to verify endpoint, model ID, and API key. Rejects with an `LlmRequestError`. */
export async function testConnection(config: LlmConfig, options: RequestOptions = {}): Promise<void> {
    await generateText(config, { systemPrompt: 'Reply with OK.', userPrompt: 'Ping' }, options);
}

/** Whether an OpenAI-compatible server answers at `baseUrl` right now. */
export async function isServerRunning(baseUrl: string, options: RequestOptions = {}): Promise<boolean> {
    const config: LlmConfig = { provider: 'openai-compatible', baseUrl, model: '' };
    try {
        return isSuccess(await send(config, modelsUrl(config), { timeoutMs: PROBE_TIMEOUT_MS, ...options }));
    } catch {
        return false;
    }
}

/** HTTP headers for requests with `config`, including authentication. */
export function requestHeaders(config: LlmConfig): Record<string, string> {
    const apiKey = config.apiKey?.trim() ?? '';
    const needsSession = config.provider === 'opencode-go' || config.baseUrl.toLowerCase().includes('opencode.ai');
    return {
        'Content-Type': 'application/json',
        ...(apiKey !== '' && authenticationHeader(config.provider, apiKey)),
        ...(config.provider === 'anthropic' && { 'anthropic-version': ANTHROPIC_VERSION }),
        ...(needsSession && { 'x-opencode-session': config.sessionId?.trim() || defaultSessionId }),
    };
}

function authenticationHeader(provider: ProviderId, apiKey: string): Record<string, string> {
    switch (provider) {
        case 'anthropic':
            return { 'x-api-key': apiKey };
        case 'gemini':
            return { 'x-goog-api-key': apiKey };
        default:
            return { Authorization: `Bearer ${apiKey}` };
    }
}

/** URL to which prompts are posted. */
export function endpointUrl(config: LlmConfig): string {
    const base = trimmedBaseUrl(config);
    switch (config.provider) {
        case 'anthropic':
            if (base.endsWith('/v1/messages')) {
                return base;
            }
            return base.endsWith('/v1') ? `${base}/messages` : `${base}/v1/messages`;
        case 'gemini': {
            if (base.includes(':generateContent')) {
                return base;
            }
            const model = encodeURIComponent(config.model.trim().replace(/^models\//, ''));
            return `${base.replace(/\/v1beta$/, '')}/v1beta/models/${model}:generateContent`;
        }
        default:
            return base.endsWith('/chat/completions') ? base : `${base}/chat/completions`;
    }
}

/** URL of the model catalog, continuing after the pagination `cursor` when given. */
export function modelsUrl(config: LlmConfig, cursor?: string): string {
    const base = trimmedBaseUrl(config);
    const continuation = (parameter: string): string => (cursor === undefined ? '' : `&${parameter}=${encodeURIComponent(cursor)}`);
    switch (config.provider) {
        case 'anthropic': {
            const root = withoutPathEnd(withoutPathEnd(base, 'messages'), 'v1');
            return `${root}/v1/models?limit=${MODELS_PAGE_SIZE}${continuation('after_id')}`;
        }
        case 'gemini': {
            const root = withoutPathEnd(base, base.includes(':generateContent') ? 'v1beta.*' : 'v1beta');
            return `${root}/v1beta/models?pageSize=${MODELS_PAGE_SIZE}${continuation('pageToken')}`;
        }
        default: {
            const root = withoutPathEnd(base, 'chat/completions');
            return root.endsWith('/models') ? root : `${root}/models`;
        }
    }
}

/** Removes `/<pattern>` from the end of `url`, unless it is the host that matches: requests must not go to another one. */
function withoutPathEnd(url: string, pattern: string): string {
    return url.replace(new RegExp(`(?<!/)/${pattern}$`), '');
}

/** Parses one page of a provider's model catalog. */
export function parseModelsPage(provider: ProviderId, body: string): ModelsPage {
    const json = parseObject(body);
    if (provider === 'gemini') {
        const models = objects(json['models'])
            .filter((model) => array(model['supportedGenerationMethods']).includes('generateContent'))
            .flatMap((model) => nonEmpty(string(model['name'])?.replace(/^models\//, '')));
        return modelsPage(models, string(json['nextPageToken']));
    }
    const models = objects(json['data']).flatMap((model) => nonEmpty(string(model['id'])?.trim()));
    return modelsPage(models, provider === 'anthropic' && json['has_more'] === true ? string(json['last_id']) : undefined);
}

function modelsPage(models: readonly string[], nextCursor: string | undefined): ModelsPage {
    return { models: [...new Set(models)], ...(nextCursor !== undefined && { nextCursor }) };
}

/** Returns `false` for model IDs whose name marks them as embedding, speech, image, or similar models. */
export function isLikelyChatModel(modelId: string, baseUrl: string): boolean {
    const segments = modelId.toLowerCase().split(/[-_/:. ]/);
    return (
        !segments.some((segment) => NON_CHAT_SEGMENTS.has(segment)) &&
        !(isOpenAiApi(baseUrl) && segments.some((segment) => OPENAI_NON_CHAT_SEGMENTS.has(segment)))
    );
}

/**
 * Builds the provider-specific JSON request for `prompt`.
 *
 * @param openAiParameters Whether to send only what OpenAI's current models accept (`max_completion_tokens`, default
 *   temperature) instead of the classic parameters understood by local servers.
 */
export function requestBody(
    config: LlmConfig,
    prompt: PromptMessages,
    openAiParameters: boolean = isOpenAiApi(config.baseUrl),
): Record<string, unknown> {
    const model = config.model.trim();
    switch (config.provider) {
        case 'anthropic':
            return {
                model,
                max_tokens: MAX_OUTPUT_TOKENS,
                ...(supportsClaudeEffort(model) && { output_config: { effort: 'low' } }),
                system: prompt.systemPrompt,
                messages: [{ role: 'user', content: prompt.userPrompt }],
            };
        case 'gemini':
            return {
                systemInstruction: { parts: [{ text: prompt.systemPrompt }] },
                contents: [{ role: 'user', parts: [{ text: prompt.userPrompt }] }],
            };
        default:
            return {
                model,
                ...(openAiParameters
                    ? { max_completion_tokens: MAX_OUTPUT_TOKENS }
                    : { temperature: 0.2, max_tokens: MAX_OUTPUT_TOKENS }),
                messages: [
                    { role: 'system', content: prompt.systemPrompt },
                    { role: 'user', content: prompt.userPrompt },
                ],
            };
    }
}

/**
 * Turns an HTTP error response into one readable line, e.g. `HTTP 404: model 'x' not found`. API keys echoed by the
 * server are masked.
 */
export function describeHttpError(status: number, body: string, apiKey?: string): string {
    return quote(`HTTP ${status}: ${errorMessage(tryParse(body)) ?? statusHint(status)}`, apiKey);
}

function statusHint(status: number): string {
    switch (status) {
        case 401:
            return 'Authentication failed. Check the API key.';
        case 403:
            return 'Access denied. Check the permissions of the API key.';
        case 404:
            return 'Not found. Check the Base URL and the model ID.';
        case 429:
            return 'Rate limit reached. Try again later.';
        default:
            if (status >= 300 && status < 400) {
                return 'The endpoint redirects elsewhere. Check the Base URL.';
            }
            return status >= 500 ? 'The server failed to handle the request. Try again later.' : 'Request failed.';
    }
}

/** Extracts the generated text from a response, skipping reasoning. Empty if the response contains no text. */
export function responseText(provider: ProviderId, json: JsonObject): string {
    switch (provider) {
        case 'anthropic':
            return joinTextBlocks(json['content']).trim();
        case 'gemini':
            return objects(object(objects(json['candidates'])[0]?.['content'])['parts'])
                .filter((part) => part['thought'] !== true)
                .map((part) => string(part['text']) ?? '')
                .join('')
                .trim();
        default: {
            const content = object(objects(json['choices'])[0]?.['message'])['content'];
            // Mistral-style servers return typed content parts instead of a plain string
            const text = string(content) ?? joinTextBlocks(content);
            // Local reasoning models may print their thoughts inline ahead of the answer
            return text.replace(/^\s*<think>.*?(?:<\/think>|$)/s, '').trim();
        }
    }
}

function joinTextBlocks(blocks: unknown): string {
    return objects(blocks)
        .filter((block) => block['type'] === 'text')
        .map((block) => string(block['text']) ?? '')
        .join('');
}

/** Why the provider declined to answer, or `undefined` if it did answer. */
function refusalReason(provider: ProviderId, json: JsonObject): string | undefined {
    switch (provider) {
        case 'anthropic': {
            const details = object(json['stop_details']);
            const reason = string(details['explanation']) ?? string(details['category']) ?? 'no reason given';
            return json['stop_reason'] === 'refusal' ? reason : undefined;
        }
        case 'gemini':
            return string(object(json['promptFeedback'])['blockReason']);
        default: {
            const choice = object(objects(json['choices'])[0]);
            const refusal = string(object(choice['message'])['refusal'])?.trim();
            return refusal || (choice['finish_reason'] === 'content_filter' ? 'content filter' : undefined);
        }
    }
}

function emptyResponseReason({ provider, apiKey }: LlmConfig, json: JsonObject): string {
    const message = errorMessage(json);
    if (message !== undefined) {
        return quote(message, apiKey);
    }
    const reason = stopReason(provider, json);
    switch (reason?.toLowerCase()) {
        case 'length':
        case 'max_tokens':
            return 'The model used its whole output budget for reasoning. Choose a model that reasons less.';
        case undefined:
        case 'stop':
        case 'end_turn':
            return 'The model returned an empty response.';
        default:
            return quote(`The model returned an empty response (${reason}).`, apiKey);
    }
}

function stopReason(provider: ProviderId, json: JsonObject): string | undefined {
    switch (provider) {
        case 'anthropic':
            return string(json['stop_reason']);
        case 'gemini':
            return string(objects(json['candidates'])[0]?.['finishReason']);
        default:
            return string(objects(json['choices'])[0]?.['finish_reason']);
    }
}

/** Whether a Claude model accepts `output_config.effort`; unknown IDs are treated as not supporting it. */
function supportsClaudeEffort(model: string): boolean {
    const version = /claude-(?:opus|sonnet|haiku|fable|mythos)-(\d+)(?:-(\d{1,2}))?(?!\d)/.exec(model);
    const major = Number(version?.[1] ?? 0);
    return major > 4 || (major === 4 && Number(version?.[2] ?? 0) >= 6);
}

function isOpenAiFormat(provider: ProviderId): boolean {
    return provider === 'openai-compatible' || provider === 'opencode-go';
}

/** Whether `baseUrl` is OpenAI's own API, including its regional hosts such as `eu.api.openai.com`. */
function isOpenAiApi(baseUrl: string): boolean {
    const host = parseHttpUrl(baseUrl)?.hostname ?? '';
    return host === 'api.openai.com' || host.endsWith('.api.openai.com');
}

function rejectsClassicParameters(response: HttpResult): boolean {
    const message = response.status === 400 ? errorMessage(tryParse(response.body)) : undefined;
    return message !== undefined && (message.includes('max_tokens') || message.includes('temperature'));
}

function trimmedBaseUrl(config: LlmConfig): string {
    return config.baseUrl.trim().replace(/\/+$/, '');
}

interface HttpResult {
    readonly status: number;
    readonly body: string;
}

function isSuccess({ status }: HttpResult): boolean {
    return status >= 200 && status < 300;
}

function successBody(response: HttpResult, config: LlmConfig): string {
    if (!isSuccess(response)) {
        throw new LlmRequestError(describeHttpError(response.status, response.body, config.apiKey));
    }
    return response.body;
}

/** Sends a GET request, or a POST request if there is a `body`. Every failure is translated into a readable message. */
async function send(config: LlmConfig, url: string, options: RequestOptions & { timeoutMs: number }, body?: string): Promise<HttpResult> {
    if (!/^https?:\/\/[^/]/.test(url)) {
        throw new LlmRequestError('The Base URL must start with http:// or https://.');
    }
    const { username, password } = parseHttpUrl(url) ?? {};
    if (username === undefined) {
        throw new LlmRequestError('The Base URL is not a valid URL.');
    }
    // `fetch` would reject them with a message quoting the password
    if (username !== '' || password !== '') {
        throw new LlmRequestError('The Base URL must not contain a user name or password.');
    }
    // `fetch` would reject such a header with a message quoting the whole key
    if (/[^\x21-\x7e]/.test(config.apiKey?.trim() ?? '')) {
        throw new LlmRequestError('The API key contains characters that are not allowed. Paste it again.');
    }
    const timeout = AbortSignal.timeout(options.timeoutMs);
    try {
        const response = await (options.fetch ?? fetch)(url, {
            method: body === undefined ? 'GET' : 'POST',
            headers: requestHeaders(config),
            // A redirect could carry the API key to another host
            redirect: 'manual',
            signal: options.signal === undefined ? timeout : AbortSignal.any([options.signal, timeout]),
            ...(body !== undefined && { body }),
        });
        return { status: response.status, body: await readBody(response) };
    } catch (error) {
        if (options.signal?.aborted === true) {
            throw new LlmRequestError('The request was cancelled.', { cause: error });
        }
        if (error instanceof LlmRequestError) {
            throw error;
        }
        throw new LlmRequestError(quote(describeFailure(error, timeout.aborted, withoutSecrets(config.baseUrl)), config.apiKey), { cause: error });
    }
}

async function readBody(response: Response): Promise<string> {
    const chunks: Uint8Array[] = [];
    let size = 0;
    // Leaving the loop early closes the connection
    for await (const chunk of response.body ?? []) {
        size += chunk.length;
        if (size > MAX_RESPONSE_BYTES) {
            throw new LlmRequestError('The answer of the endpoint is too long. Check that the Base URL points to the API.');
        }
        chunks.push(chunk);
    }
    return new TextDecoder().decode(Buffer.concat(chunks));
}

/** The Base URL as shown to the user. Google's documentation has URLs with the API key as a query parameter. */
function withoutSecrets(baseUrl: string): string {
    return baseUrl.trim().replace(/[?#].*$/, '');
}

/** Error codes of Node.js and its `fetch` implementation. */
const TIMEOUT_CODES = ['ETIMEDOUT', 'UND_ERR_CONNECT_TIMEOUT', 'UND_ERR_HEADERS_TIMEOUT', 'UND_ERR_BODY_TIMEOUT'];
const CONNECTION_CODES = ['ECONNREFUSED', 'ENOTFOUND', 'EAI_AGAIN', 'EHOSTUNREACH', 'ENETUNREACH'];

function describeFailure(error: unknown, timedOut: boolean, baseUrl: string): string {
    // `fetch` hides the reason in the cause of a generic "fetch failed"
    const cause = error instanceof Error && error.cause instanceof Error ? error.cause : error;
    const code = string(object(cause)['code']) ?? '';
    const message = cause instanceof Error && cause.message !== '' ? cause.message : code || 'unknown error';
    if (timedOut || TIMEOUT_CODES.includes(code)) {
        return `${baseUrl} did not respond in time.`;
    }
    // Electron's network stack, which VS Code may use for `fetch`, only has messages like "net::ERR_CONNECTION_REFUSED"
    const hasNoConnection = /ERR_(?:CONNECTION_REFUSED|NAME_NOT_RESOLVED|ADDRESS_UNREACHABLE|INTERNET_DISCONNECTED)/.test(message);
    if (CONNECTION_CODES.includes(code) || hasNoConnection) {
        return `Cannot connect to ${baseUrl}. Check that the server is running and the Base URL is correct.`;
    }
    return `The connection to ${baseUrl} failed: ${message}`;
}

// Providers answer `null` or omit fields freely, so every access tolerates a missing or differently typed value.
type JsonObject = Readonly<Record<string, unknown>>;

function isObject(value: unknown): value is JsonObject {
    return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function object(value: unknown): JsonObject {
    return isObject(value) ? value : {};
}

function array(value: unknown): readonly unknown[] {
    return Array.isArray(value) ? value : [];
}

function objects(value: unknown): readonly JsonObject[] {
    return array(value).filter(isObject);
}

function string(value: unknown): string | undefined {
    return typeof value === 'string' ? value : undefined;
}

function nonEmpty(value: string | undefined): readonly string[] {
    return value === undefined || value === '' ? [] : [value];
}

function tryParse(body: string): unknown {
    try {
        return JSON.parse(body);
    } catch {
        return undefined;
    }
}

function parseObject(body: string): JsonObject {
    const json = tryParse(body);
    if (json === undefined) {
        throw new LlmRequestError('The endpoint did not return JSON. Check that the Base URL points to the API.');
    }
    if (!isObject(json)) {
        throw new LlmRequestError('The endpoint returned an unexpected response. Check that the Base URL points to the API.');
    }
    return json;
}

/** Finds the error message in a response of any provider. */
function errorMessage(json: unknown): string | undefined {
    // Gemini wraps some errors in a one-element array
    const root = object(Array.isArray(json) ? json[0] : json);
    return [object(root['error'])['message'], root['error'], root['message'], root['detail']]
        .flatMap((candidate) => nonEmpty(string(candidate)?.replace(/\s+/g, ' ').trim()))
        .at(0);
}

/** Prepares a message with text of the server for being shown and logged. */
function quote(message: string, apiKey: string | undefined): string {
    return clip(redact(message, apiKey));
}

function redact(message: string, apiKey: string | undefined): string {
    const key = apiKey?.trim() ?? '';
    const withoutKey = key === '' ? message : message.replaceAll(key, '***');
    return withoutKey.replace(/\b(?:sk-[\w*-]{4,}|AIza[\w-]{10,})/g, '***');
}

function clip(message: string): string {
    return message.length <= MAX_ERROR_LENGTH ? message : `${message.slice(0, MAX_ERROR_LENGTH - 1).trimEnd()}…`;
}
