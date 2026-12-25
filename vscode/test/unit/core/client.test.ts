import assert from 'node:assert/strict';
import { createServer, type IncomingHttpHeaders } from 'node:http';
import type { AddressInfo } from 'node:net';
import { test, type TestContext } from 'node:test';
import {
    describeHttpError,
    endpointUrl,
    fetchModels,
    generateText,
    isLikelyChatModel,
    isServerRunning,
    type LlmConfig,
    LlmRequestError,
    modelsUrl,
    parseModelsPage,
    requestBody,
    requestHeaders,
    responseText,
    testConnection,
} from '../../../src/core/llm/client.ts';
import type { ProviderId } from '../../../src/core/llm/presets.ts';

const PROMPT = { systemPrompt: 'System rule', userPrompt: 'Summarize this' };

function config(provider: ProviderId, baseUrl: string, model = 'm', apiKey?: string): LlmConfig {
    return { provider, baseUrl, model, ...(apiKey !== undefined && { apiKey }) };
}

function parseResponseText(provider: ProviderId, body: string): string {
    return responseText(provider, JSON.parse(body));
}

test('client: builds provider-specific endpoint URLs', () => {
    assert.equal(endpointUrl(config('openai-compatible', 'http://localhost:11434/v1/')), 'http://localhost:11434/v1/chat/completions');
    for (const base of ['https://api.anthropic.com', 'https://api.anthropic.com/v1', 'https://api.anthropic.com/v1/messages']) {
        assert.equal(endpointUrl(config('anthropic', base)), 'https://api.anthropic.com/v1/messages');
    }
    const gemini = 'https://generativelanguage.googleapis.com';
    for (const model of ['gemini-3.5-flash-lite', 'models/gemini-3.5-flash-lite']) {
        for (const base of [gemini, `${gemini}/v1beta`]) {
            assert.equal(endpointUrl(config('gemini', base, model)), `${gemini}/v1beta/models/gemini-3.5-flash-lite:generateContent`);
        }
    }
    assert.equal(endpointUrl(config('opencode-go', 'https://opencode.ai/zen/go/v1')), 'https://opencode.ai/zen/go/v1/chat/completions');
});

test('client: builds model catalog URLs from any accepted base URL', () => {
    const local = 'http://localhost:1234/v1';
    assert.equal(modelsUrl(config('openai-compatible', `${local}/`)), `${local}/models`);
    assert.equal(modelsUrl(config('openai-compatible', `${local}/chat/completions`)), `${local}/models`);

    const claude = 'https://api.anthropic.com';
    for (const base of [claude, `${claude}/v1`, `${claude}/v1/messages`]) {
        assert.equal(modelsUrl(config('anthropic', base)), `${claude}/v1/models?limit=1000`);
    }
    assert.equal(modelsUrl(config('anthropic', claude), 'a&b'), `${claude}/v1/models?limit=1000&after_id=a%26b`);

    const gemini = 'https://generativelanguage.googleapis.com';
    for (const base of [gemini, `${gemini}/v1beta`, `${gemini}/v1beta/models/gemini-3.5-flash-lite:generateContent`]) {
        assert.equal(modelsUrl(config('gemini', base)), `${gemini}/v1beta/models?pageSize=1000`);
    }
    assert.equal(modelsUrl(config('gemini', gemini), 't=1'), `${gemini}/v1beta/models?pageSize=1000&pageToken=t%3D1`);
});

test('client: never takes the host for a part of the path', () => {
    assert.equal(modelsUrl(config('anthropic', 'http://messages')), 'http://messages/v1/models?limit=1000');
    const { host } = new URL(modelsUrl(config('gemini', 'https://v1beta.example.com/gemini:generateContent')));
    assert.equal(host, 'v1beta.example.com');
});

test('client: parses the responses of all providers', () => {
    assert.equal(parseResponseText('openai-compatible', '{"choices":[{"message":{"content":"Validate header"}}]}'), 'Validate header');
    assert.equal(parseResponseText('anthropic', '{"content":[{"type":"text","text":"Handle empty input"}]}'), 'Handle empty input');
    assert.equal(parseResponseText('gemini', '{"candidates":[{"content":{"parts":[{"text":"Parse QASM file"}]}}]}'), 'Parse QASM file');
});

