import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import {
    blockNamed,
    editorScript,
    openAnalyzed,
    parkPointer,
    pointAt,
    positionOf,
    putCursor,
    services,
    shootThemes,
    untilEqual,
    withSettings,
    withWorkbench,
} from './aidsSupport.ts';
import { delay, test, until, type Workbench } from './harness.ts';

const TYPESCRIPT = 'exits.ts';
const RUST = 'cards.rs';
/** Blocks near the end of the Rust file. As cards, all of them fit into the window. */
const CARDS = ['total', 'export_orders_between', 'is_ready'];
const CARD_LINES = [29, 42, 50];

const FADE = { 'semanticUnderstanding.fade.enabled': true };

/** Lines related to the field `orders` in the Rust file: the ones naming it in code and the declarations around them. */
const ORDERS_LINES = [5, 6, 10, 14, 23, 32, 33];
/** Lines related to the variable `queue`. */
const QUEUE_LINES = [10, 14, 23, 24, 26];

/** Opacity of the visible text by line number. */
async function opacities(workbench: Workbench, column = 1): Promise<ReadonlyMap<number, string>> {
    const entries = await workbench.evaluate<[number, string][]>(`(() => {
        ${editorScript(column)}
        return [...editor.querySelectorAll('.view-line')].flatMap((row) => {
            const texts = [...row.querySelectorAll('span span')].filter((span) => span.textContent.trim() !== '' && getComputedStyle(span).display !== 'none');
            return texts.length === 0 ? [] : [[lineAt(row), [...new Set(texts.map((span) => getComputedStyle(span).opacity))].join()]];
        }).sort(([a], [b]) => a - b);
    })()`);
    return new Map(entries);
}

async function clearLines(workbench: Workbench, column = 1): Promise<number[]> {
    return [...(await opacities(workbench, column))].filter(([, opacity]) => opacity === '1').map(([line]) => line);
}

/** Waits until all lines except the given ones are dimmed. */
async function untilClear(workbench: Workbench, expected: readonly number[], message: string, { column = 1, timeout = 4000 } = {}): Promise<void> {
    await untilEqual(() => clearLines(workbench, column), [...expected], message, timeout);
}

async function untilNothingDimmed(workbench: Workbench, message: string, column = 1): Promise<void> {
    await untilEqual(async () => [...new Set((await opacities(workbench, column)).values())], ['1'], message);
}

/** Checks for some time that no other lines get dimmed. */
async function assertStays(workbench: Workbench, expected: readonly number[], message: string): Promise<void> {
    for (let check = 0; check < 6; check++) {
        await delay(100);
        assert.deepEqual(await clearLines(workbench), expected, message);
    }
}

/** Line numbers of the first rows of cards by whether they are dimmed. */
async function cardLines(workbench: Workbench): Promise<{ readonly dimmed: number[]; readonly clear: number[] }> {
    return workbench.evaluate(`(() => {
        ${editorScript(1)}
        const cards = [...editor.querySelectorAll('.view-line')].flatMap((row) => {
            const images = [...row.querySelectorAll('span')].map((span) => /svg\\+xml;base64,([^"]*)"/.exec(getComputedStyle(span, '::before').backgroundImage)?.[1]);
            const image = images.find((candidate) => candidate !== undefined);
            return image === undefined ? [] : [{ line: lineAt(row), isDimmed: atob(image).includes(' opacity="') }];
        }).sort((a, b) => a.line - b.line);
        const first = cards.filter(({ line }, index) => cards[index - 1]?.line !== line - 1);
        return { dimmed: first.filter(({ isDimmed }) => isDimmed).map(({ line }) => line), clear: first.filter(({ isDimmed }) => !isDimmed).map(({ line }) => line) };
    })()`);
}

async function collapseSome(editor: vscode.TextEditor): Promise<void> {
    const { cards } = await services();
    await cards.collapse(editor, await Promise.all(CARDS.map((name) => blockNamed(editor, name))));
}

async function pointTo(workbench: Workbench, position: vscode.Position): Promise<void> {
    const { x, y } = await pointAt(workbench, position);
    await workbench.hover(x, y);
}

async function pointToCard(workbench: Workbench, line: number): Promise<void> {
    const { x, y } = await workbench.evaluate<{ x: number; y: number }>(`(() => {
        ${editorScript(1)}
        const { x, y, height } = [...editor.querySelectorAll('.view-line')].find((row) => lineAt(row) === ${line}).getBoundingClientRect();
        return { x: x + 300, y: y + height / 2 };
    })()`);
    await workbench.hover(x, y);
}

