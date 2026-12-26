import { strict as assert } from 'node:assert';
import { execFileSync } from 'node:child_process';
import { mkdirSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import * as vscode from 'vscode';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { Services } from '../../../src/services.ts';
import { assertSettled, cardNames, expandAll, untilCards } from './cardSupport.ts';
import { run, services, untilNotified } from './editingSupport.ts';
import { delay, open, report, test, until, visibleLines, Workbench } from './harness.ts';

const HINT = 'Run the command again to go back.';

const TEXT = `import { a } from './a';
import { b } from './b';
import { c } from './c';

export function one() {
    a();
    b();
}

export function two() {
    for (const x of c()) {
        a(x);
    }
    b();
}

export function three() {
    c();
}
`;

/** Creates an empty directory in the workspace and a function running git in it. */
function createDirectory(name: string): { readonly write: (file: string, text: string) => void; readonly git: (...args: readonly string[]) => void } {
    const folder = vscode.workspace.workspaceFolders?.[0];
    assert.ok(folder);
    const directory = join(folder.uri.fsPath, name);
    rmSync(directory, { recursive: true, force: true });
    mkdirSync(directory);
    const settings = ['user.name=Test', 'user.email=test@example.com', 'commit.gpgsign=false', 'core.autocrlf=false', 'core.hooksPath='];
    return {
        write: (file, text) => writeFileSync(join(directory, file), text),
        git: (...args) => void execFileSync('git', [...settings.flatMap((setting) => ['-c', setting]), ...args], { cwd: directory, stdio: 'ignore' }),
    };
}

/** Commits `text` as `<name>/<file>` to a new repository and opens the file, in which `edited` has been written since. */
async function openChanged(name: string, text: string, edited: string, file = 'a.ts'): Promise<vscode.TextEditor> {
    const { write, git } = createDirectory(name);
    write(file, text);
    git('init', '--initial-branch=main');
    git('add', '.');
    git('commit', '-m', 'Add');
    write(file, edited);
    const editor = await open(`${name}/${file}`);
    await expandAll(editor);
    return editor;
}

/** The blocks of a file with the given name. */
function blocksNamed({ analysis }: Services, { document }: vscode.TextEditor, name: string): SemanticBlock[] {
    return (analysis.peek(document)?.blocks ?? []).filter(({ symbolName }) => symbolName === name);
}

async function replace(editor: vscode.TextEditor, from: string, to: string): Promise<void> {
    const { document } = editor;
    const start = document.getText().indexOf(from);
    assert.ok(start >= 0, from);
    const range = new vscode.Range(document.positionAt(start), document.positionAt(start + from.length));
    assert.ok(await editor.edit((edit) => edit.replace(range, to)));
}

function unchangedTest(name: string, body: (workbench: Workbench) => Promise<void>): void {
    test(`unchanged code: ${name}`, async () => {
        const workbench = await Workbench.connect();
        try {
            await body(workbench);
        } finally {
            workbench.close();
        }
    });
}

/** Waits until the status bar shows a message about changes, or none. */
async function untilResult(workbench: Workbench, expected: string): Promise<void> {
    const script = `[...document.querySelectorAll('.statusbar-item')].map((item) => item.textContent.trim()).filter((text) => text.includes('since')).join()`;
    let shown = '';
    await until(async () => (shown = await workbench.evaluate<string>(script)) === expected, expected).catch(() => assert.equal(shown, expected));
}

unchangedTest('only changed blocks are open, and running it again goes back', async (workbench) => {
    const { analysis, cards } = await services();
    const editor = await openChanged('unchanged', TEXT, TEXT);
    const { document } = editor;
    await run('collapseUnchanged');
    await untilNotified('No code or comment has changed since the last commit.');
    assert.deepEqual(await cardNames(editor), []);

    await analysis.get(document);
    await cards.collapse(editor, blocksNamed(await services(), editor, 'two'));
    await untilCards(editor, ['two']);
    // Not saved
    await replace(editor, '    b();\n}\n\nexport function three', '    b(1);\n}\n\nexport function three');
    editor.selection = new vscode.Selection(5, 4, 5, 4);
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'three']);
    await untilResult(workbench, `1 block changed since the last commit. ${HINT}`);
    await assertSettled(editor);
    assert.deepEqual(await cardNames(editor), ['one', 'three']);
    assert.ok([9, 10, 11, 12, 13, 14].every((line) => visibleLines(editor).includes(line)), 'the changed function is open');
    report(`shot  ${await workbench.screenshot('unchanged-dark')}`);

    // Looking into a card does not lose the way back
    const three = cards.collapsedBlocks(editor).filter(({ symbolName }) => symbolName === 'three');
    await cards.expand(editor, three);
    await untilCards(editor, ['one']);
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'three']);
    await run('collapseUnchanged');
    await untilCards(editor, ['two']);
    await untilResult(workbench, '');
    await assertSettled(editor);

    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'three']);
    await run('collapseAll');
    await untilCards(editor, ['one', 'two', 'three']);
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'three'], 'a new comparison instead of the way back');
});

