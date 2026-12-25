import { strict as assert } from 'node:assert';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import * as vscode from 'vscode';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import { readGitObjects } from '../../../src/core/git/objects.ts';
import { decodeFromGit } from '../../../src/editor/gitText.ts';
import type { AnalysisService, Services } from '../../../src/services.ts';
import { delay, open, test, until } from './harness.ts';

const STEP = 'Check the header';

async function analysisService(): Promise<AnalysisService> {
    const extension = vscode.extensions.getExtension<Services>('semanticunderstanding.semantic-understanding');
    assert.ok(extension, 'the extension must be installed');
    return (await extension.activate()).analysis;
}

function workspacePath(...segments: readonly string[]): string {
    const folder = vscode.workspace.workspaceFolders?.[0];
    assert.ok(folder, 'the test workspace must be open');
    return join(folder.uri.fsPath, ...segments);
}

/** The latest known version of the block with the given summary. */
function find(analysis: AnalysisService, document: vscode.TextDocument, summary: string): SemanticBlock | undefined {
    return analysis.peek(document)?.blocks.find((block) => block.summary === summary);
}

async function untilFreshness(document: vscode.TextDocument, summary: string, freshness: string): Promise<SemanticBlock> {
    const analysis = await analysisService();
    const isReached = () => {
        const block = find(analysis, document, summary);
        return block?.freshness === freshness ? block : undefined;
    };
    return until(isReached, `"${summary}" to be ${freshness}`);
}

async function replace(editor: vscode.TextEditor, line: number, from: string, to: string): Promise<void> {
    const start = editor.document.lineAt(line).text.indexOf(from);
    assert.ok(start >= 0, `line ${line} must contain "${from}"`);
    assert.ok(await editor.edit((edit) => edit.replace(new vscode.Range(line, start, line, start + from.length), to)));
}

/** Recorded code hashes of the test workspace by identity key. */
function storedHashes(): Record<string, { readonly bodyHash: string }> {
    const path = workspacePath('.vscode', 'semantic-hashes.json');
    return existsSync(path) ? (JSON.parse(readFileSync(path, 'utf8')) as { verified: Record<string, { bodyHash: string }> }).verified : {};
}

test('analysis: finds the blocks of the current version of a file', async () => {
    const analysis = await analysisService();
    const { document } = await open('sample.rs');
    const [first, second] = await Promise.all([analysis.get(document), analysis.get(document)]);
    assert.ok(first);
    assert.equal(first, second, 'concurrent requests share one analysis');
    assert.equal(first, analysis.peek(document));
    assert.equal(first.version, document.version);
    assert.equal(first.language.id, 'rust');
    assert.equal(first.source.root.type, 'source_file');

    const step = first.blocks.find((block) => block.summary === STEP);
    assert.ok(step);
    assert.deepEqual([step.startLine, step.endLine, step.kind, step.description], [4, 7, 'VALIDATION', 'Rejects unknown versions.']);
});

test('analysis: follows edits', async () => {
    const analysis = await analysisService();
    const editor = await open('sample.rs');
    const { document } = editor;
    await analysis.get(document);

    const announced: number[] = [];
    const subscription = analysis.onDidChange((changed) => {
        if (changed === document) {
            announced.push(analysis.peek(document)?.version ?? 0);
        }
    });
    try {
        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// first\n'));
        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// second\n'));
        assert.deepEqual(announced, [], 'edits are not analyzed at once');
        await until(() => announced.at(-1) === document.version, 'the analysis of the last edit');
        assert.deepEqual(new Set(announced), new Set([document.version]), 'intermediate versions are skipped');
        assert.equal(find(analysis, document, STEP)?.startLine, 6);

        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// third\n'));
        const current = await analysis.get(document);
        assert.equal(current?.version, document.version, 'explicit requests do not wait for the delay');
        assert.equal(find(analysis, document, STEP)?.startLine, 7);
    } finally {
        subscription.dispose();
    }
});

