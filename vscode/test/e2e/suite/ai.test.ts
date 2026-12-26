import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import {
    agreeToSendTo,
    configure,
    connect,
    connection,
    FAKE_KEY,
    type MockModel,
    QuickInput,
    storedKeys,
    storeKeys,
    withModel,
} from './aiSupport.ts';
import { assertUndone, blockIn, openAnalyzed, positionOf, putCursor, run, services, textAtCursor, untilNotified } from './editingSupport.ts';
import { delay, open, report, test, until, Workbench } from './harness.ts';

const RUST = 'ai/orders.rs';
const PYTHON = 'ai/orders.py';
const TSX = 'ai/Orders.tsx';

/** Contains blocks that cannot be described. */
const REPORT = 'editing/report.py';

const ANSWER = 'Adds up the prices per customer\nCancelled orders are left out.';

/** The address of this machine in a form that the extension takes for a remote one, because only the usual ones count as local. */
const REMOTE_HOST = '[::ffff:7f00:1]';

/** Registers a test with a model server that speaks the formats of all providers. */
function aiTest(name: string, body: (model: MockModel, workbench: Workbench, quickInput: QuickInput) => Promise<void>): void {
    test(`ai: ${name}`, async () => {
        const workbench = await Workbench.connect();
        try {
            await withModel((model) => body(model, workbench, new QuickInput(workbench)));
        } finally {
            workbench.close();
        }
    });
}

/** Arguments with which a card or the view runs a command for the block with the given summary or name. */
async function referenceTo(editor: vscode.TextEditor, summary: string): Promise<unknown> {
    const { startLine, endLine } = await blockIn(editor, summary);
    return { uri: editor.document.uri.toString(), startLine, endLine };
}

/**
 * Selects `lines` whole lines beginning at `text`. A script is faster than VS Code reports what has the focus and what is
 * selected, and the model of the test answers faster than any other, so this waits for both.
 */
async function selectLines(editor: vscode.TextEditor, text: string, lines: number): Promise<void> {
    await until(() => vscode.window.activeTextEditor === editor, 'the editor to be active');
    const start = positionOf(editor, text);
    const selection = new vscode.Selection(start, new vscode.Position(start.line + lines, 0));
    await new Promise<void>((resolve) => {
        const subscription = vscode.window.onDidChangeTextEditorSelection(({ textEditor, selections }) => {
            if (textEditor === editor && selections[0]?.isEqual(selection) === true) {
                subscription.dispose();
                resolve();
            }
        });
        editor.selection = selection;
    });
}

async function untilPrompted(model: MockModel, count = 1): Promise<void> {
    await until(() => model.prompts.length === count, `${count} prompts to be sent`);
}

/** Waits until exactly the requests with the given texts are shown in the status bar, which is updated with a delay. */
async function untilInStatusBar(workbench: Workbench, expected: readonly string[]): Promise<void> {
    const script = `[...document.querySelectorAll('.statusbar-item')].map((item) => item.textContent.trim()).filter((text) => text.startsWith('Describing'))`;
    const isReached = async (): Promise<boolean> => (await workbench.evaluate<string[]>(script)).toSorted().join() === expected.toSorted().join();
    await until(isReached, `the requests in the status bar to be [${expected.join()}]`);
}

