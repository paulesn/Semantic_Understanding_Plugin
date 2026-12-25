import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import type { CardService } from '../../../src/services.ts';
import { assertOrder, assertUndone, blockIn, openAnalyzed, positionOf, putCursor, run, services, textAtCursor, untilNotified } from './editingSupport.ts';
import { screenshot, test, until, visibleLines } from './harness.ts';

const RUST = 'editing/orders.rs';
const PYTHON = 'editing/orders.py';
const TSX = 'editing/Orders.tsx';
const REPORT = 'editing/report.py';

/** Summaries of the blocks shown as cards from top to bottom. */
function collapsedIn(cards: CardService, editor: vscode.TextEditor): string[] {
    return cards
        .collapsedBlocks(editor)
        .toSorted((a, b) => a.startLine - b.startLine)
        .map(({ summary }) => summary);
}

function isHidden(editor: vscode.TextEditor, text: string): boolean {
    return !editor.document.getText().includes(text) || !visibleLines(editor).includes(positionOf(editor, text).line);
}

test('editing: writes a new description in the form of the language', async () => {
    const cases = [
        { file: RUST, at: 'self.price == 0', expected: 'impl Order {\n    /// |\n    pub fn is_free(&self) -> bool {' },
        { file: RUST, at: 'pub items', expected: '\n/// |\npub struct Order {' },
        { file: RUST, at: 'sum += order.price', expected: '\n    // |\n    for order in open {' },
        { file: PYTHON, at: 'return self.price == 0', expected: '    def is_free(self):\n        """|"""\n        return self.price == 0' },
        { file: PYTHON, at: 'class Order', expected: 'class Order:\n    """|"""\n    def is_free(self):' },
        { file: PYTHON, at: 'result += order.price', expected: '\n    # |\n    for order in open_orders:' },
        { file: TSX, at: '<li>', expected: '/**\n * |\n */' },
        { file: TSX, at: 'orders.filter', expected: 'export function Orders({ orders }: Props) {\n    // |\n    const open = useMemo(() => {' },
        { file: TSX, at: '<Empty', expected: '            <h1>Orders</h1>\n            {/* | */}\n            {open.length === 0 && (' },
        { file: TSX, at: '<Row key', expected: '            <ul>\n                {/* | */}\n                {open.map((order) => (' },
    ];
    for (const { file, at, expected } of cases) {
        const editor = await openAnalyzed(file);
        const original = editor.document.getText();
        putCursor(editor, at);
        await run('editDescription');
        assert.equal(textAtCursor(editor), expected, `${file}: ${at}`);
        await vscode.commands.executeCommand('type', { text: 'Written' });
        await blockIn(editor, 'Written');
        await vscode.commands.executeCommand('undo');
        await assertUndone(editor, original);
    }
});

test('editing: jumps to the end of an existing summary', async () => {
    const cases = [
        { file: RUST, summary: 'Totals all open orders.', expected: '/// Totals all open orders.|' },
        { file: RUST, summary: 'Add up the prices', expected: '    // @step: Add up the prices|' },
        { file: PYTHON, summary: 'Return the label printed on the parcel.', expected: '        """Return the label printed on the parcel.|"""' },
        { file: TSX, summary: 'Lists all open orders.', expected: '/** Lists all open orders.| */' },
    ];
    for (const { file, summary, expected } of cases) {
        const editor = await openAnalyzed(file);
        const { startLine, endLine } = await blockIn(editor, summary);
        await run('editDescription', { uri: editor.document.uri.toString(), startLine, endLine });
        assert.equal(textAtCursor(editor, 0, 0), expected);
        assert.equal(editor.document.isDirty, false);
    }
});

test('editing: marks an outdated description as accurate', async () => {
    const { analysis } = await services();
    const editor = await openAnalyzed(RUST);
    const edited = positionOf(editor, 'order.price > 0');
    await editor.edit((edit) => edit.insert(edited, 'order.is_open() && '));
    const summary = 'Skip empty orders';
    assert.equal((await blockIn(editor, summary)).freshness, 'STALE');
    putCursor(editor, 'order.is_open()');
    await run('markAccurate');
    assert.equal((await blockIn(editor, summary)).freshness, 'FRESH');
    assert.ok(analysis.peek(editor.document)?.blocks.some((block) => block.freshness === 'STALE'), 'only the block at the cursor is marked');

    const { startLine, endLine } = await blockIn(editor, 'struct Order');
    await run('markAccurate', { uri: editor.document.uri, startLine, endLine });
    await untilNotified('no description');
});

