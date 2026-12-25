import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import type { Services } from '../../../src/services.ts';
import { Workbench, delay, open, report, test, until, visibleLines } from './harness.ts';

const EXTENSION_ID = 'semanticunderstanding.semantic-understanding';
const TOGGLE = 'semanticUnderstanding.toggleSplitComments';
const ORDERS = 'split_orders.tsx';
const SENSOR = 'split_sensor.py';

/** Tolerated distance between a comment and its line, in pixels. */
const TOLERANCE = 2;

/** What the pane displays, with positions relative to the window. */
interface PaneContent {
    readonly rows: readonly { readonly line: number; readonly text: string; readonly top: number; readonly left: number; readonly isEmpty: boolean; readonly isFocused: boolean }[];
    readonly field?: { readonly value: string; readonly top: number };
    readonly notice: string;
    readonly hint: string;
}

/** Debugger addresses of all webviews of this extension. */
async function paneUrls(): Promise<string[]> {
    const targets = (await (await fetch(`http://127.0.0.1:${process.env['E2E_DEBUG_PORT']}/json`)).json()) as {
        type: string;
        url: string;
        webSocketDebuggerUrl: string;
    }[];
    return targets
        .filter(({ type, url }) => type === 'iframe' && url.includes(`extensionId=${EXTENSION_ID}`))
        .map(({ webSocketDebuggerUrl }) => webSocketDebuggerUrl);
}

function openSocket(url: string): Promise<WebSocket | undefined> {
    const socket = new WebSocket(url);
    return new Promise((resolve) => {
        socket.addEventListener('open', () => resolve(socket), { once: true });
        socket.addEventListener('error', () => resolve(undefined), { once: true });
    });
}

/** The comment pane and the editor next to it as the user sees them. */
class PaneTester {
    readonly workbench: Workbench;
    readonly #pane: WebSocket;
    #nextId = 0;

    private constructor(workbench: Workbench, pane: WebSocket) {
        this.workbench = workbench;
        this.#pane = pane;
    }

    /** Connects to the visible pane, which lives in a process of its own. */
    static async connect(workbench: Workbench): Promise<PaneTester> {
        // The pane of the previous test may still be listed, but it does not answer any more
        return until(async () => {
            for (const url of await paneUrls()) {
                const socket = await openSocket(url);
                const tester = socket && new PaneTester(workbench, socket);
                if (await tester?.evaluate<boolean>('content?.getElementById("rows") !== undefined').catch(() => false)) {
                    return tester;
                }
                socket?.close();
            }
            return undefined;
        }, 'the pane to load', 20_000);
    }

    send(method: string, params: Record<string, unknown> = {}): Promise<Record<string, unknown>> {
        const id = ++this.#nextId;
        return new Promise((resolve, reject) => {
            const listener = ({ data }: MessageEvent): void => {
                const message = JSON.parse(String(data)) as { id?: number; result?: Record<string, unknown>; error?: { message: string } };
                if (message.id === id) {
                    this.#pane.removeEventListener('message', listener);
                    message.error === undefined ? resolve(message.result ?? {}) : reject(new Error(message.error.message));
                }
            };
            this.#pane.addEventListener('message', listener);
            this.#pane.send(JSON.stringify({ id, method, params }));
        });
    }

    /** Evaluates `expression` in the pane, where `content` is its document. */
    async evaluate<T>(expression: string): Promise<T> {
        const script = `{ const content = document.getElementById('active-frame')?.contentDocument; ${expression} }`;
        const { result, exceptionDetails } = (await this.send('Runtime.evaluate', { expression: script, returnByValue: true })) as {
            result: { value: T };
            exceptionDetails?: { text: string; exception?: { description?: string } };
        };
        assert.equal(exceptionDetails, undefined, exceptionDetails?.exception?.description);
        return result.value;
    }

    /** Top left corner of the pane in the window. */
    async origin(): Promise<{ x: number; y: number; width: number; height: number }> {
        return this.workbench.evaluate(`(() => {
            const frame = [...document.querySelectorAll('iframe.webview')].find((candidate) => candidate.getBoundingClientRect().height > 0);
            const { x, y, width, height } = frame.getBoundingClientRect();
            return { x, y, width, height };
        })()`);
    }

    async content(): Promise<PaneContent> {
        const { x, y } = await this.origin();
        const content = await this.evaluate<PaneContent>(`
            const code = content.getElementById('code').getBoundingClientRect();
            const top = (element) => element.getBoundingClientRect().top + ${y};
            const input = content.querySelector('#code > input');
            const isShown = (element) => element.offsetHeight > 0;
            ({
                rows: [...content.querySelectorAll('.row')].map((row) => ({
                    line: Number(row.dataset.line),
                    text: row.textContent,
                    top: top(row),
                    left: row.getBoundingClientRect().left + ${x},
                    isEmpty: row.classList.contains('empty'),
                    isFocused: row.contains(content.activeElement),
                })),
                field: input ? { value: input.value, top: top(input) } : undefined,
                notice: isShown(content.getElementById('notice')) ? content.getElementById('notice').textContent : '',
                hint: content.getElementById('hint').textContent,
            })`);
        return content;
    }

    /** Texts of the visible comments by line. */
    async comments(): Promise<Record<number, string>> {
        return Object.fromEntries((await this.content()).rows.filter(({ isEmpty }) => !isEmpty).map(({ line, text }) => [line, text]));
    }

    close(): void {
        this.#pane.close();
    }
}

/** A line of code as displayed in the first editor group. */
interface CodeLine {
    readonly top: number;
    /** Text without what is hidden, followed by the marker for hidden comments. */
    readonly text: string;
}