aiTest('describes a block through every provider', async (model) => {
    model.answer = ANSWER;
    const cases = [
        {
            provider: 'openai-compatible',
            file: RUST,
            at: 'let mut totals',
            path: '/v1/chat/completions',
            header: ['authorization', `Bearer ${FAKE_KEY}`],
            expected: '\n/// Adds up the prices per customer\n/// Cancelled orders are left out.\npub fn totals(',
            prompt: ['Rust FN block', 'pub fn totals(', 'use std::collections::HashMap;', 'pub fn is_ready('],
        },
        {
            provider: 'anthropic',
            file: PYTHON,
            at: 'def load',
            path: '/v1/messages',
            header: ['x-api-key', FAKE_KEY],
            expected: 'def load(path):\n    """Adds up the prices per customer\n\n    Cancelled orders are left out.\n    """\n    with open(path)',
            prompt: ['Python FN block', 'def load(path):', 'def total(rows):'],
        },
        {
            provider: 'gemini',
            file: TSX,
            at: '<section>',
            path: '/v1beta/models/mock-large:generateContent',
            header: ['x-goog-api-key', FAKE_KEY],
            expected: '\n/**\n * Adds up the prices per customer\n * Cancelled orders are left out.\n */\nexport function OrderList(',
            prompt: ['export function OrderList(', "import { useMemo } from 'react';"],
        },
        {
            provider: 'opencode-go',
            file: TSX,
            at: '<li key',
            path: '/v1/chat/completions',
            header: ['authorization', `Bearer ${FAKE_KEY}`],
            expected: '            <ul>\n                {/* Adds up the prices per customer */}\n                {/* Cancelled orders are left out. */}\n                {open.map(',
            prompt: ['LOOP block', '<li key={order.id}>'],
        },
    ] as const;
    await storeKeys({ [`http://127.0.0.1:${model.port}`]: FAKE_KEY });
    for (const [index, { provider, file, at, path, header, expected, prompt }] of cases.entries()) {
        await connect(model, provider);
        const editor = await openAnalyzed(file);
        const original = editor.document.getText();
        putCursor(editor, at);
        await run('generateDescription');
        assert.equal(model.prompts.length, index + 1);
        assert.ok(editor.document.getText().includes(expected), `${file}: ${at}\n${editor.document.getText()}`);

        const request = model.prompts.at(-1);
        assert.equal(request?.path, path);
        assert.equal(request?.headers[header[0]], header[1]);
        prompt.forEach((text) => assert.ok(request?.prompt.includes(text), `the prompt must contain "${text}":\n${request?.prompt}`));
        const block = await blockIn(editor, 'Adds up the prices per customer');
        assert.equal(block.description, 'Cancelled orders are left out.');
        assert.equal(block.freshness, 'FRESH');
        await assertUndone(editor, original);
    }
});

aiTest('sends nothing if the answer could not be inserted', async (model) => {
    await connect(model);
    const editor = await openAnalyzed(REPORT);
    const original = editor.document.getText();
    for (const [at, reason] of [['item.price', 'a backslash joins the block'], ['item.name', 'inside of a string']] as const) {
        putCursor(editor, at);
        await run('generateDescription');
        await untilNotified(reason);
    }
    await selectLines(editor, '    total = base', 1);
    await run('collectWithAi');
    await untilNotified('joined by a backslash');
    assert.equal(model.requests.length, 0);
    assert.equal(editor.document.getText(), original);
});

aiTest('keeps the card collapsed and shows that it is waiting', async (model, workbench) => {
    await connect(model);
    model.answer = ANSWER;
    const { cards } = await services();
    const useTheme = (name: string | undefined): Thenable<void> =>
        vscode.workspace.getConfiguration('workbench').update('colorTheme', name, vscode.ConfigurationTarget.Global);
    try {
        for (const theme of ['Dark', 'Light']) {
            await useTheme(`Default ${theme} Modern`);
            const editor = await openAnalyzed(RUST);
            const original = editor.document.getText();
            await cards.collapse(editor, [await blockIn(editor, 'fn totals(...)'), await blockIn(editor, 'fn largest(...)')]);
            model.hold();
            const count = model.prompts.length;
            const generation = run('generateDescription', await referenceTo(editor, 'fn totals(...)'));
            await untilPrompted(model, count + 1);
            await untilInStatusBar(workbench, ['Describing totals']);
            await delay(500);
            report(`shot  ${await workbench.screenshot(`ai-busy-${theme.toLowerCase()}`)}`);

            // Asking twice does not cost twice
            await run('generateDescription', await referenceTo(editor, 'fn totals(...)'));
            await untilNotified('already being generated');
            assert.equal(model.prompts.length, count + 1);

            model.release();
            await generation;
            const block = await blockIn(editor, 'Adds up the prices per customer');
            assert.equal(block.freshness, 'FRESH');
            await until(() => cards.collapsedBlocks(editor).length === 2, 'both cards to be collapsed');
            assert.ok(cards.isCollapsed(editor, block));
            await untilInStatusBar(workbench, []);
            await delay(500);
            report(`shot  ${await workbench.screenshot(`ai-described-${theme.toLowerCase()}`)}`);
            await run('generateDescription', await referenceTo(editor, 'Adds up the prices per customer'));
            await untilNotified('already has a description');
            await assertUndone(editor, original);
            await cards.expandAll(editor);
        }
    } finally {
        await useTheme(undefined);
    }
});