test('fade: follows the symbol or block at the cursor', async () => {
    const editor = await openAnalyzed(RUST);
    editor.selection = new vscode.Selection(1, 0, 1, 0);
    await withWorkbench(async (workbench) => {
        await parkPointer(workbench);
        await untilNothingDimmed(workbench, 'nothing to be dimmed while the mode is off');
        await vscode.commands.executeCommand('semanticUnderstanding.toggleFade');
        assert.equal(vscode.workspace.getConfiguration().get('semanticUnderstanding.fade.enabled'), true);
        try {
            await delay(500);
            await untilNothingDimmed(workbench, 'nothing to be dimmed on a blank line');

            putCursor(editor, 'orders:');
            await untilClear(workbench, ORDERS_LINES, 'a field: matches in code, not in comments');
            assert.equal((await opacities(workbench)).get(1), '0.35');
            await shootThemes(workbench, 'fade-symbol');

            putCursor(editor, 'queue.push', { shift: 5 });
            await untilClear(workbench, QUEUE_LINES, 'a local variable, with the cursor behind its name');
            putCursor(editor, 'for order in');
            await untilClear(workbench, [33, 34, 35, 36], 'the block starting with a keyword');
            putCursor(editor, '@step(validation)');
            await untilClear(workbench, [15, 16, 17, 18, 19, 20], 'a block in comments');
            await shootThemes(workbench, 'fade-block');
            putCursor(editor, 'use std');
            await untilNothingDimmed(workbench, 'nothing to be dimmed at an unrelated keyword');

            putCursor(editor, 'orders:');
            await untilClear(workbench, ORDERS_LINES, 'the field again');
        } finally {
            await vscode.commands.executeCommand('semanticUnderstanding.toggleFade');
        }
        await untilNothingDimmed(workbench, 'nothing to be dimmed after switching the mode off');
        await vscode.workspace.getConfiguration().update('semanticUnderstanding.fade.enabled', undefined, vscode.ConfigurationTarget.Global);
    });
});

test('fade: settings take effect immediately', async () => {
    const editor = await openAnalyzed(RUST);
    putCursor(editor, 'orders:');
    await withWorkbench(async (workbench) => {
        await withSettings({ ...FADE, 'semanticUnderstanding.fade.opacity': 60 }, async () => {
            await untilClear(workbench, ORDERS_LINES, 'the field');
            await untilEqual(async () => (await opacities(workbench)).get(1), '0.6', 'the configured opacity');
            await vscode.workspace.getConfiguration().update('semanticUnderstanding.fade.opacity', 20, vscode.ConfigurationTarget.Global);
            await untilEqual(async () => (await opacities(workbench)).get(1), '0.2', 'the new opacity');
            await untilClear(workbench, ORDERS_LINES, 'the field with another opacity');
        });
        await untilNothingDimmed(workbench, 'nothing to be dimmed');
    });
});

test('fade: uses the language server', async () => {
    const editor = await openAnalyzed(TYPESCRIPT);
    editor.selection = new vscode.Selection(1, 0, 1, 0);
    await withSettings(FADE, () =>
        withWorkbench(async (workbench) => {
            // The parameter in the other function has the same name. TypeScript may still be starting, so try it repeatedly.
            const isFound = async (): Promise<boolean> => {
                editor.selection = new vscode.Selection(1, 0, 1, 0);
                await delay(300);
                putCursor(editor, 'retries', { occurrence: 2 });
                await delay(1200);
                return (await clearLines(workbench)).join() === '4,6,10,12';
            };
            await until(isFound, 'the references found by TypeScript', 30_000);
        }),
    );
});

test('fade: copes with slow and wrong language servers', async () => {
    const editor = await openAnalyzed(RUST);
    const { document } = editor;
    const lineRange = (line: number, text: string): vscode.Range => {
        const start = document.lineAt(line - 1).text.indexOf(text);
        assert.ok(start >= 0, `line ${line} must contain ${text}`);
        return new vscode.Range(line - 1, start, line - 1, start + text.length);
    };
    editor.selection = new vscode.Selection(1, 0, 1, 0);
    let requests = 0;
    let answer: () => Promise<vscode.Location[]> = async () => [];
    const server = vscode.languages.registerReferenceProvider('rust', {
        provideReferences: () => {
            requests++;
            return answer();
        },
    });
    try {
        await withSettings(FADE, () =>
            withWorkbench(async (workbench) => {
                await parkPointer(workbench);
                const elsewhere = new vscode.Location(vscode.Uri.joinPath(document.uri, '..', 'other.rs'), new vscode.Position(1, 0));
                answer = async () => [new vscode.Location(document.uri, lineRange(23, 'queue')), new vscode.Location(document.uri, lineRange(26, 'queue')), elsewhere];
                putCursor(editor, 'let queue', { shift: 4 });
                await untilClear(workbench, [10, 14, 23, 26], 'what the server found in this file');
                await assertStays(workbench, [10, 14, 23, 26], 'the result must be stable');
                assert.equal(requests, 1, 'the server must be asked once');

                answer = async () => [new vscode.Location(document.uri, lineRange(1, 'std'))];
                putCursor(editor, 'orders:');
                await untilClear(workbench, ORDERS_LINES, 'names, because the server did not find the symbol itself');

                answer = () => new Promise(() => {});
                const start = Date.now();
                putCursor(editor, 'queue.len');
                await untilClear(workbench, QUEUE_LINES, 'names, because the server is too slow');
                assert.ok(Date.now() - start < 2500);
                putCursor(editor, 'orders.entry');
                await untilClear(workbench, [10, 14, 23], 'names in this function without asking the slow server again');
                assert.equal(requests, 3);
            }),
        );
    } finally {
        server.dispose();
    }
});