/** Visible lines of the first editor group. Wrapped lines are at the position of their first row. */
async function codeLines(workbench: Workbench): Promise<Map<number, CodeLine>> {
    const lines = await workbench.evaluate<[number, CodeLine][]>(`(() => {
        const editor = document.querySelector('.editor-group-container .monaco-editor');
        const { top, bottom } = editor.getBoundingClientRect();
        const topOf = (element) => element.getBoundingClientRect().top;
        const texts = new Map([...editor.querySelectorAll('.view-lines > .view-line')].map((line) => {
            const marker = [...line.querySelectorAll('span')]
                .map((span) => getComputedStyle(span, '::after').content)
                .find((content) => content.includes('💬'));
            const text = [...line.querySelectorAll('span > span')]
                .filter((span) => span.childElementCount === 0 && getComputedStyle(span).display !== 'none')
                .map((span) => span.textContent).join('');
            return [topOf(line), text.replaceAll('\\u00a0', ' ') + (marker ? ' 💬' : '')];
        }));
        return [...editor.querySelectorAll('.margin-view-overlays .line-numbers')]
            .map((number) => [Number(number.textContent) - 1, { top: topOf(number), text: texts.get(topOf(number)) ?? '' }])
            .filter(([line, { top: y }]) => line >= 0 && y > top - 100 && y < bottom);
    })()`);
    return new Map(lines);
}

/** Distances between the visible comments and their lines. Comments next to no visible line are an error. */
async function distances(pane: PaneTester): Promise<number[]> {
    const lines = await codeLines(pane.workbench);
    return (await pane.content()).rows.map(({ line, top }) => Math.abs(top - (lines.get(line)?.top ?? NaN)));
}

/** Waits until scrolling has come to rest and checks that every visible comment is next to its line. */
async function assertAligned(pane: PaneTester, situation: string): Promise<void> {
    await delay(300);
    const isAligned = async (): Promise<boolean> => {
        const measured = await distances(pane);
        return measured.length > 0 && measured.every((distance) => distance <= TOLERANCE);
    };
    await until(isAligned, `the comments to be aligned ${situation}`, 2000).catch(async (error: unknown) => {
        report(`${situation}: ${JSON.stringify([...(await codeLines(pane.workbench))].map(([line, { top }]) => [line, top]))}`);
        report(JSON.stringify((await pane.content()).rows.map(({ line, top }) => [line, top])));
        throw error;
    });
    await delay(200);
    assert.ok(await isAligned(), `the comments must stay aligned ${situation}`);
}

async function services(): Promise<Services> {
    const extension = vscode.extensions.getExtension<Services>(EXTENSION_ID);
    assert.ok(extension, 'the extension must be installed');
    return extension.activate();
}

/** The tab of the pane, if there is one. */
function paneTab(): vscode.Tab | undefined {
    const tabs = vscode.window.tabGroups.all.flatMap((group) => group.tabs);
    return tabs.find(({ input }) => input instanceof vscode.TabInputWebview);
}

/** Opens `path`, switches the pane on, and runs `body`. Files are left with the pane switched off. */
async function withPane(
    path: string,
    body: (editor: vscode.TextEditor, pane: PaneTester) => Promise<void>,
    openFile: (path: string) => Promise<vscode.TextEditor> = open,
): Promise<void> {
    await services();
    const workbench = await Workbench.connect();
    let pane: PaneTester | undefined;
    try {
        const editor = await openFile(path);
        // VS Code remembers where files were scrolled to
        await vscode.commands.executeCommand('cursorTop');
        await vscode.commands.executeCommand('editor.unfoldAll');
        // It opens by itself if it was not switched off for this file, e.g. because all editors were closed
        if (paneTab() === undefined) {
            await vscode.commands.executeCommand(TOGGLE);
        }
        pane = await PaneTester.connect(workbench);
        const { width } = await until(async () => {
            const origin = await pane?.origin();
            return origin !== undefined && origin.width < 400 ? origin : undefined;
        }, 'the pane to be narrower than the code');
        assert.ok(width > 160, 'the pane must be wide enough to read something');
        await until(async () => Object.keys((await pane?.comments()) ?? {}).length > 0, 'the comments to be displayed');
        // Chromium drops mouse events in frames whose size has just changed
        await delay(300);
        await body(editor, pane);
    } finally {
        pane?.close();
        workbench.close();
        const tab = paneTab();
        if (tab !== undefined) {
            await vscode.window.tabGroups.close(tab);
            await delay(250);
        }
    }
}

/** Text of the notifications on display. */
async function notifications(workbench: Workbench): Promise<string> {
    return workbench.evaluate('[...document.querySelectorAll(".notification-toast")].map((toast) => toast.textContent).join()');
}

async function wheel(workbench: Workbench, x: number, y: number, deltaY: number): Promise<void> {
    await workbench.send('Input.dispatchMouseEvent', { type: 'mouseWheel', x, y, deltaX: 0, deltaY });
}

async function press(workbench: Workbench, key: string, code: number, modifiers = 0): Promise<void> {
    const event = { key, code: key.length === 1 ? `Key${key.toUpperCase()}` : key, windowsVirtualKeyCode: code, modifiers };
    await workbench.send('Input.dispatchKeyEvent', { type: 'keyDown', ...event, ...(key === 'Enter' && { text: '\r' }) });
    await workbench.send('Input.dispatchKeyEvent', { type: 'keyUp', ...event });
}

const pressEnter = (workbench: Workbench): Promise<void> => press(workbench, 'Enter', 13);
const pressEscape = (workbench: Workbench): Promise<void> => press(workbench, 'Escape', 27);