aiTest('describes several blocks at once and keeps Windows line breaks', async (model, workbench) => {
    await connect(model);
    const editor = await openAnalyzed(RUST);
    await editor.edit((edit) => edit.setEndOfLine(vscode.EndOfLine.CRLF));
    model.hold();
    const generations = [];
    for (const summary of ['fn largest(...)', 'fn totals(...)', 'for order in orders']) {
        generations.push(run('generateDescription', await referenceTo(editor, summary)));
        await untilPrompted(model, generations.length);
    }
    await untilInStatusBar(workbench, ['Describing largest', 'Describing totals', 'Describing for order in orders']);
    model.release();
    await Promise.all(generations);
    const text = editor.document.getText();
    for (const expected of ['/// Generated summary\r\npub fn totals(', '    // Generated summary\r\n    for order in orders', '/// Generated summary\r\npub fn largest(']) {
        assert.ok(text.includes(expected), `${JSON.stringify(expected)} must be in\n${text}`);
    }
    assert.equal(text.match(/Generated summary/g)?.length, 3);
    assert.equal(text.replaceAll('\r\n', '').search(/[\r\n]/), -1);
});

aiTest('collects the selected lines', async (model) => {
    await connect(model);
    model.answer = '- Sum up\n- Only what counts';
    const cases = [
        {
            file: RUST,
            from: 'let paid',
            lines: 2,
            expected: '    // @step: Sum up|\n    // Only what counts\n    let paid = orders.iter().filter(|order| order.is_paid());\n    paid.max_by_key(|order| order.price)\n    // @end\n}',
        },
        {
            file: PYTHON,
            from: 'with open',
            lines: 2,
            expected: '    # @step: Sum up|\n    # Only what counts\n    with open(path) as file:\n        rows = json.load(file)\n    # @end\n    return',
        },
        {
            file: TSX,
            from: '<h1>',
            lines: 2,
            expected:
                '            {/* @step: Sum up| */}\n            {/* Only what counts */}\n            <h1>Orders</h1>\n            <p>{open.length} open</p>\n            {/* @end */}\n            <ul>',
        },
    ];
    for (const { file, from, lines, expected } of cases) {
        const editor = await openAnalyzed(file);
        const original = editor.document.getText();
        await selectLines(editor, from, lines);
        await run('collectWithAi', editor.document.uri);
        assert.ok(textAtCursor(editor, 0, 5).startsWith(expected), `${file}\n${textAtCursor(editor, 0, 5)}`);
        assert.equal((await blockIn(editor, 'Sum up')).description, 'Only what counts');
        await assertUndone(editor, original);
    }
    assert.ok(model.prompts[0]?.prompt.includes('Rust STEP block'));

    const editor = await openAnalyzed(RUST);
    putCursor(editor, 'let paid');
    await run('collectWithAi');
    await untilNotified('Select the lines');
    assert.equal(model.prompts.length, cases.length);
});

aiTest('reports errors without revealing the key', async (model, workbench) => {
    await connect(model);
    await storeKeys({ [`http://127.0.0.1:${model.port}`]: FAKE_KEY });
    model.failure = { status: 401, message: `Incorrect API key provided: ${FAKE_KEY}.` };
    const editor = await openAnalyzed(RUST);
    const original = editor.document.getText();
    putCursor(editor, 'let mut totals');
    await run('generateDescription');
    assert.equal(model.prompts[0]?.headers.authorization, `Bearer ${FAKE_KEY}`);
    await untilNotified('HTTP 401: Incorrect API key provided: ***.');
    assert.equal(await workbench.evaluate<boolean>(`document.body.textContent.includes(${JSON.stringify(FAKE_KEY)})`), false);
    assert.equal(editor.document.getText(), original);

    model.failure = undefined;
    model.answer = '```\n```';
    await run('generateDescription');
    await untilNotified('empty description');
    assert.equal(editor.document.getText(), original);
    await untilInStatusBar(workbench, []);
});

aiTest('can be cancelled in the status bar', async (model, workbench) => {
    await connect(model);
    model.hold();
    const editor = await openAnalyzed(RUST);
    const original = editor.document.getText();
    putCursor(editor, 'let mut totals');
    const generation = run('generateDescription');
    await untilPrompted(model);
    const { x, y } = await workbench.evaluate<{ x: number; y: number }>(`(() => {
        const item = [...document.querySelectorAll('.statusbar-item')].find((item) => item.textContent.includes('Describing totals'));
        const box = item.getBoundingClientRect();
        return { x: box.x + box.width / 2, y: box.y + box.height / 2 };
    })()`);
    await workbench.click(x, y);
    await generation;
    await until(() => model.prompts[0]?.isAborted === true, 'the request to be aborted');
    model.release();
    await delay(200);
    assert.equal(editor.document.getText(), original);
    await untilInStatusBar(workbench, []);
});

