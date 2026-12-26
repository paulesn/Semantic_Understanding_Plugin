import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { Services } from '../../../src/services.ts';
import { delay, open, report, test, until, visibleLines, Workbench } from './harness.ts';

const SAMPLE = 'cards.rs';

/** Time without any changes after which cards have come to rest. Folding takes less than that. */
const SETTLING_MS = 700;

async function services(): Promise<Services> {
    const extension = vscode.extensions.getExtension<Services>('semanticunderstanding.semantic-understanding');
    assert.ok(extension, 'the extension must be installed');
    return extension.activate();
}

/** Opens a file with all blocks expanded, whatever an earlier test left behind. */
async function openExpanded(path: string): Promise<vscode.TextEditor> {
    const editor = await open(path);
    editor.selection = new vscode.Selection(0, 0, 0, 0);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.AtTop);
    await expandAll(editor);
    return editor;
}

async function expandAll(editor: vscode.TextEditor): Promise<void> {
    const { analysis, cards } = await services();
    await analysis.get(editor.document);
    await cards.expandAll(editor);
    await until(() => cards.collapsedBlocks(editor).length === 0, 'all cards to be expanded');
}

async function blockNamed(document: vscode.TextDocument, name: string): Promise<SemanticBlock> {
    const { analysis } = await services();
    const blocks = (await analysis.get(document))?.blocks ?? [];
    const block = blocks.find(({ symbolName, summary }) => symbolName === name || summary === name);
    assert.ok(block, `${name} must be a block, not only ${blocks.map(({ summary }) => summary).join(', ')}`);
    return block;
}

/** Names of the blocks shown as cards. */
async function cardNames(editor: vscode.TextEditor): Promise<string[]> {
    const { cards } = await services();
    return cards.collapsedBlocks(editor).map(({ symbolName, summary }) => symbolName ?? summary);
}

async function untilCards(editor: vscode.TextEditor, expected: readonly string[], message = 'the cards'): Promise<void> {
    let names: string[] = [];
    const isReached = async (): Promise<boolean> => {
        names = await cardNames(editor);
        return names.join() === expected.join();
    };
    await until(isReached, message).catch(() => assert.deepEqual(names, expected, message));
}

/** Waits until cards and folds do not change anymore. Fails if VS Code and the extension keep working against each other. */
async function assertSettled(editor: vscode.TextEditor): Promise<void> {
    const changes: string[] = [];
    let quietSince = Date.now();
    const note = (change: string): void => {
        changes.push(change);
        quietSince = Date.now();
    };
    const { cards } = await services();
    const describe = ({ visibleRanges }: vscode.TextEditor): string => visibleRanges.map(({ start, end }) => `${start.line}-${end.line}`).join();
    const subscriptions = [
        cards.onDidChange((changed) => void cardNames(changed).then((names) => note(`cards: ${names.join()}`))),
        vscode.window.onDidChangeTextEditorVisibleRanges(({ textEditor }) => note(`lines: ${describe(textEditor)}`)),
    ];
    try {
        await until(() => Date.now() - quietSince >= SETTLING_MS, `${editor.document.fileName} to come to rest`, 5000).catch(() => assert.deepEqual(changes, []));
    } finally {
        subscriptions.forEach((subscription) => subscription.dispose());
    }
}

/** Waits until exactly the lines of `block` after the first `rows` ones are hidden. */
async function untilFolded(editor: vscode.TextEditor, { startLine, endLine }: SemanticBlock, rows: number): Promise<void> {
    const linesOf = (): number[] => visibleLines(editor).filter((line) => startLine <= line && line <= endLine + 1);
    const rowLines = Array.from({ length: rows }, (_, row) => startLine + row);
    // VS Code does not report an empty last line after a fold
    const isLast = endLine === editor.document.lineCount - 2 && editor.document.lineAt(endLine + 1).text === '';
    const expected = isLast ? rowLines : [...rowLines, endLine + 1];
    if (!visibleLines(editor).includes(startLine)) {
        editor.revealRange(new vscode.Range(startLine, 0, startLine, 0), vscode.TextEditorRevealType.InCenter);
    }
    await until(() => linesOf().join() === expected.join(), 'the fold', 2000).catch(() =>
        assert.deepEqual(linesOf(), expected, `lines ${startLine}-${endLine} should be a card with ${rows} rows`),
    );
}

interface PaintedRow {
    readonly x: number;
    readonly y: number;
    readonly width: number;
    readonly height: number;
    /** SVG source. */
    readonly image: string;
}

/** Images of cards found in the user interface, from top to bottom. */
async function paintedRows(workbench: Workbench): Promise<PaintedRow[]> {
    return workbench.evaluate(`[...document.querySelectorAll('.editor-instance .view-line span')].flatMap((span) => {
        const style = getComputedStyle(span, '::before');
        const image = /^url\\("data:image\\/svg\\+xml;base64,([^"]*)"\\)/.exec(style.backgroundImage);
        const line = span.closest('.view-line').getBoundingClientRect();
        const bytes = image && Uint8Array.from(atob(image[1]), (char) => char.charCodeAt(0));
        const box = { x: line.x + parseFloat(style.marginLeft), y: line.y, width: parseFloat(style.width), height: parseFloat(style.height) };
        return image ? [{ ...box, image: new TextDecoder().decode(bytes) }] : [];
    }).filter((row, index, rows) => rows.findIndex((other) => other.y === row.y) === index).sort((a, b) => a.y - b.y)`);
}

/** Text drawn on a row of a card. */
function textOf({ image }: PaintedRow): string {
    const entities: Readonly<Record<string, string>> = { amp: '&', lt: '<', gt: '>', quot: '"', '#39': "'" };
    const unescape = (text: string): string => text.replace(/&(amp|lt|gt|quot|#39);/g, (_, name: string) => entities[name] ?? '');
    return [...image.matchAll(/<text[^>]*>([^<]*)<\/text>/g)].map(([, text = '']) => unescape(text)).join(' ');
}

/** Registers a test that runs in a window of the size used for screenshots, which is as large as the connection lasts. */
function cardTest(name: string, body: (workbench: Workbench) => Promise<void>): void {
    test(`cards: ${name}`, async () => {
        const workbench = await Workbench.connect();
        try {
            await body(workbench);
        } finally {
            workbench.close();
        }
    });
}

async function withSettings(settings: Readonly<Record<string, unknown>>, action: () => Promise<void>): Promise<void> {
    const update = async (value: (key: string) => unknown): Promise<void> => {
        for (const key of Object.keys(settings)) {
            await vscode.workspace.getConfiguration().update(key, value(key), vscode.ConfigurationTarget.Global);
        }
    };
    await update((key) => settings[key]);
    try {
        await action();
    } finally {
        await update(() => undefined);
    }
}

/** Takes screenshots with VS Code's default themes. */
async function shootThemes(workbench: Workbench, name: string, themes: Readonly<Record<string, string>> = THEMES): Promise<void> {
    await workbench.hover(700, 780);
    for (const [suffix, theme] of Object.entries(themes)) {
        await withSettings({ 'workbench.colorTheme': theme }, async () => {
            await delay(450);
            report(`shot  ${await workbench.screenshot(`${name}-${suffix}`)}`);
        });
    }
}

const THEMES = { dark: 'Default Dark Modern', light: 'Default Light Modern' };

cardTest('collapse and expand all blocks', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const announced: string[] = [];
    const subscription = cards.onDidChange((changed) => announced.push(changed.document.fileName));

    await vscode.commands.executeCommand('semanticUnderstanding.collapseAll');
    assert.deepEqual(await cardNames(editor), ['Backlog', 'Backlog', 'export_orders_between', 'is_ready', 'tests']);
    assert.deepEqual(announced, [document.fileName]);
    for (const block of cards.collapsedBlocks(editor)) {
        await untilFolded(editor, block, 2);
    }
    assert.equal(cards.isCollapsed(editor, await blockNamed(document, 'Append the order')), true, 'blocks in other cards are collapsed, too');
    await assertSettled(editor);

    const rows = await paintedRows(workbench);
    assert.equal(rows.length, 10);
    assert.match(rows.map(textOf).join('\n'), /TYPE 6 lines pub struct Backlog\nOrders waiting for payment, by customer\.\nIMPL 31 lines impl Backlog\nNo description\n/);
    const [first, second] = rows;
    assert.ok(first && second);
    assert.ok(Math.abs(first.y + first.height - second.y) < 0.05, 'rows must not have a gap between them');
    assert.equal(new Set(rows.map(({ x, width }) => Math.round(x + width))).size, 1, 'cards are aligned');
    await shootThemes(workbench, 'cards-collapsed');
    await shootThemes(workbench, 'cards-collapsed', { contrast: 'Default High Contrast', 'contrast-light': 'Default High Contrast Light' });

    await vscode.commands.executeCommand('semanticUnderstanding.expandAll');
    assert.deepEqual(await cardNames(editor), []);
    assert.equal(cards.isCollapsed(editor, await blockNamed(document, 'Append the order')), false);
    await assertSettled(editor);
    assert.deepEqual(await paintedRows(workbench), []);
    subscription.dispose();
});

cardTest('blocks inside of others', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    await cards.collapseAll(editor);
    await cards.expand(editor, [(await blockNamed(document, 'fn total(...)')), ...cards.collapsedBlocks(editor).filter(({ kind }) => kind === 'IMPL')]);
    const loop = await blockNamed(document, 'for order in self.orders.values().flatten()');
    await untilCards(editor, ['Backlog', 'add', loop.summary, 'export_orders_between', 'is_ready', 'tests']);
    await untilFolded(editor, loop, 1);
    await cards.expand(editor, [await blockNamed(document, 'add')]);
    await untilCards(editor, ['Backlog', 'Reject empty orders', 'Append the order', loop.summary, 'export_orders_between', 'is_ready', 'tests']);
    await assertSettled(editor);
    await shootThemes(workbench, 'cards-nested');

    // Collapsing the outer block hides the others without forgetting them
    await cards.collapse(editor, [await blockNamed(document, 'add')]);
    assert.ok(cards.isCollapsed(editor, await blockNamed(document, 'Append the order')));
    await untilFolded(editor, await blockNamed(document, 'add'), 2);
    await assertSettled(editor);
});

cardTest('toggle the block at the cursor', async () => {
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const toggle = (argument?: unknown): Thenable<unknown> => vscode.commands.executeCommand('semanticUnderstanding.toggleBlock', argument);
    const step = await blockNamed(document, 'Append the order');
    editor.selection = new vscode.Selection(step.startLine + 1, 9, step.startLine + 1, 9);
    await toggle();
    assert.deepEqual(await cardNames(editor), ['Append the order']);
    await untilFolded(editor, step, 1);
    await toggle();
    assert.deepEqual(await cardNames(editor), []);

    const { startLine, endLine } = await blockNamed(document, 'is_ready');
    await toggle({ uri: document.uri.toString(), startLine, endLine });
    assert.deepEqual(await cardNames(editor), ['is_ready']);
    assert.equal(editor.selection.active.line, step.startLine, 'the cursor stays where VS Code put it when folding the lines around it');
    await toggle({ uri: document.uri, startLine, endLine });
    assert.deepEqual(await cardNames(editor), []);
    await toggle({ uri: document.uri, startLine: 1, endLine: 2 });
    assert.deepEqual(await cardNames(editor), []);
});

cardTest('folds of the user become cards', async () => {
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const add = await blockNamed(document, 'add');
    await vscode.commands.executeCommand('editor.fold', { selectionLines: [add.startLine], levels: 1 });
    await untilCards(editor, ['add']);
    await until(() => !visibleLines(editor).includes(add.startLine + 2) && visibleLines(editor).includes(add.startLine + 1), 'the second row');
    await untilFolded(editor, add, 2);
    await assertSettled(editor);

    await vscode.commands.executeCommand('editor.unfold', { selectionLines: [add.startLine + 1] });
    await untilCards(editor, []);
    assert.ok(visibleLines(editor).includes(add.startLine + 5));
    await assertSettled(editor);

    await vscode.commands.executeCommand('editor.foldAll');
    await untilCards(editor, ['Backlog', 'Backlog', 'export_orders_between', 'is_ready', 'tests']);
    await assertSettled(editor);
    await vscode.commands.executeCommand('editor.unfoldAll');
    await untilCards(editor, []);
    await assertSettled(editor);
    assert.equal(visibleLines(editor).filter((line) => line < 30).length, 30);

    // The body of a documented function starts further down than the function
    const signature = document.lineAt(add.annotationTargetLine + 1).text.includes('pub fn add') ? add.annotationTargetLine + 1 : add.annotationTargetLine;
    await vscode.commands.executeCommand('editor.fold', { selectionLines: [signature], levels: 1 });
    await untilCards(editor, ['add'], 'the card after folding the body');
    await assertSettled(editor);
    await untilFolded(editor, add, 2);
});