test('analysis: only covers editable files of supported languages', async () => {
    const analysis = await analysisService();
    const plain = await vscode.workspace.openTextDocument({ language: 'plaintext', content: '// @step: No\n// @end' });
    assert.equal(analysis.isSupported(plain), false);
    assert.equal(await analysis.get(plain), undefined);

    const untitled = await vscode.workspace.openTextDocument({ language: 'python', content: '# @step: Load\nx = 1\n# @end' });
    assert.equal(analysis.isSupported(untitled), true);
    assert.deepEqual((await analysis.get(untitled))?.blocks.map((block) => block.summary), ['Load']);

    const provider = vscode.workspace.registerTextDocumentContentProvider('semantic-test', { provideTextDocumentContent: () => 'fn main() {\n}' });
    try {
        const internal = await vscode.workspace.openTextDocument(vscode.Uri.parse('semantic-test:/old/sample.rs'));
        assert.equal(analysis.isSupported(internal), false);
    } finally {
        provider.dispose();
    }
});

test('analysis: finds the blocks of other versions of a file', async () => {
    const analysis = await analysisService();
    const { document } = await open('sample.rs');
    const current = await analysis.get(document);
    const text = '// @step: Before\r\nfn before() {\r\n    a();\r\n}\r\n// @end\r\n';
    const [other, broken, huge] = await Promise.all([
        analysis.analyzeOther(document, text),
        analysis.analyzeOther(document, 'fn ('),
        analysis.analyzeOther(document, 'x'.repeat(2_000_000)),
    ]);
    assert.deepEqual(other?.blocks.map(({ startLine, endLine, summary }) => `${startLine}-${endLine} ${summary}`), ['0-4 Before', '1-3 fn before(...)']);
    assert.equal(other.lines[1], 'fn before() {');
    assert.deepEqual(broken, { lines: ['fn ('], blocks: [] }, 'syntax errors are no obstacle');
    assert.equal(huge, undefined);
    // Below the limit, but not if both characters of each line break counted
    const large = await analysis.analyzeOther(document, `${'// 5678901234567890123'}\r\n`.repeat(63_000));
    assert.equal(large?.lines.length, 63_001);
    assert.equal(analysis.peek(document), current, 'the analysis of the editor is not affected');
    assert.equal(current?.source.root.type, 'source_file');
});

test('analysis: skips huge files', async () => {
    const analysis = await analysisService();
    writeFileSync(workspacePath('huge.rs'), '// @step: Huge\nlet x = 1;\n// @end\n'.repeat(50_000));
    try {
        const { document } = await open('huge.rs');
        assert.equal(analysis.isSupported(document), true);
        assert.equal(await analysis.get(document), undefined);
    } finally {
        rmSync(workspacePath('huge.rs'));
    }
});

test('analysis: reacts to the setting for regions', async () => {
    const analysis = await analysisService();
    const content = '// region Helpers\nint a;\n// endregion\n';
    const document = await vscode.workspace.openTextDocument({ language: 'java', content });
    const summaries = () => analysis.peek(document)?.blocks.map((block) => block.summary).join();
    await until(() => summaries() === 'Helpers', 'the region to be found');
    const configuration = vscode.workspace.getConfiguration('semanticUnderstanding');
    await configuration.update('recognizeRegions', false, vscode.ConfigurationTarget.Global);
    try {
        await until(() => summaries() === '', 'the region to disappear');
    } finally {
        await configuration.update('recognizeRegions', undefined, vscode.ConfigurationTarget.Global);
    }
    await until(() => summaries() === 'Helpers', 'the region to be found again');
});

