import { strict as assert } from 'node:assert';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import * as vscode from 'vscode';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import { findFormerCode } from '../../../src/editor/formerCode.ts';
import { blockIn, positionOf, putCursor, run, services, untilNotified } from './editingSupport.ts';
import { delay, open, screenshot, test, until, Workbench } from './harness.ts';

const SCHEME = 'semantic-understanding-verified';
const OLD_TIME = 1772539200; // 2026-03-03, at noon in Greenwich
const NEW_TIME = OLD_TIME + 1000;

interface Directory {
    readonly write: (file: string, text: string) => void;
    /** Commits a file at the given time. */
    readonly commit: (file: string, text: string, time: number) => string;
}

/** Creates an empty directory in the workspace. */
function createDirectory(name: string): Directory {
    const folder = vscode.workspace.workspaceFolders?.[0];
    assert.ok(folder);
    const directory = join(folder.uri.fsPath, name);
    rmSync(directory, { recursive: true, force: true });
    mkdirSync(directory);
    const settings = ['user.name=Test', 'user.email=test@example.com', 'commit.gpgsign=false', 'core.autocrlf=false', 'core.hooksPath='];
    const git = (...args: readonly string[]): string =>
        execFileSync('git', [...settings.flatMap((setting) => ['-c', setting]), ...args], { cwd: directory, encoding: 'utf8', stdio: 'pipe' });
    const write = (file: string, text: string): void => writeFileSync(join(directory, file), text);
    return {
        write,
        commit: (file, text, time) => {
            write(file, text);
            git('init', '-q');
            git('add', file);
            git('commit', '-q', '-m', 'Change', `--date=@${time} +0000`);
            return git('rev-parse', '--short=7', 'HEAD').trim();
        },
    };
}

/** Two described functions, the first of which has the given statements. */
const textWith = (...statements: readonly string[]): string =>
    ['import { a } from "./a";', '', '// Starts it', 'export function start() {', ...statements.map((line) => `    ${line}`), '}', '', '// Stops it', 'export function stop() {', '    a();', '}', ''].join('\n');

async function untilFreshness(editor: vscode.TextEditor, summary: string, freshness: string): Promise<void> {
    const { analysis } = await services();
    const current = (): string | undefined => analysis.peek(editor.document)?.blocks.find((block) => block.summary === summary)?.freshness;
    await until(() => current() === freshness, `"${summary}" to be ${freshness}, not ${current()}`);
}

async function replace(editor: vscode.TextEditor, from: string, to: string): Promise<void> {
    const start = positionOf(editor, from);
    assert.ok(await editor.edit((edit) => edit.replace(new vscode.Range(start, editor.document.positionAt(editor.document.offsetAt(start) + from.length)), to)));
}

/** All comparisons that are open. */
function comparisons(): { readonly tab: vscode.Tab; readonly original: vscode.Uri; readonly modified: vscode.Uri }[] {
    const tabs = vscode.window.tabGroups.all.flatMap((group) => group.tabs);
    return tabs.flatMap((tab) => {
        const { input } = tab;
        return input instanceof vscode.TabInputTextDiff && input.original.scheme === SCHEME ? [{ tab, original: input.original, modified: input.modified }] : [];
    });
}

async function untilCompared(): Promise<ReturnType<typeof comparisons>[number]> {
    const comparison = await until(() => comparisons()[0], 'the comparison');
    assert.equal(comparisons().length, 1);
    return comparison;
}

function formerText({ original }: { readonly original: vscode.Uri }): string {
    const document = vscode.workspace.textDocuments.find(({ uri }) => uri.toString() === original.toString());
    return document?.getText() ?? assert.fail('the left side must be open');
}

/** Opens a file whose first function was changed after it had been verified, without ever being committed. */
async function openOutdated(name: string): Promise<vscode.TextEditor> {
    createDirectory(name).write('a.ts', textWith('a(1);', 'a(2);'));
    const editor = await open(`${name}/a.ts`);
    await untilFreshness(editor, 'Starts it', 'FRESH');
    await replace(editor, 'a(2);', 'a(3);');
    await untilFreshness(editor, 'Starts it', 'STALE');
    return editor;
}