cardTest('unfolding right after folding', async () => {
    const editor = await openExpanded(SAMPLE);
    const add = await blockNamed(editor.document, 'add');
    for (const pause of [20, 80, 140, 200, 260, 320]) {
        // The body starts on another line than the card
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [add.startLine + 3], levels: 1 });
        await until(() => !visibleLines(editor).includes(add.startLine + 7), 'the body to be folded');
        await delay(pause);
        await vscode.commands.executeCommand('editor.unfoldAll');
        await untilCards(editor, [], `no card after unfolding ${pause} ms later`);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        assert.ok(visibleLines(editor).includes(add.startLine + 7));
    }
});

cardTest('folds of other code are left alone', async () => {
    const provider = vscode.languages.registerFoldingRangeProvider('rust', { provideFoldingRanges: () => [new vscode.FoldingRange(5, 6)] });
    try {
        const editor = await openExpanded(SAMPLE);
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [5], levels: 1 });
        await until(() => !visibleLines(editor).includes(6), 'the lines to be folded');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        assert.ok(!visibleLines(editor).includes(6));
        await vscode.commands.executeCommand('editor.unfoldAll');
    } finally {
        provider.dispose();
    }
});

cardTest('real clicks', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const ready = await blockNamed(editor.document, 'is_ready');
    const expected = ['Backlog', 'Backlog', 'export_orders_between', 'tests'];
    await cards.collapseAll(editor);
    await workbench.evaluate(`document.querySelectorAll('.notifications-toasts .codicon-notifications-clear').forEach((button) => button.click())`);
    await delay(200);
    // Right after collapsing a block, the previous state may still be on the screen
    const rows = async (): Promise<PaintedRow[]> => {
        await delay(150);
        return until(async () => [await paintedRows(workbench)].find(({ length }) => length === 10), 'all cards to be painted');
    };
    const rowOf = async (text: string): Promise<PaintedRow> => {
        const row = (await rows()).find((candidate) => textOf(candidate).includes(text));
        assert.ok(row);
        return row;
    };
    for (const offset of [6, 300]) {
        const header = await rowOf('is_ready');
        await workbench.click(header.x + offset, header.y + 8);
        await untilCards(editor, expected, `the card to expand after a click at ${offset}`);
        await assertSettled(editor);
        await cards.collapse(editor, [ready]);
    }
    const description = (await rows())[7];
    assert.ok(description);
    await workbench.click(description.x + 100, description.y + 8);
    await untilCards(editor, expected, 'the card to expand after a click on its second row');
    await cards.collapse(editor, [ready]);

    // Next to the card, clicks only move the cursor
    const beside = await rowOf('is_ready');
    await workbench.click(beside.x + beside.width + 12, beside.y + 8);
    await until(() => editor.selection.active.line === ready.startLine, 'the cursor to be on the line');
    await assertSettled(editor);
    assert.equal((await cardNames(editor)).length, 5);

    // The arrow in the gutter is on the last row
    const last = (await rows())[7];
    assert.ok(last);
    const arrows = await workbench.evaluate<{ x: number; y: number }[]>(
        `[...document.querySelectorAll('.margin-view-overlays .codicon-folding-collapsed')].map((icon) => { const { x, y, width, height } = icon.getBoundingClientRect(); return { x: x + width / 2, y: y + height / 2 }; })`,
    );
    assert.equal(arrows.length, 5, 'each card has one arrow');
    const arrow = arrows.find(({ y }) => Math.abs(y - last.y - last.height / 2) < 3);
    assert.ok(arrow);
    await workbench.click(arrow.x, arrow.y);
    await untilCards(editor, expected, 'the card to expand after a click on the arrow');
    await assertSettled(editor);

    // The arrow of an expanded block is on its first line
    await workbench.hover(arrow.x, arrow.y);
    await workbench.click(arrow.x, arrow.y - last.height);
    await untilCards(editor, ['Backlog', 'Backlog', 'export_orders_between', 'is_ready', 'tests'], 'the block to collapse after a click on the arrow');
    await assertSettled(editor);
    await untilFolded(editor, ready, 2);

    await withSettings({ 'semanticUnderstanding.cards.expandOnClick': false }, async () => {
        const row = await rowOf('is_ready');
        await workbench.click(row.x + 200, row.y + 8);
        await until(() => editor.selection.active.line === ready.startLine && editor.selection.active.character === 0, 'the cursor to be on the card');
        await delay(300);
        assert.equal((await cardNames(editor)).length, 5);
    });
});