test('client: skips reasoning in responses', () => {
    const claude = '{"content":[{"type":"thinking","thinking":"","signature":"s"},{"type":"text","text":"Handle "},{"type":"text","text":"empty input"}]}';
    assert.equal(parseResponseText('anthropic', claude), 'Handle empty input');
    const gemini = '{"candidates":[{"content":{"parts":[{"text":"Hm.","thought":true},{"text":"Parse QASM file"}]}}]}';
    assert.equal(parseResponseText('gemini', gemini), 'Parse QASM file');
    const inline = '{"choices":[{"message":{"content":"<think>\\nLooks like\\na sort.</think>\\n\\nSort users"}}]}';
    assert.equal(parseResponseText('openai-compatible', inline), 'Sort users');
    const parts = '{"choices":[{"message":{"content":[{"type":"thinking","thinking":[]},{"type":"text","text":"Sort users"}]}}]}';
    assert.equal(parseResponseText('openai-compatible', parts), 'Sort users');
});

test('client: responses without text are empty', () => {
    assert.equal(parseResponseText('openai-compatible', '{"choices":[{"message":{"content":null}}]}'), '');
    assert.equal(parseResponseText('openai-compatible', '{"choices":[]}'), '');
    assert.equal(parseResponseText('openai-compatible', '{"choices":[{"message":{"content":"<think>cut off"}}]}'), '');
    assert.equal(parseResponseText('anthropic', '{"content":[]}'), '');
    assert.equal(parseResponseText('gemini', '{"candidates":[{"finishReason":"SAFETY"}]}'), '');
});

test('client: keeps the classic parameters for local servers and OpenCode', () => {
    for (const [provider, url] of [
        ['openai-compatible', 'http://localhost:11434/v1'],
        ['opencode-go', 'https://opencode.ai/zen/go/v1'],
    ] as const) {
        assert.deepEqual(requestBody(config(provider, url, 'llama3'), PROMPT), {
            model: 'llama3',
            temperature: 0.2,
            max_tokens: 4096,
            messages: [
                { role: 'system', content: 'System rule' },
                { role: 'user', content: 'Summarize this' },
            ],
        });
    }
});

test('client: sends only parameters accepted by current models to OpenAI', () => {
    for (const url of ['https://api.openai.com/v1', 'https://eu.api.openai.com/v1']) {
        const body = requestBody(config('openai-compatible', url, 'gpt-6-luna'), PROMPT);
        assert.deepEqual(Object.keys(body), ['model', 'max_completion_tokens', 'messages']);
        assert.equal(body['max_completion_tokens'], 4096);
    }
});

test('client: lowers the effort of Claude models supporting it', () => {
    const body = (model: string) => requestBody(config('anthropic', 'https://api.anthropic.com', model), PROMPT);
    assert.deepEqual(body('claude-haiku-5-5'), {
        model: 'claude-haiku-5-5',
        max_tokens: 4096,
        output_config: { effort: 'low' },
        system: 'System rule',
        messages: [{ role: 'user', content: 'Summarize this' }],
    });
    for (const model of ['claude-sonnet-5-6', 'claude-opus-5-6', 'claude-sonnet-5', 'claude-opus-4-6']) {
        assert.deepEqual(body(model)['output_config'], { effort: 'low' }, model);
    }
    for (const model of ['claude-haiku-4-5', 'claude-haiku-4-5-20251001', 'claude-opus-4-20250514', 'claude-3-5-haiku-latest', 'my-model']) {
        assert.equal('output_config' in body(model), false, model);
    }
});

test('client: builds Gemini requests', () => {
    assert.deepEqual(requestBody(config('gemini', 'https://generativelanguage.googleapis.com'), PROMPT), {
        systemInstruction: { parts: [{ text: 'System rule' }] },
        contents: [{ role: 'user', parts: [{ text: 'Summarize this' }] }],
    });
});