/** Clicks next to `line` in the pane. */
async function clickLine(pane: PaneTester, line: number, clicks = 1): Promise<void> {
    const { x } = await pane.origin();
    const top = await until(async () => (await codeLines(pane.workbench)).get(line)?.top, `line ${line} to be displayed`);
    for (let click = 1; click <= clicks; click++) {
        await pane.workbench.click(x + 60, top + 9, click);
    }
}

/** Waits for the text field and replaces its text. */
async function typeComment(pane: PaneTester, text: string): Promise<void> {
    await until(async () => (await pane.content()).field, 'the text field');
    if (text === '') {
        await press(pane.workbench, 'Delete', 46);
    } else {
        await pane.workbench.send('Input.insertText', { text });
    }
}

async function untilLine(editor: vscode.TextEditor, line: number, text: string): Promise<void> {
    await until(() => editor.document.lineAt(line).text === text, `line ${line} to be "${text}", not "${editor.document.lineAt(line).text}"`);
}

async function configure(section: string, values: Readonly<Record<string, unknown>>, body: () => Promise<void>): Promise<void> {
    const configuration = vscode.workspace.getConfiguration(section);
    try {
        for (const [key, value] of Object.entries(values)) {
            await configuration.update(key, value, vscode.ConfigurationTarget.Global);
        }
        await body();
    } finally {
        for (const key of Object.keys(values)) {
            await configuration.update(key, undefined, vscode.ConfigurationTarget.Global);
        }
    }
}

test('split: moves trailing comments out of the code and back', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        assert.equal(vscode.window.activeTextEditor, editor, 'the editor keeps the focus');
        assert.equal(paneTab()?.label, 'Comments: split_orders.tsx');
        const [code, comments] = [vscode.window.tabGroups.all[0], vscode.window.tabGroups.all[1]];
        assert.ok(code?.isActive && comments?.tabs.length === 1, 'the pane is in a group of its own beside the editor');

        const shown = await pane.comments();
        assert.equal(shown[4], 'assigned by the database');
        assert.equal(shown[17], 'not a comment: the scheme of the URL');
        assert.equal(shown[13], undefined, 'standalone comments stay in the code');
        await until(async () => (await codeLines(pane.workbench)).get(4)?.text === '    readonly id: number; 💬', 'the comment to be hidden');
        const lines = await codeLines(pane.workbench);
        assert.equal(lines.get(0)?.text, '// @ts-nocheck');
        assert.equal(lines.get(13)?.text, '// Orders above this amount need a second approval');

        await vscode.commands.executeCommand(TOGGLE);
        await until(() => paneTab() === undefined, 'the pane to be closed');
        await until(
            async () => (await codeLines(pane.workbench)).get(4)?.text === '    readonly id: number; // assigned by the database',
            'the comment to be back in the code',
        );
    });
});

test('split: shows comments in the code on lines with a cursor', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const textOf = async (line: number): Promise<string | undefined> => (await codeLines(pane.workbench)).get(line)?.text;
        editor.selection = new vscode.Selection(10, 3, 10, 3);
        await until(async () => (await textOf(10))?.endsWith('about 1% of all requests'), 'the comment at the cursor to be shown');
        assert.equal((await pane.comments())[10], 'the gateway drops about 1% of all requests', 'the pane shows it nevertheless');
        editor.selections = [new vscode.Selection(4, 0, 6, 0), new vscode.Selection(14, 0, 14, 0)];
        await until(async () => (await textOf(6))?.endsWith('including taxes'), 'the comments in the selection to be shown');
        await until(async () => (await textOf(4))?.endsWith('database'), 'the comment on the first selected line');
        await until(async () => (await textOf(14))?.endsWith('cents'), 'the comment at the second cursor');
        await until(async () => (await textOf(10))?.endsWith('3; 💬'), 'the comment to be hidden again after the cursor has left');
    });
});

test('split: respects the settings', async () => {
    await withPane(ORDERS, async (_editor, pane) => {
        const textOf = async (line: number): Promise<string | undefined> => (await codeLines(pane.workbench)).get(line)?.text;
        await configure('semanticUnderstanding', { 'comments.showIndicator': false, 'comments.includeStandalone': true }, async () => {
            await until(async () => (await pane.comments())[13] === 'Orders above this amount need a second approval', 'standalone comments');
            await until(async () => (await textOf(4)) === '    readonly id: number;', 'the comment to be hidden without a trace');
            await until(async () => (await textOf(13)) === '', 'the standalone comment to be hidden');
        });
        await until(async () => (await pane.comments())[13] === undefined, 'the standalone comment to be back in the code');
        await until(async () => (await textOf(4))?.endsWith('💬'), 'the marker to be back');
        await configure('editor', { fontSize: 18, lineHeight: 30, 'padding.top': 12 }, () => assertAligned(pane, 'with a large font'));
        await configure('breadcrumbs', { enabled: false }, () => assertAligned(pane, 'without breadcrumbs'));
    });
});

test('split: stays aligned while scrolling', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        await assertAligned(pane, 'at the start');
        // Mouse wheels leave the editor between two lines
        for (const distance of [50, 77, 333, -120, -13, -7, -5, 3, 1000, -31]) {
            await wheel(workbench, 400, 400, distance);
            await assertAligned(pane, `after scrolling by ${distance} pixels`);
        }
        editor.revealRange(new vscode.Range(90, 0, 90, 0), vscode.TextEditorRevealType.InCenter);
        await assertAligned(pane, 'after revealing a line');
        for (let step = 0; step < 5; step++) {
            await vscode.commands.executeCommand('scrollLineDown');
        }
        await assertAligned(pane, 'after scrolling with the keyboard');
        await configure('editor', { smoothScrolling: true }, async () => {
            await wheel(workbench, 400, 400, -170);
            await assertAligned(pane, 'after scrolling smoothly');
        });
        await vscode.commands.executeCommand('cursorBottom');
        await assertAligned(pane, 'at the end');
        await configure('editor', { scrollBeyondLastLine: false }, async () => {
            await vscode.commands.executeCommand('cursorTop');
            await vscode.commands.executeCommand('cursorBottom');
            await assertAligned(pane, 'at the end without space below');
        });
    });
});