cardTest('clicking a card that was folded with the cursor at the start of its line', async (workbench) => {
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: 'fn a() {\n    if x {\n        y();\n        z();\n    }\n}\n' });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await blockNamed(document, 'if x');
    editor.selection = new vscode.Selection(1, 0, 1, 0);
    await vscode.commands.executeCommand('editor.fold');
    await untilCards(editor, ['if x']);
    await assertSettled(editor);
    const [row] = await paintedRows(workbench);
    assert.ok(row);
    await workbench.click(row.x + 100, row.y + 8);
    await untilCards(editor, [], 'the card to expand after a click');
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('expanding cards in quick succession', async () => {
    const { cards } = await services();
    const names = ['compute0', 'compute1', 'compute2'];
    const document = await vscode.workspace.openTextDocument({ language: 'python', content: FUNCTIONS.python('item') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    const blocks = await Promise.all(names.map((name) => blockNamed(document, name)));
    for (const pause of [0, 1, 2, 4, 8]) {
        await cards.collapse(editor, blocks);
        await untilCards(editor, names);
        await assertSettled(editor);
        for (const block of blocks) {
            void cards.expand(editor, [block]);
            await delay(pause);
        }
        await untilCards(editor, []);
        await assertSettled(editor);
        assert.equal(visibleLines(editor)[20], 20, `no code stays hidden when cards are expanded every ${pause} ms`);
    }
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('keyboard', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const ready = await blockNamed(document, 'is_ready');
    await cards.collapse(editor, [ready]);
    editor.selection = new vscode.Selection(ready.startLine - 1, 0, ready.startLine - 1, 0);
    const lines: number[] = [];
    for (let step = 0; step < 4; step++) {
        await vscode.commands.executeCommand('cursorDown');
        await delay(60);
        lines.push(editor.selection.active.line);
    }
    assert.deepEqual(lines, [ready.startLine, ready.startLine + 1, ready.endLine + 1, ready.endLine + 2]);
    assert.deepEqual(await cardNames(editor), ['is_ready'], 'moving the cursor over a card does not expand it');

    // Neither does it after typing somewhere else
    editor.selection = new vscode.Selection(ready.startLine - 1, 0, ready.startLine - 1, 0);
    await vscode.commands.executeCommand('type', { text: ' ' });
    for (let step = 1; step <= 3; step++) {
        for (const type of ['keyDown', 'keyUp']) {
            await workbench.send('Input.dispatchKeyEvent', { type, key: 'ArrowDown', code: 'ArrowDown', windowsVirtualKeyCode: 40 });
        }
        await until(() => editor.selection.active.line === (lines[step - 1] ?? 0), `the cursor to move for the ${step}. time`);
    }
    await delay(300);
    assert.deepEqual(await cardNames(editor), ['is_ready']);
    await vscode.commands.executeCommand('undo');

    // Changing hidden text shows it
    editor.selection = new vscode.Selection(ready.startLine, 0, ready.startLine, 0);
    await vscode.commands.executeCommand('type', { text: ' ' });
    await untilCards(editor, [], 'the card to expand when typing');
    await vscode.commands.executeCommand('undo');
    await assertSettled(editor);
});

cardTest('edits above, inside, and undoing them', async (workbench) => {
    const { analysis, cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    await cards.collapse(editor, [await blockNamed(document, 'is_ready'), await blockNamed(document, 'add')]);
    await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// one\n// two\n// three\n'));
    await analysis.get(document);
    await until(async () => (await blockNamed(document, 'is_ready')).startLine === 52, 'the blocks to move');
    await untilCards(editor, ['add', 'is_ready']);
    await assertSettled(editor);
    await untilFolded(editor, await blockNamed(document, 'add'), 2);

    const add = await blockNamed(document, 'add');
    const summary = document.lineAt(add.startLine).text;
    await editor.edit((edit) => edit.replace(new vscode.Range(add.startLine, 8, add.startLine, summary.length), 'Queues <one> "order".'));
    await until(async () => (await paintedRows(workbench)).some((row) => textOf(row) === 'Queues <one> "order".'), 'the new description on the card');
    await untilCards(editor, ['add', 'is_ready']);

    // The body of a described block changes without its description
    await until(async () => (await paintedRows(workbench))[0]?.image.includes('#4CC366'), 'a green dot');
    await editor.edit((edit) => edit.insert(new vscode.Position(add.endLine - 1, 0), '        self.total += 1;\n'));
    await until(async () => (await paintedRows(workbench))[0]?.image.includes('#F5A623'), 'an amber dot');
    assert.deepEqual(await cardNames(editor), ['add', 'is_ready']);
    await analysis.markFresh(document, await blockNamed(document, 'add'));
    await until(async () => (await paintedRows(workbench))[0]?.image.includes('#4CC366'), 'a green dot again');
    await assertSettled(editor);

    // Deleting a block removes its card, and undoing that brings it back
    const ready = await blockNamed(document, 'is_ready');
    await editor.edit((edit) => edit.delete(new vscode.Range(ready.startLine, 0, ready.endLine + 1, 0)));
    await untilCards(editor, ['add'], 'the card to disappear with its block');
    await assertSettled(editor);
    await vscode.commands.executeCommand('undo');
    await untilCards(editor, ['add', 'is_ready'], 'the card to return with its block');
    await assertSettled(editor);
    await untilFolded(editor, await blockNamed(document, 'is_ready'), 2);
    await vscode.commands.executeCommand('workbench.action.files.revert');
});

cardTest('deleting one of several similar blocks', async () => {
    const { analysis, cards } = await services();
    const loop = (body: string): string => `    for item in items {\n        ${body}(item);\n    }\n`;
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: `fn a() {\n${loop('go')}    b();\n${loop('go')}    c();\n}\n` });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    const loops = ((await analysis.get(document))?.blocks ?? []).filter(({ kind }) => kind === 'LOOP');
    await cards.collapse(editor, loops.slice(0, 1));
    await untilCards(editor, ['for item in items']);
    await editor.edit((edit) => edit.delete(new vscode.Range(1, 0, 4, 0)));
    await analysis.get(document);
    await untilCards(editor, [], 'the card to disappear with its block');
    for (const body of ['go', 'stop']) {
        await editor.edit((edit) => edit.insert(new vscode.Position(1, 0), loop(body)));
        const blocks = (await analysis.get(document))?.blocks ?? [];
        assert.deepEqual(blocks.filter((block) => cards.isCollapsed(editor, block)), [], `after adding a loop calling ${body}`);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
    }
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('code that does not parse', async () => {
    const { analysis, cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    await cards.collapse(editor, [await blockNamed(document, 'is_ready'), await blockNamed(document, 'tests')]);
    for (const text of ['fn typing() { let s = "', 'fn typing() { foo(', '/* ', 'struct X {']) {
        await editor.edit((edit) => edit.insert(new vscode.Position(1, 0), text));
        await analysis.get(document);
        await delay(500);
        assert.deepEqual(await cardNames(editor), ['is_ready', 'tests'], `after typing ${text}`);
        await vscode.commands.executeCommand('undo');
        await analysis.get(document);
        await delay(500);
        assert.deepEqual(await cardNames(editor), ['is_ready', 'tests'], `after undoing ${text}`);
    }
    await assertSettled(editor);
});

cardTest('moving a block', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const ready = await blockNamed(document, 'is_ready');
    const tests = await blockNamed(document, 'tests');
    await cards.collapse(editor, [ready]);
    const text = (first: number, last: number): string => document.getText(new vscode.Range(first, 0, last + 1, 0));
    const swapped = `${text(tests.startLine, tests.endLine)}\n${text(ready.startLine, ready.endLine)}`;
    await editor.edit((edit) => edit.replace(new vscode.Range(ready.startLine, 0, tests.endLine + 1, 0), swapped));
    await until(async () => (await blockNamed(document, 'is_ready')).startLine > tests.startLine, 'the block to move');
    await untilCards(editor, ['is_ready'], 'the card to move with its block');
    await assertSettled(editor);
    await untilFolded(editor, await blockNamed(document, 'is_ready'), 2);
    await vscode.commands.executeCommand('undo');
    await until(async () => (await blockNamed(document, 'is_ready')).startLine === ready.startLine, 'the block to move back');
    await untilCards(editor, ['is_ready'], 'the card to move back');
    await assertSettled(editor);
});

/** Three small functions with documentation. The length of `name` decides on how many characters everything below moves. */
const FUNCTIONS = {
    python: (name: string) =>
        [0, 1, 2]
            .map((index) => `def compute${index}(items):\n    """Computes value ${index}."""\n    result = ${index}\n    for ${name} in items:\n        result += ${name}\n        print(${name})\n    return result\n`)
            .join('\n'),
    typescript: (name: string) =>
        [0, 1, 2]
            .map((index) => `/** Computes value ${index}. */\nexport function compute${index}(items: number[]): number {\n    let sum = ${index};\n    for (const ${name} of items) {\n        sum += ${name};\n    }\n    return sum;\n}\n`)
            .join('\n'),
};

for (const [language, before, after] of [['python', 'item', 'entry'], ['python', 'element', 'x'], ['typescript', 'item', 'entry']] as const) {
    cardTest(`all text is replaced by another extension in ${language}, with ${after} for ${before}`, async (workbench) => {
        const { analysis, cards } = await services();
        const textWith = FUNCTIONS[language];
        const all = ['compute0', 'compute1', 'compute2'];
        const document = await vscode.workspace.openTextDocument({ language, content: textWith(before) });
        const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        await cards.collapseAll(editor);
        await untilCards(editor, all);
        await assertSettled(editor);

        const replace = async (text: string): Promise<void> => {
            assert.ok(await editor.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), text)));
            await analysis.get(document);
        };
        const assertFolded = async (): Promise<void> => {
            await untilCards(editor, all, 'the cards');
            await assertSettled(editor);
            for (const name of all) {
                await untilFolded(editor, await blockNamed(document, name), 2);
            }
            assert.equal((await paintedRows(workbench)).length, 6);
        };
        await replace(textWith(after));
        await assertFolded();
        await vscode.commands.executeCommand('undo');
        await assertFolded();
        await cards.expand(editor, [await blockNamed(document, 'compute1')]);
        const [, loop] = cards.collapsedBlocks(editor);
        assert.equal(loop?.summary, language === 'python' ? `for ${before} in items` : `for (const ${before} of items)`);
        await untilFolded(editor, loop, 1);
        await cards.collapse(editor, [await blockNamed(document, 'compute1')]);

        // Lines are added at the same time
        await replace(`${language === 'python' ? '#' : '//'} A new first line\n\n${textWith(after)}`);
        await assertFolded();
        assert.equal((await blockNamed(document, 'compute0')).startLine, 2);

        // No other folds have remained
        await cards.expandAll(editor);
        await assertSettled(editor);
        assert.equal(visibleLines(editor).filter((line) => line < 20).length, 20);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    });
}

cardTest('two functions change places', async () => {
    const { cards } = await services();
    const text = (first: string, second: string): string =>
        [first, second].map((name) => `/// Computes ${name}.\nfn ${name}() {\n    start();\n    for item in ${name} {\n        a(item);\n        b(item);\n    }\n    finish();\n}\n`).join('\n');
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: text('left', 'late') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await cards.collapse(editor, [await blockNamed(document, 'left'), await blockNamed(document, 'for item in late')]);
    await untilCards(editor, ['left', 'for item in late']);
    await assertSettled(editor);

    // Only the names are edited, so that VS Code keeps its folds where they are
    const edit = new vscode.WorkspaceEdit();
    for (const { index } of document.getText().matchAll(/left|late/g)) {
        const [start, end] = [index, index + 4].map((offset) => document.positionAt(offset));
        assert.ok(start && end);
        edit.replace(document.uri, new vscode.Range(start, end), document.getText(new vscode.Range(start, end)) === 'left' ? 'late' : 'left');
    }
    assert.ok(await vscode.workspace.applyEdit(edit));
    assert.equal(document.getText(), text('late', 'left'));
    await untilCards(editor, ['for item in late', 'left']);
    await assertSettled(editor);
    await cards.expand(editor, [await blockNamed(document, 'left')]);
    await assertSettled(editor);
    assert.deepEqual(await cardNames(editor), ['for item in late'], 'the loop inside of the other function was not collapsed');
    assert.equal(visibleLines(editor).filter((line) => line > 10).length, document.lineCount - 11, 'all of its code is visible');
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('all text is replaced while two editors show it', async () => {
    const { analysis, cards } = await services();
    const all = ['compute0', 'compute1', 'compute2'];
    const textWith = FUNCTIONS.python;
    const document = await vscode.workspace.openTextDocument({ language: 'python', content: textWith('item') });
    const first = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await cards.collapseAll(first);
    await vscode.commands.executeCommand('workbench.action.splitEditor');
    const second = await until(() => vscode.window.visibleTextEditors.find(({ viewColumn }) => viewColumn === vscode.ViewColumn.Two), 'a second editor');
    await untilCards(second, all);
    await assertSettled(second);
    await second.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), textWith('entry')));
    await analysis.get(document);
    // Restoring the cards of one editor must not cost the other one its cards
    for (const editor of [second, first, second, first]) {
        await vscode.window.showTextDocument(document, editor.viewColumn);
        await untilCards(editor, all, `the cards in column ${editor.viewColumn}`);
        await assertSettled(editor);
        await untilFolded(editor, await blockNamed(document, 'compute1'), 2);
    }
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('reopened files, other tabs, and split editors', async (workbench) => {
    const { cards } = await services();
    let editor = await openExpanded(SAMPLE);
    await cards.collapse(editor, [await blockNamed(editor.document, 'is_ready'), await blockNamed(editor.document, 'Append the order')]);
    const expected = ['Append the order', 'is_ready'];

    // Another tab in the same column
    await open('sample.rs');
    await delay(300);
    editor = await open(SAMPLE);
    await untilCards(editor, expected, 'the cards after returning to the tab');
    await assertSettled(editor);

    // Both editors start with the same cards but are independent of each other
    const first = editor;
    await vscode.commands.executeCommand('workbench.action.splitEditor');
    const second = await until(() => vscode.window.visibleTextEditors.find(({ viewColumn }) => viewColumn === vscode.ViewColumn.Two), 'a second editor');
    await untilCards(second, expected, 'the cards in the second editor');
    await cards.expandAll(second);
    await cards.collapse(second, [await blockNamed(second.document, 'add')]);
    await untilCards(second, ['add'], 'other cards in the second editor');
    await assertSettled(second);
    assert.deepEqual(await cardNames(first), expected, 'the first editor does not change');
    await vscode.window.showTextDocument(first.document, vscode.ViewColumn.One);
    await untilCards(first, expected, 'the cards of the first editor when it gets the focus');
    await assertSettled(first);
    await shootThemes(workbench, 'cards-split', { dark: THEMES.dark });
    await untilFolded(first, await blockNamed(first.document, 'is_ready'), 2);

    await first.edit((edit) => edit.insert(new vscode.Position(0, 0), '\n\n'));
    await until(async () => (await blockNamed(first.document, 'add')).startLine === 12, 'the edit to be analyzed');
    await untilCards(first, expected, 'the cards of the edited editor');
    await untilCards(second, ['add'], 'the cards of the other editor');
    await assertSettled(first);

    // Splitting the editor once more starts over
    await vscode.commands.executeCommand('workbench.action.closeEditorsInOtherGroups');
    await until(() => vscode.window.visibleTextEditors.length === 1, 'the second editor to be closed');
    await vscode.commands.executeCommand('workbench.action.splitEditor');
    const third = await until(() => vscode.window.visibleTextEditors.find(({ viewColumn }) => viewColumn === vscode.ViewColumn.Two), 'another editor');
    await untilCards(third, expected, 'the cards of the editor that was split');
});

cardTest('files that were closed', async () => {
    const { cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'cards_reopened.rs');
    await vscode.workspace.fs.copy(vscode.Uri.joinPath(folder, SAMPLE), uri);
    // Documents that are opened through the API stay open for minutes
    const openFile = async (isBusy = false): Promise<vscode.TextEditor> => {
        const opening = vscode.commands.executeCommand('vscode.open', uri);
        if (isBusy) {
            // Lets the extension learn about the document and its editor at once, i.e. before the blocks are known
            await delay(5);
            const end = Date.now() + 400;
            while (Date.now() < end);
        }
        await opening;
        return until(() => vscode.window.visibleTextEditors.find(({ document }) => document.uri.toString() === uri.toString()), 'the file to be opened');
    };
    const editor = await openFile();
    await cards.collapse(editor, [await blockNamed(editor.document, 'is_ready'), await blockNamed(editor.document, 'Append the order')]);
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    await until(() => editor.document.isClosed, 'the document to be closed');

    // Lines may have been added by other programs in the meantime
    const text = new TextDecoder().decode(await vscode.workspace.fs.readFile(uri));
    await vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(`// A new first line\n${text}`));
    const reopened = await openFile(true);
    await untilCards(reopened, ['Append the order', 'is_ready'], 'the cards after reopening the file');
    await assertSettled(reopened);
    await untilFolded(reopened, await blockNamed(reopened.document, 'is_ready'), 2);
    assert.equal((await blockNamed(reopened.document, 'is_ready')).startLine, 50);

    const renamed = vscode.Uri.joinPath(folder, 'cards_renamed.rs');
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    const edit = new vscode.WorkspaceEdit();
    edit.renameFile(uri, renamed);
    assert.ok(await vscode.workspace.applyEdit(edit));
    await vscode.commands.executeCommand('vscode.open', renamed);
    const other = await until(() => vscode.window.visibleTextEditors.find(({ document }) => document.uri.toString() === renamed.toString()), 'the renamed file');
    await untilCards(other, ['Append the order', 'is_ready'], 'the cards of the renamed file');
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    await vscode.workspace.fs.delete(renamed);
});

cardTest('an open file that is renamed and replaces another open one', async () => {
    const { cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const [uri, other] = [vscode.Uri.joinPath(folder, 'cards_moved.rs'), vscode.Uri.joinPath(folder, 'cards_overwritten.rs')];
    const loop = 'while let Some(order) = orders.pop()';
    const added = `fn drain(orders: &mut Vec<Order>) {\n    ${loop} {\n        order.cancel();\n    }\n}\n\n`;
    for (const collapsed of [['drain', loop, 'is_ready'], []]) {
        for (const file of [uri, other]) {
            await vscode.workspace.fs.copy(vscode.Uri.joinPath(folder, SAMPLE), file, { overwrite: true });
        }
        const replaced = await openExpanded('cards_overwritten.rs');
        await cards.collapse(replaced, [await blockNamed(replaced.document, 'total')]);
        const editor = await openExpanded('cards_moved.rs');
        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), added));
        await cards.collapse(editor, await Promise.all(collapsed.map((name) => blockNamed(editor.document, name))));

        const edit = new vscode.WorkspaceEdit();
        edit.renameFile(uri, other, { overwrite: true });
        assert.ok(await vscode.workspace.applyEdit(edit));
        const isRenamed = ({ document }: vscode.TextEditor): boolean => document.uri.toString() === other.toString() && document.getText().startsWith(added);
        const renamed = await until(() => vscode.window.visibleTextEditors.find(isRenamed), 'the renamed file');
        // One of the blocks is hidden in the card of another one
        await untilCards(renamed, collapsed.filter((name) => name !== loop), 'the cards of the renamed file');
        await assertSettled(renamed);
        assert.equal(cards.isCollapsed(renamed, await blockNamed(renamed.document, loop)), collapsed.includes(loop));
        assert.equal(cards.isCollapsed(renamed, await blockNamed(renamed.document, 'total')), false);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
    }
    await vscode.workspace.fs.delete(other);
});