aiTest('finds the block again after edits', async (model) => {
    await connect(model);
    model.answer = 'Adds up all prices';
    const generate = async (edit: (editor: vscode.TextEditor) => Thenable<unknown>): Promise<vscode.TextEditor> => {
        const editor = await openAnalyzed(RUST);
        putCursor(editor, 'let mut totals');
        model.hold();
        const count = model.prompts.length;
        const generation = run('generateDescription');
        await untilPrompted(model, count + 1);
        await edit(editor);
        model.release();
        await generation;
        return editor;
    };
    const revert = (): Thenable<unknown> => vscode.commands.executeCommand('workbench.action.files.revert');

    // Changes above and inside
    const moved = await generate((editor) =>
        editor.edit((edit) => {
            edit.insert(new vscode.Position(0, 0), '// Orders of the shop\n\n');
            edit.insert(positionOf(editor, '    totals\n}'), '    totals.shrink_to_fit();\n');
        }),
    );
    assert.ok(moved.document.getText().startsWith('// Orders of the shop\n\nuse std::collections::HashMap;\n\n/// Adds up all prices\npub fn totals('));
    await revert();

    // Code that cannot be parsed for the moment
    const broken = await generate((editor) => editor.edit((edit) => edit.insert(positionOf(editor, '*totals'), 'if (order. {\n        ')));
    assert.ok(broken.document.getText().includes('\n/// Adds up all prices\npub fn totals('), broken.document.getText());
    await revert();

    // The file is not visible anymore
    const { document } = await generate(async () => open(PYTHON));
    assert.ok(document.getText().includes('\n/// Adds up all prices\npub fn totals('));
    assert.equal(vscode.window.activeTextEditor?.document.fileName.endsWith('orders.py'), true);
    await vscode.window.showTextDocument(document);
    await revert();

    // The block is gone
    const deleted = await generate(async (editor) => {
        const { startLine, endLine } = await blockIn(editor, 'fn totals(...)');
        await editor.edit((edit) => edit.delete(new vscode.Range(startLine, 0, endLine + 2, 0)));
    });
    await untilNotified('removed or rewritten');
    assert.equal(deleted.document.getText().includes('Adds up all prices'), false);
    await revert();

    // Nobody wants a closed file to come back with changes
    const { document: closed } = await generate(() => vscode.commands.executeCommand('workbench.action.closeActiveEditor'));
    assert.equal(closed.getText().includes('Adds up all prices'), false);
    assert.equal(closed.isDirty, false);

    // The user was faster
    const described = await generate((editor) => editor.edit((edit) => edit.insert(positionOf(editor, 'pub fn totals'), '/// My own words\n')));
    await untilNotified('described in the meantime');
    assert.equal(described.document.getText().includes('Adds up all prices'), false);
    await revert();
});