test('client: identifies the session to OpenCode', () => {
    const headers = requestHeaders(config('opencode-go', 'https://opencode.ai/zen/go/v1', 'deepseek-v4.1-flash', 'oc_sk_key'));
    assert.equal(headers['Authorization'], 'Bearer oc_sk_key');
    assert.match(headers['x-opencode-session'] ?? '', /^ses_[0-9a-f]{32}$/);
    assert.match(requestHeaders(config('openai-compatible', 'https://OpenCode.ai/v1'))['x-opencode-session'] ?? '', /^ses_/);
    assert.deepEqual(requestHeaders(config('openai-compatible', 'http://localhost/v1')), { 'Content-Type': 'application/json' });
});

test('client: parses paginated catalogs', () => {
    const openAi = '{"object":"list","data":[{"id":"deepseek-v4.1-flash"},{"id":"glm-5.3"},{"id":"glm-5.3"}]}';
    assert.deepEqual(parseModelsPage('openai-compatible', openAi), { models: ['deepseek-v4.1-flash', 'glm-5.3'] });

    const claude = '{"data":[{"type":"model","id":"claude-opus-5-6"}],"has_more":true,"last_id":"claude-opus-5-6"}';
    assert.deepEqual(parseModelsPage('anthropic', claude), { models: ['claude-opus-5-6'], nextCursor: 'claude-opus-5-6' });
    assert.deepEqual(parseModelsPage('anthropic', claude.replace('true', 'false')), { models: ['claude-opus-5-6'] });

    const gemini = `{"models":[
        {"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent","countTokens"]},
        {"name":"models/gemini-embedding-001","supportedGenerationMethods":["embedContent"]},
        {"name":"models/aqa"}],"nextPageToken":"p2"}`;
    assert.deepEqual(parseModelsPage('gemini', gemini), { models: ['gemini-3.8-flash'], nextCursor: 'p2' });
});

test('client: recognizes models that cannot chat', () => {
    const openAi = 'https://api.openai.com/v1';
    const local = 'http://localhost:11434/v1';
    const others = [
        ...['text-embedding-3-small', 'gpt-4o-mini-tts', 'tts-1-hd', 'whisper-1', 'gpt-image-2.6-flare', 'dall-e-3'],
        ...['gpt-realtime-2.1', 'gpt-transcribe', 'gpt-audio-1.5', 'omni-moderation-latest', 'sora-2'],
        ...['gpt-3.5-turbo-instruct', 'davinci-002', 'gpt-live-1.2'],
    ];
    for (const model of others) {
        assert.equal(isLikelyChatModel(model, openAi), false, model);
    }
    for (const model of ['gpt-6-luna', 'gpt-5.4-mini', 'gpt-4.1', 'chat-latest', 'o3']) {
        assert.equal(isLikelyChatModel(model, openAi), true, model);
    }
    assert.equal(isLikelyChatModel('nomic-embed-text:latest', local), false);
    // "instruct" marks chat-tuned open models, but completion-only models at OpenAI
    assert.equal(isLikelyChatModel('qwen2.5-coder-7b-instruct', local), true);
});

test('client: describes HTTP errors in one readable line', () => {
    assert.equal(describeHttpError(404, `{"error":{"message":"model 'x'\\n not found","type":"api_error"}}`), "HTTP 404: model 'x' not found");
    assert.equal(describeHttpError(400, '[{"error":{"code":400,"message":"API key not valid."}}]'), 'HTTP 400: API key not valid.');
    assert.equal(describeHttpError(400, '{"error":"bad request"}'), 'HTTP 400: bad request');
    assert.equal(describeHttpError(422, '{"detail":"missing field"}'), 'HTTP 422: missing field');
    assert.equal(
        describeHttpError(502, '<html><body>Bad Gateway</body></html>'),
        'HTTP 502: The server failed to handle the request. Try again later.',
    );
    assert.equal(describeHttpError(401, ''), 'HTTP 401: Authentication failed. Check the API key.');
    assert.equal(describeHttpError(302, ''), 'HTTP 302: The endpoint redirects elsewhere. Check the Base URL.');
    assert.equal(describeHttpError(400, `{"message":"${'x'.repeat(1000)}"}`).length, 300);
});