test('fade: follows the mouse pointer', async () => {
    const editor = await openAnalyzed(RUST);
    let hovers = 0;
    const counter = vscode.languages.registerHoverProvider('rust', { provideHover: () => void hovers++ });
    try {
        await withWorkbench(async (workbench) => {
            await parkPointer(workbench);
            await withSettings(FADE, async () => {
                putCursor(editor, 'orders:');
                await untilClear(workbench, ORDERS_LINES, 'the symbol at the cursor');
                await pointTo(workbench, positionOf(editor, 'let queue', { shift: 5 }));
                await untilClear(workbench, QUEUE_LINES, 'the symbol at the mouse pointer');
                await workbench.screenshot('fade-hover');
                hovers = 0;
                await assertStays(workbench, QUEUE_LINES, 'the pointer rests');
                assert.equal(hovers, 0, 'dimming must not make VS Code ask for hovers again');

                await pointTo(workbench, positionOf(editor, 'use std', { shift: 1 }));
                await untilClear(workbench, ORDERS_LINES, 'the cursor, because there is nothing at the pointer');

                await pointTo(workbench, positionOf(editor, 'let queue', { shift: 5 }));
                await untilClear(workbench, QUEUE_LINES, 'the symbol at the pointer again');
                await parkPointer(workbench);
                await untilClear(workbench, ORDERS_LINES, 'the cursor after the pointer has left', { timeout: 8000 });

                await pointTo(workbench, positionOf(editor, 'let queue', { shift: 6 }));
                await untilClear(workbench, QUEUE_LINES, 'the symbol at the pointer once more');
                putCursor(editor, 'for order in');
                await untilClear(workbench, [33, 34, 35, 36], 'the cursor after it was moved');
            });
            await parkPointer(workbench);
            await withSettings({ ...FADE, 'semanticUnderstanding.fade.onHover': false }, async () => {
                putCursor(editor, 'orders:');
                await untilClear(workbench, ORDERS_LINES, 'the symbol at the cursor');
                await pointTo(workbench, positionOf(editor, 'let queue', { shift: 5 }));
                await delay(700);
                await assertStays(workbench, ORDERS_LINES, 'the pointer has no effect');
            });
            await parkPointer(workbench);
        });
    } finally {
        counter.dispose();
    }
});

test('fade: cards are dimmed as a whole', async () => {
    const { cards } = await services();
    const editor = await openAnalyzed(RUST);
    await collapseSome(editor);
    await withSettings(FADE, () =>
        withWorkbench(async (workbench) => {
            await parkPointer(workbench);
            putCursor(editor, 'orders:');
            const expected = { dimmed: [42, 50], clear: [29] };
            await untilEqual(() => cardLines(workbench), expected, 'cards without the field to be dimmed');
            await untilClear(workbench, [5, 6, 10, 14, 23], 'text beside the cards');
            await shootThemes(workbench, 'fade-cards');

            const first = editor.document.lineAt(41).range;
            editor.selection = new vscode.Selection(first.end, first.end);
            await untilEqual(() => cardLines(workbench), { dimmed: [29, 50], clear: [42] }, 'the card at the cursor');
            await untilClear(workbench, [], 'all text beside the card to be dimmed');

            await pointTo(workbench, positionOf(editor, 'let queue', { shift: 5 }));
            await untilClear(workbench, QUEUE_LINES, 'the symbol at the pointer');
            await untilEqual(() => cardLines(workbench), { dimmed: CARD_LINES, clear: [] }, 'all cards to be dimmed');
            await pointToCard(workbench, 29);
            await untilEqual(() => cardLines(workbench), { dimmed: [42, 50], clear: [29] }, 'the card at the pointer');
            await delay(700);
            await workbench.screenshot('fade-card-hover');
            assert.deepEqual(await cardLines(workbench), { dimmed: [42, 50], clear: [29] }, 'the card must stay clear while its hover is shown');
            await parkPointer(workbench);

            putCursor(editor, 'let queue', { shift: 4 });
            const total = [await blockNamed(editor, 'total')];
            await cards.expand(editor, total);
            await untilClear(workbench, QUEUE_LINES, 'the code of the expanded card to be dimmed');
            await cards.collapse(editor, total);
            await untilEqual(async () => (await cardLines(workbench)).dimmed.length, 3, 'the card to be dimmed again');
        }),
    );
    await withWorkbench((workbench) => untilEqual(() => cardLines(workbench), { dimmed: [], clear: CARD_LINES }, 'cards after switching the mode off'));
    await cards.expandAll(editor);
});