cardTest('files opened with a syntax error', async () => {
    const { analysis, cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'cards_broken.rs');
    const sample = new TextDecoder().decode(await vscode.workspace.fs.readFile(vscode.Uri.joinPath(folder, SAMPLE)));
    const write = (text: string): Thenable<void> => vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(text));
    // Documents that are opened through the API stay open for minutes
    const show = async (): Promise<vscode.TextEditor> => {
        await vscode.commands.executeCommand('vscode.open', uri);
        const activeEditor = (): vscode.TextEditor | undefined => vscode.window.activeTextEditor;
        const editor = await until(() => (activeEditor()?.document.uri.toString() === uri.toString() ? activeEditor() : undefined), 'the file to be opened');
        await analysis.get(editor.document);
        return editor;
    };
    const showCollapsed = async (): Promise<vscode.TextEditor> => {
        await write(sample);
        const editor = await show();
        await cards.expandAll(editor);
        await cards.collapse(editor, [await blockNamed(editor.document, 'is_ready'), await blockNamed(editor.document, 'Append the order')]);
        return editor;
    };
    const close = async ({ document }: vscode.TextEditor): Promise<void> => {
        await vscode.commands.executeCommand('workbench.action.files.revert');
        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        await until(() => document.isClosed, 'the document to be closed');
    };
    const insert = async ({ document }: vscode.TextEditor, before: string, text: string): Promise<void> => {
        const edit = new vscode.WorkspaceEdit();
        edit.insert(uri, document.positionAt(document.getText().indexOf(before)), text);
        await vscode.workspace.applyEdit(edit);
        await analysis.get(document);
    };
    const cases: readonly { readonly meanwhile: string; readonly act: (editor: vscode.TextEditor) => Promise<unknown>; readonly expected: readonly string[] }[] = [
        { meanwhile: 'doing nothing', act: async () => undefined, expected: ['Append the order', 'is_ready'] },
        {
            meanwhile: 'collapsing another block and closing the file',
            act: async (editor) => {
                await cards.collapse(editor, [await blockNamed(editor.document, 'total')]);
                await close(editor);
            },
            expected: ['Append the order', 'total', 'is_ready'],
        },
        {
            meanwhile: 'splitting the editor',
            act: async () => {
                await vscode.commands.executeCommand('workbench.action.splitEditor');
                await until(() => vscode.window.activeTextEditor?.viewColumn === vscode.ViewColumn.Two, 'a second editor');
            },
            expected: ['Append the order', 'is_ready'],
        },
        { meanwhile: 'expanding all blocks', act: async (editor) => cards.expandAll(editor), expected: [] },
        {
            meanwhile: 'moving the cursor into the hidden block',
            act: async (editor) => {
                const cursor = editor.document.positionAt(editor.document.getText().indexOf('order.is_paid() &&'));
                editor.selection = new vscode.Selection(cursor, cursor);
            },
            expected: ['Append the order'],
        },
        { meanwhile: 'editing the hidden block', act: async (editor) => insert(editor, 'order.is_paid() &&', '!order.is_new() && '), expected: ['Append the order'] },
    ];
    for (const { meanwhile, act, expected } of cases) {
        await close(await showCollapsed());
        await write(sample.replace('fn is_ready', '/* TODO\nfn is_ready'));
        const broken = await show();
        await untilCards(broken, ['Append the order'], 'the cards above the error');
        await act(broken);
        const editor = await show();
        await assertSettled(editor);
        const { active } = editor.selection;
        await insert(editor, '\nfn is_ready', ' */');
        await untilCards(editor, expected, `the cards after ${meanwhile}`);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), expected, `the cards after ${meanwhile}`);
        assert.ok(editor.selection.active.isEqual(active), `the cursor must not move after ${meanwhile}`);
        await close(editor);
    }

    // An error in a card, for example because of replacing text in the whole file, is not saved
    const changed = await showCollapsed();
    await insert(changed, 'order.is_paid() &&', '/* ');
    await untilCards(changed, ['Append the order'], 'the card with the error to disappear');
    await close(changed);
    const restored = await show();
    await untilCards(restored, ['Append the order', 'is_ready'], 'the cards without the error');
    await close(restored);
    await vscode.workspace.fs.delete(uri);
});

cardTest('unfolding a card right before the file is closed', async () => {
    const { analysis, cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'cards_closed.rs');
    await vscode.workspace.fs.copy(vscode.Uri.joinPath(folder, SAMPLE), uri);
    const show = async (): Promise<vscode.TextEditor> => {
        await vscode.commands.executeCommand('vscode.open', uri);
        const editor = await until(() => vscode.window.visibleTextEditors.find(({ document }) => document.uri.toString() === uri.toString()), 'the file to be opened');
        await analysis.get(editor.document);
        return editor;
    };
    for (let round = 1; round <= 5; round++) {
        const editor = await show();
        const append = await blockNamed(editor.document, 'Append the order');
        await cards.collapse(editor, [append, await blockNamed(editor.document, 'is_ready')]);
        await assertSettled(editor);
        await vscode.commands.executeCommand('editor.unfold', { selectionLines: [append.startLine] });
        await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
        await until(() => editor.document.isClosed, 'the document to be closed');
        const reopened = await show();
        await untilCards(reopened, ['is_ready'], `the cards of the reopened file in round ${round}`);
        await assertSettled(reopened);
        assert.deepEqual(await cardNames(reopened), ['is_ready']);
        await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
        await until(() => reopened.document.isClosed, 'the document to be closed again');
    }
    await vscode.workspace.fs.delete(uri);
});

cardTest('a syntax error that comes and goes in a card', async () => {
    const { analysis, cards } = await services();
    const functionNamed = (name: string): string => `def ${name}(items):\n    print(items)\n${'    items.pop()\n'.repeat(6)}    return items\n`;
    const document = await vscode.workspace.openTextDocument({ language: 'python', content: ['one', 'two', 'three'].map(functionNamed).join('\n\n') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await cards.collapse(editor, [await blockNamed(document, 'two')]);
    await assertSettled(editor);
    const before = await blockNamed(document, 'two');
    const line = before.startLine + 4;
    const change = async (range: vscode.Range, text: string): Promise<void> => {
        const edit = new vscode.WorkspaceEdit();
        edit.replace(document.uri, range, text);
        assert.ok(await vscode.workspace.applyEdit(edit));
        await analysis.get(document);
        await assertSettled(editor);
    };
    // A string that is not closed is not part of the function anymore
    await change(new vscode.Range(line, 0, line, 0), 'text = """\n');
    assert.equal((await blockNamed(document, 'two')).endLine, line - 1);
    await change(new vscode.Range(line, 0, line + 1, 0), '');
    assert.equal((await blockNamed(document, 'two')).endLine, before.endLine);
    assert.deepEqual(await cardNames(editor), ['two']);
    await untilFolded(editor, before, 2);
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('a function that grows when a bracket is removed', async () => {
    const { analysis, cards } = await services();
    const functionNamed = (name: string): string => `/// Computes ${name}.\nfn ${name}() {\n    if ready() {\n        go();\n        go();\n    }\n    stop();\n    wait();\n}\n`;
    for (const collapse of [(editor: vscode.TextEditor) => cards.collapseAll(editor), () => vscode.commands.executeCommand('editor.foldAll')]) {
        const document = await vscode.workspace.openTextDocument({ language: 'rust', content: ['one', 'two', 'three'].map(functionNamed).join('\n') });
        const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        const complete = await blockNamed(document, 'two');
        const bracket = complete.startLine + 4;
        await editor.edit((edit) => edit.insert(new vscode.Position(bracket, 0), '    }\n'));
        assert.equal((await blockNamed(document, 'two')).endLine, bracket + 2);
        await assertSettled(editor);
        await collapse(editor);
        await untilCards(editor, ['one', 'two', 'three']);
        await assertSettled(editor);

        const edit = new vscode.WorkspaceEdit();
        edit.delete(document.uri, new vscode.Range(bracket, 0, bracket + 1, 0));
        assert.ok(await vscode.workspace.applyEdit(edit));
        await analysis.get(document);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), ['one', 'two', 'three']);
        await untilFolded(editor, complete, 2);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    }
});

cardTest('folds of code that turns out to be a function', async (workbench) => {
    const { analysis } = await services();
    // Too small for all functions
    await workbench.send('Emulation.setDeviceMetricsOverride', { width: 1280, height: 270, deviceScaleFactor: 1, mobile: false });
    const functionNamed = (name: string, added = ''): string =>
        `def ${name}(items):\n    """Computes ${name}."""\n    for item in items:\n        print(item)\n${added}    if items:\n        print(name)\n        items.pop()\n    return items\n`;
    const content = (added: string): string => [functionNamed('one', added), functionNamed('two', added), functionNamed('three'), functionNamed('four')].join('\n');
    // The strings that are not closed end at the next documentation, so that code and text have changed places
    const document = await vscode.workspace.openTextDocument({ language: 'python', content: content('text = """\n') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    assert.equal((await analysis.get(document))?.blocks.some(({ symbolName }) => symbolName === 'two'), false);
    await assertSettled(editor);
    await vscode.commands.executeCommand('editor.foldAll');
    await assertSettled(editor);

    const edit = new vscode.WorkspaceEdit();
    edit.replace(document.uri, new vscode.Range(0, 0, document.lineCount, 0), content(''));
    assert.ok(await vscode.workspace.applyEdit(edit));
    await analysis.get(document);
    // VS Code does not accept the fold of the card at first
    await delay(1500);
    await assertSettled(editor);
    assert.deepEqual((await cardNames(editor)).slice(0, 2), ['one', 'two']);
    await untilFolded(editor, await blockNamed(document, 'two'), 2);
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('unfolding a card while another one is being collapsed', async () => {
    const { cards } = await services();
    for (const pause of [0, 100, 200]) {
        const editor = await openExpanded(SAMPLE);
        const { document } = editor;
        const append = await blockNamed(document, 'Append the order');
        await cards.collapse(editor, [append, await blockNamed(document, 'is_ready')]);
        await assertSettled(editor);
        const collapsing = cards.collapse(editor, [await blockNamed(document, 'total')]);
        await delay(pause);
        await vscode.commands.executeCommand('editor.unfold', { selectionLines: [append.startLine] });
        await collapsing;
        await untilCards(editor, ['total', 'is_ready'], `the cards after unfolding one ${pause} ms later`);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), ['total', 'is_ready']);
    }
});

/** Functions of a hundred lines each, so that only one of them is in view at a time. */
function longFunctions(names: readonly string[]): string {
    const body = Array.from({ length: 100 }, (_, index) => `    step_${index}();`).join('\n');
    return names.map((name) => `/// Computes ${name}.\n/// Takes a while.\n/// Is never cached.\nfn ${name}() {\n${body}\n}\n`).join('\n');
}

async function typeText(text: string): Promise<void> {
    for (const character of text) {
        await vscode.commands.executeCommand('type', { text: character });
        await delay(60);
    }
}

cardTest('collapsing all blocks after some were unfolded out of view', async () => {
    const { cards } = await services();
    const names = ['one', 'two', 'three', 'four'];
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: longFunctions(names) });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await cards.collapse(editor, [await blockNamed(document, 'one'), await blockNamed(document, 'four')]);
    await untilCards(editor, ['one', 'four']);
    const { startLine } = await blockNamed(document, 'four');
    editor.selection = new vscode.Selection(startLine, 5, startLine, 5);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.InCenter);
    await until(() => !visibleLines(editor).includes(0), 'the first function to be out of view');
    await assertSettled(editor);
    await vscode.commands.executeCommand('editor.unfoldAll');
    await until(async () => !(await cardNames(editor)).includes('four'), 'the function in view to be expanded');
    await cards.collapseAll(editor);
    await untilCards(editor, names);
    await assertSettled(editor);
    assert.deepEqual(await cardNames(editor), names);
    assert.ok(names.length * 3 > visibleLines(editor).length, 'nothing but the cards is visible');
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('typing into a card that was unfolded out of view', async () => {
    const { analysis, cards } = await services();
    for (const names of [['three'], ['one', 'three'], ['one', 'two', 'three', 'four']]) {
        const document = await vscode.workspace.openTextDocument({ language: 'rust', content: longFunctions(['one', 'two', 'three', 'four']) });
        const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        const blocks = await Promise.all(names.map((name) => blockNamed(document, name)));
        await cards.collapse(editor, blocks);
        await untilCards(editor, names);
        editor.revealRange(new vscode.Range(0, 0, 0, 0), vscode.TextEditorRevealType.AtTop);
        await assertSettled(editor);
        await vscode.commands.executeCommand('editor.unfoldAll');
        await assertSettled(editor);

        const line = (await blockNamed(document, 'three')).startLine + 50;
        editor.selection = new vscode.Selection(line, 0, line, 0);
        editor.revealRange(editor.selection, vscode.TextEditorRevealType.InCenter);
        await typeText('abc');
        await analysis.get(document);
        await assertSettled(editor);
        await typeText('def');
        assert.equal(document.lineAt(line).text.slice(0, 6), 'abcdef', `the text must stay together after unfolding ${names.join()}`);
        assert.ok(!(await cardNames(editor)).includes('three'));
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    }
});

cardTest('typing into a collapsed block that is open since its file was rewritten', async () => {
    const { analysis, cards } = await services();
    const text = (step: string): string =>
        ['one', 'two', 'three'].map((name) => `/// Computes ${name}.\nfn ${name}() {\n    ${step}();\n    for item in ${name} {\n        a(item);\n        b(item);\n    }\n}\n`).join('\n');
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: text('start') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    // The loops inside of the functions are collapsed as well
    await cards.collapseAll(editor);
    await untilCards(editor, ['one', 'two', 'three']);
    await assertSettled(editor);
    await editor.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), text('begin')));
    const line = document.getText().split('\n').findIndex((candidate) => candidate.includes('in one')) + 1;
    editor.selection = new vscode.Selection(line, 16, line, 16);
    await typeText('abc');
    await analysis.get(document);
    await delay(500);
    await assertSettled(editor);
    assert.deepEqual([editor.selection.active.line, editor.selection.active.character], [line, 19], 'the cursor stays where the text was typed');
    await typeText('def');
    assert.equal(document.lineAt(line).text, '        a(item);abcdef');
    await untilCards(editor, ['two', 'three']);
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('returning to a tab scrolled below a card taller than the editor', async () => {
    const { cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'cards_tall.rs');
    await vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(longFunctions(['one', 'two', 'three'])));
    let editor = await open('cards_tall.rs');
    await cards.collapse(editor, [await blockNamed(editor.document, 'one')]);
    const line = (await blockNamed(editor.document, 'two')).startLine + 30;
    editor.selection = new vscode.Selection(line, 4, line, 4);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.AtTop);
    await assertSettled(editor);
    const top = visibleLines(editor)[0];
    assert.ok(top !== undefined && top > 100, 'the card must be out of view');
    await open('sample.rs');
    await delay(300);
    editor = await open('cards_tall.rs');
    await delay(500);
    await assertSettled(editor);
    assert.deepEqual(await cardNames(editor), ['one']);
    assert.equal(visibleLines(editor)[0], top, 'the scroll position is kept');
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    await vscode.workspace.fs.delete(uri);
});