test('client: never exposes the API key', () => {
    assert.equal(
        describeHttpError(401, '{"error":{"message":"Incorrect API key provided: my.secret"}}', 'my.secret'),
        'HTTP 401: Incorrect API key provided: ***',
    );
    assert.equal(
        describeHttpError(401, '{"error":{"message":"Incorrect API key provided: sk-proj-ab********yz12."}}', 'other'),
        'HTTP 401: Incorrect API key provided: ***.',
    );
});

interface RecordedRequest {
    readonly method: string;
    readonly path: string;
    readonly query: URLSearchParams;
    readonly headers: IncomingHttpHeaders;
    readonly body: string;
}

type Reply = readonly [status: number, body: string];

/** Local HTTP server standing in for a provider. Paths without a registered reply answer with HTTP 404. */
class FakeServer {
    readonly requests: RecordedRequest[] = [];
    readonly #handlers = new Map<string, (request: RecordedRequest) => Reply | Promise<Reply>>();
    readonly #server = createServer((request, response) => {
        const chunks: Buffer[] = [];
        request.on('data', (chunk: Buffer) => chunks.push(chunk));
        request.on('end', async () => {
            const { pathname: path, searchParams: query } = new URL(request.url ?? '', 'http://localhost');
            const recorded = { method: request.method ?? '', path, query, headers: request.headers, body: Buffer.concat(chunks).toString() };
            this.requests.push(recorded);
            const [status, body] = (await this.#handlers.get(path)?.(recorded)) ?? [404, '{"error":"unknown path"}'];
            response.writeHead(status, status === 302 ? { Location: '/elsewhere' } : {}).end(body);
        });
    });

    static async start(context: TestContext): Promise<FakeServer> {
        const server = new FakeServer();
        await new Promise<void>((resolve) => server.#server.listen(0, '127.0.0.1', resolve));
        context.after(() => server.stop());
        return server;
    }

    get url(): string {
        return `http://127.0.0.1:${(this.#server.address() as AddressInfo).port}`;
    }

    reply(path: string, body: string, status = 200): void {
        this.handle(path, () => [status, body]);
    }

    handle(path: string, handler: (request: RecordedRequest) => Reply | Promise<Reply>): void {
        this.#handlers.set(path, handler);
    }

    stop(): void {
        this.#server.closeAllConnections();
        this.#server.close();
    }
}

const openAi = (server: FakeServer) => config('openai-compatible', `${server.url}/v1`, 'm', 'secret');
const anthropic = (server: FakeServer) => config('anthropic', server.url, 'claude-haiku-5-5', 'secret');
const gemini = (server: FakeServer) => config('gemini', server.url, 'gemini-3.5-flash-lite', 'secret');

async function failure(call: Promise<unknown>): Promise<string> {
    const error = await call.then(() => undefined, (reason: unknown) => reason);
    assert.ok(error instanceof LlmRequestError, `expected a readable failure but got ${error}`);
    return error.message;
}

test('client: generates text with an OpenAI-compatible server', async (context) => {
    const server = await FakeServer.start(context);
    server.reply('/v1/chat/completions', '{"choices":[{"message":{"content":" Sort users "},"finish_reason":"stop"}]}');
    assert.equal(await generateText(openAi(server), PROMPT), 'Sort users');
    await testConnection(openAi(server));

    const [request] = server.requests;
    assert.equal(request?.method, 'POST');
    assert.equal(request.headers.authorization, 'Bearer secret');
    assert.equal(request.headers['content-type'], 'application/json');
    assert.equal(request.headers['x-opencode-session'], undefined);
    assert.match(request.body, /"max_tokens"/);
});