test('analysis: records fresh descriptions and flags them as stale after an edit', async () => {
    const analysis = await analysisService();
    const editor = await open('sample.rs');
    const { document } = editor;
    await untilFreshness(document, STEP, 'FRESH');
    const recorded = () => Object.entries(storedHashes()).find(([key]) => key.startsWith('sample.rs::VALIDATION::'));
    const [key, { bodyHash }] = await until(recorded, 'the hash to be stored');
    assert.match(key, /::[0-9a-f]{12}#0$/);
    assert.match(bodyHash, /^[0-9a-f]{12}$/);

    await replace(editor, 6, 'parse(req)', 'decode(req)');
    const stale = await untilFreshness(document, STEP, 'STALE');
    await replace(editor, 6, 'decode(req)', 'parse(req)');
    await untilFreshness(document, STEP, 'FRESH');
    await replace(editor, 6, 'parse(req)', 'decode(req)');
    await untilFreshness(document, STEP, 'STALE');

    await analysis.markFresh(document, stale);
    assert.equal(find(analysis, document, STEP)?.freshness, 'FRESH', 'marking takes effect immediately');
    // A comment or different formatting does not make the description stale
    await editor.edit((edit) => edit.insert(new vscode.Position(7, 0), '    // Note\n\n'));
    await analysis.get(document);
    assert.equal(find(analysis, document, STEP)?.freshness, 'FRESH');

    await vscode.commands.executeCommand('workbench.action.files.revert');
    await analysis.get(document);
    assert.equal(find(analysis, document, STEP)?.freshness, 'FRESH', 'discarding the changes discards what was verified about them');
    assert.equal(storedHashes()[key]?.bodyHash, bodyHash, 'nothing about unsaved code is stored');
});

test('analysis: undoing changes also undoes what was verified about them', async () => {
    const analysis = await analysisService();
    const editor = await open('sample.rs');
    const { document } = editor;
    await untilFreshness(document, STEP, 'FRESH');
    await replace(editor, 6, 'parse(req)', 'decode(req)');
    await analysis.markFresh(document, await untilFreshness(document, STEP, 'STALE'));
    assert.equal(find(analysis, document, STEP)?.freshness, 'FRESH');

    await vscode.commands.executeCommand('undo');
    await until(() => !document.isDirty, 'the document to be unchanged again');
    await analysis.get(document);
    await untilFreshness(document, STEP, 'FRESH');
    await replace(editor, 6, 'parse(req)', 'decode(req)');
    await untilFreshness(document, STEP, 'STALE');
});

/**
 * Creates a repository with a `file` in which the code of the step "Old" is newer than its description.
 *
 * @param encode Turns the text of the file into its content.
 */
function createHistory(directory: string, encode = (text: string): string | Buffer => text, file = 'steps.rs'): void {
    const git = (date: number, ...args: readonly string[]): void => {
        const identity = ['-c', 'user.name=Test', '-c', 'user.email=test@example.com', '-c', 'commit.gpgsign=false'];
        const env = { ...process.env, GIT_AUTHOR_DATE: `${date} +0000`, GIT_COMMITTER_DATE: `${date} +0000` };
        execFileSync('git', [...identity, ...args], { cwd: directory, env, stdio: 'ignore' });
    };
    const code = (value: number) => `// @step: Old\nlet x = ${value};\n// @end\n\n// @step: Current\nlet y = 1;\n// @end\n${'let z = 1;\n'.repeat(5)}`;
    writeFileSync(join(directory, file), encode(code(1)));
    git(1700000000, 'init');
    git(1700000000, 'add', '.');
    git(1700000000, 'commit', '-m', 'first');
    writeFileSync(join(directory, file), encode(code(2)));
    git(1700005000, 'commit', '-am', 'second');
}

test('analysis: judges descriptions by the history of their lines', async () => {
    const analysis = await analysisService();
    const directory = workspacePath('history');
    mkdirSync(directory);
    createHistory(directory);

    const editor = await open('history/steps.rs');
    const { document } = editor;
    const old = await untilFreshness(document, 'Old', 'STALE');
    await untilFreshness(document, 'Current', 'FRESH');
    const keys = () => Object.keys(storedHashes()).filter((key) => key.startsWith('history/steps.rs::'));
    await until(() => keys().length === 1, 'only the fresh description to be stored');

    await analysis.markFresh(document, old);
    assert.equal(find(analysis, document, 'Old')?.freshness, 'FRESH');
    await until(() => keys().length === 2, 'the verified description to be stored');

    // Descriptions typed since the last save are stored as they are when saving
    await replace(editor, 4, 'Current', 'Curr');
    await untilFreshness(document, 'Curr', 'FRESH');
    await replace(editor, 4, 'Curr', 'Renamed');
    await untilFreshness(document, 'Renamed', 'FRESH');
    assert.equal(keys().length, 2);
    assert.ok(await document.save());
    await until(() => keys().length === 3, 'the final description to be stored');
});

async function rename(from: string, to: string): Promise<void> {
    const edit = new vscode.WorkspaceEdit();
    edit.renameFile(vscode.Uri.file(workspacePath(from)), vscode.Uri.file(workspacePath(to)));
    assert.ok(await vscode.workspace.applyEdit(edit));
}

function openDocument(path: string): vscode.TextDocument | undefined {
    return vscode.workspace.textDocuments.find(({ uri, isClosed }) => !isClosed && uri.fsPath === workspacePath(path));
}

/** Files with recorded code hashes in directories starting with `prefix`, each as often as it has descriptions. */
function storedFiles(prefix: string): string[] {
    return Object.keys(storedHashes()).map((key) => key.split('::')[0] ?? '').filter((path) => path.startsWith(prefix));
}

test('analysis: what is known about files follows them when they are renamed', async () => {
    mkdirSync(workspacePath('renames', 'src'), { recursive: true });
    createHistory(workspacePath('renames'), undefined, 'src/steps.rs');
    await untilFreshness((await open('renames/src/steps.rs')).document, 'Old', 'STALE');
    await until(() => storedFiles('renames').length === 1, 'the fresh description to be stored');

    await rename('renames/src/steps.rs', 'renames/src/first.rs');
    await rename('renames/src', 'renames/lib');
    await rename('renames/lib/first.rs', 'renames/second.rs');
    const document = await until(() => openDocument('renames/second.rs'), 'the renamed file to be open');
    const paths = ['renames/second.rs', 'renames/lib/first.rs', 'renames/src/first.rs', 'renames/src/steps.rs'];
    assert.deepEqual((await analysisService()).gitPaths(document.uri), paths.map((path) => workspacePath(path)));
    await untilFreshness(document, 'Old', 'STALE');
    await untilFreshness(document, 'Current', 'FRESH');
    // Longer than it takes to write the file
    await delay(700);
    assert.deepEqual(storedFiles('renames'), ['renames/second.rs']);

    // Another file at a path that was used before has none of it
    const edit = new vscode.WorkspaceEdit();
    edit.deleteFile(document.uri);
    assert.ok(await vscode.workspace.applyEdit(edit));
    writeFileSync(workspacePath('renames', 'second.rs'), '// @step: Old\nlet x = 2;\n// @end\n');
    await untilFreshness((await open('renames/second.rs')).document, 'Old', 'FRESH');
});

test('analysis: what was verified about unsaved text survives renaming', async () => {
    writeFileSync(workspacePath('unsaved.rs'), '// @step: First\nlet x = 1;\n// @end\n\n// @step: Second\nlet x = 1;\n// @end\n');
    const editor = await open('unsaved.rs');
    await untilFreshness(editor.document, 'First', 'FRESH');
    await until(() => storedFiles('unsaved').length === 2, 'the fresh descriptions to be stored');
    await replace(editor, 1, '1', '2');
    await replace(editor, 5, '1', '2');
    await (await analysisService()).markFresh(editor.document, await untilFreshness(editor.document, 'First', 'STALE'));

    await rename('unsaved.rs', 'unsaved2.rs');
    const document = await until(() => openDocument('unsaved2.rs'), 'the renamed file to be open');
    assert.ok(document.isDirty);
    await untilFreshness(document, 'Second', 'STALE');
    await untilFreshness(document, 'First', 'FRESH');
    assert.ok(await document.save());
    const stored = () => Object.entries(storedHashes()).filter(([key]) => key.startsWith('unsaved2.rs::')).map(([, { bodyHash }]) => bodyHash);
    await until(() => new Set(stored()).size === 2, 'the hash of the changed code to be stored');
    rmSync(workspacePath('unsaved2.rs'));
});

test('analysis: moving an outdated block does not verify its description', async () => {
    mkdirSync(workspacePath('moved'));
    createHistory(workspacePath('moved'));
    const editor = await open('moved/steps.rs');
    const { document } = editor;
    await untilFreshness(document, 'Old', 'STALE');
    const text = document.getText(new vscode.Range(0, 0, 4, 0));
    await editor.edit((edit) => {
        edit.delete(new vscode.Range(0, 0, 4, 0));
        edit.insert(document.lineAt(document.lineCount - 1).range.end, `\n${text}`);
    });
    assert.ok(await document.save());
    await (await analysisService()).get(document);
    // Longer than it takes to ask git and to write the file
    await delay(1000);
    assert.equal(find(await analysisService(), document, 'Old')?.freshness, 'STALE');
    assert.equal(storedFiles('moved').length, 1);
});

test('analysis: descriptions shared by functions of the same name keep their status', async () => {
    const analysis = await analysisService();
    const textOf = (bodies: string): string =>
        bodies.split(' ').map((body) => `// Creates a new instance.\nfn new() {\n    ${body}();\n}\n`).join('\n');
    writeFileSync(workspacePath('siblings.rs'), textOf('a b'));
    const editor = await open('siblings.rs');
    const { document } = editor;
    const statuses = () => analysis.peek(document)?.blocks.map(({ freshness }) => freshness).join(' ');
    const write = async (bodies: string): Promise<void> => {
        const all = new vscode.Range(0, 0, document.lineCount, 0);
        assert.ok(await editor.edit((edit) => edit.replace(all, textOf(bodies))));
    };
    const change = async (bodies: string, expected: string): Promise<void> => {
        await write(bodies);
        await analysis.get(document);
        await until(() => statuses() === expected, `"${bodies}" to be ${expected}`);
        // Longer than it takes to ask git
        await delay(300);
        assert.equal(statuses(), expected);
    };
    const stored = () => storedFiles('siblings.rs').length;
    await until(() => stored() === 2, 'the baselines to be stored');

    await change('c a b', 'FRESH FRESH FRESH');
    await change('c a2 b', 'FRESH STALE FRESH');
    await change('d c a2 b', 'FRESH FRESH STALE FRESH');
    assert.ok(await document.save());
    await until(() => stored() === 4, 'all of them to be stored');
    await change('a2 b c d', 'STALE FRESH FRESH FRESH');
    // Cut and pasted, with time to analyze the text in between
    await change('b c d', 'FRESH FRESH FRESH');
    assert.ok(await document.save());
    await change('b c d a2', 'FRESH FRESH FRESH STALE');
    await change('b c d a', 'FRESH FRESH FRESH FRESH');
    await change('b c d a2', 'FRESH FRESH FRESH STALE');
    assert.ok(await document.save());
    // Longer than it takes to write the file
    await delay(700);
    assert.equal(stored(), 4);
    assert.equal(statuses(), 'FRESH FRESH FRESH STALE');

    // Saved right after a removal was taken back, before the text is analyzed again
    const hashes = storedHashes();
    await change('c d a2', 'FRESH FRESH STALE');
    await write('b c d a2');
    assert.ok(await document.save());
    await analysis.get(document);
    await delay(700);
    assert.equal(statuses(), 'FRESH FRESH FRESH STALE');
    assert.deepEqual(storedHashes(), hashes);
    rmSync(workspacePath('siblings.rs'));
});

test('analysis: changes of code that is incomplete for a moment are noticed', async () => {
    const analysis = await analysisService();
    const textOf = (first: string, isComplete = true): string =>
        [first, 'b'].map((body, index) => `// Creates it.\nfn ${index > 0 || isComplete ? 'new' : ''}() {\n    ${body}();\n}\n`).join('\n');
    writeFileSync(workspacePath('incomplete.rs'), textOf('a'));
    const editor = await open('incomplete.rs');
    const { document } = editor;
    const change = async (text: string, expected: string): Promise<void> => {
        assert.ok(await editor.edit((edit) => edit.replace(new vscode.Range(0, 0, document.lineCount, 0), text)));
        await analysis.get(document);
        const statuses = () => analysis.peek(document)?.blocks.map(({ freshness }) => freshness).join(' ');
        await until(() => statuses() === expected, `${JSON.stringify(text)} to be ${expected}`);
    };
    await until(() => storedFiles('incomplete.rs').length === 2, 'the baselines to be stored');

    await change(textOf('a2', false), 'FRESH');
    assert.ok(await document.save());
    await change(textOf('a2'), 'STALE FRESH');
    await change(textOf('a'), 'FRESH FRESH');
    await vscode.commands.executeCommand('workbench.action.files.revert');
    rmSync(workspacePath('incomplete.rs'));
});

test('analysis: judges files in other encodings', async () => {
    const encodings = {
        utf8bom: (text: string) => `\uFEFF${text}`,
        windows1252: (text: string) => Buffer.from(text.replace('Old', 'Größe'), 'latin1'),
    };
    for (const [encoding, encode] of Object.entries(encodings)) {
        const directory = workspacePath(`history-${encoding}`);
        mkdirSync(directory);
        createHistory(directory, encode);
        const document = await vscode.workspace.openTextDocument(vscode.Uri.file(join(directory, 'steps.rs')), { encoding });
        assert.equal(document.encoding, encoding);
        await vscode.window.showTextDocument(document);
        await untilFreshness(document, encoding === 'windows1252' ? 'Größe' : 'Old', 'STALE');
        await untilFreshness(document, 'Current', 'FRESH');

        const [former] = (await readGitObjects(directory, ['HEAD^:./steps.rs'])).contents;
        assert.ok(former);
        assert.equal(await decodeFromGit(former, document), document.getText().replace('x = 2', 'x = 1'));
    }
});

test('analysis: verifies nothing while the recorded hashes are unreadable', async () => {
    const { document } = await open('sample.rs');
    await untilFreshness(document, STEP, 'FRESH');
    const path = workspacePath('.vscode', 'semantic-hashes.json');
    const isStep = (key: string): boolean => key.startsWith('sample.rs::VALIDATION::');
    const key = await until(() => Object.keys(storedHashes()).find(isStep), 'the hash to be stored');
    const content = readFileSync(path, 'utf8');
    const outdated = content.replaceAll(storedHashes()[key]?.bodyHash ?? '', 'aaaaaaaaaaaa');
    writeFileSync(path, outdated);
    try {
        await untilFreshness(document, STEP, 'STALE');
        writeFileSync(path, `<<<<<<< HEAD\n${outdated}`);
        // As far as git knows
        await untilFreshness(document, STEP, 'FRESH');
        writeFileSync(path, outdated);
        await untilFreshness(document, STEP, 'STALE');
        // Longer than it takes to write the file
        await delay(700);
        assert.equal(storedHashes()[key]?.bodyHash, 'aaaaaaaaaaaa');
    } finally {
        writeFileSync(path, content);
    }
    await untilFreshness(document, STEP, 'FRESH');
});

test('analysis: notices verified descriptions of others', async () => {
    const { document } = await open('sample.rs');
    await untilFreshness(document, STEP, 'FRESH');
    const path = workspacePath('.vscode', 'semantic-hashes.json');
    const isStep = (key: string): boolean => key.startsWith('sample.rs::VALIDATION::');
    const key = await until(() => Object.keys(storedHashes()).find(isStep), 'the hash to be stored');
    const { bodyHash } = storedHashes()[key] ?? { bodyHash: '' };
    const content = readFileSync(path, 'utf8');
    assert.ok(content.includes(bodyHash));
    writeFileSync(path, content.replaceAll(bodyHash, 'aaaaaaaaaaaa'));
    try {
        await untilFreshness(document, STEP, 'STALE');
    } finally {
        writeFileSync(path, content);
    }
    await untilFreshness(document, STEP, 'FRESH');
});

test('analysis: does not run git in repositories outside of the workspace', async () => {
    const analysis = await analysisService();
    const directory = mkdtempSync(join(tmpdir(), 'semantic-understanding-outside-'));
    try {
        createHistory(directory);
        const document = await vscode.workspace.openTextDocument(vscode.Uri.file(join(directory, 'steps.rs')));
        await vscode.window.showTextDocument(document, vscode.ViewColumn.One);
        await analysis.get(document);
        assert.equal(analysis.gitPaths(document.uri), undefined);
        // Within the workspace, git answers in a fraction of that
        await delay(1500);
        assert.deepEqual(analysis.peek(document)?.blocks.map(({ summary, freshness }) => `${summary}: ${freshness}`), ['Old: UNKNOWN', 'Current: UNKNOWN']);
    } finally {
        rmSync(directory, { recursive: true });
    }
});

test('analysis: shows verified descriptions of others that are noticed while writing', async () => {
    const { document } = await open('sample.rs');
    await untilFreshness(document, STEP, 'FRESH');
    const path = workspacePath('.vscode', 'semantic-hashes.json');
    const isStep = (key: string): boolean => key.startsWith('sample.rs::VALIDATION::');
    const key = await until(() => Object.keys(storedHashes()).find(isStep), 'the hash to be stored');
    const { bodyHash } = storedHashes()[key] ?? { bodyHash: '' };
    const content = readFileSync(path, 'utf8');
    writeFileSync(workspacePath('recorded.rs'), '// @step: Recorded\nlet x = 1;\n// @end\n');
    try {
        const { document: other } = await open('recorded.rs');
        await untilFreshness(other, 'Recorded', 'FRESH');
        // The hash of the new file is written shortly afterwards, before VS Code can report the change made meanwhile
        writeFileSync(path, content.replaceAll(bodyHash, 'aaaaaaaaaaaa'));
        const end = Date.now() + 800;
        while (Date.now() < end);
        await until(() => Object.keys(storedHashes()).some((stored) => stored.startsWith('recorded.rs::')), 'the new hash to be stored');
        assert.equal(storedHashes()[key]?.bodyHash, 'aaaaaaaaaaaa', 'the change of others is kept');
        await untilFreshness(document, STEP, 'STALE');
    } finally {
        rmSync(workspacePath('recorded.rs'));
        writeFileSync(path, content);
    }
    await untilFreshness(document, STEP, 'FRESH');
});