test('split: scrolls the editor from the pane', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        const { x, y } = await pane.origin();
        const firstLine = (): number => editor.visibleRanges[0]?.start.line ?? -1;
        const scroll = async (distance: number): Promise<void> => {
            await wheel(workbench, x + 60, y + 300, distance);
            await assertAligned(pane, `after scrolling the pane by ${distance} pixels`);
        };
        await scroll(190);
        assert.equal(firstLine(), 10);
        await scroll(-95);
        assert.equal(firstLine(), 5);
        // With the focus in the pane, editor commands have no effect
        await clickLine(pane, 6);
        await until(async () => (await pane.content()).field, 'the text field');
        await pressEscape(workbench);
        await until(() => paneTab()?.group.isActive, 'the pane to have the focus');
        await scroll(950);
        assert.equal(firstLine(), 55);
        await scroll(-380);
        assert.equal(firstLine(), 35);
        for (const distance of [77, 50, -31, -120]) {
            await wheel(workbench, 400, 400, distance);
            await assertAligned(pane, `after scrolling the inactive editor by ${distance} pixels`);
        }
        await scroll(-9000);
        assert.equal(firstLine(), 0);
    });
});

test('split: follows folded regions', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [3, 16, 32] });
        await until(() => !visibleLines(editor).includes(20), 'the regions to be folded');
        await assertAligned(pane, 'with folded regions');
        const lines = Object.keys(await pane.comments()).map(Number);
        assert.ok(lines.includes(10) && lines.includes(44), 'comments between folded regions are shown');
        assert.ok(!lines.some((line) => (line > 3 && line < 8) || (line > 16 && line < 26)), 'folded comments are not shown');
        await wheel(pane.workbench, 400, 400, 190);
        await assertAligned(pane, 'after scrolling with folded regions');
        await vscode.commands.executeCommand('editor.unfoldAll');
        await until(async () => (await pane.comments())[17] !== undefined, 'unfolded comments to be shown again');
        await assertAligned(pane, 'after unfolding');
    });
});

test('split: leaves collapsed cards alone', async () => {
    const { analysis, cards } = await services();
    await withPane(ORDERS, async (editor, pane) => {
        const blocks = (await analysis.get(editor.document))?.blocks ?? [];
        const load = blocks.find(({ startLine }) => startLine === 16);
        const books = blocks.find(({ startLine }) => startLine === 32);
        assert.ok(load && books);
        await cards.collapse(editor, [load, books]);
        await until(() => cards.collapsedBlocks(editor).length === 2 && !visibleLines(editor).includes(20), 'the cards');
        await until(async () => (await pane.comments())[17] === undefined, 'the comments of the card to disappear');
        await assertAligned(pane, 'with collapsed cards');
        const lines = Object.keys(await pane.comments()).map(Number);
        assert.ok(lines.includes(14) && lines.includes(44) && !lines.some((line) => line >= 16 && line <= 26));
        await vscode.commands.executeCommand('notifications.clearAll');
        report(`shot  ${await pane.workbench.screenshot('split-cards')}`);
        await clickLine(pane, 16, 2);
        await until(async () => (await pane.content()).hint.includes('Expand the card'), 'an explanation');
        // Regions can only be unfolded in the active editor
        await vscode.window.showTextDocument(editor.document, { viewColumn: vscode.ViewColumn.One });
        await cards.expand(editor, [load, books]);
        await until(async () => (await pane.comments())[17] !== undefined, 'the comments of the card to be back');
        await until(async () => (await codeLines(pane.workbench)).get(17)?.text.endsWith('💬'), 'the comment to be hidden in the code');
        await assertAligned(pane, 'after expanding the cards');
    });
});

test('split: does not touch diffs', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { uri } = editor.document;
        const other = vscode.Uri.joinPath(uri, '..', SENSOR);
        await vscode.commands.executeCommand('vscode.diff', other, uri, 'Comparison', { viewColumn: vscode.ViewColumn.One, preview: false });
        await until(() => paneTab()?.label === 'Comments', 'the pane to be inactive');
        const text = `[...document.querySelectorAll('.monaco-diff-editor .modified .view-line')].map((line) => line.innerText.replaceAll('\\u00a0', ' ')).join('\\n')`;
        await until(async () => (await pane.workbench.evaluate<string>(text)).includes('// assigned by the database'), 'all changes to be visible');
        await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
        await until(() => paneTab()?.label.endsWith(ORDERS), 'the pane to be active again');
    });
});

test('split: takes code lenses into account', async () => {
    const provider = vscode.languages.registerCodeLensProvider({ pattern: `**/${ORDERS}` }, {
        provideCodeLenses: () =>
            [16, 28, 32, 43, 54].map((line) => new vscode.CodeLens(new vscode.Range(line, 0, line, 0), { title: '2 references', command: 'noop' })),
    });
    try {
        await withPane(ORDERS, async (_editor, pane) => {
            await until(() => pane.workbench.evaluate<boolean>('document.querySelector(".codelens-decoration") !== null'), 'the lenses');
            await assertAligned(pane, 'below code lenses');
            for (const distance of [100, 250, -60, 400]) {
                await wheel(pane.workbench, 400, 400, distance);
                await assertAligned(pane, `after scrolling by ${distance} pixels past code lenses`);
            }
        });
    } finally {
        provider.dispose();
    }
});