test('fade: only affects the active editor', async () => {
    const { cards } = await services();
    const editor = await openAnalyzed(RUST);
    const { document } = editor;
    await collapseSome(editor);
    // The lines naming the field that are not behind a card
    const related = ORDERS_LINES.filter((line) => line < 29);
    await withWorkbench(async (workbench) => {
        await parkPointer(workbench);
        await withSettings(FADE, async () => {
            putCursor(editor, 'orders:');
            await untilClear(workbench, related, 'the first editor');
            const other = await vscode.window.showTextDocument(vscode.Uri.joinPath(document.uri, '..', 'exits.rs'), { viewColumn: vscode.ViewColumn.Two });
            await untilNothingDimmed(workbench, 'the inactive editor to be cleared');
            await untilEqual(() => cardLines(workbench), { dimmed: [], clear: CARD_LINES }, 'the cards in it to be cleared');
            putCursor(other, 'version(');
            await untilClear(workbench, [19], 'the second editor', { column: 2 });
            await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
            await untilClear(workbench, related, 'the first editor after closing the second');

            // Another file in the same column hides the editor, which must be clean when it is shown again
            await untilEqual(async () => (await cardLines(workbench)).dimmed, [42, 50], 'the cards to be dimmed');
            const plain = await vscode.workspace.openTextDocument({ language: 'plaintext', content: 'orders\nqueue\n' });
            await vscode.window.showTextDocument(plain, vscode.ViewColumn.One);
            await delay(400);
            await untilNothingDimmed(workbench, 'unsupported files');
        });
        await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        await untilEqual(() => cardLines(workbench), { dimmed: [], clear: CARD_LINES }, 'the cards after the mode was switched off in the meantime');
        await untilNothingDimmed(workbench, 'the text after the mode was switched off in the meantime');
    });
    const reopened = vscode.window.activeTextEditor;
    assert.ok(reopened);
    await cards.expandAll(reopened);
});

test('fade: stays while the comment pane has the focus, but leaves diffs alone', async () => {
    const editor = await openAnalyzed(RUST);
    await withWorkbench(async (workbench) => {
        await parkPointer(workbench);
        await withSettings(FADE, async () => {
            putCursor(editor, 'orders:');
            await vscode.commands.executeCommand('semanticUnderstanding.toggleSplitComments');
            await untilClear(workbench, ORDERS_LINES, 'the editor beside the pane');
            await vscode.commands.executeCommand('workbench.action.focusSecondEditorGroup');
            await until(() => vscode.window.activeTextEditor === undefined, 'the pane to be active');
            await assertStays(workbench, ORDERS_LINES, 'the reader still sees the code');
            await vscode.commands.executeCommand('workbench.action.focusFirstEditorGroup');
            await vscode.commands.executeCommand('semanticUnderstanding.toggleSplitComments');

            const { uri } = editor.document;
            await vscode.commands.executeCommand('vscode.diff', vscode.Uri.joinPath(uri, '..', 'exits.rs'), uri, 'Comparison', { viewColumn: vscode.ViewColumn.One });
            const diff = await until(() => vscode.window.activeTextEditor, 'the diff');
            putCursor(diff, 'Backlog');
            await delay(700);
            const dimmed = await workbench.evaluate<number>(`[...document.querySelectorAll('.view-line span span')].filter((span) => getComputedStyle(span).opacity === '0.35').length`);
            assert.equal(dimmed, 0, 'all changes must be visible');
        });
    });
});

test('fade: follows edits', async () => {
    const content = 'fn first(a: u32) {\r\n    let b = a;\r\n    use_it(b);\r\n    log(a);\r\n}\r\n\r\nfn second() {}\r\n';
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content });
    const editor = await vscode.window.showTextDocument(document);
    await withSettings(FADE, () =>
        withWorkbench(async (workbench) => {
            putCursor(editor, 'b = a');
            await untilClear(workbench, [1, 2, 3], 'the variable');
            await editor.edit((edit) => edit.insert(new vscode.Position(3, 11), '\r\n    log(b);'));
            await untilClear(workbench, [1, 2, 3, 5], 'the new line');
            await vscode.commands.executeCommand('type', { text: 'b' });
            await untilClear(workbench, [1, 2], 'the variable after renaming it');
            await vscode.languages.setTextDocumentLanguage(document, 'plaintext');
            await untilNothingDimmed(workbench, 'plain text');
        }),
    );
});