unchangedTest('compares with the main branch what is committed', async (workbench) => {
    const { write, git } = createDirectory('unchanged-branch');
    write('a.ts', TEXT);
    git('init', '--initial-branch=main');
    git('add', '.');
    git('commit', '-m', 'Add');
    git('checkout', '-b', 'feature');
    write('a.ts', TEXT.replace('    c();\n', ''));
    write('b.ts', TEXT);
    git('add', '.');
    git('commit', '-m', 'Change');
    const editor = await open('unchanged-branch/a.ts');
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'two']);
    await untilResult(workbench, `1 block changed since the last commit shared with main. ${HINT}`);

    await open('unchanged-branch/b.ts');
    await run('collapseUnchanged');
    await untilResult(workbench, '');
    await untilNotified('all of this file is new since the last commit shared with main.');
    git('checkout', '--orphan', 'alone');
    git('commit', '-m', 'Start anew');
    await run('collapseUnchanged');
    await untilNotified('No code or comment has changed since the last commit. No commit shared with main was found.');
});

unchangedTest('tells why nothing can be compared', async (workbench) => {
    const { write, git } = createDirectory('unchanged-new');
    write('a.ts', TEXT);
    write('b.ts', 'a();\n');
    // The workspace itself is no repository
    const editor = await open('unchanged-new/a.ts');
    await run('collapseUnchanged');
    await untilNotified('This file is not in a Git repository.');
    git('init');
    await run('collapseUnchanged');
    await untilNotified('There is no commit to compare with yet.');
    git('add', 'b.ts');
    git('commit', '-m', 'Add');
    await run('collapseUnchanged');
    await untilNotified('This file is new since the last commit, so there is nothing to collapse.');
    assert.deepEqual(await cardNames(editor), []);

    await replace(await open('unchanged-new/b.ts'), 'a();', 'b();');
    await run('collapseUnchanged');
    await untilResult(workbench, 'Code outside of blocks changed since the last commit.');
    const untitled = await vscode.workspace.openTextDocument({ language: 'typescript', content: TEXT });
    await vscode.window.showTextDocument(untitled, vscode.ViewColumn.One);
    await run('collapseUnchanged');
    await untilNotified('Git is only used for files in trusted workspaces.');
});

unchangedTest('folds that hide a change are unfolded, others are not', async () => {
    const isHidden = (editor: vscode.TextEditor, line: number): boolean => !visibleLines(editor).includes(line);
    for (const [index, edited, hidden] of [
        [1, TEXT.replace('b(', 'b2('), true],
        [2, TEXT.replace("'./b'", "'./b2'"), false],
        [3, TEXT.replace("import { b } from './b';\n", ''), false],
    ] as const) {
        const editor = await openChanged(`unchanged-folds-${index}`, TEXT, edited);
        await until(async () => {
            await vscode.commands.executeCommand('editor.fold', { selectionLines: [0], levels: 1 });
            return isHidden(editor, 1);
        }, 'the imports to be folded');
        await run('collapseUnchanged');
        await untilCards(editor, index === 1 ? ['two', 'three'] : ['one', 'two', 'three']);
        await assertSettled(editor);
        assert.equal(isHidden(editor, 1), hidden, `the imports of version ${index}`);
        await vscode.commands.executeCommand('editor.unfoldAll');
    }
});