test('editing: collects the selected lines', async () => {
    const cases = [
        {
            file: RUST,
            from: 'let mut sum',
            to: ';\n    // @step(validation)',
            expected: '    // @step: Sum|\n    let mut sum = 0;\n    // @end\n    // @step(validation): Skip empty orders',
        },
        { file: PYTHON, from: 'return self.price', to: '\n\n    def label', expected: '        # @step: Sum|\n        return self.price == 0\n        # @end\n' },
        {
            file: TSX,
            from: '<h1>',
            to: '            {open.length',
            expected: '            {/* @step: Sum| */}\n            <h1>Orders</h1>\n            {/* @end */}\n            {open.length === 0 && (',
        },
        { file: TSX, from: 'const label', to: '    return <li>', expected: '    // @step: Sum|\n    const label = `${order.items.length} items`;\n    // @end\n    return <li>{label}</li>;' },
    ];
    for (const { file, from, to, expected } of cases) {
        const editor = await openAnalyzed(file);
        const original = editor.document.getText();
        editor.selection = new vscode.Selection(positionOf(editor, from), positionOf(editor, to));
        // The context menu passes the file to the command
        await run('collect', editor.document.uri);
        await vscode.commands.executeCommand('type', { text: 'Sum' });
        assert.equal(textAtCursor(editor, 0, 3), expected);
        await blockIn(editor, 'Sum');
        await vscode.commands.executeCommand('undo');
        await assertUndone(editor, original);
    }
});

test('editing: collects the directives for the selected lines as well', async () => {
    const cases = [
        { file: RUST, code: '    let mut sum = 0;', directive: '    // noinspection RsUnusedMut', opening: '    // @step: |' },
        { file: TSX, code: '            <h1>Orders</h1>', directive: '            {/* prettier-ignore */}', opening: '            {/* @step: | */}' },
    ];
    for (const { file, code, directive, opening } of cases) {
        const editor = await openAnalyzed(file);
        const original = editor.document.getText();
        const start = positionOf(editor, code);
        assert.ok(await editor.edit((edit) => edit.insert(start, `${directive}\n`)));
        editor.selection = new vscode.Selection(positionOf(editor, code), positionOf(editor, code).translate(0, code.length));
        await run('collect');
        assert.equal(textAtCursor(editor, 0, 2), [opening, directive, code].join('\n'));
        await vscode.commands.executeCommand('undo');
        await assertUndone(editor, original);
    }
});

test('editing: collecting needs a selection of complete code', async () => {
    const editor = await openAnalyzed(RUST);
    const original = editor.document.getText();
    putCursor(editor, 'let mut sum');
    await run('collect');
    await untilNotified('Select the lines');
    assert.equal(editor.document.getText(), original);
});

test('editing: refuses comments that would become part of a string, break a statement, or describe other code', async () => {
    const editor = await openAnalyzed(REPORT);
    const original = editor.document.getText();
    const reasons = [
        ['item.price', 'a backslash joins the block'],
        ['item.name', 'inside of a string'],
        ['order.name', 'shares its first line'],
    ] as const;
    for (const [at, reason] of reasons) {
        putCursor(editor, at);
        await run('editDescription');
        await untilNotified(reason);
    }
    editor.selection = new vscode.Selection(positionOf(editor, 'total = base'), positionOf(editor, '\n        sum'));
    await run('collect');
    await untilNotified('joined by a backslash');
    assert.equal(editor.document.getText(), original);
});