aiTest('follows files that are renamed', async (model, workbench) => {
    await connect(model);
    model.answer = 'Adds up all prices';
    const { cards } = await services();
    const folder = vscode.Uri.joinPath(vscode.workspace.workspaceFolders?.[0]?.uri ?? assert.fail('a folder must be open'), 'renamed');
    const at = (path: string): vscode.Uri => vscode.Uri.joinPath(folder, path);
    const original = await vscode.workspace.fs.readFile(vscode.Uri.joinPath(folder, '..', RUST));
    const rename = async (from: string, to: string): Promise<void> => {
        const edit = new vscode.WorkspaceEdit();
        edit.renameFile(at(from), at(to));
        assert.ok(await vscode.workspace.applyEdit(edit));
    };
    const documentAt = (path: string): Promise<vscode.TextDocument> =>
        until(() => vscode.workspace.textDocuments.find(({ uri }) => uri.toString() === at(path).toString()), `${path} to be open`);
    const start = async (command: string): Promise<{ readonly editor: vscode.TextEditor; readonly generation: Promise<void> }> => {
        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        await vscode.workspace.fs.writeFile(at('a/orders.rs'), original);
        const editor = await openAnalyzed('renamed/a/orders.rs');
        await selectLines(editor, 'let mut totals', 8);
        model.hold();
        const count = model.prompts.length;
        const generation = run(command);
        await untilPrompted(model, count + 1);
        return { editor, generation };
    };
    try {
        // Meanwhile, another file with the same code takes the old path
        const { editor, generation } = await start('generateDescription');
        putCursor(editor, 'use std');
        await cards.collapse(editor, [await blockIn(editor, 'fn totals(...)')]);
        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// Orders of the shop\n'));
        await rename('a/orders.rs', 'a/sales.rs');
        const sales = await documentAt('a/sales.rs');
        await vscode.workspace.fs.writeFile(at('a/orders.rs'), original);
        const other = await open('renamed/a/orders.rs');
        const renamed = await vscode.window.showTextDocument(sales, { viewColumn: vscode.ViewColumn.One, preview: false });
        await renamed.edit((edit) => edit.insert(new vscode.Position(0, 0), '// Copyright\n'));
        await until(async () => cards.isCollapsed(renamed, await blockIn(renamed, 'fn totals(...)')), 'the block to stay collapsed');
        await untilInStatusBar(workbench, ['Describing totals']);
        await run('generateDescription', await referenceTo(renamed, 'fn totals(...)'));
        await untilNotified('already being generated');
        model.release();
        await generation;
        assert.ok(sales.getText().startsWith('// Copyright\n// Orders of the shop\nuse std::collections::HashMap;\n\n/// Adds up all prices\npub fn totals('), sales.getText());
        const block = await blockIn(renamed, 'Adds up all prices');
        assert.equal(block.freshness, 'FRESH');
        await until(() => cards.isCollapsed(renamed, block), 'the described block to be collapsed');
        assert.equal(other.document.getText().includes('Adds up all prices'), false);
        await vscode.commands.executeCommand('workbench.action.files.revert');

        // The folder is renamed, and its files are not visible
        for (const command of ['generateDescription', 'collectWithAi']) {
            const hidden = await start(command);
            await open(PYTHON);
            await rename('a', 'b');
            await rename('b', 'c');
            model.release();
            await hidden.generation;
            const moved = await documentAt('c/orders.rs');
            assert.ok(moved.getText().includes('Adds up all prices'), `${command}: ${moved.getText()}`);
            await vscode.window.showTextDocument(moved);
            await vscode.commands.executeCommand('workbench.action.files.revert');
            await vscode.workspace.fs.delete(at('c'), { recursive: true });
        }

        // There are no blocks in the renamed file
        const unsupported = await start('generateDescription');
        await rename('a/orders.rs', 'a/orders.txt');
        model.release();
        await unsupported.generation;
        await untilNotified('orders.txt');
        assert.equal((await documentAt('a/orders.txt')).getText().includes('Adds up all prices'), false);
    } finally {
        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        await vscode.workspace.fs.delete(folder, { recursive: true });
    }
});

aiTest('only takes the code the model has seen for described', async (model) => {
    await connect(model);
    const generate = async (start: () => Promise<unknown>, added: string): Promise<vscode.TextEditor> => {
        const editor = await openAnalyzed(RUST);
        putCursor(editor, 'let mut totals');
        model.hold();
        const count = model.prompts.length;
        const generation = start();
        await untilPrompted(model, count + 1);
        await editor.edit((edit) => edit.insert(positionOf(editor, '    totals\n}'), added));
        model.release();
        await generation;
        return editor;
    };
    for (const [added, freshness] of [['    // A note\n', 'FRESH'], ['    totals.shrink_to_fit();\n', 'STALE']] as const) {
        for (const start of [
            () => run('generateDescription'),
            async () => {
                await selectLines(await openAnalyzed(RUST), 'let mut totals', 8);
                await run('collectWithAi');
            },
        ]) {
            const editor = await generate(start, added);
            await until(async () => (await blockIn(editor, 'Generated summary')).freshness === freshness, `the description to be ${freshness}`);
            if (freshness === 'STALE') {
                const { startLine, endLine } = await blockIn(editor, 'Generated summary');
                await run('showChanges', { uri: editor.document.uri.toString(), startLine, endLine });
                const { input } = vscode.window.tabGroups.activeTabGroup.activeTab ?? {};
                assert.ok(input instanceof vscode.TabInputTextDiff);
                const former = await vscode.workspace.openTextDocument(input.original);
                assert.ok(former.getText().includes('let mut totals') && !former.getText().includes(added), 'the code the model was shown');
                await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
                await vscode.window.showTextDocument(editor.document);
            }
            await vscode.commands.executeCommand('workbench.action.files.revert');
        }
    }
});