test('client: retries with OpenAI parameters behind gateways rejecting the classic ones', async (context) => {
    const server = await FakeServer.start(context);
    server.handle('/v1/chat/completions', ({ body }) =>
        body.includes('max_completion_tokens')
            ? [200, '{"choices":[{"message":{"content":"Sort users"}}]}']
            : [400, `{"error":{"message":"Unsupported parameter: 'max_tokens' is not supported with this model."}}`],
    );
    assert.equal(await generateText(openAi(server), PROMPT), 'Sort users');
    assert.equal(server.requests.length, 2);
    assert.doesNotMatch(server.requests[1]?.body ?? '', /temperature/);
});

test('client: does not retry unrelated errors', async (context) => {
    const server = await FakeServer.start(context);
    server.reply('/v1/chat/completions', `{"error":{"message":"model 'm' not found"}}`, 400);
    assert.equal(await failure(generateText(openAi(server), PROMPT)), "HTTP 400: model 'm' not found");
    assert.equal(server.requests.length, 1);
});

test('client: generates text with Anthropic and Gemini', async (context) => {
    const server = await FakeServer.start(context);
    server.reply('/v1/messages', '{"content":[{"type":"thinking","thinking":""},{"type":"text","text":"Sort users"}],"stop_reason":"end_turn"}');
    assert.equal(await generateText(anthropic(server), PROMPT), 'Sort users');
    assert.equal(server.requests[0]?.headers['x-api-key'], 'secret');
    assert.equal(server.requests[0]?.headers['anthropic-version'], '2026-10-21');
    assert.equal(server.requests[0]?.headers.authorization, undefined);

    server.reply(
        '/v1beta/models/gemini-3.5-flash-lite:generateContent',
        '{"candidates":[{"content":{"parts":[{"text":"Sort users"}]},"finishReason":"STOP"}]}',
    );
    assert.equal(await generateText(gemini(server), PROMPT), 'Sort users');
    assert.equal(server.requests[1]?.headers['x-goog-api-key'], 'secret');
});

test('client: explains refused and truncated answers', async (context) => {
    const server = await FakeServer.start(context);
    const completions = '/v1/chat/completions';
    server.reply(
        '/v1/messages',
        '{"content":[{"type":"text","text":"Half an"}],"stop_reason":"refusal","stop_details":{"type":"refusal","category":"cyber","explanation":null}}',
    );
    assert.equal(await failure(generateText(anthropic(server), PROMPT)), 'The model declined to answer: cyber');

    server.reply('/v1/messages', '{"content":[{"type":"thinking","thinking":""}],"stop_reason":"max_tokens"}');
    assert.match(await failure(generateText(anthropic(server), PROMPT)), /output budget/);

    server.reply(completions, '{"choices":[{"message":{"content":null},"finish_reason":"length"}]}');
    assert.match(await failure(generateText(openAi(server), PROMPT)), /output budget/);

    server.reply(completions, '{"choices":[{"message":{"content":null,"refusal":"I cannot help."}}]}');
    assert.equal(await failure(generateText(openAi(server), PROMPT)), 'The model declined to answer: I cannot help.');

    server.reply(completions, '{"choices":[{"message":{"content":"x"},"finish_reason":"content_filter"}]}');
    assert.equal(await failure(generateText(openAi(server), PROMPT)), 'The model declined to answer: content filter');

    server.reply('/v1beta/models/gemini-3.5-flash-lite:generateContent', '{"promptFeedback":{"blockReason":"SAFETY"}}');
    assert.equal(await failure(generateText(gemini(server), PROMPT)), 'The model declined to answer: SAFETY');

    server.reply(completions, '{"choices":[{"message":{"content":""},"finish_reason":"stop"}]}');
    assert.equal(await failure(generateText(openAi(server), PROMPT)), 'The model returned an empty response.');
});

test('client: masks the API key in answers that report success', async (context) => {
    const server = await FakeServer.start(context);
    const config = { ...openAi(server), apiKey: 'my.gateway.key' };
    server.reply('/v1/chat/completions', '{"error":{"message":"Incorrect API key provided: my.gateway.key."}}');
    assert.equal(await failure(generateText(config, PROMPT)), 'Incorrect API key provided: ***.');
    server.reply('/v1/chat/completions', '{"choices":[{"message":{"content":null,"refusal":"Not with my.gateway.key"}}]}');
    assert.equal(await failure(generateText(config, PROMPT)), 'The model declined to answer: Not with ***');
});