cardTest('typing line breaks right after returning to a tab', async () => {
    const { analysis, cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'cards_returned.rs');
    const names = ['one', 'two', 'three', 'four', 'five'];
    const loop = '    for item in items {\n        sum += item;\n        print(sum);\n    }\n';
    const content = names.map((name) => `/// Computes ${name}.\nfn ${name}(items: &[u32]) {\n${'    step();\n'.repeat(20)}${loop}}\n`).join('\n');
    await vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(content));
    const show = async (path: vscode.Uri): Promise<vscode.TextEditor> => {
        await vscode.commands.executeCommand('vscode.open', path, { viewColumn: vscode.ViewColumn.One, preview: false });
        return until(() => vscode.window.visibleTextEditors.find(({ document }) => document.uri.toString() === path.toString()), 'the file to be opened');
    };
    let editor = await show(uri);
    const { document } = editor;
    const loops = ((await analysis.get(document))?.blocks ?? []).filter(({ kind }) => kind === 'LOOP');
    await cards.collapse(editor, loops);
    let line = (await blockNamed(document, 'three')).startLine + 6;
    editor.selection = new vscode.Selection(line, 11, line, 11);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.InCenter);
    await assertSettled(editor);
    for (const pause of [50, 100, 150, 200]) {
        await show(vscode.Uri.joinPath(folder, 'sample.rs'));
        await delay(300);
        editor = await show(uri);
        await delay(pause);
        // Meanwhile, VS Code does not know the folds of the new lines
        for (let count = 0; count < 2; count++) {
            await vscode.commands.executeCommand('type', { text: '\n' });
            await delay(30);
        }
        line += 2;
        await analysis.get(document);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), loops.map(({ summary }) => summary), `only loops are cards after typing ${pause} ms later`);
        assert.deepEqual([editor.selection.active.line, editor.selection.active.character], [line, 4], `the cursor after typing ${pause} ms later`);
    }
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    await vscode.workspace.fs.delete(uri);
});

cardTest('typing into a file that was just rewritten', async (workbench) => {
    const { analysis, cards } = await services();
    // Much shorter lines make VS Code report almost all of them as hidden for a while
    const text = (call: string): string => ['one', 'two', 'three', 'four'].map((name) => `/// Computes ${name}.\nfn ${name}() {\n${`    ${call}\n`.repeat(12)}}\n`).join('\n');
    for (const pause of [270, 320]) {
        const document = await vscode.workspace.openTextDocument({ language: 'rust', content: text(`record_the_progress(started, finished, "${'message '.repeat(8)}");`) });
        const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        await cards.collapse(editor, [await blockNamed(document, 'one'), await blockNamed(document, 'four')]);
        await assertSettled(editor);
        const rewritten = text('go();');
        await editor.edit((edit) => edit.replace(new vscode.Range(1, 0, document.lineCount, 0), rewritten.slice(rewritten.indexOf('\n') + 1)));
        await delay(pause);
        const line = 21;
        const { x, y } = await workbench.evaluate<{ x: number; y: number }>(`(() => {
            const editor = document.querySelector('.editor-group-container .monaco-editor');
            const number = [...editor.querySelectorAll('.line-numbers')].find(({ textContent }) => textContent === '${line + 1}');
            return { x: editor.querySelector('.view-lines').getBoundingClientRect().left + 300, y: number.getBoundingClientRect().top + 8 };
        })()`);
        await workbench.click(x, y);
        await until(() => editor.selection.active.line === line, 'the cursor to be on the line');
        for (const character of 'abcdefghijkl') {
            await workbench.send('Input.insertText', { text: character });
            await delay(80);
        }
        await analysis.get(document);
        await assertSettled(editor);
        assert.equal(document.getText(), rewritten.split('\n').with(line, '    go();abcdefghijkl').join('\n'), `the text must stay together after ${pause} ms`);
        assert.deepEqual(await cardNames(editor), ['one', 'four']);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    }
});

cardTest('unfolding all code after cards were edited', async () => {
    const { analysis, cards } = await services();
    const toFunction = (name: string, steps: number): string =>
        `/// Computes ${name}.\nfn ${name}() {\n${'    step();\n'.repeat(steps)}    for item in ${name} {\n        a(item);\n        b(item);\n    }\n}\n`;
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: ['one', 'two', 'three'].map((name) => toFunction(name, name === 'one' ? 5 : 60)).join('\n') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await cards.collapseAll(editor);
    await untilCards(editor, ['one', 'two', 'three']);
    const edit = new vscode.WorkspaceEdit();
    for (const name of ['one', 'two']) {
        const { startLine } = await blockNamed(document, name);
        edit.replace(document.uri, new vscode.Range(startLine + 3, 4, startLine + 3, 8), 'jump');
    }
    assert.ok(await vscode.workspace.applyEdit(edit));
    await analysis.get(document);
    // Unfolding reveals the cards one after the other, because the first one is out of view
    const { startLine } = await blockNamed(document, 'two');
    editor.selection = new vscode.Selection(startLine + 1, 5, startLine + 1, 5);
    await delay(1000);
    await vscode.commands.executeCommand('editorScroll', { to: 'down', by: 'wrappedLine', value: 3, revealCursor: false });
    await until(() => visibleLines(editor)[0] === startLine, 'the first function to be out of view');
    await assertSettled(editor);
    await vscode.commands.executeCommand('editor.unfoldAll');
    await until(async () => !(await cardNames(editor)).includes('two'), 'the function in view to be expanded');
    await delay(1000);
    await assertSettled(editor);
    editor.revealRange(new vscode.Range(0, 0, 0, 0), vscode.TextEditorRevealType.AtTop);
    await until(() => visibleLines(editor)[0] === 0, 'the first function to be in view');
    await assertSettled(editor);
    assert.equal(visibleLines(editor).filter((line) => line < 30).length, 30, 'the loops inside of the functions are unfolded as well');
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('unfolding a card whose first row is out of view', async (workbench) => {
    await withSettings({ 'semanticUnderstanding.cards.maxSummaryLines': 4, 'editor.stickyScroll.enabled': false }, async () => {
        const { cards } = await services();
        const document = await vscode.workspace.openTextDocument({ language: 'rust', content: longFunctions(['one', 'two', 'three']) });
        const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        const two = await blockNamed(document, 'two');
        await cards.collapse(editor, [two]);
        await untilFolded(editor, two, 4);
        editor.revealRange(new vscode.Range(two.startLine + 1, 0, two.startLine + 1, 0), vscode.TextEditorRevealType.AtTop);
        await until(() => visibleLines(editor)[0] === two.startLine + 1, 'the first row to be out of view');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), ['two']);
        assert.equal((await paintedRows(workbench)).length, 3);

        await vscode.commands.executeCommand('editor.unfold', { selectionLines: [two.startLine + 3] });
        await untilCards(editor, [], 'the card to be expanded by the user');
        await assertSettled(editor);
        assert.deepEqual(await paintedRows(workbench), []);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    });
});

cardTest('files opened at a line inside of a card', async () => {
    const { cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const names = ['one', 'two', 'three', 'four'];
    const show = async (path: string, line = 0): Promise<vscode.TextEditor> => {
        const uri = vscode.Uri.joinPath(folder, path);
        // What a click on a search result or a compiler error does. Documents opened through the API stay open for minutes
        await vscode.commands.executeCommand('vscode.open', uri, { viewColumn: vscode.ViewColumn.One, preview: false, selection: new vscode.Range(line, 4, line, 4) });
        return until(() => vscode.window.visibleTextEditors.find(({ document }) => document.uri.toString() === uri.toString()), 'the file to be opened');
    };
    for (const situation of ['closed', 'hidden', 'changed', 'visible'] as const) {
        const path = `cards_opened_${situation}.rs`;
        const uri = vscode.Uri.joinPath(folder, path);
        const write = (text: string): Thenable<void> => vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(text));
        await write(longFunctions(names));
        const before = await show(path);
        await blockNamed(before.document, 'three');
        await cards.collapseAll(before);
        await untilCards(before, names);
        await assertSettled(before);
        if (situation === 'closed') {
            await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
            await until(() => before.document.isClosed, 'the document to be closed');
        } else if (situation !== 'visible') {
            await show('sample.rs');
            await delay(300);
        }
        if (situation === 'changed') {
            await write(`// A new first line\n${longFunctions(names)}`);
            await until(() => before.document.lineAt(0).text.includes('new'), 'the change to be noticed');
        }
        const line = 260;
        const editor = await show(path, line);
        await untilCards(editor, ['one', 'two', 'four'], `the other cards of a file that was ${situation}`);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), ['one', 'two', 'four']);
        assert.deepEqual([editor.selection.active.line, editor.selection.active.character], [line, 4], `the cursor in a file that was ${situation}`);
        // As for all folds, VS Code does not always scroll to the line it has unfolded
        editor.revealRange(editor.selection);
        await until(() => visibleLines(editor).includes(line), `the line to be visible in a file that was ${situation}`);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
        await vscode.workspace.fs.delete(uri);
    }
});

cardTest('folding a block that is a card in another editor', async () => {
    const { cards } = await services();
    const document = await vscode.workspace.openTextDocument({ language: 'python', content: FUNCTIONS.python('item') });
    const first = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await vscode.commands.executeCommand('workbench.action.splitEditor');
    const second = await until(() => vscode.window.visibleTextEditors.find(({ viewColumn }) => viewColumn === vscode.ViewColumn.Two), 'a second editor');
    await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    const block = await blockNamed(document, 'compute1');
    await cards.collapse(first, [block]);
    await untilCards(first, ['compute1']);
    await vscode.window.showTextDocument(document, vscode.ViewColumn.Two);
    await assertSettled(second);
    assert.deepEqual(await cardNames(second), []);
    // The innermost fold offered at this line is that of the card
    second.selection = new vscode.Selection(block.endLine, 4, block.endLine, 4);
    await vscode.commands.executeCommand('editor.fold');
    await untilCards(second, ['compute1'], 'the block to become a card');
    await untilFolded(second, block, 2);
    await assertSettled(second);
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('all text is replaced while two editors show it, with cards out of view', async () => {
    const { analysis, cards } = await services();
    const names = ['one', 'two', 'three', 'four'];
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: longFunctions(names) });
    const first = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await cards.collapse(first, [await blockNamed(document, 'one'), await blockNamed(document, 'four')]);
    await vscode.commands.executeCommand('workbench.action.splitEditor');
    const second = await until(() => vscode.window.visibleTextEditors.find(({ viewColumn }) => viewColumn === vscode.ViewColumn.Two), 'a second editor');
    await untilCards(second, ['one', 'four']);
    for (const editor of [first, second]) {
        editor.revealRange(new vscode.Range(0, 0, 0, 0), vscode.TextEditorRevealType.AtTop);
    }
    await assertSettled(second);
    await second.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), longFunctions(names).replaceAll('step', 'task')));
    await analysis.get(document);
    for (const editor of [second, first, second, first]) {
        await vscode.window.showTextDocument(document, editor.viewColumn);
        await delay(1200);
        await assertSettled(editor);
    }
    for (const editor of [first, second]) {
        await vscode.window.showTextDocument(document, editor.viewColumn);
        const { startLine } = await blockNamed(document, 'four');
        editor.revealRange(new vscode.Range(startLine, 0, startLine, 0), vscode.TextEditorRevealType.AtTop);
        await until(() => visibleLines(editor).includes(startLine), 'the last function to be in view');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), ['one', 'four'], `the cards in column ${editor.viewColumn}`);
        assert.ok(!visibleLines(editor).includes(startLine + 50), `the code of the card must be hidden in column ${editor.viewColumn}`);
    }
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

/** Five short functions, with as many additional lines in each as given. */
function shortFunctions(lengths: Readonly<Record<string, number>>, item: string): string {
    const toText = ([name, length]: readonly [string, number]): string =>
        `/// Computes ${name}.\npub fn ${name}(items: &[u32]) -> u32 {\n    let mut sum = 0;\n${'    sum += 1;\n'.repeat(length)}    for ${item} in items {\n        sum += ${item};\n        print(sum);\n    }\n    sum\n}\n`;
    return Object.entries(lengths).map(toText).join('\n');
}

