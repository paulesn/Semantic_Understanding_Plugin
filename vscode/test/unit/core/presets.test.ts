import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { detectOpenCodeKey, parseOpenCodeAuth } from '../../../src/core/llm/opencodeAuth.ts';
import {
    connectionProblem,
    CUSTOM_PRESET,
    defaultModel,
    isLocalEndpoint,
    isModelConfigured,
    pickModel,
    presetFor,
    PROVIDER_PRESETS,
    type ProviderPreset,
} from '../../../src/core/llm/presets.ts';

function preset(id: string): ProviderPreset {
    const found = PROVIDER_PRESETS.find((candidate) => candidate.id === id);
    assert.ok(found, id);
    return found;
}

test('presets: only Ollama and LM Studio run locally', () => {
    assert.deepEqual(PROVIDER_PRESETS.filter(({ baseUrl }) => isLocalEndpoint(baseUrl)).map(({ id }) => id), ['ollama', 'lm-studio']);
});

test('presets: every known provider has a help page and a default model', () => {
    for (const known of PROVIDER_PRESETS.filter((candidate) => candidate !== CUSTOM_PRESET)) {
        assert.match(known.helpUrl ?? '', /^https:/, known.id);
        assert.notEqual(defaultModel(known), '', known.id);
        assert.notEqual(known.description, '', known.id);
    }
    assert.equal(defaultModel(preset('anthropic')), 'claude-haiku-5-5');
    assert.equal(defaultModel(CUSTOM_PRESET), '');
});

test('presets: picks a model suited to short summaries', () => {
    const claude = ['claude-opus-5-6', 'claude-sonnet-5-6', 'claude-haiku-5-5'];
    assert.equal(pickModel(preset('anthropic'), claude, ''), 'claude-haiku-5-5');
    assert.equal(pickModel(preset('anthropic'), ['claude-opus-6', 'claude-haiku-6'], ''), 'claude-haiku-6');
    assert.equal(pickModel(preset('ollama'), ['llama3:latest', 'Qwen3-Coder:30b'], ''), 'Qwen3-Coder:30b');
    assert.equal(pickModel(preset('ollama'), ['llama3:latest'], ''), 'llama3:latest');
    assert.equal(pickModel(CUSTOM_PRESET, ['first', 'second'], ''), 'first');
    assert.equal(pickModel(CUSTOM_PRESET, [], 'gone'), '');
});

test('presets: keeps the current model while it is offered', () => {
    const models = ['claude-opus-5-6', 'claude-haiku-5-5'];
    assert.equal(pickModel(preset('anthropic'), models, 'claude-opus-5-6'), 'claude-opus-5-6');
    assert.equal(pickModel(preset('anthropic'), models, 'retired'), 'claude-haiku-5-5');
});

test('presets: recognizes the preset of a stored connection', () => {
    assert.equal(presetFor('openai-compatible', 'http://localhost:11434/v1/').id, 'ollama');
    assert.equal(presetFor('openai-compatible', 'http://localhost:1234/v1').id, 'lm-studio');
    assert.equal(presetFor('openai-compatible', 'https://api.openai.com/v1').id, 'openai');
    assert.equal(presetFor('openai-compatible', 'https://llm.example.com/v1').id, 'custom');
    assert.equal(presetFor('anthropic', 'https://proxy.example.com').id, 'anthropic');
    assert.equal(presetFor('gemini', 'https://generativelanguage.googleapis.com').id, 'gemini');
    assert.equal(presetFor('opencode-go', 'https://opencode.ai/zen/go/v1').id, 'opencode-go');
});

test('presets: detects servers on this machine', () => {
    for (const url of ['http://localhost:11434/v1', 'http://127.0.0.1:1234/v1', 'http://[::1]:8080/v1', 'http://0.0.0.0']) {
        assert.equal(isLocalEndpoint(url), true, url);
    }
    for (const url of ['https://api.openai.com/v1', 'not a url', '', 'http://localhost.example.com']) {
        assert.equal(isLocalEndpoint(url), false, url);
    }
});

test('presets: a model is configured with a URL, a model, and a key unless it is local', () => {
    assert.equal(isModelConfigured('http://localhost:11434/v1', 'qwen2.5-coder:7b', false), true);
    assert.equal(isModelConfigured('https://api.openai.com/v1', 'gpt-6-luna', false), false);
    assert.equal(isModelConfigured('https://api.openai.com/v1', 'gpt-6-luna', true), true);
    assert.equal(isModelConfigured('', 'gpt-6-luna', true), false);
    assert.equal(isModelConfigured('http://localhost:11434/v1', ' ', false), false);
});

test('presets: explains what is missing for a connection', () => {
    const anthropic = preset('anthropic');
    assert.equal(connectionProblem(anthropic, anthropic.baseUrl, 'key'), undefined);
    assert.equal(connectionProblem(anthropic, anthropic.baseUrl, ' '), 'Enter your Anthropic API key.');
    for (const url of ['', 'localhost:11434', 'ftp://localhost', 'http://', 'http://my host', 'http:/path']) {
        assert.equal(connectionProblem(anthropic, url, 'key'), 'Enter a Base URL starting with http:// or https://.', url);
    }
    const ollama = preset('ollama');
    assert.equal(connectionProblem(ollama, ollama.baseUrl, ''), undefined);
    assert.equal(connectionProblem(ollama, 'http://gpu-box:11434/v1', ''), 'Enter your Ollama API key.');
    assert.equal(connectionProblem(CUSTOM_PRESET, 'http://127.0.0.1:8080/v1', ''), undefined);
    assert.match(connectionProblem(CUSTOM_PRESET, 'https://llm.example.com/v1', '') ?? '', /placeholder/);
});

test('opencodeAuth: parses all formats of auth.json', () => {
    assert.equal(parseOpenCodeAuth('{"opencode-go":{"type":"api","key":"oc_sk_test_123"}}'), 'oc_sk_test_123');
    assert.equal(parseOpenCodeAuth('{"opencode":{"apiKey":"oc_sk_generic"}}'), 'oc_sk_generic');
    assert.equal(parseOpenCodeAuth('{"opencode-go":{"key":""},"zen":" oc_sk_zen "}'), 'oc_sk_zen');
    assert.equal(parseOpenCodeAuth('{"other":{"key":"abc"}}'), undefined);
    assert.equal(parseOpenCodeAuth('no json'), undefined);
});

test('opencodeAuth: prefers the environment over the files of the CLI', (context) => {
    const home = mkdtempSync(join(tmpdir(), 'semantic-opencode-'));
    context.after(() => rmSync(home, { recursive: true, force: true }));
    assert.equal(detectOpenCodeKey({}, home), undefined);

    const path = join(home, '.local', 'share', 'opencode', 'auth.json');
    mkdirSync(dirname(path), { recursive: true });
    writeFileSync(path, '{"opencode":{"key":"from-file"}}');
    assert.deepEqual(detectOpenCodeKey({}, home), { apiKey: 'from-file', source: 'OpenCode CLI (auth.json)' });
    assert.deepEqual(detectOpenCodeKey({ OPENCODE_API_KEY: ' from-env ' }, home), {
        apiKey: 'from-env',
        source: 'OPENCODE_API_KEY environment variable',
    });
});