aiTest('notices changes made while code is incomplete when its description arrives', async (model) => {
    await connect(model);
    const folder = vscode.workspace.workspaceFolders?.[0]?.uri ?? assert.fail('a folder must be open');
    const renamed = 'ai/renamed.rs';
    const rename = async (from: string, to: string): Promise<void> => {
        const edit = new vscode.WorkspaceEdit();
        edit.renameFile(vscode.Uri.joinPath(folder, from), vscode.Uri.joinPath(folder, to));
        assert.ok(await vscode.workspace.applyEdit(edit));
    };
    for (const [added, freshness, isRenamed] of [
        ['    totals.shrink_to_fit();\n', 'STALE', false],
        ['', 'FRESH', false],
        ['    totals.clear();\n', 'STALE', true],
    ] as const) {
        let editor = await openAnalyzed(RUST);
        putCursor(editor, 'let mut totals');
        model.hold();
        const count = model.prompts.length;
        const generation = run('generateDescription');
        await untilPrompted(model, count + 1);
        const incomplete = 'if (order. {\n        ';
        await editor.edit((edit) => {
            edit.insert(positionOf(editor, '*totals'), incomplete);
            edit.insert(positionOf(editor, '    totals\n}'), added);
        });
        model.release();
        await generation;
        assert.ok(editor.document.getText().includes('\n/// Generated summary\npub fn totals('));
        const analysis = await (await services()).analysis.get(editor.document);
        assert.equal(analysis?.blocks.some(({ summary }) => summary === 'Generated summary'), false, 'the parser must not find the function');
        if (isRenamed) {
            await rename(RUST, renamed);
            editor = await openAnalyzed(renamed);
        }

        const start = positionOf(editor, incomplete);
        await editor.edit((edit) => edit.delete(new vscode.Range(start, start.translate(1, 8 - start.character))));
        await until(async () => (await blockIn(editor, 'Generated summary')).freshness === freshness, `the description to be ${freshness}`);
        // Longer than it takes to ask git
        await delay(300);
        assert.equal((await blockIn(editor, 'Generated summary')).freshness, freshness);
        await vscode.commands.executeCommand('workbench.action.files.revert');
        if (isRenamed) {
            await rename(renamed, RUST);
        }
    }
});

aiTest('does not move the cursor of a user who went on working', async (model) => {
    await connect(model);
    model.answer = 'Find the largest one';
    const editor = await openAnalyzed(RUST);
    await selectLines(editor, 'let paid', 2);
    model.hold();
    const collection = run('collectWithAi');
    await untilPrompted(model);
    putCursor(editor, 'use std');
    await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// Orders\n'));
    model.release();
    await collection;
    assert.ok(editor.document.getText().includes('    // @step: Find the largest one\n    let paid'));
    assert.equal(editor.selection.active.line, 1);
});

aiTest('sends code to other machines only with consent', async (model) => {
    const origin = `http://${REMOTE_HOST}:${model.port}`;
    await connect(model, 'openai-compatible', REMOTE_HOST);
    const { llm } = await services();
    // The key of one server is not used for another one
    await storeKeys({ [`http://127.0.0.1:${model.port}`]: FAKE_KEY });
    assert.equal(llm.isConfigured(), false);
    await storeKeys({ [origin]: FAKE_KEY });
    await until(() => llm.isConfigured(), 'the key to be noticed');

    const editor = await openAnalyzed(RUST);
    putCursor(editor, 'let mut totals');
    // VS Code does not show dialogs in tests, but reports their text
    await run('generateDescription');
    await untilNotified(`Send code to ${REMOTE_HOST}:${model.port}?`);
    await assert.rejects(llm.generate({ systemPrompt: '', userPrompt: '' }, new AbortController().signal), /Send code to/);
    assert.equal(model.requests.length, 0);

    await agreeToSendTo(`${REMOTE_HOST}:${model.port}`);
    await run('generateDescription');
    assert.equal(model.prompts[0]?.headers.authorization, `Bearer ${FAKE_KEY}`);
    assert.ok(editor.document.getText().includes('/// Generated summary\npub fn totals('));
    // Not even the port may be another one
    await configure({ provider: 'openai-compatible', baseUrl: `http://${REMOTE_HOST}:9/v1`, model: 'mock-large' });
    assert.equal(llm.isConfigured(), false);
});