test('split: takes wrapped lines into account', async () => {
    await withPane(ORDERS, async (_editor, pane) => {
        await configure('editor', { wordWrap: 'on' }, async () => {
            await assertAligned(pane, 'with wrapped lines');
            for (const distance of [50, 210, 77, -120, 500, 300, -700]) {
                await wheel(pane.workbench, 400, 400, distance);
                await assertAligned(pane, `after scrolling by ${distance} pixels with wrapped lines`);
            }
        });
        await configure('editor', { wordWrap: 'wordWrapColumn', wordWrapColumn: 40, wrappingIndent: 'indent' }, async () => {
            await assertAligned(pane, 'with narrow lines');
        });
        // The setting stays the same, and extensions are not told
        await assertAligned(pane, 'without wrapped lines');
        await vscode.commands.executeCommand('editor.action.toggleWordWrap');
        try {
            await assertAligned(pane, 'after toggling word wrap for this editor');
            await wheel(pane.workbench, 400, 400, -200);
            await assertAligned(pane, 'after scrolling with word wrap toggled');
        } finally {
            await vscode.commands.executeCommand('editor.action.toggleWordWrap');
        }
        await assertAligned(pane, 'after toggling word wrap back');
    });
});

test('split: edits, adds, and deletes comments', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        const original = editor.document.getText();

        await clickLine(pane, 10);
        const field = await until(async () => (await pane.content()).field, 'the text field');
        assert.equal(field.value, 'the gateway drops about 1% of all requests');
        await typeComment(pane, 'discarded');
        await pressEscape(workbench);
        await until(async () => (await pane.content()).field === undefined, 'the text field to disappear');
        assert.equal(editor.document.getText(), original, 'Escape changes nothing');

        await clickLine(pane, 10);
        await typeComment(pane, 'as agreed with the provider');
        await pressEnter(workbench);
        await untilLine(editor, 10, 'const RETRIES = 3; // as agreed with the provider');
        await until(async () => (await pane.comments())[10] === 'as agreed with the provider', 'the new text in the pane');
        assert.ok((await pane.content()).rows.find(({ line }) => line === 10)?.isFocused, 'the row keeps the focus');

        await clickLine(pane, 11, 2);
        await typeComment(pane, 'a request usually takes 200 ms');
        // Leaving the text field saves as well
        await workbench.click(500, (await codeLines(workbench)).get(1)?.top ?? 0);
        await untilLine(editor, 11, 'const TIMEOUT_MS = 2_000;  // a request usually takes 200 ms');
        await until(async () => (await pane.comments())[11] !== undefined, 'the new comment in the pane');
        await assertAligned(pane, 'after adding a comment');

        await clickLine(pane, 14);
        await typeComment(pane, '');
        await pressEnter(workbench);
        await untilLine(editor, 14, 'const APPROVAL_LIMIT = 500_00;');
        await until(async () => (await pane.comments())[14] === undefined, 'the comment to disappear');

        await vscode.window.showTextDocument(editor.document, { viewColumn: vscode.ViewColumn.One });
        await vscode.commands.executeCommand('undo');
        await untilLine(editor, 14, 'const APPROVAL_LIMIT = 500_00; // cents');
        await vscode.commands.executeCommand('undo');
        await untilLine(editor, 11, 'const TIMEOUT_MS = 2_000;');
        await vscode.commands.executeCommand('undo');
        assert.equal(editor.document.getText(), original, 'every edit is a single step');
        await until(async () => (await pane.comments())[14] === 'cents', 'the comment to be back in the pane');
    });
});

test('split: writes comments in the syntax of their line', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        editor.revealRange(new vscode.Range(147, 0, 147, 0), vscode.TextEditorRevealType.InCenter);
        await until(async () => (await pane.comments())[146] === 'shown on the printed page', 'the comment in the markup');
        await assertAligned(pane, 'at the markup');
        await clickLine(pane, 146);
        await typeComment(pane, 'ends */ here');
        await pressEnter(pane.workbench);
        await untilLine(editor, 146, '            <h1>Order {order.id}</h1> {/* ends * / here */}');
        await until(async () => (await pane.content()).field === undefined, 'the text field to disappear');
        await clickLine(pane, 147, 2);
        await typeComment(pane, 'in euros');
        await pressEnter(pane.workbench);
        await untilLine(editor, 147, '            <p>Total: {euros}</p>{/* in euros */}');
        await until(async () => (await pane.comments())[147] === 'in euros', 'the new comment in the pane');
    });
});

test('split: keeps an edit while the document changes', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        const change = async (build: (edit: vscode.WorkspaceEdit, uri: vscode.Uri) => void): Promise<void> => {
            const edit = new vscode.WorkspaceEdit();
            build(edit, editor.document.uri);
            assert.ok(await vscode.workspace.applyEdit(edit));
        };
        await clickLine(pane, 14);
        await typeComment(pane, 'in cents');
        const before = await until(async () => (await pane.content()).field, 'the text field');
        await change((edit, uri) => edit.insert(uri, new vscode.Position(2, 0), 'type Id = number; // unique\ntype Cents = number;\n'));
        await until(async () => (await pane.comments())[2] === 'unique', 'the inserted comment');
        const after = (await pane.content()).field;
        assert.equal(after?.value, 'in cents');
        assert.equal(after?.top, before.top + 38, 'the text field moves along with its line');
        await pressEnter(workbench);
        await untilLine(editor, 16, 'const APPROVAL_LIMIT = 500_00; // in cents');

        await until(async () => (await pane.content()).field === undefined, 'the text field to disappear');
        await clickLine(pane, 12);
        await typeComment(pane, 'outdated');
        await change((edit, uri) => edit.replace(uri, new vscode.Range(12, 0, 12, 100), 'const RETRIES = 5; // changed by a colleague'));
        await pressEnter(workbench);
        await until(async () => (await notifications(workbench)).includes('has been changed in the meantime'), 'a warning');
        assert.equal(editor.document.lineAt(12).text, 'const RETRIES = 5; // changed by a colleague');
        await vscode.commands.executeCommand('notifications.clearAll');
    });
});

