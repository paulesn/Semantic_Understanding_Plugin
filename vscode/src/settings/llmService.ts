import * as vscode from 'vscode';
import { generateText, type LlmConfig, LlmRequestError, testConnection } from '../core/llm/client.ts';
import { isModelConfigured, parseHttpUrl } from '../core/llm/presets.ts';
import type { PromptMessages } from '../core/llm/promptBuilder.ts';
import { plainMessage } from '../plainMessage.ts';
import type { LlmService } from '../services.ts';
import { ApiKeyStore } from './apiKeyStore.ts';
import { affectsSettings, readSettings, updateSetting } from './config.ts';
import { checkTrust, confirmSendingCode, UNTRUSTED_MESSAGE } from './sendingConsent.ts';
import { runSetupWizard, type SetupResult } from './setupWizard.ts';

const CONNECTION_SETTINGS = ['provider', 'baseUrl', 'model'];
const CHANGE_SETUP = 'Change Setup...';

/** Creates the service talking to the configured model, and registers the commands to configure it. */
export function createLlmService(context: vscode.ExtensionContext, log: vscode.LogOutputChannel): LlmService & vscode.Disposable {
    return new ModelConnection(context, log);
}

/**
 * Waits until `isConfigured` can be relied on. Reading the API key takes a moment, which matters if starting a command is
 * what activated the extension.
 */
export async function whenReady(llm: LlmService): Promise<void> {
    if (llm instanceof ModelConnection) {
        await llm.loadApiKey();
    }
}

/** Tells the user that a request failed and offers to change the setup. */
export function reportRequestFailure(llm: LlmService, message: string): void {
    void vscode.window.showWarningMessage(plainMessage(message), CHANGE_SETUP).then((choice) => choice === CHANGE_SETUP && llm.setUp());
}

class ModelConnection implements LlmService, vscode.Disposable {
    readonly onDidChange: vscode.Event<void>;
    readonly #changes = new vscode.EventEmitter<void>();
    readonly #state: vscode.Memento;
    readonly #log: vscode.LogOutputChannel;
    readonly #keys: ApiKeyStore;
    readonly #subscriptions: vscode.Disposable;