for (const [situation, change, isOnDisk] of [
    ['tab', 'rewritten', false],
    ['tab', 'rewritten', true],
    ['tab', 'reordered', true],
    ['closed', 'rewritten', false],
    ['visible', 'reordered', true],
] as const) {
    // As done by coding agents or `git checkout`
    cardTest(`${situation === 'visible' ? 'a visible file' : `a file shown again (${situation})`} is ${change} ${isOnDisk ? 'on disk' : 'in the editor'}`, async () => {
        const { analysis, cards } = await services();
        const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
        assert.ok(folder);
        const uri = vscode.Uri.joinPath(folder, 'cards_replaced.rs');
        const write = (text: string): Thenable<void> => vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(text));
        const show = async (): Promise<vscode.TextEditor> => {
            await vscode.commands.executeCommand('vscode.open', uri, { viewColumn: vscode.ViewColumn.One, preview: false });
            return until(() => vscode.window.visibleTextEditors.find(({ document }) => document.uri.toString() === uri.toString()), 'the file to be opened');
        };
        const lengths = { alpha: 0, beta: 1, gamma: 2, delta: 0, epsilon: 1 };
        const { alpha, ...others } = lengths;
        await write(shortFunctions(lengths, 'item'));
        let editor = await show();
        await analysis.get(editor.document);
        await cards.collapseAll(editor);
        await untilCards(editor, Object.keys(lengths));
        await assertSettled(editor);
        if (situation === 'closed') {
            const { document } = editor;
            await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
            await until(() => document.isClosed, 'the document to be closed');
        } else if (situation === 'tab') {
            await open('sample.rs');
            await delay(500);
        }
        editor = await show();
        await delay(50);

        const { document } = editor;
        const text = change === 'reordered' ? shortFunctions({ ...others, alpha }, 'item') : shortFunctions({ alpha: 3, beta: 1, gamma: 1, delta: 1, epsilon: 1 }, 'x');
        if (isOnDisk) {
            await write(text);
        } else {
            await editor.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), text));
        }
        await until(() => document.getText() === text, 'the new text');
        await analysis.get(document);
        await delay(1500);
        await assertSettled(editor);
        const names = change === 'reordered' ? Object.keys({ ...others, alpha }) : Object.keys(lengths);
        for (const name of names) {
            await untilFolded(editor, await blockNamed(document, name), 2);
        }
        assert.deepEqual(await cardNames(editor), names);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
        await vscode.workspace.fs.delete(uri);
    });
}

cardTest('turning to another file while the cards of a rewritten one are restored', async () => {
    const { analysis, cards } = await services();
    const lengths = { alpha: 0, beta: 1, gamma: 2 };
    const show = async (column: vscode.ViewColumn): Promise<vscode.TextEditor> => {
        const document = await vscode.workspace.openTextDocument({ language: 'rust', content: shortFunctions(lengths, 'item') });
        const editor = await vscode.window.showTextDocument(document, column);
        await blockNamed(document, 'alpha');
        await cards.collapseAll(editor);
        await untilCards(editor, Object.keys(lengths));
        await assertSettled(editor);
        return editor;
    };
    const other = await show(vscode.ViewColumn.Two);
    const rewritten = await show(vscode.ViewColumn.One);
    const { document } = rewritten;
    await rewritten.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), shortFunctions({ gamma: 2, beta: 1, alpha: 0 }, 'item')));
    await analysis.get(document);
    await vscode.window.showTextDocument(other.document, vscode.ViewColumn.Two);
    await delay(1200);
    await assertSettled(other);
    assert.deepEqual(await cardNames(other), Object.keys(lengths), 'the cards of the other file');
    await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    await untilCards(rewritten, ['gamma', 'beta', 'alpha'], 'the cards of the rewritten file');
    await assertSettled(rewritten);
    for (const name of ['gamma', 'beta', 'alpha']) {
        await untilFolded(rewritten, await blockNamed(document, name), 2);
    }
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
    await vscode.window.showTextDocument(other.document, vscode.ViewColumn.Two);
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('clicking into code whose card was lost while another editor had the focus', async (workbench) => {
    const { analysis, cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'cards_inactive.rs');
    const write = (text: string): Thenable<void> => vscode.workspace.fs.writeFile(uri, new TextEncoder().encode(text));
    await write(shortFunctions({ alpha: 0, beta: 1, gamma: 2 }, 'item'));
    const editor = await open('cards_inactive.rs');
    const { document } = editor;
    await analysis.get(document);
    await cards.collapseAll(editor);
    await untilCards(editor, ['alpha', 'beta', 'gamma']);
    await vscode.window.showTextDocument(vscode.Uri.joinPath(folder, 'sample.rs'), { viewColumn: vscode.ViewColumn.Two });
    await write(shortFunctions({ beta: 1, gamma: 2, alpha: 0 }, 'item'));
    await until(() => document.lineAt(0).text.includes('beta'), 'the new text');
    await analysis.get(document);
    // VS Code drops folds together with their lines, and they can only be restored in the active editor
    const line = (await blockNamed(document, 'gamma')).startLine + 3;
    await until(() => visibleLines(editor).includes(line), 'the code to be visible');
    await assertSettled(editor);

    const { x, y } = await workbench.evaluate<{ x: number; y: number }>(`(() => {
        const editor = document.querySelector('.editor-group-container .monaco-editor');
        const number = [...editor.querySelectorAll('.line-numbers')].find(({ textContent }) => textContent === '${line + 1}');
        return { x: editor.querySelector('.view-lines').getBoundingClientRect().left + 5, y: number.getBoundingClientRect().top + 8 };
    })()`);
    await workbench.click(x, y);
    await until(() => vscode.window.activeTextEditor === editor, 'the editor to have the focus');
    await untilCards(editor, ['beta', 'for item in items', 'alpha'], 'the other cards, including the one inside of the function');
    await assertSettled(editor);
    assert.equal(editor.selection.active.line, line);
    await typeText('abc');
    assert.ok(document.lineAt(line).text.includes('abc'));
    await vscode.commands.executeCommand('workbench.action.files.revert');
    await vscode.workspace.fs.delete(uri);
});

cardTest('other extensions offering folds', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const add = await blockNamed(document, 'add');
    await cards.collapse(editor, [add]);
    await untilFolded(editor, add, 2);

    // Language servers register late, fold the comment above a function, and possibly something else on the same lines
    const line = add.startLine;
    const providers = [
        vscode.languages.registerFoldingRangeProvider({ language: 'rust' }, {
            provideFoldingRanges: () => [new vscode.FoldingRange(line, line + 2, vscode.FoldingRangeKind.Comment), new vscode.FoldingRange(line + 3, add.endLine)],
        }),
        vscode.languages.registerFoldingRangeProvider({ language: 'rust' }, {
            provideFoldingRanges: () => [new vscode.FoldingRange(line + 1, line + 2), new vscode.FoldingRange(line, line + 1)],
        }),
    ];
    try {
        await delay(1200);
        await untilCards(editor, ['add'], 'the card in spite of other folds');
        await assertSettled(editor);
        await untilFolded(editor, add, 2);

        await vscode.commands.executeCommand('editor.unfold', { selectionLines: [line + 1] });
        await untilCards(editor, [], 'the card to be expanded by the user');
        await assertSettled(editor);
        await cards.collapseAll(editor);
        await cards.expand(editor, cards.collapsedBlocks(editor).filter(({ kind }) => kind === 'IMPL'));
        await untilCards(editor, ['Backlog', 'add', 'fn total(...)', 'export_orders_between', 'is_ready', 'tests'].map((name) => (name === 'fn total(...)' ? 'total' : name)));
        await untilFolded(editor, add, 2);
        await assertSettled(editor);

        await cards.expandAll(editor);
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [line + 3], levels: 1 });
        await untilCards(editor, ['add'], 'the card after folding the body with the fold of another extension');
        await assertSettled(editor);
        await untilFolded(editor, add, 2);
        await cards.expand(editor, [add]);
        assert.deepEqual(await cardNames(editor), []);
        assert.ok(visibleLines(editor).includes(add.startLine + 6), 'no other fold remains');
        await assertSettled(editor);
    } finally {
        providers.forEach((provider) => provider.dispose());
    }
});

cardTest('folds of other extensions that end before the block', async () => {
    const { cards } = await services();
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, 'branches.rs');
    const text = [
        'fn resolve(base: &Path) -> &Path {',
        '    let directory = if base.is_file() {',
        '        base.parent().unwrap()',
        '    } else {',
        '        base',
        '    };',
        '    // Oversized frames never reach the parser',
        '    if directory.is_large() {',
        '        reject();',
        '    } else {',
        '        parse();',
        '    }',
        '    // @step: Finish',
        '    // Writes the result',
        '    write(directory);',
        '    // @end',
        '    directory',
        '}',
        '',
    ].join('\n');
    await vscode.workspace.fs.writeFile(uri, Buffer.from(text));
    const editor = await openExpanded('branches.rs');
    const range = (start: number, end: number): vscode.FoldingRange => new vscode.FoldingRange(start, end);
    const folds = [range(0, 16), range(1, 2), range(3, 4), range(7, 8), range(9, 10), range(12, 13)];
    const expected = [
        [1, 'if base.is_file()'],
        [7, 'Oversized frames never reach the parser'],
        [12, 'Finish'],
    ] as const;
    for (const [line, card] of expected) {
        // Language servers register late, so that their folds have precedence until a card needs the line
        const provider = vscode.languages.registerFoldingRangeProvider({ language: 'rust' }, { provideFoldingRanges: () => folds });
        try {
            await delay(1200);
            await vscode.commands.executeCommand('editor.fold', { selectionLines: [line], levels: 1 });
            await untilCards(editor, [card], `the card after folding line ${line}`);
            await assertSettled(editor);
            const [block] = cards.collapsedBlocks(editor);
            assert.ok(block);
            await untilFolded(editor, block, 1);
            await cards.expand(editor, [block]);
            await untilCards(editor, []);
            await assertSettled(editor);
            assert.equal(visibleLines(editor).filter((visible) => visible < 18).length, 18, 'no other fold remains');
        } finally {
            provider.dispose();
        }
    }
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    await vscode.workspace.fs.delete(uri);
});

/** Opens a new Rust file for which another extension offers `folds`, which have precedence as with a language server. */
async function withForeignFolds(
    name: string,
    lines: readonly string[],
    folds: readonly (readonly [number, number, vscode.FoldingRangeKind?])[],
    body: (editor: vscode.TextEditor) => Promise<void>,
): Promise<void> {
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri;
    assert.ok(folder);
    const uri = vscode.Uri.joinPath(folder, name);
    await vscode.workspace.fs.writeFile(uri, Buffer.from(lines.join('\n')));
    const editor = await openExpanded(name);
    const provider = vscode.languages.registerFoldingRangeProvider(
        { language: 'rust', pattern: `**/${name}` },
        { provideFoldingRanges: () => folds.map(([start, end, kind]) => new vscode.FoldingRange(start, end, kind)) },
    );
    try {
        await delay(1200);
        await body(editor);
    } finally {
        provider.dispose();
        await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
        await vscode.workspace.fs.delete(uri);
    }
}

/** Folds the range starting on `line` like a click on its arrow. */
async function foldAt(line: number): Promise<void> {
    await vscode.commands.executeCommand('editor.fold', { selectionLines: [line], levels: 1 });
}

const STEPS = [
    'fn run() {',
    '    // @step: First',
    '    // Reads it',
    '    let a = read();',
    '    check(a);',
    '    // @end',
    '',
    '    // @step: Second',
    '    // Writes it',
    '    write(a);',
    '    close(a);',
    '    // @end',
    '}',
    '',
];

cardTest('folding all comments leaves the code visible', async () => {
    const { Comment } = vscode.FoldingRangeKind;
    await withForeignFolds('steps_folded.rs', STEPS, [[0, 11], [1, 2, Comment], [7, 8, Comment]], async (editor) => {
        await vscode.commands.executeCommand('editor.foldAllBlockComments');
        await until(() => !visibleLines(editor).includes(8), 'the comments to be folded');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        assert.deepEqual(visibleLines(editor).slice(0, 11), [0, 1, 3, 4, 5, 6, 7, 9, 10, 11, 12]);

        // Unfolding one of them does not turn the other one into a card
        await vscode.commands.executeCommand('editor.unfold', { selectionLines: [1] });
        await until(() => visibleLines(editor).includes(2), 'the first comment');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        await vscode.commands.executeCommand('editor.unfoldAll');
        await until(() => visibleLines(editor).includes(8), 'the second comment');
        await assertSettled(editor);
        await foldAt(1);
        await untilCards(editor, ['First'], 'the arrow of a single step still collapses it');
    });
});

cardTest('folds inside of a call are left alone', async () => {
    const lines = [
        'fn run() {',
        '    let task = spawn(async move {',
        '        // Shared by all',
        '        // of the requests',
        '        let config = Config {',
        '            a: 1,',
        '            b: 2,',
        '        };',
        '        send(config);',
        '    });',
        '    task.join();',
        '}',
        '',
    ];
    await withForeignFolds('callback.rs', lines, [[0, 10], [1, 8], [2, 3], [4, 6]], async (editor) => {
        for (const [line, hidden] of [
            [2, 3],
            [4, 5],
        ] as const) {
            await foldAt(line);
            await until(() => !visibleLines(editor).includes(hidden), 'the lines to be folded');
            await assertSettled(editor);
            assert.deepEqual(await cardNames(editor), []);
            assert.ok(!visibleLines(editor).includes(hidden));
        }
    });
});