test('split: an edit does not end up on an identical line when its own is deleted', async () => {
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'split_twins.ts');
    const twin = '    let total = 0; // in cents';
    const lines = ['net', 'gross'].flatMap((name) => [`export function ${name}(): number {`, twin, '    return total;', '}']);
    await vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(lines.join('\n')));
    try {
        await withPane('split_twins.ts', async ({ document }, pane) => {
            for (const deleted of [1, 5]) {
                await clickLine(pane, deleted);
                await typeComment(pane, 'in euros');
                const edit = new vscode.WorkspaceEdit();
                edit.delete(uri, new vscode.Range(deleted, 0, deleted + 1, 0));
                assert.ok(await vscode.workspace.applyEdit(edit));
                await pressEnter(pane.workbench);
                await until(async () => (await pane.content()).field === undefined, 'the text field to disappear');
                assert.equal(document.getText(), lines.toSpliced(deleted, 1).join('\n'), 'the comment of the other line stays the same');
                await until(async () => (await notifications(pane.workbench)).includes('has been changed in the meantime'), 'a warning');
                assert.match(await notifications(pane.workbench), /Copy Text/, 'the typed text is not lost');
                await vscode.commands.executeCommand('notifications.clearAll');
                await vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(lines.join('\n')));
                await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
                await vscode.commands.executeCommand('workbench.action.files.revert');
                await until(async () => (await pane.comments())[deleted] === 'in cents', 'the comment to be back');
            }
        });
    } finally {
        await vscode.workspace.fs.delete(uri);
    }
});

const pressCloseKey = (workbench: Workbench): Promise<void> => press(workbench, 'w', 87, process.platform === 'darwin' ? 4 : 2);

/** Ways in which the text field may disappear, without leaving its script the time to send the result. */
const INTERRUPTIONS: Readonly<Record<string, (pane: PaneTester, editor: vscode.TextEditor) => Promise<unknown>>> = {
    'closing the pane with the keyboard': ({ workbench }) => pressCloseKey(workbench),
    'closing the pane with the mouse': async ({ workbench }) => {
        const { x, y } = await workbench.evaluate<{ x: number; y: number }>(`(() => {
            const tab = [...document.querySelectorAll('.tab')].find((candidate) => candidate.textContent.includes('Comments: '));
            const { x, y, width, height } = tab.querySelector('.tab-actions .action-label').getBoundingClientRect();
            return { x: x + width / 2, y: y + height / 2 };
        })()`);
        await workbench.click(x, y);
    },
    'switching the pane off': async () => vscode.commands.executeCommand(TOGGLE),
    'opening a file in front of the pane': async (_pane, { document }) =>
        vscode.window.showTextDocument(vscode.Uri.joinPath(document.uri, '..', SENSOR), { viewColumn: vscode.ViewColumn.Two }),
    'opening a file in front of the code': async (_pane, { document }) =>
        vscode.window.showTextDocument(vscode.Uri.joinPath(document.uri, '..', SENSOR), { viewColumn: vscode.ViewColumn.One, preserveFocus: true }),
    'moving the pane to another group': async () => vscode.commands.executeCommand('workbench.action.moveEditorToFirstGroup'),
    'closing the code': async (_pane, { document }) => {
        const tabs = vscode.window.tabGroups.all.flatMap((group) => group.tabs);
        const tab = tabs.find(({ input }) => input instanceof vscode.TabInputText && input.uri.toString() === document.uri.toString());
        assert.ok(tab);
        await vscode.window.tabGroups.close(tab);
    },
    'closing all editors': async () => vscode.commands.executeCommand('workbench.action.closeAllEditors'),
};

for (const [description, interrupt] of Object.entries(INTERRUPTIONS)) {
    test(`split: saves what was typed when ${description}`, async () => {
        const { workspaceState } = (await services()).context;
        const draft = (): string | undefined => workspaceState.get<{ text: string }[]>('splitComments.drafts', []).at(-1)?.text;
        await withPane(ORDERS, async (editor, pane) => {
            const { document } = editor;
            const text = `typed before ${description}`;
            await clickLine(pane, 10);
            await typeComment(pane, text);
            // This is what remains if the window is closed now
            await until(() => draft() === text, 'the text to be remembered');
            try {
                await interrupt(pane, editor);
                await until(() => document.lineAt(10).text === `const RETRIES = 3; // ${text}`, 'the comment to be saved', 3000);
            } finally {
                await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
                await vscode.commands.executeCommand('workbench.action.files.revert');
                await vscode.commands.executeCommand('workbench.action.closeEditorsInOtherGroups');
                await delay(400);
            }
        });
    });
}