    constructor(context: vscode.ExtensionContext, log: vscode.LogOutputChannel) {
        this.onDidChange = this.#changes.event;
        this.#state = context.globalState;
        this.#log = log;
        this.#keys = new ApiKeyStore(context.secrets, {
            onChange: () => this.#changes.fire(),
            onError: (message, error) => log.error(message, error),
        });
        const commands: Readonly<Record<string, () => Promise<unknown>>> = {
            setupProvider: () => this.setUp(),
            testConnection: () => this.#testConnection(),
            clearApiKey: () => this.#clearApiKey(),
        };
        this.#subscriptions = vscode.Disposable.from(
            this.#changes,
            this.#keys,
            vscode.workspace.onDidChangeConfiguration((event) => {
                if (CONNECTION_SETTINGS.some((key) => affectsSettings(event, key))) {
                    void this.loadApiKey();
                    this.#changes.fire();
                }
            }),
            ...Object.entries(commands).map(([name, run]) =>
                vscode.commands.registerCommand(`semanticUnderstanding.${name}`, () => run().catch((error: unknown) => this.#reportFailure(error))),
            ),
        );
        void this.loadApiKey();
    }

    dispose(): void {
        this.#subscriptions.dispose();
    }

    isConfigured(): boolean {
        const { baseUrl, model } = readSettings().llm;
        return isModelConfigured(baseUrl, model, this.#keys.has(baseUrl));
    }

    /** Reads the API key if it decides on whether a model is configured. The system may ask for a password to do so. */
    async loadApiKey(): Promise<void> {
        const { baseUrl, model } = readSettings().llm;
        if (isModelConfigured(baseUrl, model, true) && !this.isConfigured()) {
            await this.#keys.load();
        }
    }

    async generate(prompt: PromptMessages, signal: AbortSignal): Promise<string> {
        if (!vscode.workspace.isTrusted) {
            throw new Error(UNTRUSTED_MESSAGE);
        }
        const settings = readSettings().llm;
        const config = await this.#currentConfig();
        if (!isModelConfigured(config.baseUrl, config.model, config.apiKey !== undefined)) {
            throw new Error('No model is configured. Set up an AI provider first.');
        }
        const host = hostOf(config);
        if (!(await confirmSendingCode(this.#state, settings))) {
            throw new Error(`No code was sent to ${host} because you did not agree to it.`);
        }
        const start = Date.now();
        try {
            const text = await generateText(config, prompt, { signal });
            this.#log.info(`${config.model} at ${host} answered after ${Date.now() - start} ms.`);
            return text;
        } catch (error) {
            if (!signal.aborted) {
                this.#log.warn(`The request to ${config.model} at ${host} failed: ${messageOf(error)}`);
            }
            throw error instanceof LlmRequestError ? error : new Error(messageOf(error), { cause: error });
        }
    }

    async setUp(): Promise<boolean> {
        if (!checkTrust()) {
            return false;
        }
        const result = await runSetupWizard({
            current: readSettings().llm,
            // The user can enter a new key if the stored one cannot be read
            storedApiKey: (baseUrl) => this.#keys.get(baseUrl).catch(() => undefined),
        });
        if (result === undefined) {
            return false;
        }
        try {
            await this.#save(result);
        } catch (error) {
            this.#log.error('The setup could not be saved.', messageOf(error));
            void vscode.window.showErrorMessage(plainMessage(`The setup could not be saved. ${messageOf(error)}`));
            return false;
        }
        const { model } = result.config;
        void vscode.window.showInformationMessage(result.isTested ? plainMessage(`Connected. Descriptions are now written by ${model}.`) : 'The AI setup was saved.');
        return true;
    }

    async #save({ config, enteredApiKey }: SetupResult): Promise<void> {
        // The key goes first: it is useless on its own, whereas settings without their key would not work
        if (enteredApiKey !== undefined) {
            await this.#keys.set(config.baseUrl, enteredApiKey);
        }
        await updateSetting('provider', config.provider);
        await updateSetting('baseUrl', config.baseUrl);
        await updateSetting('model', config.model);
    }

    async #currentConfig(): Promise<LlmConfig> {
        const { provider, baseUrl, model } = readSettings().llm;
        const apiKey = await this.#keys.get(baseUrl);
        return { provider, baseUrl, model, ...(apiKey !== undefined && { apiKey }) };
    }

    /** Sends a tiny prompt without any code to the configured model. */
    async #testConnection(): Promise<void> {
        await this.loadApiKey();
        if (!this.isConfigured()) {
            // The wizard tests the connection as well
            await this.setUp();
            return;
        }
        if (!checkTrust()) {
            return;
        }
        const config = await this.#currentConfig();
        const options = { location: vscode.ProgressLocation.Notification, title: `Waiting for ${config.model} at ${hostOf(config)}`, cancellable: true };
        await vscode.window.withProgress(options, async (_, token) => {
            const abortion = new AbortController();
            const subscription = token.onCancellationRequested(() => abortion.abort());
            try {
                await testConnection(config, { signal: abortion.signal });
                void vscode.window.showInformationMessage(plainMessage(`The connection works: ${config.model} has answered.`));
            } catch (error) {
                if (!abortion.signal.aborted) {
                    this.#log.warn(`Testing the connection to ${hostOf(config)} failed: ${messageOf(error)}`);
                    reportRequestFailure(this, messageOf(error));
                }
            } finally {
                subscription.dispose();
            }
        });
    }

    async #clearApiKey(): Promise<void> {
        const origins = await this.#keys.origins();
        if (origins.length === 0) {
            void vscode.window.showInformationMessage('No API key is stored.');
            return;
        }
        const current = parseHttpUrl(readSettings().llm.baseUrl)?.origin;
        const items = [
            ...origins.map((origin) => ({ label: `$(key) ${origin}`, description: origin === current ? 'in use' : '', origins: [origin] })),
            ...(origins.length > 1 ? [{ label: '$(trash) All stored API keys', description: '', origins }] : []),
        ];
        const choice = await vscode.window.showQuickPick(items, { title: 'Remove Stored API Key', placeHolder: 'Which key should be removed?' });
        if (choice !== undefined) {
            await this.#keys.delete(choice.origins);
            const [origin] = choice.origins;
            const isSingle = choice.origins.length === 1;
            void vscode.window.showInformationMessage(isSingle ? `The API key for ${origin} was removed.` : 'All stored API keys were removed.');
        }
    }

    #reportFailure(error: unknown): void {
        this.#log.error(messageOf(error));
        void vscode.window.showErrorMessage(plainMessage(messageOf(error)));
    }
}

function hostOf({ baseUrl }: LlmConfig): string {
    return parseHttpUrl(baseUrl)?.host ?? baseUrl;
}

function messageOf(error: unknown): string {
    return error instanceof Error ? error.message : 'The request failed.';
}