/** Lets git wait before it answers to the given argument, until the returned function is called. */
function delayGit(argument: string, seconds: number): () => void {
    const directory = mkdtempSync(join(tmpdir(), 'semantic-git-'));
    const git = execFileSync('which', ['git'], { encoding: 'utf8' }).trim();
    writeFileSync(join(directory, 'git'), `#!/bin/sh\ncase "$*" in *${argument}*) sleep ${seconds};; esac\nexec '${git}' "$@"\n`, { mode: 0o755 });
    const { PATH } = process.env;
    process.env['PATH'] = `${directory}:${PATH}`;
    return () => {
        process.env['PATH'] = PATH;
        rmSync(directory, { recursive: true });
    };
}

/** Commits a file whose first function was changed after it had been described, and opens it. */
async function openCommitted(name: string): Promise<vscode.TextEditor> {
    const { commit } = createDirectory(name);
    commit('a.ts', textWith('a(1);'), OLD_TIME);
    commit('a.ts', textWith('a(2);'), NEW_TIME);
    const editor = await open(`${name}/a.ts`);
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, 'a(2);');
    return editor;
}

/** Where the button for marking the description is, if it is shown. */
const BUTTON = `(() => {
    const button = document.querySelector('.editor-group-container.active .editor-actions [aria-label*="Mark Description as Accurate"]');
    const box = button?.getBoundingClientRect();
    return box && box.width > 0 ? { x: box.x + box.width / 2, y: box.y + box.height / 2 } : undefined;
})()`;

test('comparison: shows what has changed in code that was never committed', async () => {
    const editor = await openOutdated('compared');
    await replace(editor, 'import { a }', '// Elsewhere\nimport { a }');
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, 'a(1);');
    await run('showChanges');

    const comparison = await untilCompared();
    assert.equal(comparison.tab.label, 'a.ts: start · Verified code (kept on this computer) ↔ Current code');
    assert.equal(comparison.modified.toString(), editor.document.uri.toString());
    assert.equal(formerText(comparison), `// Elsewhere\n${textWith('a(1);', 'a(2);')}`);
    const active = await until(() => vscode.window.activeTextEditor, 'the right side to be active');
    assert.equal(active.document, editor.document);
    assert.equal(active.document.lineAt(active.selection.active.line).text.trim(), 'a(3);');
    assert.ok(active.selection.isEmpty, 'the first key must not replace the block');
    await delay(800);
    await screenshot('comparison');

    const workbench = await Workbench.connect();
    try {
        const marks = `['.editor.original .line-delete', '.editor.modified .line-insert'].map((name) => document.querySelectorAll('.monaco-diff-editor ' + name).length)`;
        assert.deepEqual(await workbench.evaluate(marks), [1, 1], 'only the block is different');

        // Where the cursor is does not matter
        putCursor(active, 'export function stop');
        const { x, y } = await until(() => workbench.evaluate<{ x: number; y: number }>(BUTTON), 'the button');
        await workbench.click(x, y);
        await untilFreshness(editor, 'Starts it', 'FRESH');
        await until(async () => (await workbench.evaluate(BUTTON)) === undefined, 'the button to disappear');
        assert.equal(comparisons().length, 1, 'the user may want to go on reading');

        await replace(active, 'a(3);', 'a(4);');
        await until(() => workbench.evaluate(BUTTON), 'the button to return');
    } finally {
        workbench.close();
    }
});

test('comparison: there is one for each block, with its latest state', async () => {
    const editor = await openOutdated('repeated');
    const block = await blockIn(editor, 'Starts it');
    const reference = { uri: editor.document.uri.toString(), startLine: block.startLine, endLine: block.endLine };
    await run('showChanges', reference);
    const [first] = comparisons();
    // VS Code creates another editor whenever it shows a file again
    const again = (): Thenable<vscode.TextEditor> => vscode.window.showTextDocument(editor.document, { viewColumn: vscode.ViewColumn.One });
    await replace(await again(), 'a();', 'b();');
    await untilFreshness(editor, 'Stops it', 'STALE');
    await run('showChanges', reference);
    const comparison = await untilCompared();
    assert.equal(comparison.original.toString(), first?.original.toString());
    await until(() => formerText(comparison).includes('b();'), 'the latest text around the block');

    putCursor(await again(), 'b();');
    await run('showChanges');
    await until(() => comparisons().length === 2, 'the comparison of the other block');
    const other = comparisons().find(({ tab }) => tab.label.startsWith('a.ts: stop'));
    assert.ok(other && formerText(other).includes('a();\n}'));
});

