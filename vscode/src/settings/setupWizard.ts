import * as vscode from 'vscode';
import { fetchModels, isServerRunning, type LlmConfig, testConnection } from '../core/llm/client.ts';
import { detectOpenCodeKey, isOpenCodeServer } from '../core/llm/opencodeAuth.ts';
import { connectionProblem, CUSTOM_PRESET, isLocalEndpoint, parseHttpUrl, pickModel, PROVIDER_PRESETS, type ProviderPreset } from '../core/llm/presets.ts';
import type { Settings } from './config.ts';
import {
    configFor,
    type Discovery,
    initialInput,
    type ModelChoice,
    modelChoices,
    type SetupInput,
    type SetupStep,
    stepFrom,
    stepsFor,
    withBaseUrl,
    withPreset,
} from './setupState.ts';

/** What the wizard has to know about the connection used so far. */
export interface SetupContext {
    readonly current: Settings['llm'];
    /** Never rejects. */
    storedApiKey(baseUrl: string): Promise<string | undefined>;
}

/** Outcome of the wizard, which has not been saved yet. */
export interface SetupResult {
    readonly config: LlmConfig;
    /** API key entered in the wizard, as opposed to one that was stored before. */
    readonly enteredApiKey: string | undefined;
    /** Whether the model has answered. */
    readonly isTested: boolean;
}

/** Where the user goes from a page. */
interface Transition {
    readonly input: SetupInput;
    readonly step: SetupStep | 'done';
    readonly isTested?: boolean;
}

/**
 * Guides the user through connecting a language model: choosing a provider, entering what is needed to reach it, choosing
 * one of its models, and testing the result. Changes nothing by itself.
 *
 * @returns the new connection, or `undefined` if the user closed the wizard.
 */
export async function runSetupWizard(context: SetupContext): Promise<SetupResult | undefined> {
    return new SetupWizard(context).run();
}

const OPEN_WEBSITE_ICON = new vscode.ThemeIcon('link-external');

class SetupWizard {
    readonly #context: SetupContext;
    /** Models listed last, so that going back and forth does not list them again. */
    #listed: { readonly config: LlmConfig; readonly models: readonly string[] } | undefined;

    constructor(context: SetupContext) {
        this.#context = context;
    }