test('client: lists the chat models of a server', async (context) => {
    const server = await FakeServer.start(context);
    server.reply('/v1/models', '{"data":[{"id":"qwen2.5-coder:7b"},{"id":"nomic-embed-text"},{"id":"llama3:latest"}]}');
    assert.deepEqual(await fetchModels(openAi(server)), ['qwen2.5-coder:7b', 'llama3:latest']);
    assert.equal(server.requests[0]?.method, 'GET');
    assert.equal(server.requests[0]?.headers.authorization, 'Bearer secret');

    server.reply('/v1/models', '{"data":[{"id":"glm-5.3"}]}');
    await fetchModels({ ...openAi(server), provider: 'opencode-go', sessionId: 'ses_1' });
    assert.equal(server.requests[1]?.headers['x-opencode-session'], 'ses_1');
});

test('client: follows the pagination of catalogs', async (context) => {
    const server = await FakeServer.start(context);
    server.handle('/v1/models', ({ query }) => {
        switch (query.get('after_id')) {
            case null:
                return [200, '{"data":[{"id":"claude-opus-5-6"},{"id":"claude-sonnet-5-6"}],"has_more":true,"last_id":"claude-sonnet-5-6"}'];
            case 'claude-sonnet-5-6':
                return [200, '{"data":[{"id":"claude-haiku-5-5"}],"has_more":false,"last_id":"claude-haiku-5-5"}'];
            default:
                return [400, '{"error":{"message":"unexpected cursor"}}'];
        }
    });
    assert.deepEqual(await fetchModels(anthropic(server)), ['claude-opus-5-6', 'claude-sonnet-5-6', 'claude-haiku-5-5']);

    server.handle('/v1beta/models', ({ query }) => [
        200,
        query.get('pageToken') === null
            ? `{"models":[{"name":"models/gemini-3.8-flash","supportedGenerationMethods":["generateContent"]},
                {"name":"models/gemini-3.8-flash-image","supportedGenerationMethods":["generateContent"]}],"nextPageToken":"two"}`
            : '{"models":[{"name":"models/gemini-3.5-flash-lite","supportedGenerationMethods":["generateContent"]}]}',
    ]);
    assert.deepEqual(await fetchModels(gemini(server)), ['gemini-3.8-flash', 'gemini-3.5-flash-lite']);
    assert.equal(server.requests.at(-1)?.query.get('pageToken'), 'two');
});

test('client: stops when a server repeats the same page forever', async (context) => {
    const server = await FakeServer.start(context);
    server.reply('/v1/models', '{"data":[{"id":"claude-haiku-5-5"}],"has_more":true,"last_id":"claude-haiku-5-5"}');
    assert.deepEqual(await fetchModels(anthropic(server)), ['claude-haiku-5-5']);
    assert.equal(server.requests.length, 2);
});

test('client: explains catalogs without chat models and endpoints that are no API', async (context) => {
    const server = await FakeServer.start(context);
    server.reply('/v1/models', '{"data":[{"id":"nomic-embed-text"}]}');
    assert.equal(await failure(fetchModels(openAi(server))), 'The endpoint offers no chat models.');
    server.reply('/v1/models', '{"error":{"type":"authentication_error","message":"invalid x-api-key: secret"}}', 401);
    assert.equal(await failure(fetchModels(anthropic(server))), 'HTTP 401: invalid x-api-key: ***');
    server.reply('/v1/models', '<!doctype html><html></html>');
    assert.match(await failure(fetchModels(openAi(server))), /^The endpoint did not return JSON\./);
    server.reply('/v1/models', '[1, 2]');
    assert.match(await failure(fetchModels(openAi(server))), /^The endpoint returned an unexpected response\./);
    // The API key must not follow a redirect to wherever
    server.reply('/v1/models', '', 302);
    assert.match(await failure(fetchModels(openAi(server))), /^HTTP 302: The endpoint redirects elsewhere\./);
    assert.equal(server.requests.at(-1)?.path, '/v1/models');
});

