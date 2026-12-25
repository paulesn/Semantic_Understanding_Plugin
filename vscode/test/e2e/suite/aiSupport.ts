import { strict as assert } from 'node:assert';
import { createServer, type IncomingHttpHeaders, type Server, type ServerResponse } from 'node:http';
import type { AddressInfo } from 'node:net';
import * as vscode from 'vscode';
import type { ProviderId } from '../../../src/core/llm/presets.ts';
import { services } from './editingSupport.ts';
import { delay, until, type Workbench } from './harness.ts';

/** Shaped like a real key, but accepted by nobody. */
export const FAKE_KEY = 'sk-test-0123456789abcdef';

const KEYS_SECRET = 'semanticUnderstanding.apiKeys';
const HOSTS_STATE = 'semanticUnderstanding.hostsReceivingCode';

export interface RecordedRequest {
    readonly method: string;
    readonly path: string;
    readonly headers: IncomingHttpHeaders;
    /** Text of the prompt, if any. */
    readonly prompt: string;
    /** Whether the client gave up before it got an answer. */
    isAborted: boolean;
}

/** A model server on this machine that speaks the formats of all providers. */
export class MockModel {
    readonly requests: RecordedRequest[] = [];
    models: readonly string[] = ['mock-large', 'mock-coder-small', 'text-embedding-mock'];
    /** Text of the next answers. */
    answer = 'Generated summary';
    /** Makes all requests fail if set. */
    failure: { readonly status: number; readonly message: string } | undefined;
    readonly #server: Server;
    #release: (() => void) | undefined;
    #held: Promise<void> = Promise.resolve();

    private constructor() {
        this.#server = createServer((request, response) => {
            const chunks: Buffer[] = [];
            request.on('data', (chunk: Buffer) => chunks.push(chunk));
            request.on('end', () => {
                const body = Buffer.concat(chunks).toString('utf8');
                const { method = '', url = '', headers } = request;
                const recorded: RecordedRequest = { method, path: url, headers, prompt: promptOf(body), isAborted: false };
                this.requests.push(recorded);
                response.on('close', () => (recorded.isAborted = !response.writableFinished));
                void (method === 'POST' ? this.#held : Promise.resolve()).then(() => this.#respond(recorded, response));
            });
        });
    }

    static async start(): Promise<MockModel> {
        const model = new MockModel();
        await new Promise<void>((resolve) => model.#server.listen(0, '127.0.0.1', resolve));
        return model;
    }

    stop(): void {
        this.release();
        this.#server.close();
        this.#server.closeAllConnections();
    }

    get port(): number {
        return (this.#server.address() as AddressInfo).port;
    }

    /** Requests with a prompt. */
    get prompts(): readonly RecordedRequest[] {
        return this.requests.filter(({ method }) => method === 'POST');
    }

    /** Makes the model think about its next answers until `release` is called. */
    hold(): void {
        this.#held = new Promise((resolve) => (this.#release = resolve));
    }

    release(): void {
        this.#release?.();
        this.#held = Promise.resolve();
    }

    /** Address to be configured for `provider`. */
    baseUrl(provider: ProviderId, host = '127.0.0.1'): string {
        const isRootExpected = provider === 'anthropic' || provider === 'gemini';
        return `http://${host}:${this.port}${isRootExpected ? '' : '/v1'}`;
    }

    #respond({ method, path }: RecordedRequest, response: ServerResponse): void {
        const { status, message } = this.failure ?? { status: 200, message: '' };
        const isGemini = path.startsWith('/v1beta/');
        const answers: Readonly<Record<string, unknown>> = {
            '/v1/chat/completions': { choices: [{ message: { content: this.answer }, finish_reason: 'stop' }] },
            '/v1/messages': { content: [{ type: 'text', text: this.answer }], stop_reason: 'end_turn' },
        };
        const catalog = isGemini
            ? { models: this.models.map((id) => ({ name: `models/${id}`, supportedGenerationMethods: ['generateContent'] })) }
            : { data: this.models.map((id) => ({ id })) };
        const success = method === 'GET' ? catalog : (answers[path] ?? { candidates: [{ content: { parts: [{ text: this.answer }] } }] });
        response.writeHead(status, { 'Content-Type': 'application/json' });
        response.end(JSON.stringify(status === 200 ? success : { error: { message } }));
    }
}

/** All text in a request, whichever format it has. */
function promptOf(body: string): string {
    const texts: string[] = [];
    const collect = (value: unknown): void => {
        if (typeof value === 'string') {
            texts.push(value);
        } else if (typeof value === 'object' && value !== null) {
            Object.values(value).forEach(collect);
        }
    };
    collect(body === '' ? undefined : JSON.parse(body));
    return texts.join('\n');
}

/** Runs `action` with a model server and leaves nothing of the setup behind. */
export async function withModel(action: (model: MockModel) => Promise<void>): Promise<void> {
    const model = await MockModel.start();
    try {
        await forgetSetup();
        await action(model);
    } finally {
        model.stop();
        await forgetSetup();
        await vscode.commands.executeCommand('notifications.clearAll');
    }
}

async function forgetSetup(): Promise<void> {
    const { context } = await services();
    await configure({ provider: undefined, baseUrl: undefined, model: undefined });
    await context.secrets.delete(KEYS_SECRET);
    await context.globalState.update(HOSTS_STATE, undefined);
}

export type Connection = Readonly<Record<'provider' | 'baseUrl' | 'model', string | undefined>>;

export async function configure(connection: Connection): Promise<void> {
    for (const [key, value] of Object.entries(connection)) {
        await vscode.workspace.getConfiguration('semanticUnderstanding').update(key, value, vscode.ConfigurationTarget.Global);
    }
}