test('comparison: finds verified and described code in the history', async () => {
    const { commit } = createDirectory('historical');
    const described = commit('a.ts', textWith('a(1);'), OLD_TIME);
    commit('a.ts', textWith('a(2);'), NEW_TIME);
    const editor = await open('historical/a.ts');
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, 'a(2);');
    await run('showChanges');
    const comparison = await untilCompared();
    assert.equal(comparison.tab.label, `a.ts: start · Code when it was described (${described}, 2026-03-03) ↔ Current code`);
    assert.equal(formerText(comparison), textWith('a(1);'));
});

test('comparison: says so if only the formatting has changed', async () => {
    const { commit } = createDirectory('formatted');
    commit('a.ts', textWith('a(1, 2);'), OLD_TIME);
    commit('a.ts', textWith('a(', '    1,', '    2', '); // Now'), NEW_TIME);
    const editor = await open('formatted/a.ts');
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, '// Now');
    await run('showChanges');
    assert.equal(comparisons().length, 0);
    const workbench = await Workbench.connect();
    try {
        await vscode.commands.executeCommand('notifications.showList');
        const button = `[...document.querySelectorAll('.notification-list-item')].filter((item) => item.textContent.includes('Only the formatting or the comments')).map((item) => item.querySelector('.notification-list-item-buttons-container .monaco-button')?.getBoundingClientRect()).filter(Boolean).map(({ x, y, width, height }) => ({ x: x + width / 2, y: y + height / 2 }))[0]`;
        const { x, y } = await until(() => workbench.evaluate<{ x: number; y: number }>(button), 'the button of the notification');
        await workbench.click(x, y);
        await untilFreshness(editor, 'Starts it', 'FRESH');
    } finally {
        workbench.close();
    }
});

test('comparison: tells why there is none', async () => {
    const editor = await openOutdated('missing');
    putCursor(editor, 'import');
    await run('showChanges');
    await untilNotified('There is no block with an outdated description at the cursor.');
    putCursor(editor, 'a();');
    await run('showChanges', { uri: editor.document.uri.toString(), ...(await blockIn(editor, 'Stops it')) });
    await untilNotified('The description of this block is not outdated.');

    // Verified by somebody else, who has never committed it
    const { write } = createDirectory('unknown');
    write('a.ts', textWith('a(2);'));
    const other = await open('unknown/a.ts');
    await untilFreshness(other, 'Starts it', 'FRESH');
    await vscode.workspace.saveAll();
    const path = join(vscode.workspace.workspaceFolders?.[0]?.uri.fsPath ?? '', '.vscode', 'semantic-hashes.json');
    const isStored = (): boolean => readFileSync(path, 'utf8').includes('unknown/a.ts::start');
    await until(isStored, 'the hash to be stored');
    writeFileSync(path, readFileSync(path, 'utf8').replace(/("unknown\/a\.ts::start[^}]*"bodyHash": ")[0-9a-f]+/, '$1aaaaaaaaaaaa'));
    await untilFreshness(other, 'Starts it', 'STALE');
    putCursor(other, 'a(2);');
    await run('showChanges');
    await untilNotified('was not found. It is neither in the Git history of a.ts nor kept on this computer.');
    assert.equal(comparisons().length, 0);
});

test('comparison: the search ends early if it takes too long or is cancelled', async () => {
    const { commit } = createDirectory('searched');
    ['a(1);', 'a(2);', 'a(3);'].forEach((statement, index) => commit('a.ts', textWith(statement), OLD_TIME + index));
    const { document } = await open('searched/a.ts');
    const { analysis } = await services();
    const { language } = (await analysis.get(document)) ?? assert.fail();
    const baseline = { status: 'verified', bodyHash: 'aaaaaaaaaaaa', time: undefined } as const;
    const query = { document, language, baseline, outdated: { key: '', code: [] }, signal: new AbortController().signal };
    assert.deepEqual(await findFormerCode(analysis, query), { status: 'missing', searched: 3, unreadable: 0 });
    assert.deepEqual(await findFormerCode(analysis, { ...query, maxSeconds: -1 }), { status: 'missing', unfinished: 3, searched: 0, unreadable: 0 });
    const abortion = new AbortController();
    const search = findFormerCode(analysis, { ...query, signal: abortion.signal });
    abortion.abort();
    assert.equal(await search, undefined);
});