test('client: explains connection problems without leaking the key', async (context) => {
    const server = await FakeServer.start(context);
    const stopped = openAi(server);
    server.stop();
    assert.ok((await failure(generateText(stopped, PROMPT))).startsWith(`Cannot connect to ${stopped.baseUrl}.`));

    for (const baseUrl of ['localhost:11434/v1', 'ftp://localhost/v1', '', 'http://']) {
        assert.equal(await failure(generateText({ ...stopped, baseUrl }, PROMPT)), 'The Base URL must start with http:// or https://.');
    }
    assert.equal(await failure(generateText({ ...stopped, baseUrl: 'http://my host/v1' }, PROMPT)), 'The Base URL is not a valid URL.');

    const message = await failure(generateText({ ...stopped, apiKey: 'sec\nret' }, PROMPT));
    assert.match(message, /^The API key contains characters/);
    assert.doesNotMatch(message, /ret"/);
});

test('client: does not repeat secrets in the Base URL', async (context) => {
    const server = await FakeServer.start(context);
    const { url } = server;
    server.stop();
    const path = '/v1beta/models/gemini-3.8-flash:generateContent';
    const withKey = config('gemini', `${url}${path}?key=my.secret`);
    assert.ok((await failure(generateText(withKey, PROMPT))).startsWith(`Cannot connect to ${url}${path}. `));

    const withPassword = config('openai-compatible', url.replace('//', '//me:my.secret@'));
    assert.equal(await failure(generateText(withPassword, PROMPT)), 'The Base URL must not contain a user name or password.');
});

test('client: gives up on endless answers', async (context) => {
    const chunk = Buffer.alloc(1024 * 1024, ' ');
    const server = createServer((_, response) => {
        const send = (): void => void (response.destroyed || response.write(chunk, send));
        send();
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    context.after(() => server.close());
    const disconnected = new Promise((resolve) => server.on('connection', (socket) => socket.on('close', resolve)));
    const endless = config('openai-compatible', `http://127.0.0.1:${(server.address() as AddressInfo).port}`);
    assert.match(await failure(generateText(endless, PROMPT, { timeoutMs: 5000 })), /^The answer of the endpoint is too long\./);
    await disconnected;
});

test('client: gives up on slow servers and can be cancelled', async (context) => {
    const server = await FakeServer.start(context);
    server.handle('/v1/chat/completions', () => new Promise(() => undefined));
    assert.equal(await failure(generateText(openAi(server), PROMPT, { timeoutMs: 50 })), `${server.url}/v1 did not respond in time.`);
    assert.equal(await failure(generateText(openAi(server), PROMPT, { signal: AbortSignal.timeout(50) })), 'The request was cancelled.');
    assert.equal(await failure(generateText(openAi(server), PROMPT, { signal: AbortSignal.abort() })), 'The request was cancelled.');
});

test('client: explains failures of an injected fetch', async () => {
    const failing = (error: Error) => ({ fetch: () => Promise.reject(error) });
    const local = config('openai-compatible', 'http://localhost:1/v1');
    assert.match(await failure(generateText(local, PROMPT, failing(new TypeError('net::ERR_CONNECTION_REFUSED')))), /^Cannot connect to/);
    assert.equal(
        await failure(generateText(local, PROMPT, failing(new TypeError('fetch failed', { cause: new Error('certificate has expired') })))),
        'The connection to http://localhost:1/v1 failed: certificate has expired',
    );
});

test('client: tells whether a server is running', async (context) => {
    const server = await FakeServer.start(context);
    const { url } = server;
    server.reply('/v1/models', '{"data":[]}');
    assert.equal(await isServerRunning(`${url}/v1`), true);
    assert.equal(await isServerRunning(`${url}/other`), false);
    server.stop();
    assert.equal(await isServerRunning(`${url}/v1`), false);
});