/** Configures `model` as if the wizard had been used. */
export async function connect(model: MockModel, provider: ProviderId = 'openai-compatible', host?: string): Promise<void> {
    await configure({ provider, baseUrl: model.baseUrl(provider, host), model: 'mock-large' });
}

export function connection(): Connection {
    const settings = vscode.workspace.getConfiguration('semanticUnderstanding');
    const valueOf = (key: string): string | undefined => settings.inspect<string>(key)?.globalValue;
    return { provider: valueOf('provider'), baseUrl: valueOf('baseUrl'), model: valueOf('model') };
}

/** API keys by origin. */
export async function storedKeys(): Promise<Record<string, string>> {
    const { context } = await services();
    return JSON.parse((await context.secrets.get(KEYS_SECRET)) ?? '{}') as Record<string, string>;
}

export async function storeKeys(keys: Readonly<Record<string, string>>): Promise<void> {
    const { context } = await services();
    await context.secrets.store(KEYS_SECRET, JSON.stringify(keys));
}

/** Agrees to sending code to `host`, which a test cannot do in the dialog because VS Code does not show any in tests. */
export async function agreeToSendTo(host: string): Promise<void> {
    const { context } = await services();
    await context.globalState.update(HOSTS_STATE, [host]);
}

export interface QuickInputState {
    readonly title: string;
    readonly value: string;
    readonly placeholder: string;
    readonly isPassword: boolean;
    readonly message: string;
    readonly buttons: readonly string[];
    /** Text of the entries, with details after a line break. */
    readonly items: readonly string[];
    readonly active: string;
}

/** Drives the quick input at the top of the window like a user. */
export class QuickInput {
    readonly #workbench: Workbench;

    constructor(workbench: Workbench) {
        this.#workbench = workbench;
    }

    /** What is shown at the moment, or `undefined` if the quick input is closed. */
    state(): Promise<QuickInputState | undefined> {
        return this.#workbench.evaluate(`(() => {
            const widget = document.querySelector('.quick-input-widget');
            if (!widget || getComputedStyle(widget).display === 'none') return undefined;
            const text = (element) => element?.textContent?.trim() ?? '';
            const input = widget.querySelector('.quick-input-box input');
            const isShown = (element) => element.checkVisibility() && element.getBoundingClientRect().height > 0;
            const rows = [...widget.querySelectorAll('.quick-input-list .monaco-list-row')];
            const describe = (row) => row && [...row.querySelectorAll('.quick-input-list-row')].filter(isShown).map(text).filter(Boolean).join('\\n');
            const buttons = [...widget.querySelectorAll('.quick-input-titlebar .action-label')];
            return {
                title: text(widget.querySelector('.quick-input-title')),
                value: input.value,
                placeholder: input.placeholder,
                isPassword: input.type === 'password',
                message: [...widget.querySelectorAll('.quick-input-message, .quick-input-description')].filter(isShown).map(text).join('\\n'),
                buttons: buttons.map((button) => button.getAttribute('aria-label')),
                items: rows.map(describe),
                active: describe(rows.find((row) => row.classList.contains('focused'))) ?? '',
            };
        })()`);
    }

    /** Waits for a page whose title contains `title` and that satisfies `condition`. */
    async page(title: string, condition: (state: QuickInputState) => boolean = () => true): Promise<QuickInputState> {
        let last: QuickInputState | undefined;
        const isReached = async (): Promise<QuickInputState | undefined> => {
            last = await this.state();
            return last?.title.includes(title) === true && condition(last) ? last : undefined;
        };
        return until(isReached, `the page "${title}"`).catch(() => assert.fail(`"${title}" must be shown instead of ${JSON.stringify(last, undefined, 1)}`));
    }

    async closed(): Promise<void> {
        await until(async () => (await this.state()) === undefined, 'the quick input to be closed');
    }

    async type(text: string): Promise<void> {
        await this.#workbench.evaluate(`(() => {
            const input = document.querySelector('.quick-input-box input');
            input.focus();
            Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(input, ${JSON.stringify(text)});
            input.dispatchEvent(new Event('input', { bubbles: true }));
        })()`);
        // The extension learns about it a little later
        await delay(100);
    }

    async accept(): Promise<void> {
        await vscode.commands.executeCommand('workbench.action.acceptSelectedQuickOpenItem');
    }

    /** Chooses the entry starting with `label`. */
    async choose(label: string): Promise<void> {
        const position = await until(
            () =>
                this.#workbench.evaluate<{ x: number; y: number } | undefined>(`(() => {
                    const rows = [...document.querySelectorAll('.quick-input-list .monaco-list-row')];
                    const box = rows.find((row) => row.textContent.trim().startsWith(${JSON.stringify(label)}))?.getBoundingClientRect();
                    return box && { x: box.x + 60, y: box.y + 10 };
                })()`),
            `the entry "${label}"`,
        );
        await this.#workbench.click(position.x, position.y);
    }

    async press(button: string): Promise<void> {
        const isFound = await this.#workbench.evaluate<boolean>(`(() => {
            const buttons = [...document.querySelectorAll('.quick-input-titlebar .action-label')];
            const button = buttons.find((candidate) => candidate.getAttribute('aria-label')?.includes(${JSON.stringify(button)}));
            button?.click();
            return button !== undefined;
        })()`);
        assert.ok(isFound, `there must be a button "${button}"`);
    }

    async cancel(): Promise<void> {
        await vscode.commands.executeCommand('workbench.action.closeQuickOpen');
        await this.closed();
    }
}