const BRANCHES = [
    'fn run(a: bool) {',
    '    start(); // Unless it runs already',
    '    // or is about to',
    '    if a {',
    '        one();',
    '        two();',
    '    } else {',
    '        three();',
    '    }',
    '}',
    '',
];

cardTest('a fold stays as it is if the card cannot take its place', async () => {
    // The first one crosses the block with its comment, and VS Code prefers it because it starts earlier
    await withForeignFolds('impossible.rs', BRANCHES, [[0, 8], [1, 2], [3, 5]], async (editor) => {
        await foldAt(3);
        await until(() => !visibleLines(editor).includes(5), 'the branch to be folded');
        await delay(3000);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        assert.deepEqual(visibleLines(editor), [0, 1, 2, 3, 6, 7, 8, 9, 10], 'the branch stays folded');
    });
});

cardTest('folding and unfolding a branch at once', async () => {
    await withForeignFolds('hasty.rs', BRANCHES, [[0, 8], [3, 5]], async (editor) => {
        for (const pause of [0, 40, 80, 150, 250]) {
            await foldAt(3);
            await delay(pause);
            await vscode.commands.executeCommand('editor.unfold', { selectionLines: [3], levels: 1 });
            await delay(600);
            await assertSettled(editor);
            const names = await cardNames(editor);
            // Later on, the card is already there, whose fold starts on another line
            if (names.length === 0) {
                assert.equal(visibleLines(editor).length, BRANCHES.length, `all lines are visible after ${pause} ms`);
            }
            await expandAll(editor);
            await assertSettled(editor);
        }
        // A cursor in the other branch does not keep the block open
        editor.selection = new vscode.Selection(7, 0, 7, 0);
        await foldAt(3);
        await untilCards(editor, ['or is about to']);
    });
});

cardTest('a function whose first statement is folded as well', async () => {
    const lines = ['fn run(a: bool) {', '    if a {', '        one();', '        two();', '    }', '}', '', 'fn other() {}', ''];
    // Like most language servers, this one leaves the closing brackets visible
    await withForeignFolds('nested_folds.rs', lines, [[0, 4], [1, 3]], async (editor) => {
        await foldAt(1);
        await untilCards(editor, ['if a']);
        await assertSettled(editor);
        await vscode.commands.executeCommand('editor.unfold', { selectionLines: [1], levels: 1 });
        await untilCards(editor, [], 'the card to be expanded at the first attempt');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
    });
    await withForeignFolds('nested_folds.rs', lines, [[0, 4], [1, 3]], async (editor) => {
        await foldAt(0);
        await untilCards(editor, ['run'], 'the card of the function');
        await assertSettled(editor);
        await untilFolded(editor, await blockNamed(editor.document, 'run'), 2);
    });
});

/** Clicks the arrow next to `line` in the leftmost editor with the mouse. */
async function clickArrow(workbench: Workbench, line: number): Promise<void> {
    const { x, y } = await until(
        () =>
            workbench.evaluate<{ x: number; y: number } | null>(`(() => {
                const left = (element) => element.getBoundingClientRect().x;
                const [editor] = [...document.querySelectorAll('.editor-instance')].sort((a, b) => left(a) - left(b));
                const row = [...editor.querySelectorAll('.margin-view-overlays > div')]
                    .find((element) => element.querySelector('.line-numbers')?.textContent.trim() === '${line + 1}');
                const arrow = row?.querySelector('[class*="codicon-folding"]')?.getBoundingClientRect();
                return arrow === undefined ? null : { x: arrow.x + arrow.width / 2, y: arrow.y + arrow.height / 2 };
            })()`),
        `the arrow on line ${line}`,
    );
    await workbench.click(x, y);
}

/** Three `if` statements with descriptions of two lines, on whose code lines only the first branch can be folded. */
const DESCRIBED = [
    'fn run() {',
    ...['a', 'b', 'c'].flatMap((name) => [
        `    // Explains ${name}`,
        '    // in two lines',
        `    if ${name} {`,
        '        one();',
        '        two();',
        '    } else {',
        '        three();',
        '    }',
    ]),
    '}',
    '',
];
const DESCRIBED_FOLDS = [[0, 24], [3, 5], [11, 13], [19, 21]] as const;

cardTest('several arrows clicked in a row', async (workbench) => {
    for (const pause of [150, 400]) {
        await withForeignFolds('quick.rs', DESCRIBED, DESCRIBED_FOLDS, async (editor) => {
            for (const line of [3, 11, 19]) {
                await clickArrow(workbench, line);
                await delay(pause);
            }
            await untilCards(editor, ['Explains a', 'Explains b', 'Explains c'], `all cards after clicks every ${pause} ms`);
            await assertSettled(editor);
        });
    }
});

cardTest('arrows clicked in an editor without the focus', async (workbench) => {
    await withForeignFolds('unfocused.rs', DESCRIBED, DESCRIBED_FOLDS, async (editor) => {
        const { document } = editor;
        await vscode.window.showTextDocument(await vscode.workspace.openTextDocument({ content: 'text' }), vscode.ViewColumn.Two);
        await delay(500);
        for (const line of [3, 11]) {
            await clickArrow(workbench, line);
            await delay(500);
        }
        const focused = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        await untilCards(focused, ['Explains a', 'Explains b'], 'the cards once the editor has the focus');
        await assertSettled(focused);
        await vscode.window.showTextDocument(vscode.window.visibleTextEditors.find(({ viewColumn }) => viewColumn === 2)?.document ?? document, 2);
        await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
        await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    });
});

cardTest('a cursor below the block does not keep it open', async (workbench) => {
    const lines = ['fn run(a: bool) {', '    start();', '    if a {', '        one();', '        two();', '    } else {', '        three();', '    }', '    end();', '}', '', ''];
    for (const cursor of [6, 7, 8]) {
        await withForeignFolds('cursor.rs', lines, [[0, 8], [2, 4]], async (editor) => {
            editor.selection = new vscode.Selection(cursor, 0, cursor, 0);
            await delay(300);
            await clickArrow(workbench, 2);
            await untilCards(editor, ['if a'], `the card with the cursor on line ${cursor}`);
            await assertSettled(editor);
        });
    }
    for (const cursor of [9, 10]) {
        await withForeignFolds('cursor.rs', lines, [[0, 8], [2, 4]], async (editor) => {
            editor.selection = new vscode.Selection(cursor, 0, cursor, 0);
            await delay(300);
            await clickArrow(workbench, 0);
            await untilCards(editor, ['run'], `the card of the function with the cursor on line ${cursor}`);
            await assertSettled(editor);
        });
    }
});

cardTest('folding all comments of documented functions', async () => {
    const { Comment } = vscode.FoldingRangeKind;
    const lines = ['a', 'b', 'c'].flatMap((name) => [
        `/// Does ${name}`,
        '/// in two lines',
        `fn ${name}() {`,
        ...(name === 'b' ? ['    // @step: Only', '    // With a text', '    one();', '    // @end'] : ['    one();', '    two();']),
        '}',
        '',
    ]);
    const folds = [[0, 1, Comment], [2, 4], [7, 8, Comment], [9, 13], [10, 11, Comment], [16, 17, Comment], [18, 20]] as const;
    await withForeignFolds('documented.rs', lines, folds, async (editor) => {
        await vscode.commands.executeCommand('editor.foldAllBlockComments');
        await until(() => !visibleLines(editor).includes(17), 'the comments to be folded');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        assert.ok(visibleLines(editor).includes(12), 'the code of the step');
        // A folded comment stays one when a card needs its fold to have precedence
        await foldAt(18);
        await untilCards(editor, ['c']);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), ['c']);
        assert.ok(!visibleLines(editor).includes(1) && visibleLines(editor).includes(3), 'only the comment is folded');
    });
});

cardTest('ranges folded by hand are left alone', async () => {
    await withForeignFolds('manual.rs', BRANCHES, [[0, 8], [3, 5]], async (editor) => {
        editor.selection = new vscode.Selection(3, 0, 4, 5);
        await vscode.commands.executeCommand('editor.createFoldingRangeFromSelection');
        await until(() => !visibleLines(editor).includes(4), 'the range to be folded');
        await delay(2500);
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        assert.deepEqual(visibleLines(editor), [0, 1, 2, 3, 5, 6, 7, 8, 9, 10]);
        await vscode.commands.executeCommand('editor.removeManualFoldingRanges');
    });
});

cardTest('rapid changes come to rest', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    const add = await blockNamed(document, 'add');
    for (let round = 0; round < 6; round++) {
        void vscode.commands.executeCommand('editor.foldAll');
        await delay(round * 40);
        void vscode.commands.executeCommand('editor.unfoldAll');
        await delay(round * 25);
        void vscode.commands.executeCommand('editor.fold', { selectionLines: [add.startLine], levels: 1 });
        void cards.collapseAll(editor);
        void cards.expandAll(editor);
    }
    await delay(2000);
    await assertSettled(editor);
    await cards.collapseAll(editor);
    await untilCards(editor, ['Backlog', 'Backlog', 'export_orders_between', 'is_ready', 'tests']);
    await assertSettled(editor);
    await expandAll(editor);
    await assertSettled(editor);
    assert.equal(visibleLines(editor).filter((line) => line < 30).length, 30);
});

cardTest('the scroll position is kept', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    editor.selection = new vscode.Selection(0, 3, 0, 3);
    editor.revealRange(new vscode.Range(40, 0, 40, 0), vscode.TextEditorRevealType.AtTop);
    await until(() => (visibleLines(editor)[0] ?? 0) > 20, 'the editor to scroll');
    const [top] = visibleLines(editor);
    const ready = await blockNamed(editor.document, 'is_ready');
    await cards.collapse(editor, [ready]);
    await untilFolded(editor, ready, 2);
    assert.equal(visibleLines(editor)[0], top);
    assert.deepEqual([editor.selection.active.line, editor.selection.active.character], [0, 3]);
    await assertSettled(editor);
    assert.equal(visibleLines(editor)[0], top);
    await cards.expand(editor, [ready]);
    assert.equal(visibleLines(editor)[0], top);
    await vscode.commands.executeCommand('workbench.action.focusFirstEditorGroup');
    await cards.collapse(editor, [ready, await blockNamed(editor.document, 'add')]);
    await cards.expandAll(editor);
    await untilCards(editor, []);
    assert.deepEqual([editor.selection.active.line, editor.selection.active.character], [0, 3]);
});

cardTest('another editor has the focus', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const ready = await blockNamed(editor.document, 'is_ready');
    // The input of the debug console is an editor, too. VS Code applies folding commands to it now.
    await vscode.commands.executeCommand('workbench.debug.action.focusRepl');
    await delay(500);
    await cards.collapse(editor, [ready]);
    assert.equal(cards.isCollapsed(editor, ready), true);
    await vscode.window.showTextDocument(editor.document, vscode.ViewColumn.One);
    await untilCards(editor, ['is_ready'], 'the card when the editor has the focus');
    await assertSettled(editor);
    await vscode.commands.executeCommand('workbench.action.closePanel');
});

cardTest('text selected by others', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const ready = await blockNamed(editor.document, 'is_ready');
    await cards.collapse(editor, [ready]);
    editor.selection = new vscode.Selection(ready.startLine, 3, ready.startLine, 3);
    await delay(300);
    assert.deepEqual(await cardNames(editor), ['is_ready'], 'the name of the function is visible on its card');
    editor.selection = new vscode.Selection(ready.startLine, 3, ready.startLine, 8);
    await untilCards(editor, [], 'the card to expand for a search result');
});

cardTest('editors that do not scroll beyond the last line', async () => {
    await withSettings({ 'editor.scrollBeyondLastLine': false }, async () => {
        const { cards } = await services();
        const editor = await openExpanded('sample.rs');
        const validate = await blockNamed(editor.document, 'validate');
        await cards.collapse(editor, [validate]);
        assert.deepEqual(await cardNames(editor), ['validate']);
        await until(() => visibleLines(editor).length <= 3, 'the visible lines to be known');
        await cards.expand(editor, [validate]);
        assert.deepEqual(await cardNames(editor), []);
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [0], levels: 1 });
        await vscode.commands.executeCommand('vscode.executeHoverProvider', editor.document.uri, new vscode.Position(0, 5));
        await untilCards(editor, ['validate'], 'the fold to be noticed when the mouse moves');
    });
});