unchangedTest('nothing is hidden out of view', async () => {
    const lines = (count: number, indentation: string): string => `${indentation}a();\n`.repeat(count);
    const branches = `    if (a) {\n${lines(40, '        ')}    } else {\n${lines(40, '        ')}    }\n`;
    const text = `${TEXT}\nexport function four() {\n${branches}}\n\nexport function five() {\n${lines(80, '    ')}}\n`;
    const elseLine = text.split('\n').findIndex((line) => line.includes('} else {'));
    const start = text.lastIndexOf('        a();\n');
    const editor = await openChanged('unchanged-view', text, `${text.slice(0, start)}        z();\n${text.slice(start + 13)}`);
    const { document } = editor;
    const changedLine = document.positionAt(start).line;
    assert.match(document.lineAt(changedLine).text, /z\(\)/);
    // One branch of the changed statement and the imports, both out of view
    editor.revealRange(new vscode.Range(document.lineCount - 1, 0, document.lineCount - 1, 0));
    await until(() => !visibleLines(editor).includes(elseLine) && !visibleLines(editor).includes(0), 'the end of the file to be shown');
    await vscode.commands.executeCommand('editor.fold', { selectionLines: [elseLine], levels: 1 });
    await run('collapseUnchanged');
    await assertSettled(editor);
    for (const line of [changedLine, elseLine, 0]) {
        editor.revealRange(new vscode.Range(line, 0, line, 0), vscode.TextEditorRevealType.InCenter);
        await until(() => visibleLines(editor).includes(line), `line ${line} to be shown`);
        await assertSettled(editor);
        assert.ok(visibleLines(editor).includes(line), `line ${line} is still there`);
        assert.ok(!(await cardNames(editor)).includes('four'), 'the changed function does not become a card');
    }
    assert.deepEqual(await cardNames(editor), ['one', 'two', 'three', 'five']);
});

unchangedTest('removed functions are named until the user has seen it', async (workbench) => {
    const editor = await openChanged('unchanged-removed', TEXT, TEXT.replace(/export function one[^}]*}\n\n/, '').replace('b();', 'b(1);'));
    await run('collapseUnchanged');
    const message = `1 block changed since the last commit. Removed: one. ${HINT}`;
    await untilResult(workbench, message);
    await untilNotified(message);
    await untilCards(editor, ['three']);
});

unchangedTest('finds renamed files, whatever their line breaks and encoding', async () => {
    const { write, git } = createDirectory('unchanged-renamed');
    write('a.ts', `\uFEFF${TEXT.replace("'./a'", "'./ä'").replaceAll('\n', '\r\n')}`);
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    const { document } = await open('unchanged-renamed/a.ts');
    const to = vscode.Uri.joinPath(document.uri, '..', 'b.ts');
    const rename = new vscode.WorkspaceEdit();
    rename.renameFile(document.uri, to);
    assert.ok(await vscode.workspace.applyEdit(rename));
    const editor = await open('unchanged-renamed/b.ts');
    await run('collapseUnchanged');
    await untilNotified('No code or comment has changed since the last commit.');
    await replace(editor, 'c();\r\n}', 'c(1);\r\n}');
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'two']);
});

/** Folds the imports of a file in which one of them has changed. */
async function foldChangedImports(editor: vscode.TextEditor): Promise<void> {
    await until(async () => {
        await vscode.commands.executeCommand('editor.fold', { selectionLines: [0], levels: 1 });
        return !visibleLines(editor).includes(1);
    }, 'the imports to be folded');
    await assertSettled(editor);
}

unchangedTest('changes are shown even if folds are still being arranged', async () => {
    const { cards } = await services();
    const editor = await openChanged('unchanged-busy', TEXT, TEXT.replace("'./b'", "'./b2'"));
    await foldChangedImports(editor);
    await cards.collapse(editor, blocksNamed(await services(), editor, 'two'));
    await untilCards(editor, ['two']);
    // Replaces code together with the end of a card, after which VS Code has to forget folds there
    const start = editor.document.getText().indexOf('    for (const x');
    const end = editor.document.getText().indexOf('export function three');
    const range = new vscode.Range(editor.document.positionAt(start), editor.document.positionAt(end));
    assert.ok(await editor.edit((edit) => edit.replace(range, '    for (const y of c()) {\n        a(y);\n    }\n    b();\n}\n\n')));
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'three']);
    await assertSettled(editor);
    assert.ok(visibleLines(editor).includes(1), 'the changed import');
    assert.deepEqual(await cardNames(editor), ['one', 'three']);
});