    async run(): Promise<SetupResult | undefined> {
        const pages: Readonly<Record<SetupStep, (input: SetupInput) => Promise<Transition | undefined>>> = {
            provider: (input) => this.#chooseProvider(input),
            baseUrl: (input) => this.#enterBaseUrl(input),
            apiKey: (input) => this.#enterApiKey(input),
            model: (input) => this.#chooseModel(input),
            test: (input) => this.#test(input),
        };
        let input = initialInput(this.#context.current);
        let step: SetupStep = 'provider';
        for (;;) {
            const transition: Transition | undefined = await pages[step](input);
            if (transition === undefined) {
                return undefined;
            }
            input = transition.input;
            if (transition.step === 'done') {
                return {
                    config: await this.#configFor(input),
                    enteredApiKey: input.apiKey === '' ? undefined : input.apiKey,
                    isTested: transition.isTested === true,
                };
            }
            step = transition.step;
        }
    }

    async #configFor(input: SetupInput): Promise<LlmConfig> {
        return configFor(input, input.apiKey === '' ? await this.#context.storedApiKey(input.baseUrl) : undefined);
    }

    #chooseProvider(input: SetupInput): Promise<Transition | undefined> {
        const pick = vscode.window.createQuickPick<PresetItem>();
        pick.placeholder = 'Choose who describes your code';
        pick.matchOnDetail = true;
        /** Local servers that were looked for, and whether they were found. */
        const servers = new Map<ProviderPreset, boolean>();
        const inputWith = (preset: ProviderPreset): SetupInput => withPreset(input, preset, servers.get(preset));
        const isInUse = this.#context.current.baseUrl !== '' && this.#context.current.model !== '';
        const render = (active: ProviderPreset): void => {
            pick.items = presetItems(servers, isInUse ? initialInput(this.#context.current).preset : undefined);
            pick.activeItems = pick.items.filter(({ preset }) => preset === active);
        };
        return ask(pick, 'Set Up AI Provider', input, 'provider', (finish, signal) => {
            render(input.preset);
            for (const preset of PROVIDER_PRESETS.filter(({ baseUrl }) => isLocalEndpoint(baseUrl))) {
                void isServerRunning(preset.baseUrl, { signal }).then((isRunning) => {
                    if (!signal.aborted) {
                        servers.set(preset, isRunning);
                        render(pick.activeItems[0]?.preset ?? input.preset);
                    }
                });
            }
            return [
                // Some providers need fewer pages than others
                pick.onDidChangeActive(([item]) => {
                    pick.totalSteps = stepsFor(inputWith(item?.preset ?? input.preset)).length;
                }),
                pick.onDidAccept(() => {
                    const preset = pick.selectedItems[0]?.preset;
                    if (preset !== undefined) {
                        const next = inputWith(preset);
                        finish({ input: next, step: stepFrom(next, 'provider', 1) });
                    }
                }),
            ];
        });
    }

    #enterBaseUrl(input: SetupInput): Promise<Transition | undefined> {
        const { displayName, baseUrl, helpUrl } = input.preset;
        const isLocal = isLocalEndpoint(baseUrl);
        const box = vscode.window.createInputBox();
        box.value = input.baseUrl;
        box.placeholder = 'https://llm.example.com/v1';
        box.prompt =
            isLocal && input.baseUrl === baseUrl
                ? `${displayName} was not found at this address. Start it, or enter the address it uses.`
                : 'Address of the API, usually ending with the version.';
        const website: vscode.QuickInputButton = { iconPath: OPEN_WEBSITE_ICON, tooltip: `Get ${displayName}` };
        box.buttons = [vscode.QuickInputButtons.Back, ...(isLocal && helpUrl !== undefined ? [website] : [])];
        return ask(box, 'Enter the Base URL', input, 'baseUrl', (finish) => [
            box.onDidTriggerButton((button) => {
                if (button === website) {
                    openWebsite(helpUrl);
                } else {
                    finish({ input, step: stepFrom(input, 'baseUrl', -1) });
                }
            }),
            box.onDidChangeValue(() => (box.validationMessage = undefined)),
            box.onDidAccept(() => {
                if (parseHttpUrl(box.value) === undefined) {
                    box.validationMessage = 'Enter a Base URL starting with http:// or https://.';
                } else {
                    const next = withBaseUrl(input, box.value);
                    finish({ input: next, step: stepFrom(next, 'baseUrl', 1) });
                }
            }),
        ]);
    }

    async #enterApiKey(input: SetupInput): Promise<Transition | undefined> {
        const { helpUrl, provider } = input.preset;
        const storedApiKey = await this.#context.storedApiKey(input.baseUrl);
        const isLocal = isLocalEndpoint(input.baseUrl);
        const box = vscode.window.createInputBox();
        box.password = true;
        box.value = input.apiKey;
        box.placeholder = apiKeyPlaceholder(input, storedApiKey !== undefined);
        box.prompt = `Only sent to ${parseHttpUrl(input.baseUrl)?.host ?? 'the server'} and kept in the secret storage of VS Code.`;

        const website: vscode.QuickInputButton = { iconPath: OPEN_WEBSITE_ICON, tooltip: 'Get an API Key' };
        const importKey: vscode.QuickInputButton = { iconPath: new vscode.ThemeIcon('terminal'), tooltip: 'Import from OpenCode CLI or Environment' };
        const changeUrl: vscode.QuickInputButton = { iconPath: new vscode.ThemeIcon('globe'), tooltip: 'Use Another Base URL' };
        box.buttons = [
            vscode.QuickInputButtons.Back,
            ...(provider === 'opencode-go' && isOpenCodeServer(input.baseUrl) ? [importKey] : []),
            ...(helpUrl !== undefined && !isLocal ? [website] : []),
            ...(input.asksForBaseUrl ? [] : [changeUrl]),
        ];
        let imported: ImportedKey | undefined;
        return ask(box, `Enter the API Key for ${providerName(input)}`, input, 'apiKey', (finish) => [
            box.onDidTriggerButton((button) => {
                switch (button) {
                    case website:
                        return openWebsite(helpUrl);
                    case importKey:
                        imported = importOpenCodeKey();
                        box.value = imported?.apiKey ?? box.value;
                        box.validationMessage = imported?.message ?? KEY_NOT_FOUND;
                        return undefined;
                    case changeUrl:
                        return finish({ input: { ...input, asksForBaseUrl: true }, step: 'baseUrl' });
                    default:
                        return finish({ input, step: stepFrom(input, 'apiKey', -1) });
                }
            }),
            // Also reported for the imported key itself
            box.onDidChangeValue((value) => (box.validationMessage = value === imported?.apiKey ? imported.message : undefined)),
            box.onDidAccept(() => {
                const apiKey = box.value.trim();
                const problem = connectionProblem(input.preset, input.baseUrl, apiKey === '' ? (storedApiKey ?? '') : apiKey);
                if (problem === undefined) {
                    finish({ input: { ...input, apiKey }, step: stepFrom(input, 'apiKey', 1) });
                } else {
                    box.validationMessage = problem;
                }
            }),
        ]);
    }

