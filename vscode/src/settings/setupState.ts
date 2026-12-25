import type { LlmConfig } from '../core/llm/client.ts';
import { CUSTOM_PRESET, defaultModel, isLocalEndpoint, presetFor, PROVIDER_PRESETS, type ProviderId, type ProviderPreset } from '../core/llm/presets.ts';
import { originOf } from './apiKeyStore.ts';

/** Pages of the setup wizard. */
export type SetupStep = 'provider' | 'baseUrl' | 'apiKey' | 'model' | 'test';

/** Everything entered in the setup wizard so far. Never log it: it contains the API key. */
export interface SetupInput {
    readonly preset: ProviderPreset;
    readonly baseUrl: string;
    /** Key entered in the wizard. If empty, the one stored for the endpoint is used, if any. */
    readonly apiKey: string;
    readonly model: string;
    /** Whether to show the page for the Base URL, which is known for most providers. */
    readonly asksForBaseUrl: boolean;
    /** Whether to show the page for the API key even if the endpoint does not require one. */
    readonly asksForApiKey: boolean;
}

/** The connection to begin with: the current one if there is any, or else Ollama. */
export function initialInput(current: { readonly provider: ProviderId; readonly baseUrl: string; readonly model: string }): SetupInput {
    const { provider, baseUrl, model } = current;
    if (baseUrl === '' || model === '') {
        return inputFor(PROVIDER_PRESETS[0] ?? CUSTOM_PRESET);
    }
    const preset = presetFor(provider, baseUrl);
    return { ...inputFor(preset), baseUrl, model, asksForBaseUrl: isOtherUrl(preset, baseUrl) };
}

function inputFor(preset: ProviderPreset): SetupInput {
    const isCustom = preset.baseUrl === '';
    return { preset, baseUrl: preset.baseUrl, apiKey: '', model: '', asksForBaseUrl: isCustom, asksForApiKey: isCustom };
}

function isOtherUrl(preset: ProviderPreset, baseUrl: string): boolean {
    return preset.baseUrl === '' || baseUrl.replace(/\/+$/, '') !== preset.baseUrl;
}

/**
 * Switches to `preset` with its default connection, so that nothing entered for one provider is sent to another one.
 * Choosing the same one again keeps the input.
 *
 * @param isRunning Whether the server of a local provider was found, or `undefined` if that is not known. If it was not,
 *   it may listen elsewhere, so the user is asked for the address.
 */
export function withPreset(input: SetupInput, preset: ProviderPreset, isRunning?: boolean): SetupInput {
    const next = preset === input.preset ? input : inputFor(preset);
    return { ...next, asksForBaseUrl: isOtherUrl(preset, next.baseUrl) || (isLocalEndpoint(preset.baseUrl) && isRunning === false) };
}

/** Changes the address. An API key entered for another server is dropped. */
export function withBaseUrl(input: SetupInput, baseUrl: string): SetupInput {
    const url = baseUrl.trim();
    return { ...input, baseUrl: url, apiKey: originOf(url) === originOf(input.baseUrl) ? input.apiKey : '' };
}

/** The pages to be shown for `input` in order. */
export function stepsFor(input: SetupInput): readonly SetupStep[] {
    const needsApiKey = input.asksForApiKey || (input.baseUrl !== '' && !isLocalEndpoint(input.baseUrl));
    return ['provider', ...(input.asksForBaseUrl ? (['baseUrl'] as const) : []), ...(needsApiKey ? (['apiKey'] as const) : []), 'model', 'test'];
}

/** The page `distance` pages after `step`, or before it if negative. */
export function stepFrom(input: SetupInput, step: SetupStep, distance: 1 | -1): SetupStep {
    const steps = stepsFor(input);
    return steps[steps.indexOf(step) + distance] ?? step;
}

/** The connection described by `input`. */
export function configFor(input: SetupInput, storedApiKey: string | undefined): LlmConfig {
    const apiKey = input.apiKey === '' ? storedApiKey : input.apiKey;
    return { provider: input.preset.provider, baseUrl: input.baseUrl, model: input.model, ...(apiKey !== undefined && { apiKey }) };
}

/** Progress of listing the models of an endpoint. */
export type Discovery =
    | { readonly state: 'running' }
    | { readonly state: 'succeeded'; readonly models: readonly string[] }
    | { readonly state: 'failed'; readonly reason: string };

/** An entry on the page where the model is chosen. */
export type ModelChoice =
    | { readonly kind: 'model'; readonly id: string; readonly origin: 'offered' | 'suggested' | 'typed' }
    | { readonly kind: 'retry'; readonly reason: string }
    | { readonly kind: 'baseUrl' }
    | { readonly kind: 'apiKey' };

/**
 * Entries to be shown while the user has typed `query`: the offered models matching it, the query itself as the ID of a
 * model that is not listed, and ways out if the models could not be listed.
 */
export function modelChoices(input: SetupInput, discovery: Discovery, query: string): readonly ModelChoice[] {
    const id = query.trim();
    const models = discovery.state === 'succeeded' ? discovery.models : [];
    const offered = filterModels(models, id).map((model): ModelChoice => ({ kind: 'model', id: model, origin: 'offered' }));
    const isNewId = id !== '' && !/\s/.test(id) && !models.includes(id);
    const typed: readonly ModelChoice[] = isNewId ? [{ kind: 'model', id, origin: 'typed' }] : [];
    if (discovery.state !== 'failed') {
        return [...offered, ...typed];
    }
    const suggestion = input.model === '' ? defaultModel(input.preset) : input.model;
    const steps = stepsFor(input);
    return [
        ...typed,
        { kind: 'retry', reason: discovery.reason },
        ...(id === '' && suggestion !== '' ? [{ kind: 'model', id: suggestion, origin: 'suggested' } as const] : []),
        ...(steps.includes('baseUrl') ? [] : [{ kind: 'baseUrl' } as const]),
        ...(steps.includes('apiKey') ? [] : [{ kind: 'apiKey' } as const]),
    ];
}

/** The `models` containing every whitespace-separated term of `query`, ignoring case. */
export function filterModels(models: readonly string[], query: string): readonly string[] {
    const terms = query.toLowerCase().split(/\s+/);
    return models.filter((model) => terms.every((term) => model.toLowerCase().includes(term)));
}