aiTest('guides through the setup', async (model, _, quickInput) => {
    const { llm } = await services();
    const setup = llm.setUp();
    const providers = await quickInput.page('Set Up AI Provider (1/', ({ items }) => items.length === 7 && !items.some((item) => item.includes('looking for')));
    assert.match(providers.active, /^Ollama/);
    await quickInput.choose('Custom');

    await quickInput.page('Enter the Base URL (2/5)');
    await quickInput.type('localhost:1234');
    await quickInput.accept();
    await quickInput.page('Enter the Base URL', ({ message }) => message.includes('starting with http://'));
    await quickInput.type(`${model.baseUrl('openai-compatible', REMOTE_HOST)}/`);
    await quickInput.accept();

    const key = await quickInput.page('Enter the API Key', ({ isPassword }) => isPassword);
    assert.match(key.title, /\(3\/5\)/);
    await quickInput.accept();
    await quickInput.page('Enter the API Key', ({ message }) => message.includes('Enter an API key'));
    // Nothing is lost on the way back
    await quickInput.press('Back');
    await quickInput.page('Enter the Base URL', ({ value }) => value.startsWith(`http://${REMOTE_HOST}`));
    await quickInput.accept();
    await quickInput.page('Enter the API Key');
    await quickInput.type(` ${FAKE_KEY} `);
    await quickInput.accept();

    const models = await quickInput.page('Choose a Model (4/5)', ({ items }) => items.length > 0);
    assert.deepEqual(models.items, ['mock-large', 'mock-coder-small']);
    assert.equal(model.requests.at(-1)?.headers.authorization, `Bearer ${FAKE_KEY}`);
    await quickInput.type('SMALL coder');
    assert.deepEqual((await quickInput.page('Choose a Model')).items, ['mock-coder-small']);
    await quickInput.type('mock-hidden');
    await quickInput.page('Choose a Model', ({ items }) => items.length === 1 && items[0]?.startsWith('Use "mock-hidden"') === true);
    model.failure = { status: 404, message: "model 'mock-hidden' not found" };
    await quickInput.accept();
    await quickInput.page('Test mock-hidden (5/5)', ({ items }) => items[0]?.includes("HTTP 404: model 'mock-hidden' not found") === true);
    assert.deepEqual(connection(), { provider: undefined, baseUrl: undefined, model: undefined }, 'nothing is saved before the end');
    assert.deepEqual(await storedKeys(), {});

    model.failure = undefined;
    await quickInput.choose('Choose Another Model');
    await quickInput.page('Choose a Model', ({ items }) => items.length === 2);
    await quickInput.choose('mock-coder-small');
    assert.equal(await setup, true);
    await untilNotified('Connected. Descriptions are now written by mock-coder-small.');
    assert.deepEqual(connection(), { provider: 'openai-compatible', baseUrl: `${model.baseUrl('openai-compatible', REMOTE_HOST)}/`, model: 'mock-coder-small' });
    assert.deepEqual(await storedKeys(), { [`http://${REMOTE_HOST}:${model.port}`]: FAKE_KEY });
    assert.equal(llm.isConfigured(), true);
    assert.equal(model.requests.filter(({ method }) => method === 'GET').length, 1, 'the models are listed only once');

    await run('testConnection');
    await untilNotified('The connection works');

    // The stored key can be kept
    const change = llm.setUp();
    await quickInput.page('Set Up AI Provider', ({ active }) => active.includes('in use'));
    await quickInput.choose('Custom');
    await quickInput.page('Enter the Base URL', ({ value }) => value.startsWith(`http://${REMOTE_HOST}`));
    await quickInput.accept();
    await quickInput.page('Enter the API Key', ({ value, placeholder }) => value === '' && placeholder === 'Leave empty to keep the stored key');
    await quickInput.accept();
    await quickInput.page('Choose a Model', ({ active }) => active === 'mock-coder-smallin use');
    await quickInput.choose('mock-large');
    assert.equal(await change, true);
    assert.equal(connection().model, 'mock-large');
    assert.equal(model.requests.at(-1)?.headers.authorization, `Bearer ${FAKE_KEY}`);
    assert.equal(llm.isConfigured(), true);

    void run('clearApiKey');
    await quickInput.page('Remove Stored API Key', ({ items }) => items[0]?.includes(`http://${REMOTE_HOST}:${model.port}`) === true);
    await quickInput.accept();
    await untilNotified('was removed');
    assert.deepEqual(await storedKeys(), {});
    assert.equal(llm.isConfigured(), false);
});