test('comparison: explains why changed white space is not shown', async () => {
    const { write } = createDirectory('indented');
    write('a.ts', textWith('a(`', 'x', '`);'));
    const editor = await open('indented/a.ts');
    await untilFreshness(editor, 'Starts it', 'FRESH');
    await replace(editor, '    x', '      x');
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, 'x');
    await run('showChanges');
    await untilNotified('Only the indentation has changed, which comparisons do not show because of the setting "diffEditor.ignoreTrimWhitespace".');
});

test('comparison: indentation is shown where it matters', async () => {
    const { write } = createDirectory('scoped');
    write('a.py', '# Starts it\nif a:\n    for item in items:\n        use(item)\n        finish()\n');
    const editor = await open('scoped/a.py');
    await untilFreshness(editor, 'Starts it', 'FRESH');
    await replace(editor, '        finish', '    finish');
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, 'if a');
    await run('showChanges');
    await untilCompared();
    assert.equal(vscode.window.activeTextEditor?.selection.active.line, 4);
    await delay(500);
    const workbench = await Workbench.connect();
    try {
        assert.equal(await workbench.evaluate(`document.querySelectorAll('.monaco-diff-editor .editor.modified .line-insert').length`), 1);
        await vscode.commands.executeCommand('notifications.showList');
        assert.equal(await workbench.evaluate(`document.querySelector('.notification-list-item-message')?.textContent.includes('Only the indentation') ?? false`), false);
        await vscode.commands.executeCommand('notifications.clearAll');
    } finally {
        workbench.close();
    }
});

test('comparison: nobody is interrupted who has gone on to something else', async () => {
    const restore = delayGit('cat-file', 1);
    try {
        const editor = await openCommitted('left');
        const search = run('showChanges');
        await vscode.commands.executeCommand('workbench.action.openSettings2');
        await search;
        assert.equal(comparisons().length, 0, 'the settings are in front');

        await vscode.window.showTextDocument(editor.document);
        const another = run('showChanges');
        await open('sample.rs');
        await another;
        assert.equal(comparisons().length, 0, 'another file is in front');

        await vscode.window.showTextDocument(editor.document);
        const last = run('showChanges');
        await vscode.commands.executeCommand('workbench.action.closeAllEditors');
        await last;
        assert.equal(comparisons().length, 0, 'nothing is open');
        await vscode.commands.executeCommand('notifications.clearAll');
    } finally {
        restore();
    }
});

test('comparison: another one can be opened from the left side', async () => {
    const editor = await openOutdated('left-side');
    await replace(editor, 'a();', 'b();');
    await untilFreshness(editor, 'Stops it', 'STALE');
    putCursor(editor, 'a(3);');
    await run('showChanges');
    await untilCompared();
    await vscode.commands.executeCommand('workbench.action.compareEditor.focusSecondarySide');
    await until(() => vscode.window.activeTextEditor?.document.uri.scheme === SCHEME, 'the left side to be active');
    const { startLine, endLine } = await blockIn(editor, 'Stops it');
    await run('showChanges', { uri: editor.document.uri.toString(), startLine, endLine });
    await until(() => comparisons().length === 2, 'the comparison of the other block');
});

test('comparison: only the compared block is marked as accurate', async () => {
    const twin = (name: string, value: number): string => `class ${name} {\n    // Runs it\n    run() {\n        a(${value});\n    }\n}\n`;
    createDirectory('twins').write('a.ts', twin('A', 1) + twin('B', 2) + twin('C', 3));
    const editor = await open('twins/a.ts');
    const { analysis } = await services();
    const statuses = (): string => (analysis.peek(editor.document)?.blocks ?? []).filter(({ summary }) => summary === 'Runs it').map(({ freshness }) => freshness).join(' ');
    await until(() => statuses() === 'FRESH FRESH FRESH', 'all descriptions to be verified');
    for (const value of [1, 2, 3]) {
        await replace(editor, `a(${value})`, `a(${value}0)`);
        await analysis.get(editor.document);
    }
    await until(() => statuses() === 'STALE STALE STALE', 'all descriptions to be outdated');
    putCursor(editor, 'a(20)');
    await run('showChanges');
    assert.ok(formerText(await untilCompared()).includes('a(10);') && formerText(await untilCompared()).includes('a(2);'));
    const right = vscode.window.activeTextEditor;
    assert.ok(right);
    await replace(right, twin('A', 10), '');
    await until(() => statuses() === 'STALE STALE', 'one to be gone');
    await run('confirmComparison');
    await untilNotified('The block or its description has changed in the meantime. Please compare it again.');
    assert.equal(statuses(), 'STALE STALE');
});