test('split: does not lose what was typed when its file is closed', async () => {
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'split_closed.tsx');
    await vscode.workspace.fs.copy(vscode.Uri.joinPath(folder, ORDERS), uri);
    // Documents that are opened through the API stay open for minutes
    const openFile = async (): Promise<vscode.TextEditor> => {
        await vscode.commands.executeCommand('vscode.open', uri, { viewColumn: vscode.ViewColumn.One, preview: false });
        return until(() => vscode.window.visibleTextEditors.find(isShown), 'the file to be opened');
    };
    const isShown = ({ document }: vscode.TextEditor): boolean => document.uri.toString() === uri.toString();
    try {
        for (const command of ['workbench.action.closeEditorsInOtherGroups', 'workbench.action.closeAllEditors']) {
            const body = async (_editor: vscode.TextEditor, pane: PaneTester): Promise<void> => {
                    await clickLine(pane, 10);
                await typeComment(pane, 'as agreed with the provider');
                await delay(100);
                await vscode.commands.executeCommand(command);
                // If the edit arrives in time, VS Code shows the file again because it has unsaved changes
                const isSaved = (): boolean => vscode.window.visibleTextEditors.find(isShown)?.document.lineAt(10).text === 'const RETRIES = 3; // as agreed with the provider';
                const isWarned = async (): Promise<boolean> => (await notifications(pane.workbench)).includes('split_closed.tsx has been closed');
                await until(async () => isSaved() || (await isWarned()), 'the comment or a warning');
                await vscode.window.showTextDocument(uri, { viewColumn: vscode.ViewColumn.One });
                await vscode.commands.executeCommand('workbench.action.files.revert');
                await delay(400);
            };
            await withPane('split_closed.tsx', body, openFile);
            await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        }
    } finally {
        await vscode.commands.executeCommand('notifications.clearAll');
        await vscode.workspace.fs.delete(uri);
    }
});

test('split: remembers the width of the pane, but only beside the code', async () => {
    const { workspaceState } = (await services()).context;
    const width = (): number => workspaceState.get('splitComments.paneWidth', 0);
    await workspaceState.update('splitComments.paneWidth', 250);
    await withPane(ORDERS, async () => {
        for (let step = 0; step < 3; step++) {
            await vscode.commands.executeCommand('workbench.action.decreaseViewWidth');
        }
        await until(() => width() > 300, 'the width given by the user to be remembered');
    });
    await workspaceState.update('splitComments.paneWidth', 300);
    // Without the code beside it, the pane is as wide as the window
    for (const command of ['moveEditorToFirstGroup', 'closeEditorsInOtherGroups', 'closeAllEditors']) {
        await withPane(ORDERS, async (editor) => {
            await until(() => width() === 300, 'the pane to have the width of the last one');
            await vscode.commands.executeCommand('workbench.action.focusSecondEditorGroup');
            await vscode.commands.executeCommand(`workbench.action.${command}`);
            await delay(900);
            assert.equal(width(), 300, command);
            await vscode.window.showTextDocument(editor.document, vscode.ViewColumn.One);
            await delay(400);
        });
    }
    await workspaceState.update('splitComments.paneWidth', undefined);
});

test('split: explains why a comment cannot be added', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        await clickLine(pane, 13, 2);
        await until(async () => (await pane.content()).hint.includes('already has a comment'), 'an explanation');
        assert.equal((await pane.content()).field, undefined);
        await editor.edit((edit) => edit.insert(new vscode.Position(1, 0), 'const text = `\n\n`;'));
        await until(async () => (await pane.comments())[6] === 'assigned by the database', 'the moved comments');
        await clickLine(pane, 2, 2);
        await until(async () => (await pane.content()).hint.includes('would change the code'), 'an explanation');
        assert.equal((await pane.content()).field, undefined);
    });
});

test('split: can be operated with the keyboard', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        const focusedLine = async (): Promise<number | undefined> => (await pane.content()).rows.find(({ isFocused }) => isFocused)?.line;
        const untilFocused = (line: number): Promise<unknown> => until(async () => (await focusedLine()) === line, `line ${line} to have the focus`);
        await clickLine(pane, 10);
        await until(async () => (await pane.content()).field, 'the text field');
        await pressEscape(workbench);
        await untilFocused(10);
        await press(workbench, 'ArrowDown', 40);
        await untilFocused(14);
        await press(workbench, 'ArrowUp', 38);
        await untilFocused(10);
        await press(workbench, 'ArrowDown', 40, 2);
        await untilFocused(11);
        await pressEnter(workbench);
        await typeComment(pane, 'added without the mouse');
        await pressEnter(workbench);
        await untilLine(editor, 11, 'const TIMEOUT_MS = 2_000;  // added without the mouse');
        await untilFocused(11);
        await press(workbench, 'Delete', 46);
        await untilLine(editor, 11, 'const TIMEOUT_MS = 2_000;');
        await untilFocused(14);
        await press(workbench, 'z', 90, 2);
        await untilLine(editor, 11, 'const TIMEOUT_MS = 2_000;  // added without the mouse');
        await until(() => paneTab()?.group.isActive, 'the pane to have the focus again');
        await until(() => pane.evaluate<boolean>('content.hasFocus()'), 'the pane to receive keys again');
        await untilFocused(14);
        // On its way back, the focus may leave the pane once more for a moment, with which no element has it anymore
        await pane.evaluate(`content.activeElement.blur(); content.defaultView.dispatchEvent(new content.defaultView.FocusEvent('focus'));`);
        await untilFocused(14);
        await press(workbench, 'End', 35);
        await untilFocused(146);
        await assertAligned(pane, 'after moving to the last comment');
        await pressEscape(workbench);
        await until(() => editor.viewColumn === vscode.window.tabGroups.activeTabGroup.viewColumn, 'the editor to have the focus');
    });
});