test('editing: moves blocks up and down', async () => {
    const cases = [
        { file: RUST, at: 'let open', down: ['Add up the prices', 'Skip empty orders'], up: ['Skip empty orders', 'let mut sum'] },
        { file: RUST, at: 'self.price == 0', down: ['pub fn label', 'pub fn is_free'], up: undefined },
        { file: RUST, at: 'self.items.len()', down: undefined, up: ['pub fn label', 'pub fn is_free'] },
        { file: PYTHON, at: 'open_orders = ', down: ['Add up the prices', 'Skip empty orders'], up: ['Skip empty orders', 'result = 0'] },
        { file: PYTHON, at: 'return self.price == 0', down: ['def label', 'def is_free'], up: undefined },
        { file: TSX, at: '<Empty', down: ['open.map', 'open.length === 0'], up: ['open.length === 0', '<h1>'] },
        { file: TSX, at: '<li>', down: undefined, up: ['function Row', 'Lists all open orders', 'function Orders'] },
    ] as const;
    for (const { file, at, ...expected } of cases) {
        for (const direction of ['up', 'down'] as const) {
            const editor = await openAnalyzed(file);
            const original = editor.document.getText();
            putCursor(editor, at);
            await run(direction === 'up' ? 'moveBlockUp' : 'moveBlockDown');
            const order = expected[direction];
            if (order === undefined) {
                await untilNotified(direction === 'up' ? 'already the first' : 'already the last');
                assert.equal(editor.document.getText(), original, `${file}: ${at} ${direction}`);
                continue;
            }
            const offsets = order.map((text) => editor.document.offsetAt(positionOf(editor, text)));
            assert.deepEqual(offsets, offsets.toSorted((a, b) => a - b), `${file}: ${at} ${direction}\n${editor.document.getText()}`);
            await until(() => editor.selection.active.isEqual(positionOf(editor, at)), 'the cursor to move along');
            await assertUndone(editor, original);
        }
    }
});