test('comparison: blocks with the same code keep their own comments', async () => {
    const step = (name: string, code: string): string => `// @step: ${name}\n${code}\n// @end\n`;
    createDirectory('same').write('a.ts', step('First', 'go();') + step('Second', 'go();'));
    const editor = await open('same/a.ts');
    await untilFreshness(editor, 'First', 'FRESH');
    await untilFreshness(editor, 'Second', 'FRESH');
    await replace(editor, 'go();', 'go(2);');
    await untilFreshness(editor, 'First', 'STALE');
    putCursor(editor, 'go(2);');
    await run('showChanges');
    assert.equal(formerText(await untilCompared()), step('First', 'go();') + step('Second', 'go();'));
});

test('comparison: verified code follows a function that is renamed', async () => {
    const { commit } = createDirectory('renamed');
    commit('a.ts', textWith('a(1);'), OLD_TIME);
    commit('a.ts', textWith('a(2);'), NEW_TIME);
    const editor = await open('renamed/a.ts');
    await untilFreshness(editor, 'Starts it', 'STALE');
    await run('markAccurate', { uri: editor.document.uri.toString(), ...(await blockIn(editor, 'Starts it')) });
    await untilFreshness(editor, 'Starts it', 'FRESH');
    const { analysis } = await services();
    for (const [from, to] of [['start', 'begin'], ['begin', 'launch']] as const) {
        await replace(await vscode.window.showTextDocument(editor.document), from, to);
        const isOutdated = ({ symbolName, freshness }: SemanticBlock): boolean => symbolName === to && freshness === 'STALE';
        await until(() => analysis.peek(editor.document)?.blocks.some(isOutdated), `${to} to be outdated`);
        await editor.document.save();
        putCursor(await vscode.window.showTextDocument(editor.document), 'a(2);');
        await run('showChanges');
        assert.equal(formerText(await untilCompared()), textWith('a(2);'), 'not the code from the time at which it was described');
        await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
        await until(() => comparisons().length === 0, 'the comparison to be closed');
    }
});

test('comparison: another function with the same description does not matter', async () => {
    const { commit } = createDirectory('namesakes');
    const withFunctions = (...functions: readonly (readonly [string, string])[]): string =>
        functions.map(([name, statement]) => `// Runs it\nexport function ${name}() {\n    ${statement}\n}\n`).join('\n');
    commit('a.ts', withFunctions(['first', 'one();'], ['second', 'two();']), OLD_TIME);
    commit('a.ts', withFunctions(['first', 'one();'], ['second', 'two(2);']), NEW_TIME);
    const editor = await open('namesakes/a.ts');
    const { analysis } = await services();
    const statuses = (): string => (analysis.peek(editor.document)?.blocks ?? []).filter(({ summary }) => summary === 'Runs it').map(({ freshness }) => freshness).join(' ');
    await until(() => statuses() === 'FRESH STALE', 'the second one to be outdated');
    await replace(editor, `${withFunctions(['first', 'one();'])}\n`, '');
    await until(() => statuses() === 'STALE', 'the first one to be gone');
    putCursor(editor, 'two(2);');
    await run('showChanges');
    const comparison = await untilCompared();
    assert.match(comparison.tab.label, /^a\.ts: second · Code when it was described/);
    assert.equal(formerText(comparison), withFunctions(['second', 'two();']));

    // Renamed while it is compared: the button is still there and tells what to do
    const right = vscode.window.activeTextEditor;
    assert.ok(right);
    await replace(right, 'second', 'third');
    await until(() => analysis.peek(editor.document)?.blocks.some(({ symbolName, freshness }) => symbolName === 'third' && freshness === 'STALE'), 'the other name');
    const workbench = await Workbench.connect();
    try {
        const { x, y } = await until(() => workbench.evaluate<{ x: number; y: number }>(BUTTON), 'the button');
        await workbench.click(x, y);
        await untilNotified('The block or its description has changed in the meantime. Please compare it again.');
    } finally {
        workbench.close();
    }
});

