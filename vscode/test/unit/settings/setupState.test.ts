import assert from 'node:assert/strict';
import { test } from 'node:test';
import { PROVIDER_PRESETS, type ProviderPreset } from '../../../src/core/llm/presets.ts';
import {
    configFor,
    filterModels,
    initialInput,
    type ModelChoice,
    modelChoices,
    type SetupInput,
    type SetupStep,
    stepFrom,
    stepsFor,
    withBaseUrl,
    withPreset,
} from '../../../src/settings/setupState.ts';

const NOTHING = { provider: 'openai-compatible', baseUrl: '', model: '' } as const;

function preset(id: string): ProviderPreset {
    const found = PROVIDER_PRESETS.find((candidate) => candidate.id === id);
    assert.ok(found, id);
    return found;
}

function inputFor(id: string, isRunning?: boolean): SetupInput {
    return withPreset(initialInput(NOTHING), preset(id), isRunning);
}

test('setup: starts with Ollama unless a connection is configured', () => {
    const fresh = initialInput(NOTHING);
    assert.equal(fresh.preset.id, 'ollama');
    assert.equal(fresh.baseUrl, 'http://localhost:11434/v1');

    const configured = initialInput({ provider: 'anthropic', baseUrl: 'https://proxy.example.com', model: 'claude-opus-5-6' });
    assert.equal(configured.preset.id, 'anthropic');
    assert.equal(configured.baseUrl, 'https://proxy.example.com');
    assert.equal(configured.model, 'claude-opus-5-6');
    assert.ok(stepsFor(configured).includes('baseUrl'), 'an unusual address can be changed');
});

test('setup: asks only for what is not known', () => {
    const steps = (input: SetupInput): string => stepsFor(input).join(' ');
    assert.equal(steps(inputFor('ollama', true)), 'provider model test');
    assert.equal(steps(inputFor('ollama')), 'provider model test');
    assert.equal(steps(inputFor('ollama', false)), 'provider baseUrl model test');
    assert.equal(steps(inputFor('anthropic')), 'provider apiKey model test');
    assert.equal(steps(inputFor('custom')), 'provider baseUrl apiKey model test');
    assert.equal(steps(withBaseUrl(inputFor('ollama', false), 'http://gpu-box:11434/v1')), 'provider baseUrl apiKey model test');
});

test('setup: walks through all pages and back', () => {
    const input = inputFor('custom');
    const visited: SetupStep[] = ['provider'];
    for (let step: SetupStep = 'provider'; step !== 'test'; ) {
        const next = stepFrom(input, step, 1);
        assert.equal(stepFrom(input, next, -1), step);
        visited.push(next);
        step = next;
    }
    assert.deepEqual(visited, stepsFor(input));
    assert.equal(stepFrom(input, 'provider', -1), 'provider');
});

test('setup: never carries a key over to another server', () => {
    const claude: SetupInput = { ...inputFor('anthropic'), apiKey: 'key', model: 'claude-haiku-5-5' };
    const gemini = withPreset(claude, preset('gemini'));
    assert.equal(gemini.apiKey, '');
    assert.equal(gemini.model, '');
    assert.equal(gemini.baseUrl, preset('gemini').baseUrl);
    assert.equal(withPreset(claude, preset('anthropic')).apiKey, 'key');

    assert.equal(withBaseUrl(claude, 'https://proxy.example.com').apiKey, '');
    assert.equal(withBaseUrl(claude, 'https://api.anthropic.com/v1 ').apiKey, 'key');
});

test('setup: prefers the entered key to the stored one', () => {
    const input: SetupInput = { ...inputFor('anthropic'), model: 'claude-haiku-5-5' };
    const config = { provider: 'anthropic', baseUrl: 'https://api.anthropic.com', model: 'claude-haiku-5-5' };
    assert.deepEqual(configFor(input, undefined), config);
    assert.deepEqual(configFor(input, 'stored'), { ...config, apiKey: 'stored' });
    assert.deepEqual(configFor({ ...input, apiKey: 'entered' }, 'stored'), { ...config, apiKey: 'entered' });
});

test('setup: offers the found models and any other ID', () => {
    const describe = (choices: readonly ModelChoice[]): string[] => choices.map((choice) => (choice.kind === 'model' ? `${choice.origin} ${choice.id}` : choice.kind));
    const input = inputFor('anthropic');
    const models = ['claude-opus-5-6', 'claude-haiku-5-5'];
    const succeeded = { state: 'succeeded', models } as const;
    assert.deepEqual(describe(modelChoices(input, { state: 'running' }, '')), []);
    assert.deepEqual(describe(modelChoices(input, { state: 'running' }, 'mine')), ['typed mine']);
    assert.deepEqual(describe(modelChoices(input, succeeded, '')), ['offered claude-opus-5-6', 'offered claude-haiku-5-5']);
    assert.deepEqual(describe(modelChoices(input, succeeded, 'haiku')), ['offered claude-haiku-5-5', 'typed haiku']);
    assert.deepEqual(describe(modelChoices(input, succeeded, 'claude-haiku-5-5')), ['offered claude-haiku-5-5']);
    assert.deepEqual(describe(modelChoices(input, succeeded, '5 haiku')), ['offered claude-haiku-5-5']);

    const failed = { state: 'failed', reason: 'HTTP 500' } as const;
    assert.deepEqual(describe(modelChoices(input, failed, '')), ['retry', 'suggested claude-haiku-5-5', 'baseUrl']);
    assert.deepEqual(describe(modelChoices({ ...input, model: 'mine' }, failed, '')), ['retry', 'suggested mine', 'baseUrl']);
    assert.deepEqual(describe(modelChoices(inputFor('ollama', false), failed, 'x')), ['typed x', 'retry', 'apiKey']);
    assert.deepEqual(describe(modelChoices(inputFor('custom'), failed, '')), ['retry']);
});

test('setup: filters models by all terms', () => {
    const models = ['qwen2.5-coder:7b', 'Qwen3-Coder:30b', 'llama3:latest'];
    assert.deepEqual(filterModels(models, '  '), models);
    assert.deepEqual(filterModels(models, 'CODER qwen'), models.slice(0, 2));
    assert.deepEqual(filterModels(models, 'coder 30'), ['Qwen3-Coder:30b']);
    assert.deepEqual(filterModels(models, 'gpt'), []);
});