test('editing: repeated moves follow each other', async () => {
    const editor = await openAnalyzed(RUST);
    putCursor(editor, '// @step: Add');
    // Holding the key down does not wait for the previous command
    await Promise.all([run('moveBlockUp'), run('moveBlockUp')]);
    assert.match(editor.document.getText(), /u64 \{\n {4}\/\/ @step: Add up[^@]*@end\n {4}let mut sum = 0;\n\n {4}\/\/ @step\(validation\)/);
    assert.equal(textAtCursor(editor, 0, 0), '    |// @step: Add up the prices');
});

test('editing: keeps Windows line breaks', async () => {
    const editor = await openAnalyzed(RUST);
    await editor.edit((edit) => edit.setEndOfLine(vscode.EndOfLine.CRLF));
    const original = editor.document.getText();
    const assertLineBreaks = (): void => assert.equal(editor.document.getText().replaceAll('\r\n', '').search(/[\r\n]/), -1, 'only CRLF is used');
    putCursor(editor, 'let open');
    await run('moveBlockDown');
    assert.ok(editor.document.getText().includes('    // @end\r\n\r\n    // @step(validation): Skip empty orders\r\n'));
    assertLineBreaks();
    await assertUndone(editor, original);

    putCursor(editor, 'pub items');
    await run('editDescription');
    assert.equal(textAtCursor(editor), '\n/// |\npub struct Order {');
    assertLineBreaks();
    await assertUndone(editor, original);

    editor.selection = new vscode.Selection(positionOf(editor, 'let mut sum'), positionOf(editor, '    // @step(validation)'));
    await run('collect');
    assert.equal(textAtCursor(editor, 0, 2), '    // @step: |\n    let mut sum = 0;\n    // @end');
    assertLineBreaks();
    await assertUndone(editor, original);
});

test('editing: collapsed cards stay collapsed when blocks are moved', async () => {
    const { cards } = await services();
    const steps = [
        { summary: 'Skip empty orders', code: 'Skip empty orders', hidden: 'order.price > 0' },
        { summary: 'Add up the prices', code: 'Add up the prices', hidden: 'for order in open' },
    ] as const;
    const expressions = [
        { summary: '{open.length === 0 && <Empty>}', code: 'open.length === 0', hidden: '<Empty />' },
        { summary: '{open.map(…)}', code: 'open.map', hidden: '<Row key' },
    ] as const;
    for (const { file, blocks } of [{ file: RUST, blocks: steps }, { file: PYTHON, blocks: steps }, { file: TSX, blocks: expressions }]) {
        const editor = await openAnalyzed(file);
        const original = editor.document.getText();
        const summaries: readonly string[] = blocks.map(({ summary }) => summary);
        for (const summary of summaries) {
            await cards.collapse(editor, [await blockIn(editor, summary)]);
        }
        assert.deepEqual(collapsedIn(cards, editor), summaries);

        const { startLine, endLine } = await blockIn(editor, blocks[0].summary);
        await run('moveBlockDown', { uri: editor.document.uri.toString(), startLine, endLine });
        assertOrder(editor, blocks[1].code, blocks[0].code);
        assert.deepEqual(collapsedIn(cards, editor), summaries.toReversed());
        assert.ok(blocks.every(({ hidden }) => isHidden(editor, hidden)), 'the code of both blocks is hidden');
        await screenshot(`editing-moved-cards-${editor.document.languageId}`);

        await assertUndone(editor, original);
        await until(() => collapsedIn(cards, editor).join() === summaries.join(), 'the cards to be restored');
    }
});

test('editing: cards inside of a moved block stay collapsed', async () => {
    const { cards } = await services();
    const editor = await openAnalyzed(RUST);
    await cards.collapse(editor, [await blockIn(editor, 'Add up the prices'), await blockIn(editor, 'Returns the label printed on the parcel.')]);
    putCursor(editor, 'let mut sum');
    await run('moveBlockDown');
    assertOrder(editor, 'struct Order', 'Totals all open orders', 'impl Order');
    assert.deepEqual(collapsedIn(cards, editor), ['Add up the prices', 'Returns the label printed on the parcel.']);
    assert.ok(editor.selection.active.isEqual(positionOf(editor, 'let mut sum')));
});

test('editing: every editor of a file keeps its cards', async () => {
    const { cards } = await services();
    const first = await openAnalyzed(RUST);
    await cards.collapse(first, [await blockIn(first, 'Add up the prices')]);
    const second = await vscode.window.showTextDocument(first.document, vscode.ViewColumn.Two);
    await cards.expandAll(second);
    putCursor(second, 'let open');
    await run('moveBlockDown');
    assertOrder(second, 'Add up the prices', 'Skip empty orders');
    assert.deepEqual(collapsedIn(cards, second), []);
    const [current] = vscode.window.visibleTextEditors.filter(({ viewColumn }) => viewColumn === vscode.ViewColumn.One);
    assert.ok(current);
    assert.deepEqual(collapsedIn(cards, current), ['Add up the prices']);
});

test('editing: cards are expanded to edit their description', async () => {
    const { cards } = await services();
    const editor = await openAnalyzed(RUST);
    const original = editor.document.getText();
    const step = await blockIn(editor, 'Add up the prices');
    await cards.collapse(editor, [step]);
    await cards.collapse(editor, [await blockIn(editor, 'Totals all open orders.')]);
    assert.deepEqual(collapsedIn(cards, editor), ['Totals all open orders.']);
    await run('editDescription', { uri: editor.document.uri, startLine: step.startLine, endLine: step.endLine });
    assert.deepEqual(collapsedIn(cards, editor), []);
    assert.equal(textAtCursor(editor, 0, 0), '    // @step: Add up the prices|');

    await cards.collapse(editor, [await blockIn(editor, 'struct Order')]);
    putCursor(editor, 'pub struct Order');
    await run('editDescription');
    assert.equal(textAtCursor(editor), '\n/// |\npub struct Order {');
    assert.deepEqual(collapsedIn(cards, editor), []);
    await assertUndone(editor, original);
});

test('editing: a selected card is collected as a whole', async () => {
    const { cards } = await services();
    const editor = await openAnalyzed(RUST);
    await cards.collapse(editor, [await blockIn(editor, 'Add up the prices')]);
    editor.selection = new vscode.Selection(positionOf(editor, 'let mut sum'), positionOf(editor, '@step: Add up'));
    await run('collect');
    assert.match(editor.document.getText(), /@step: \n {4}let mut sum[^]* {8}sum \+= order\.price;\n {4}\}\n {4}\/\/ @end\n {4}\/\/ @end\n {4}sum\n/);
    await until(() => collapsedIn(cards, editor).join() === 'Add up the prices', 'the card to be collapsed as before');
});

test('editing: does nothing without a block or with an outdated reference', async () => {
    const editor = await openAnalyzed(RUST);
    const original = editor.document.getText();
    putCursor(editor, 'use std');
    for (const command of ['editDescription', 'markAccurate', 'moveBlockUp', 'moveBlockDown']) {
        await run(command);
        await untilNotified('no semantic block');
    }
    await run('moveBlockUp', { uri: editor.document.uri, startLine: 3, endLine: 5 });
    await untilNotified('changed in the meantime');
    assert.equal(editor.document.getText(), original);
});