unchangedTest('changes are shown even if the focus was in another input', async () => {
    const { cards } = await services();
    const editor = await openChanged('unchanged-focus', TEXT, TEXT.replace("'./b'", "'./b2'").replace('    c();\n', '    c(1);\n'));
    await foldChangedImports(editor);
    await cards.collapse(editor, blocksNamed(await services(), editor, 'three'));
    await untilCards(editor, ['three']);
    // Like the inputs for commit messages and chats, it does not count as an editor, but VS Code applies folding commands to it
    await vscode.commands.executeCommand('workbench.debug.action.focusRepl');
    await delay(500);
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'two']);
    await assertSettled(editor);
    await vscode.commands.executeCommand('workbench.action.closePanel');
    assert.ok(visibleLines(editor).includes(1), 'the changed import');
    assert.deepEqual(await cardNames(editor), ['one', 'two']);
});

unchangedTest('changes are shown even if the focus is lost while the command is running', async () => {
    const { cards } = await services();
    const editor = await openChanged('unchanged-lost-focus', TEXT, TEXT.replace("'./b'", "'./b2'").replace('    c();\n', '    c(1);\n'));
    await foldChangedImports(editor);
    await cards.collapse(editor, blocksNamed(await services(), editor, 'three'));
    await untilCards(editor, ['three']);
    const running = cards.collapseUnchanged(editor);
    await vscode.commands.executeCommand('workbench.debug.action.focusRepl');
    await running;
    await vscode.window.showTextDocument(editor.document, vscode.ViewColumn.One);
    await untilCards(editor, ['one', 'two']);
    await until(() => visibleLines(editor).includes(1), 'the changed import');
    await assertSettled(editor);
    await vscode.commands.executeCommand('workbench.action.closePanel');
    assert.deepEqual(await cardNames(editor), ['one', 'two']);

    // What the user folds from now on stays folded
    await foldChangedImports(editor);
    assert.ok(!visibleLines(editor).includes(1));
});

unchangedTest('the user can fold everything afterwards, also what has not been in view yet', async () => {
    const long = (name: string): string => `export function ${name}() {\n${'    a();\n'.repeat(60)}}\n`;
    const text = ['one', 'two', 'three', 'four'].map(long).join('\n');
    const changed = text.replaceAll(/(function (?:one|three|four)\(\) \{\n) {4}a/g, '$1    b');
    const editor = await openChanged('unchanged-fold-all', text, changed);
    await run('collapseUnchanged');
    await untilCards(editor, ['two']);
    await vscode.commands.executeCommand('editor.foldAll');
    await untilCards(editor, ['one', 'two', 'three', 'four']);
    await assertSettled(editor);
    assert.deepEqual(await cardNames(editor), ['one', 'two', 'three', 'four']);
});

unchangedTest('going back does not lose cards that a syntax error hides', async () => {
    const { cards } = await services();
    const { write, git } = createDirectory('unchanged-error');
    write('a.ts', TEXT);
    git('init');
    git('add', '.');
    git('commit', '-m', 'Add');
    let editor = await open('unchanged-error/a.ts');
    await cards.collapse(editor, blocksNamed(await services(), editor, 'three'));
    await untilCards(editor, ['three']);
    await vscode.commands.executeCommand('workbench.action.closeActiveEditor');
    write('a.ts', TEXT.replace('three() {', 'three() '));
    editor = await open('unchanged-error/a.ts');
    await run('collapseUnchanged');
    await untilCards(editor, ['one', 'two']);
    await run('collapseUnchanged');
    await untilCards(editor, []);
    await replace(editor, 'three() ', 'three() {');
    await untilCards(editor, ['three'], 'the card to return with its function');
});

unchangedTest('leaves a file alone that the user has left in the meantime', async (workbench) => {
    const { write } = createDirectory('unchanged-other');
    write('other.ts', TEXT);
    const editor = await openChanged('unchanged-left', TEXT, TEXT.replace('b();', 'b(1);'));
    const running = (await services()).cards.collapseUnchanged(editor);
    await open('unchanged-other/other.ts');
    await running;
    await untilResult(workbench, '');
    const again = await open('unchanged-left/a.ts');
    await assertSettled(again);
    assert.deepEqual(await cardNames(again), []);
});
