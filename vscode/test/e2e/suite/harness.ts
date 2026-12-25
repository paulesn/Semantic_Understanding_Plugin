import { strict as assert } from 'node:assert';
import { writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import * as vscode from 'vscode';

/** Minimal test registry; the suite runs inside the extension host, where `node:test` is unavailable. */
interface TestCase {
    readonly name: string;
    readonly body: () => Promise<void>;
}

const tests: TestCase[] = [];

export function test(name: string, body: () => Promise<void>): void {
    tests.push({ name, body });
}

/** Prints `message` through the runner, which hides VS Code's own log output. */
export function report(message: string): void {
    for (const line of message.split('\n')) {
        console.log(`[e2e] ${line}`);
    }
}

/** Runs all registered tests matching `E2E_FILTER` sequentially and throws if any failed. */
export async function runAll(): Promise<void> {
    const filter = process.env['E2E_FILTER'] ?? '';
    let failures = 0;
    for (const { name, body } of tests.filter((candidate) => candidate.name.includes(filter))) {
        const start = Date.now();
        try {
            await body();
            report(`ok    ${name} (${Date.now() - start} ms)`);
        } catch (error) {
            failures++;
            report(`FAIL  ${name}\n${error instanceof Error ? (error.stack ?? error.message) : String(error)}`);
            await screenshot(`failure-${name.replace(/\W+/g, '-')}`).catch(() => undefined);
        } finally {
            await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
            await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        }
    }
    if (failures > 0) {
        throw new Error(`${failures} test(s) failed`);
    }
}

/** Polls `probe` until it returns a truthy value, failing with `message` after `timeoutMs`. */
export async function until<T>(probe: () => T | Promise<T>, message: string, timeoutMs = 8000): Promise<NonNullable<T>> {
    const deadline = Date.now() + timeoutMs;
    for (;;) {
        const value = await probe();
        if (value) {
            return value as NonNullable<T>;
        }
        assert.ok(Date.now() < deadline, `Timed out waiting for: ${message}`);
        await delay(40);
    }
}

export function delay(milliseconds: number): Promise<void> {
    return new Promise((resolve) => setTimeout(resolve, milliseconds));
}

/** Opens a file of the test workspace in the first editor column. */
export async function open(relativePath: string): Promise<vscode.TextEditor> {
    const folder = vscode.workspace.workspaceFolders?.[0];
    assert.ok(folder, 'the test workspace must be open');
    const document = await vscode.workspace.openTextDocument(vscode.Uri.joinPath(folder.uri, relativePath));
    return vscode.window.showTextDocument(document, { viewColumn: vscode.ViewColumn.One, preview: false });
}

/** 0-based lines currently visible in `editor`; folded lines are missing. */
export function visibleLines(editor: vscode.TextEditor): number[] {
    return editor.visibleRanges.flatMap((range) =>
        Array.from({ length: range.end.line - range.start.line + 1 }, (_, index) => range.start.line + index),
    );
}

/** Connection to the workbench page through the Chrome DevTools Protocol, for screenshots and real mouse input. */
export class Workbench {
    readonly #socket: WebSocket;
    #nextId = 0;

    private constructor(socket: WebSocket) {
        this.#socket = socket;
    }

    static async connect(): Promise<Workbench> {
        const port = process.env['E2E_DEBUG_PORT'];
        const targets = (await (await fetch(`http://127.0.0.1:${port}/json`)).json()) as {
            type: string;
            url: string;
            webSocketDebuggerUrl: string;
        }[];
        const page = targets.find((target) => target.type === 'page' && target.url.includes('workbench'));
        assert.ok(page, 'the workbench page must be debuggable');
        const socket = new WebSocket(page.webSocketDebuggerUrl);
        await new Promise((resolve, reject) => {
            socket.addEventListener('open', resolve, { once: true });
            socket.addEventListener('error', reject, { once: true });
        });
        const workbench = new Workbench(socket);
        await workbench.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 800, deviceScaleFactor: 1, mobile: false });
        return workbench;
    }

    send(method: string, params: Record<string, unknown> = {}): Promise<Record<string, unknown>> {
        const id = ++this.#nextId;
        return new Promise((resolve, reject) => {
            const listener = (event: MessageEvent): void => {
                const message = JSON.parse(String(event.data)) as { id?: number; result?: Record<string, unknown>; error?: { message: string } };
                if (message.id !== id) {
                    return;
                }
                this.#socket.removeEventListener('message', listener);
                message.error ? reject(new Error(message.error.message)) : resolve(message.result ?? {});
            };
            this.#socket.addEventListener('message', listener);
            this.#socket.send(JSON.stringify({ id, method, params }));
        });
    }

    /** Evaluates `expression` in the workbench page and returns its JSON value. */
    async evaluate<T>(expression: string): Promise<T> {
        const response = await this.send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
        const { result, exceptionDetails } = response as { result: { value: T }; exceptionDetails?: { text: string } };
        assert.ok(exceptionDetails === undefined, `page script failed: ${exceptionDetails?.text}`);
        return result.value;
    }

    async click(x: number, y: number, clickCount = 1): Promise<void> {
        await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y });
        for (const type of ['mousePressed', 'mouseReleased']) {
            await this.send('Input.dispatchMouseEvent', { type, x, y, button: 'left', clickCount });
        }
    }

    async hover(x: number, y: number): Promise<void> {
        await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x: x - 3, y });
        await this.send('Input.dispatchMouseEvent', { type: 'mouseMoved', x, y });
    }

    /** Saves a PNG of the whole window as `<name>.png` in the artifacts directory. */
    async screenshot(name: string): Promise<string> {
        const { data } = (await this.send('Page.captureScreenshot', { format: 'png' })) as { data: string };
        const path = join(process.env['E2E_ARTIFACTS'] ?? '.', `${name}.png`);
        await writeFile(path, Buffer.from(data, 'base64'));
        return path;
    }

    close(): void {
        this.#socket.close();
    }
}

/** Takes a one-off screenshot of the current window. */
export async function screenshot(name: string): Promise<void> {
    const workbench = await Workbench.connect();
    try {
        await delay(400);
        report(`shot  ${await workbench.screenshot(name)}`);
    } finally {
        workbench.close();
    }
}