aiTest('changes nothing when the setup is cancelled', async (model, workbench, quickInput) => {
    await connect(model);
    const before = connection();
    const { llm } = await services();
    const setup = llm.setUp();
    await quickInput.page('Set Up AI Provider', ({ active }) => active.includes('in use'));
    await quickInput.choose('Anthropic');
    const key = await quickInput.page('Enter the API Key for Anthropic (2/4)');
    assert.deepEqual(key.buttons.slice(1), ['Get an API Key', 'Use Another Base URL']);
    report(`shot  ${await workbench.screenshot('ai-setup-key')}`);
    await quickInput.press('Use Another Base URL');
    await quickInput.page('Enter the Base URL (2/5)', ({ value }) => value === 'https://api.anthropic.com');
    await quickInput.type(model.baseUrl('anthropic'));
    model.failure = { status: 500, message: 'Out of memory' };
    await quickInput.accept();
    // This machine does not need a key
    const failed = await quickInput.page('Choose a Model (3/4)', ({ items }) => items.length === 3);
    assert.deepEqual(failed.items, ['Try Again\nThe models could not be listed. HTTP 500: Out of memory', 'claude-haiku-5-5suggested', 'Enter an API Key']);
    report(`shot  ${await workbench.screenshot('ai-setup-model-failed')}`);
    model.failure = undefined;
    await quickInput.accept();
    await quickInput.page('Choose a Model', ({ items }) => items.includes('mock-large'));
    model.hold();
    await quickInput.accept();
    await quickInput.page('Test mock-large (4/4)', ({ items }) => items[0]?.startsWith('Asking') === true);
    await untilPrompted(model);
    report(`shot  ${await workbench.screenshot('ai-setup-test')}`);
    await quickInput.cancel();
    assert.equal(await setup, false);
    await until(() => model.prompts[0]?.isAborted === true, 'the test to be aborted');
    assert.deepEqual(connection(), before);
    assert.deepEqual(await storedKeys(), {});
});

aiTest('imports the key of OpenCode on request', async (model, workbench, quickInput) => {
    const variable = 'OPENCODE_API_KEY';
    const previous = process.env[variable];
    // Takes precedence over the files of an installation on this machine
    process.env[variable] = FAKE_KEY;
    try {
        const { llm } = await services();
        const setup = llm.setUp();
        await quickInput.page('Set Up AI Provider');
        await quickInput.choose('OpenCode Go');
        await quickInput.page('Enter the API Key for OpenCode Go', ({ value, isPassword }) => value === '' && isPassword);
        await quickInput.press('Import from OpenCode');
        await quickInput.page('Enter the API Key', ({ value, message }) => value === FAKE_KEY && message.includes(`Imported from ${variable}`));
        report(`shot  ${await workbench.screenshot('ai-setup-import')}`);
        // The key belongs to that server only
        await quickInput.press('Use Another Base URL');
        await quickInput.page('Enter the Base URL');
        await quickInput.type(model.baseUrl('opencode-go', REMOTE_HOST));
        await quickInput.accept();
        const { buttons } = await quickInput.page('Enter the API Key', ({ value }) => value === '');
        assert.deepEqual(buttons.filter((button) => button.includes('Import')), []);
        await quickInput.cancel();
        assert.equal(await setup, false);
        assert.deepEqual(await storedKeys(), {});
    } finally {
        if (previous === undefined) {
            delete process.env[variable];
        } else {
            process.env[variable] = previous;
        }
    }
});

aiTest('starts the setup if no model is configured', async (model, _, quickInput) => {
    const editor = await openAnalyzed(RUST);
    putCursor(editor, 'let mut totals');
    const generation = run('generateDescription');
    await quickInput.page('Set Up AI Provider');
    await quickInput.choose('Custom');
    await quickInput.page('Enter the Base URL');
    await quickInput.type(model.baseUrl('openai-compatible'));
    await quickInput.accept();
    await quickInput.page('Enter the API Key');
    await quickInput.accept();
    await quickInput.page('Choose a Model', ({ items }) => items.length > 0);
    await quickInput.accept();
    await generation;
    assert.ok(editor.document.getText().includes('/// Generated summary\npub fn totals('));
    assert.deepEqual(await storedKeys(), {});
});

aiTest('opens the settings of this extension', async (_, workbench) => {
    await run('openSettings');
    const search = `document.querySelector('.settings-editor .suggest-input-container')?.textContent`;
    await until(async () => (await workbench.evaluate<string>(search))?.includes('@ext:semanticunderstanding.semantic-understanding'), 'the settings');
});