test('comparison: verified code is kept although the file is closed when it changes', async () => {
    const { write } = createDirectory('closed');
    const folder = vscode.workspace.workspaceFolders?.[0];
    assert.ok(folder);
    // Unlike documents opened by an extension, this one is closed together with its tab
    const show = async (): Promise<vscode.TextEditor> => {
        await vscode.commands.executeCommand('vscode.open', vscode.Uri.joinPath(folder.uri, 'closed/a.ts'));
        return until(() => vscode.window.activeTextEditor, 'the file to be shown');
    };
    write('a.ts', textWith('a(1);'));
    const editor = await show();
    await run('markAccurate', { uri: editor.document.uri.toString(), ...(await blockIn(editor, 'Starts it')) });
    await untilFreshness(editor, 'Starts it', 'FRESH');
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    await until(() => editor.document.isClosed, 'the file to be closed');
    write('a.ts', textWith('a(2);'));
    const again = await show();
    await untilFreshness(again, 'Starts it', 'STALE');
    putCursor(again, 'a(2);');
    await run('showChanges');
    assert.equal(formerText(await untilCompared()), textWith('a(1);'));
});

test('comparison: a description verified without saving counts', async () => {
    const editor = await openOutdated('unsaved');
    await run('markAccurate', { uri: editor.document.uri.toString(), ...(await blockIn(editor, 'Starts it')) });
    await untilFreshness(editor, 'Starts it', 'FRESH');
    await replace(editor, 'a(3);', 'a(4);');
    await untilFreshness(editor, 'Starts it', 'STALE');
    putCursor(editor, 'a(4);');
    await run('showChanges');
    assert.equal(formerText(await untilCompared()), textWith('a(1);', 'a(3);'));
});

test('comparison: nothing is recorded about files elsewhere', async () => {
    const directory = mkdtempSync(join(tmpdir(), 'semantic-outside-'));
    try {
        writeFileSync(join(directory, 'a.ts'), textWith('elsewhere(1);'));
        const editor = await vscode.window.showTextDocument(vscode.Uri.file(join(directory, 'a.ts')));
        await run('markAccurate', { uri: editor.document.uri.toString(), ...(await blockIn(editor, 'Starts it')) });
        await replace(editor, 'elsewhere(1);', 'elsewhere(2);');
        await untilFreshness(editor, 'Starts it', 'STALE');
        putCursor(editor, 'elsewhere(2);');
        await run('showChanges');
        await untilNotified('was not found, as nothing is recorded about files outside of the workspace.');
    } finally {
        rmSync(directory, { recursive: true });
    }
});

test('comparison: does not take the place of the file or of the list of blocks', async () => {
    const { commit } = createDirectory('previewed');
    commit('a.ts', textWith('a(1);'), OLD_TIME);
    commit('a.ts', textWith('a(2);'), NEW_TIME);
    const folder = vscode.workspace.workspaceFolders?.[0];
    assert.ok(folder);
    const editor = await vscode.window.showTextDocument(vscode.Uri.joinPath(folder.uri, 'previewed/a.ts'), { preview: true });
    await untilFreshness(editor, 'Starts it', 'STALE');
    await vscode.commands.executeCommand('semanticUnderstanding.blocks.focus');
    await vscode.window.showTextDocument(editor.document);
    putCursor(editor, 'a(2);');
    await run('showChanges');
    await untilCompared();
    assert.equal(vscode.window.tabGroups.activeTabGroup.tabs.length, 2, 'the file and the comparison');

    const workbench = await Workbench.connect();
    try {
        const rows = `[...document.querySelectorAll('.pane .monaco-list-row')].map((row) => row.textContent).filter((text) => text.includes('Starts it')).length`;
        await until(async () => (await workbench.evaluate<number>(rows)) > 0, 'the list of blocks');
        await vscode.commands.executeCommand('workbench.action.compareEditor.focusSecondarySide');
        await until(() => vscode.window.activeTextEditor?.document.uri.scheme === SCHEME, 'the left side to be active');
        await delay(500);
        assert.ok((await workbench.evaluate<number>(rows)) > 0, 'the list must stay');
    } finally {
        workbench.close();
        await vscode.commands.executeCommand('workbench.view.explorer');
    }
});