cardTest('an editor that becomes smaller', async (workbench) => {
    const editor = await openExpanded('editing/orders.py');
    const { document } = editor;
    const last = ((await (await services()).analysis.get(document))?.blocks ?? []).at(-1);
    assert.ok(last !== undefined && last.endLine >= document.lineCount - 2, 'the last block must reach to the end of the file');
    const resize = async (height: number): Promise<void> => {
        await workbench.send('Emulation.setDeviceMetricsOverride', { width: 1280, height, deviceScaleFactor: 1, mobile: false });
        await delay(250);
    };
    const lastLines = new Set<number | undefined>();
    for (let height = 640; height > 440; height -= 19) {
        await resize(800);
        assert.ok(visibleLines(editor).includes(last.endLine), 'the whole file must fit into a large window');
        await resize(height);
        await assertSettled(editor);
        lastLines.add(visibleLines(editor).at(-1));
        assert.deepEqual(await cardNames(editor), [], `an editor showing the lines ${visibleLines(editor).join()}`);
        assert.equal(visibleLines(editor)[0], 0, 'the scroll position is kept');
    }
    assert.ok(lastLines.has(last.startLine), `one of the sizes must cut off the last block: ${[...lastLines].join()}`);

    // The same lines are visible when the block is folded
    await resize(800);
    await vscode.commands.executeCommand('editor.fold', { selectionLines: [last.startLine], levels: 1 });
    await untilCards(editor, [last.symbolName ?? last.summary], 'the fold at the end of the file to become a card');
    assert.equal(visibleLines(editor)[0], 0, 'the scroll position is kept');
});

cardTest('folding all code at the end of a file', async () => {
    const { cards } = await services();
    const names = ['one', 'two', 'three', 'four', 'five', 'six', 'seven', 'eight'];
    const document = await vscode.workspace.openTextDocument({ language: 'python', content: names.map((name) => `def ${name}(items):\n    """Computes ${name}."""\n${'    step()\n'.repeat(12)}`).join('\n') });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    const last = await blockNamed(document, 'eight');
    editor.selection = new vscode.Selection(last.startLine + 5, 0, last.startLine + 5, 0);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.InCenter);
    await assertSettled(editor);
    await vscode.commands.executeCommand('editor.foldAll');
    await untilCards(editor, names);
    await assertSettled(editor);
    await untilFolded(editor, last, 2);
    await cards.expand(editor, [last]);
    await assertSettled(editor);
    editor.revealRange(new vscode.Range(last.endLine, 0, last.endLine, 0));
    await until(() => visibleLines(editor).includes(last.startLine + 5), 'the code of the last function to be visible');
    await vscode.commands.executeCommand('workbench.action.revertAndCloseActiveEditor');
});

cardTest('hover', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    await cards.collapseAll(editor);
    const hoverText = async (line: number): Promise<string> => {
        const hovers = await vscode.commands.executeCommand<vscode.Hover[]>('vscode.executeHoverProvider', document.uri, new vscode.Position(line, 0));
        return hovers.flatMap(({ contents }) => contents.map((content) => (typeof content === 'string' ? content : content.value))).join('\n');
    };
    const text = await hoverText((await blockNamed(document, 'export_orders_between')).startLine);
    assert.match(text, /\*\*\\\[FN\\\] Exports all orders/);
    assert.match(text, /Lines 42–48 \(7 lines\)/);
    assert.match(text, /`#\[tracing::instrument\]` `#\[deprecated\]`/);
    assert.match(text, /command:semanticUnderstanding\.toggleBlock\?/);
    assert.equal(await hoverText(0), '');

    const row = await until(async () => (await paintedRows(workbench)).find((candidate) => textOf(candidate).includes('export_orders')), 'the card');
    await workbench.hover(row.x + 200, row.y + 8);
    const find = `[...document.querySelectorAll('.monaco-hover-content a')].find((link) => link.textContent.includes('Expand'))`;
    await until(() => workbench.evaluate<boolean>(`${find} !== undefined`), 'the hover to appear');
    await delay(300);
    report(`shot  ${await workbench.screenshot('cards-hover')}`);
    const { x, y } = await workbench.evaluate<{ x: number; y: number }>(`(({ x, y }) => ({ x: x + 5, y: y + 5 }))(${find}.getBoundingClientRect())`);
    await workbench.hover(x, y);
    await workbench.click(x, y);
    await untilCards(editor, ['Backlog', 'Backlog', 'is_ready', 'tests'], 'the card to expand');
});

cardTest('settings and states', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    const { document } = editor;
    await cards.collapseAll(editor);
    await cards.expand(editor, cards.collapsedBlocks(editor).filter(({ kind, summary }) => kind === 'IMPL' || summary === 'mod tests'));
    const add = await blockNamed(document, 'add');
    await withSettings({ 'semanticUnderstanding.cards.maxSummaryLines': 3, 'semanticUnderstanding.cards.annotations': 'text' }, async () => {
        await until(() => visibleLines(editor).includes(add.startLine + 2), 'a third row');
        await assertSettled(editor);
        await untilFolded(editor, add, 3);
        const texts = (await paintedRows(workbench)).map(textOf);
        assert.ok(texts.includes('Orders without items are rejected because they could never be shipped.'), texts.join('\n'));
        assert.ok(texts.some((text) => text.includes('#[must_use]')));
        await shootThemes(workbench, 'cards-long', { light: THEMES.light });
    });
    await until(() => !visibleLines(editor).includes(add.startLine + 2), 'two rows again');
    await assertSettled(editor);

    const total = await blockNamed(document, 'total');
    cards.setBusy(document, total, true);
    cards.setDimmed(editor, ({ symbolName }) => symbolName !== 'add');
    await withSettings({ 'semanticUnderstanding.cards.accentColors': { typeAndImpl: '#C2388F' }, 'editor.fontSize': 16, 'editor.lineHeight': 26 }, async () => {
        await delay(500);
        const rows = await paintedRows(workbench);
        assert.ok(rows.every(({ height }) => Math.abs(height - 26) < 0.05));
        assert.ok(rows.some(({ image }) => image.includes('class="busy"')));
        assert.ok(rows.some(({ image }) => image.includes('opacity=".4"') || image.includes('opacity="0.4"')));
        await shootThemes(workbench, 'cards-states', { dark: THEMES.dark });
    });
    cards.setBusy(document, total, false);
    cards.setDimmed(editor, undefined);
    await until(async () => (await paintedRows(workbench)).every(({ image }) => !image.includes('busy') && !image.includes('opacity="0.4"')), 'the normal state');
});

cardTest('wrapped lines', async (workbench) => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    await withSettings({ 'editor.wordWrap': 'wordWrapColumn', 'editor.wordWrapColumn': 72 }, async () => {
        await cards.collapse(editor, [await blockNamed(editor.document, 'export_orders_between'), await blockNamed(editor.document, 'add')]);
        await until(async () => (await paintedRows(workbench)).length === 4, 'the cards');
        const distance = async (): Promise<number> => {
            const [, , first, second] = await paintedRows(workbench);
            return first && second ? Math.round((second.y - first.y) / first.height) : 0;
        };
        await until(async () => (await distance()) === 2, 'the first row to be wrapped').catch(async () => assert.equal(await distance(), 2));
        // The empty line in between looks like a part of the card
        const fillers = await workbench.evaluate<number>(`[...document.querySelectorAll('.editor-instance .view-line span')].filter((span) => {
            const style = getComputedStyle(span, '::after');
            return style.backgroundImage.startsWith('url("data:image/svg') && parseFloat(style.top) === parseFloat(style.height) && parseFloat(style.width) > 300;
        }).length`);
        assert.equal(fillers, 2);
        await delay(300);
        report(`shot  ${await workbench.screenshot('cards-wrapped')}`);
        await assertSettled(editor);
    });
});

cardTest('changing the language and the indentation', async (workbench) => {
    const { cards } = await services();
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: 'fn a() {\n\tif x {\n\t\ty();\n\t\tz();\n\t}\n}\n\nfn b() {\n    c();\n}\n' });
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    editor.options = { tabSize: 2 };
    await cards.collapse(editor, [await blockNamed(document, 'if x'), await blockNamed(document, 'b')]);
    await until(async () => (await paintedRows(workbench)).length === 3, 'the cards');
    const indentation = async (): Promise<number> => {
        const [inner, outer] = await paintedRows(workbench);
        return inner && outer ? inner.x - outer.x : 0;
    };
    const narrow = await indentation();
    assert.ok(narrow > 10);
    editor.options = { tabSize: 8 };
    await until(async () => Math.abs((await indentation()) - 4 * narrow) < 0.5, 'the card to be indented like the code');

    const changed = await vscode.languages.setTextDocumentLanguage(document, 'plaintext');
    await until(async () => (await paintedRows(workbench)).length === 0, 'the cards to disappear');
    await vscode.languages.setTextDocumentLanguage(changed, 'rust');
    await blockNamed(document, 'b');
    await cards.collapseAll(editor);
    await until(async () => (await paintedRows(workbench)).length === 4, 'cards for the language');
});

cardTest('settings that prevent folding', async () => {
    const { cards } = await services();
    const editor = await openExpanded(SAMPLE);
    await withSettings({ 'editor.foldingStrategy': 'indentation' }, async () => {
        void vscode.commands.executeCommand('semanticUnderstanding.collapseAll');
        await delay(500);
        assert.deepEqual(await cardNames(editor), []);
        await vscode.commands.executeCommand('notifications.clearAll');
        await vscode.commands.executeCommand('editor.foldAll');
        await assertSettled(editor);
        assert.deepEqual(await cardNames(editor), []);
        await vscode.commands.executeCommand('editor.unfoldAll');
    });
    await cards.collapseAll(editor);
    assert.equal((await cardNames(editor)).length, 5);
});

cardTest('large files', async (workbench) => {
    const { analysis, cards } = await services();
    const body = Array.from({ length: 7 }, (_, line) => `    step_${line}();`).join('\n');
    const functions = Array.from({ length: 500 }, (_, index) => `/// Does step ${index}.\npub fn run_${index}(input: &str) {\n${body}\n}\n`);
    const document = await vscode.workspace.openTextDocument({ language: 'rust', content: functions.join('') });
    assert.ok(document.lineCount >= 5000);
    const editor = await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
    assert.equal((await analysis.get(document))?.blocks.length, 500);
    await delay(500);
    const measure = async (action: () => Thenable<unknown>): Promise<number> => {
        const start = Date.now();
        await action();
        return Date.now() - start;
    };
    const collapsing = await measure(() => cards.collapseAll(editor));
    assert.equal((await cardNames(editor)).length, 500);
    await until(async () => (await paintedRows(workbench)).length >= 30, 'the first cards');
    editor.revealRange(new vscode.Range(4000, 0, 4000, 0), vscode.TextEditorRevealType.AtTop);
    const isPainted = async (): Promise<boolean> => (await paintedRows(workbench)).some((row) => textOf(row).includes('Does step 400.'));
    const scrolling = await measure(() => until(isPainted, 'the cards after scrolling'));
    await delay(300);
    await workbench.screenshot('cards-large');
    const editing = await measure(async () => {
        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// first\n'));
        await analysis.get(document);
    });
    assert.equal((await cardNames(editor)).length, 500);
    const toggling = await measure(async () => cards.expand(editor, [await blockNamed(document, 'run_401')]));
    const expanding = await measure(() => cards.expandAll(editor));
    report(`      collapse ${collapsing} ms, scroll ${scrolling} ms, edit ${editing} ms, toggle ${toggling} ms, expand ${expanding} ms`);
    assert.ok(collapsing < 3000 && scrolling < 1500 && editing < 1500 && toggling < 1000 && expanding < 2000);
    await assertSettled(editor);
});

for (const [language, file, outermost, theme] of [
    ['Java', 'cards.java', ['OrderService'], { dark: THEMES.dark }],
    ['Kotlin', 'cards.kt', ['OrderRow', 'OrderListViewModel'], { light: THEMES.light }],
    ['C++', 'cards.cpp', ['BlockingQueue', '#ifdef WITH_STATISTICS', 'orders'], { dark: THEMES.dark }],
    ['Python', 'cards.py', ['Order', 'list_orders'], { light: THEMES.light }],
    ['TypeScript', 'cards.tsx', ['Order', 'OrderTable', 'load'], { dark: THEMES.dark }],
] as const) {
    cardTest(`sample in ${language}`, async (workbench) => {
        const { cards } = await services();
        const editor = await openExpanded(file);
        await cards.collapseAll(editor);
        await untilCards(editor, outermost);
        await assertSettled(editor);
        // Blocks one level deeper
        const outer = cards.collapsedBlocks(editor);
        await cards.expand(editor, outer);
        await assertSettled(editor);
        const inner = cards.collapsedBlocks(editor);
        assert.ok(inner.length > 0 && inner.every(({ startLine, endLine }) => outer.some((block) => block.startLine <= startLine && endLine <= block.endLine)));
        for (const block of inner) {
            assert.ok(!visibleLines(editor).includes(block.endLine), `${block.summary} must be folded`);
        }
        const rows = await paintedRows(workbench);
        assert.deepEqual(
            inner.filter((block) => !rows.some((row) => textOf(row).includes(block.symbolName ?? block.summary))).map(({ summary }) => summary),
            [],
            'all blocks have a card',
        );
        await shootThemes(workbench, file.replace('.', '-'), theme);

        await vscode.commands.executeCommand('editor.unfoldAll');
        await untilCards(editor, [], 'all cards to be unfolded');
        await vscode.commands.executeCommand('editor.foldAll');
        await untilCards(editor, outermost, 'the outermost blocks after folding all code');
        await assertSettled(editor);
        await cards.expandAll(editor);
        assert.deepEqual(await cardNames(editor), []);
    });
}