    async #chooseModel(input: SetupInput): Promise<Transition | undefined> {
        const config = { ...(await this.#configFor(input)), model: '' };
        const { current } = this.#context;
        const modelInUse = input.baseUrl === current.baseUrl ? current.model : '';
        const pick = vscode.window.createQuickPick<ChoiceItem>();
        pick.buttons = [vscode.QuickInputButtons.Back];
        let discovery: Discovery = { state: 'running' };

        const render = (): void => {
            const models = discovery.state === 'succeeded' ? discovery.models : [];
            pick.busy = discovery.state === 'running';
            pick.placeholder = {
                running: `Loading the models offered by ${providerName(input)}... You can also enter a model ID.`,
                succeeded: `Search ${models.length} ${models.length === 1 ? 'model' : 'models'}, or enter another model ID`,
                failed: 'Enter a model ID',
            }[discovery.state];
            pick.items = modelChoices(input, discovery, pick.value).map((choice) => choiceItem(choice, modelInUse));
            if (pick.value === '') {
                const preferred = pickModel(input.preset, models, input.model);
                const item = pick.items.find(({ choice }) => choice.kind === 'model' && choice.id === preferred) ?? pick.items[0];
                pick.activeItems = item === undefined ? [] : [item];
            }
        };
        return ask(pick, 'Choose a Model', input, 'model', (finish, signal) => {
            const discover = async (): Promise<void> => {
                discovery = { state: 'running' };
                render();
                try {
                    const models = isSameConfig(this.#listed?.config, config) ? this.#listed?.models : undefined;
                    discovery = { state: 'succeeded', models: models ?? (await fetchModels(config, { signal })) };
                    this.#listed = { config, models: discovery.models };
                } catch (error) {
                    discovery = { state: 'failed', reason: messageOf(error) };
                }
                if (!signal.aborted) {
                    render();
                }
            };
            void discover();
            return [
                pick.onDidTriggerButton(() => finish({ input, step: stepFrom(input, 'model', -1) })),
                pick.onDidChangeValue(render),
                pick.onDidAccept(() => {
                    const choice = pick.selectedItems[0]?.choice;
                    switch (choice?.kind) {
                        case 'model':
                            return finish({ input: { ...input, model: choice.id }, step: 'test' });
                        case 'retry':
                            return void discover();
                        case 'baseUrl':
                            return finish({ input: { ...input, asksForBaseUrl: true }, step: 'baseUrl' });
                        case 'apiKey':
                            return finish({ input: { ...input, asksForApiKey: true }, step: 'apiKey' });
                        default:
                            return undefined;
                    }
                }),
            ];
        });
    }

    async #test(input: SetupInput): Promise<Transition | undefined> {
        const config = await this.#configFor(input);
        const pick = vscode.window.createQuickPick<ActionItem>();
        pick.buttons = [vscode.QuickInputButtons.Back];
        const loadingNote = isLocalEndpoint(config.baseUrl) ? 'The server may have to load the model first, which can take a while.' : '';
        const save: ActionItem = { label: '$(save) Save Without Testing', action: 'save' };
        return ask(pick, `Test ${config.model}`, input, 'test', (finish, signal) => {
            const test = async (): Promise<void> => {
                pick.busy = true;
                pick.placeholder = 'Waiting for an answer to a test message...';
                pick.items = [{ label: `$(loading~spin) Asking ${config.model}`, detail: loadingNote, action: 'wait' }, save];
                try {
                    await testConnection(config, { signal });
                    finish({ input, step: 'done', isTested: true });
                } catch (error) {
                    if (!signal.aborted) {
                        pick.busy = false;
                        pick.placeholder = 'The test has failed';
                        pick.items = [
                            { label: '$(refresh) Test Again', detail: messageOf(error), action: 'test' },
                            { label: '$(arrow-left) Choose Another Model', action: 'back' },
                            { ...save, label: '$(save) Save Anyway' },
                        ];
                    }
                }
            };
            void test();
            return [
                pick.onDidTriggerButton(() => finish({ input, step: 'model' })),
                pick.onDidAccept(() => {
                    switch (pick.selectedItems[0]?.action) {
                        case 'save':
                            return finish({ input, step: 'done' });
                        case 'test':
                            return void test();
                        case 'back':
                            return finish({ input, step: 'model' });
                        default:
                            return undefined;
                    }
                }),
            ];
        });
    }
}

interface PresetItem extends vscode.QuickPickItem {
    /** Missing for the headings between the items. */
    readonly preset?: ProviderPreset;
}

interface ChoiceItem extends vscode.QuickPickItem {
    readonly choice: ModelChoice;
}

interface ActionItem extends vscode.QuickPickItem {
    readonly action: 'wait' | 'save' | 'test' | 'back';
}

/**
 * Shows one page of the wizard until `finish` is called or the user closes it, which resolves to `undefined`. The signal
 * passed to `listen` is aborted at the end so that nothing goes on in the background.
 */
async function ask(
    page: vscode.QuickInput,
    title: string,
    input: SetupInput,
    step: SetupStep,
    listen: (finish: (transition: Transition) => void, signal: AbortSignal) => readonly vscode.Disposable[],
): Promise<Transition | undefined> {
    const steps = stepsFor(input);
    page.title = title;
    page.step = steps.indexOf(step) + 1;
    page.totalSteps = steps.length;
    // The user may have to leave the window to get an API key or to start a server
    page.ignoreFocusOut = true;
    const abortion = new AbortController();
    const subscriptions: vscode.Disposable[] = [page];
    try {
        return await new Promise<Transition | undefined>((resolve) => {
            subscriptions.push(page.onDidHide(() => resolve(undefined)), ...listen(resolve, abortion.signal));
            page.show();
        });
    } finally {
        abortion.abort();
        vscode.Disposable.from(...subscriptions).dispose();
    }
}

function presetItems(servers: ReadonlyMap<ProviderPreset, boolean>, current: ProviderPreset | undefined): readonly PresetItem[] {
    const heading = (label: string): PresetItem => ({ label, kind: vscode.QuickPickItemKind.Separator });
    const item = (preset: ProviderPreset): PresetItem => {
        const isRunning = servers.get(preset);
        const status = isRunning === undefined ? '$(loading~spin) looking for it' : isRunning ? '$(pass-filled) running' : 'not detected';
        const notes = [isLocalEndpoint(preset.baseUrl) ? status : '', preset === current ? 'in use' : ''];
        return { label: preset.displayName, description: notes.filter((note) => note !== '').join(' · '), detail: preset.description, preset };
    };
    const local = PROVIDER_PRESETS.filter(({ baseUrl }) => isLocalEndpoint(baseUrl));
    const custom = PROVIDER_PRESETS.filter(({ baseUrl }) => baseUrl === '');
    const cloud = PROVIDER_PRESETS.filter((preset) => !local.includes(preset) && !custom.includes(preset));
    return [heading('on this machine'), ...local.map(item), heading('in the cloud'), ...cloud.map(item), heading('other'), ...custom.map(item)];
}

function choiceItem(choice: ModelChoice, modelInUse: string): ChoiceItem {
    // The items have been filtered already, by rules of our own
    const shared = { choice, alwaysShow: true };
    switch (choice.kind) {
        case 'model':
            return choice.origin === 'typed'
                ? { ...shared, label: `$(edit) Use "${choice.id}"`, detail: 'Enter the ID of a model that is not listed.' }
                : { ...shared, label: choice.id, description: choice.origin === 'suggested' ? 'suggested' : choice.id === modelInUse ? 'in use' : '' };
        case 'retry':
            return { ...shared, label: '$(refresh) Try Again', detail: `The models could not be listed. ${choice.reason}` };
        case 'baseUrl':
            return { ...shared, label: '$(globe) Change the Base URL' };
        case 'apiKey':
            return { ...shared, label: '$(key) Enter an API Key' };
    }
}

/** Name of the provider in sentences; servers the extension does not know are named by their address. */
function providerName({ preset, baseUrl }: SetupInput): string {
    return preset === CUSTOM_PRESET ? (parseHttpUrl(baseUrl)?.host ?? 'the server') : preset.displayName;
}

function apiKeyPlaceholder({ preset, baseUrl }: SetupInput, isStored: boolean): string {
    if (isStored) {
        return 'Leave empty to keep the stored key';
    }
    if (isLocalEndpoint(baseUrl)) {
        return 'Leave empty if the server does not ask for a key';
    }
    return preset === CUSTOM_PRESET ? 'Paste your API key' : `Paste your ${preset.displayName} API key`;
}

const KEY_NOT_FOUND = 'No key found. Sign in with the OpenCode CLI, or get a key and paste it above.';

interface ImportedKey {
    readonly apiKey: string;
    readonly message: vscode.InputBoxValidationMessage;
}

function importOpenCodeKey(): ImportedKey | undefined {
    const detected = detectOpenCodeKey();
    return detected && { apiKey: detected.apiKey, message: { message: `Imported from ${detected.source}.`, severity: vscode.InputBoxValidationSeverity.Info } };
}

function isSameConfig(a: LlmConfig | undefined, b: LlmConfig): boolean {
    return a !== undefined && a.provider === b.provider && a.baseUrl === b.baseUrl && a.apiKey === b.apiKey;
}

function openWebsite(url: string | undefined): void {
    if (url !== undefined) {
        void vscode.env.openExternal(vscode.Uri.parse(url));
    }
}

function messageOf(error: unknown): string {
    return error instanceof Error ? error.message : 'The request failed.';
}