test('split: keys act on the focused comment after it has moved', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        const { document } = editor;
        const focused = async (): Promise<number | undefined> => (await pane.content()).rows.find(({ isFocused }) => isFocused)?.line;
        const original = document.getText();
        await clickLine(pane, 10);
        await until(async () => (await pane.content()).field, 'the text field');
        await pressEscape(workbench);
        await until(async () => (await focused()) === 10, 'the comment to have the focus');

        // Other programs may change the file while the pane has the focus
        const write = (text: string): Thenable<void> => vscode.workspace.fs.writeFile(document.uri, new TextEncoder().encode(text));
        try {
            await write(original.replace('\n\n', `\n\n${"import 'module';\n".repeat(4)}`));
            await until(async () => (await focused()) === 14, 'the focus to move along with the comment');
            await press(workbench, 'Delete', 46);
            await untilLine(editor, 14, 'const RETRIES = 3;');
            assert.equal(document.lineAt(10).text, '    total: number; // in cents, including taxes', 'no other comment is deleted');

            // Without a focused comment, there is nothing to delete
            await until(async () => (await focused()) === 18, 'the next comment to get the focus');
            const { x, y } = await pane.origin();
            await wheel(workbench, x + 60, y + 300, 950);
            await until(async () => (await pane.comments())[18] === undefined, 'the focused comment to be scrolled out of view');
            const text = document.getText();
            await press(workbench, 'Delete', 46);
            await delay(400);
            assert.equal(document.getText(), text);
        } finally {
            await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
            await write(original);
            await vscode.commands.executeCommand('workbench.action.files.revert');
            await until(() => document.getText() === original, 'the file to be restored');
        }
    });
});

test('split: does not delete a comment that is about to be edited', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        const original = editor.document.lineAt(10).text;
        await clickLine(pane, 10);
        await until(async () => (await pane.content()).field, 'the text field');
        await pressEscape(workbench);
        await until(async () => (await pane.content()).rows.find(({ isFocused }) => isFocused)?.line === 10, 'the comment to have the focus');

        // Both keys arrive before the extension can answer the first one, as they do while it is busy
        await pane.evaluate(`for (const key of ['Enter', 'Backspace']) {
            content.activeElement.dispatchEvent(new content.defaultView.KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
        }`);
        await until(async () => (await pane.content()).field, 'the text field');
        await delay(400);
        assert.equal(editor.document.lineAt(10).text, original, 'the comment must still be there');
        await typeComment(pane, 'as agreed');
        await pressEnter(workbench);
        await untilLine(editor, 10, 'const RETRIES = 3; // as agreed');
        await vscode.window.showTextDocument(editor.document, vscode.ViewColumn.One);
        await vscode.commands.executeCommand('workbench.action.files.revert');
    });
});

test('split: is remembered per file', async () => {
    const paneTitle = (): string | undefined => paneTab()?.label;
    await withPane(ORDERS, async (_editor, pane) => {
        await open(SENSOR);
        await until(() => paneTitle() === 'Comments', 'the pane to be inactive');
        assert.match((await pane.content()).notice, /split_sensor\.py are shown in the code/);
        await pane.workbench.screenshot('split-inactive');
        const { x, y } = await pane.origin();
        const button = await pane.evaluate<{ x: number; y: number }>('(({ x, y }) => ({ x, y }))(content.getElementById("enable").getBoundingClientRect())');
        await pane.workbench.click(x + button.x + 20, y + button.y + 10);
        await until(() => paneTitle() === 'Comments: split_sensor.py', 'the pane to be switched on for the other file');
        await until(async () => (await pane.comments())[5] === 'address of the sensor', 'the comments of the other file');
        assert.equal((await pane.comments())[15], undefined, 'directives for tools stay in the code');
        await open(ORDERS);
        await until(() => paneTitle() === 'Comments: split_orders.tsx', 'the pane to follow the active editor');
        await until(async () => (await pane.comments())[4] === 'assigned by the database', 'the comments of the first file');

        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        await until(() => vscode.window.tabGroups.all.every(({ tabs }) => tabs.length === 0), 'everything to be closed');
        await delay(300);
        await open(SENSOR);
        await until(() => paneTitle() === 'Comments: split_sensor.py', 'the pane to be restored');
        await until(() => vscode.window.activeTextEditor?.document.uri.path.endsWith(SENSOR), 'the editor to be active');
        await vscode.commands.executeCommand(TOGGLE);
        await until(() => paneTab() === undefined, 'the pane to be closed');

        await open(ORDERS);
        await until(() => paneTitle() === 'Comments: split_orders.tsx', 'the pane to be restored');
        const tab = paneTab();
        assert.ok(tab);
        await vscode.window.tabGroups.close(tab);
        await delay(400);
        assert.equal(paneTab(), undefined, 'closing the pane switches it off');
        await open(SENSOR);
        await open(ORDERS);
        await delay(300);
        assert.equal(paneTab(), undefined);
        await until(async () => (await codeLines(pane.workbench)).get(4)?.text.endsWith('// assigned by the database'), 'the comments in the code');
    });
});

test('split: looks good in dark and light themes', async () => {
    await withPane(ORDERS, async (editor, pane) => {
        const { workbench } = pane;
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [32] });
        editor.selection = new vscode.Selection(17, 0, 17, 0);
        await clickLine(pane, 14);
        await until(async () => (await pane.content()).field, 'the text field');
        for (const [name, theme] of [['dark', 'Default Dark Modern'], ['light', 'Default Light Modern'], ['contrast', 'Default High Contrast']] as const) {
            await configure('workbench', { colorTheme: theme }, async () => {
                await delay(600);
                await vscode.commands.executeCommand('notifications.clearAll');
                await workbench.hover((await pane.origin()).x + 80, ((await codeLines(workbench)).get(21)?.top ?? 0) + 9);
                await delay(200);
                report(`shot  ${await workbench.screenshot(`split-${name}`)}`);
            });
        }
        await pressEscape(workbench);
    });
});
