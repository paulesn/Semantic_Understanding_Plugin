import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import { blockNamed, editorScript, openAnalyzed, parkPointer, pointAt, positionOf, services, shootDetail, shootThemes, untilEqual, withSettings, withWorkbench } from './aidsSupport.ts';
import { delay, test, until, type Workbench } from './harness.ts';

const TYPESCRIPT = 'exits.ts';
const RUST = 'exits.rs';
const ENABLED = 'semanticUnderstanding.exitPoints.enabled';

const TYPESCRIPT_ICONS = [
    ...['11 return', '12 await', '16 continue', '18 continue', '19 break', '21 throw', '22 yield'],
    ...['30 return', '32 throw', '33 finally'],
];
const RUST_ICONS = ['3 propagate', '6 continue', '8 break', '10 propagate', '13 return', '22 throw'];

/** The icons displayed in the gutter as `<line number> <file name>`. */
async function gutterImages(workbench: Workbench, column = 1): Promise<string[]> {
    return workbench.evaluate(`(() => {
        ${editorScript(column)}
        return [...editor.querySelectorAll('.glyph-margin-widgets .cgmr')]
            .map((element) => ({ line: lineAt(element), image: /exits\\/([a-z_]+)\\.svg/.exec(getComputedStyle(element).backgroundImage)?.[1] }))
            .filter(({ image }) => image !== undefined)
            .sort((a, b) => a.line - b.line)
            .map(({ line, image }) => line + ' ' + image);
    })()`);
}

async function untilIcons(workbench: Workbench, expected: readonly string[], message: string, column = 1): Promise<void> {
    await untilEqual(async () => (await gutterImages(workbench, column)).map((icon) => icon.replace('_dark', '')), [...expected], message);
}

/** Text of the hover shown when pointing at `text`. */
async function hoverAt(workbench: Workbench, position: vscode.Position): Promise<{ readonly text: string; readonly code: readonly string[] }> {
    await parkPointer(workbench);
    await until(() => workbench.evaluate<boolean>(`document.querySelector('.monaco-hover:not(.hidden) .hover-contents') === null`), 'the last hover to disappear');
    const { x, y } = await pointAt(workbench, position);
    await workbench.hover(x, y);
    const find = (): Promise<{ text: string; code: string[] } | undefined> =>
        workbench.evaluate(`(() => {
            const row = [...document.querySelectorAll('.monaco-hover:not(.hidden) .hover-contents')].find((element) => element.querySelector('strong') !== null);
            return row && { text: row.textContent.replace(/\\s+/g, ' ').trim(), code: [...row.querySelectorAll('code')].map((code) => code.textContent) };
        })()`);
    return until(find, 'the hover');
}

test('exits: icons mark lines where control flow leaves early', async () => {
    const editor = await openAnalyzed(TYPESCRIPT);
    editor.selection = new vscode.Selection(1, 0, 1, 0);
    await withWorkbench(async (workbench) => {
        await parkPointer(workbench);
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'the icons of all lines');
        await withSettings({ 'workbench.colorTheme': 'Default Light Modern' }, () =>
            untilEqual(() => gutterImages(workbench), TYPESCRIPT_ICONS, 'icons for light themes'),
        );
        await shootThemes(workbench, 'exits-typescript');
        await shootDetail(workbench, 'exits-gutter', { x: 220, y: 275, width: 90, height: 235 }, 4);
    });
    await openAnalyzed(RUST);
    await withWorkbench(async (workbench) => {
        await untilIcons(workbench, RUST_ICONS, 'the icons of Rust code');
        await shootThemes(workbench, 'exits-rust');
        await withSettings({ 'editor.fontSize': 22 }, async () => {
            await delay(500);
            await shootDetail(workbench, 'exits-large-font', { x: 220, y: 85, width: 420, height: 330 }, 1);
        });
    });
});

test('exits: hovering over the keyword explains the exit', async () => {
    const editor = await openAnalyzed(TYPESCRIPT);
    await withWorkbench(async (workbench) => {
        const thrown = await hoverAt(workbench, positionOf(editor, 'throw new', { shift: 1 }));
        assert.equal(thrown.text, 'Throws throw new RangeError(`More than ${limits.rows} rows & <none…');
        assert.deepEqual(thrown.code, ['throw new RangeError(`More than ${limits.rows} rows & <none…'], 'source code must be shown literally');
        await workbench.screenshot('exits-hover');
        const suspended = await hoverAt(workbench, positionOf(editor, 'await readFile', { shift: 1 }));
        assert.equal(suspended.text, "Suspends await readFile(path, 'utf8')", 'although the icon of the line is another one');
    });
    const rust = await openAnalyzed(RUST);
    await withWorkbench(async (workbench) => {
        const inner = await hoverAt(workbench, positionOf(rust, 'value.parse()?', { shift: 13 }));
        assert.equal(inner.text, 'Propagates error value.parse()?');
    });
});

test('exits: settings and command take effect immediately', async () => {
    await openAnalyzed(TYPESCRIPT);
    const isEnabled = (): boolean | undefined => vscode.workspace.getConfiguration().get(ENABLED);
    const toggle = async (): Promise<void> => {
        await vscode.commands.executeCommand('semanticUnderstanding.toggleExitPoints');
    };
    await withWorkbench(async (workbench) => {
        await withSettings({ 'semanticUnderstanding.exitPoints.showSuspensionPoints': false }, () =>
            untilIcons(workbench, TYPESCRIPT_ICONS.filter((icon) => !/await|yield/.test(icon)), 'icons without suspension points'),
        );
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'all icons');
        await toggle();
        assert.equal(isEnabled(), false);
        await untilIcons(workbench, [], 'no icons');
        await toggle();
        assert.equal(isEnabled(), true);
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'the icons to return');

        // A value in the workspace settings has precedence
        const configuration = vscode.workspace.getConfiguration();
        await configuration.update(ENABLED, false, vscode.ConfigurationTarget.Workspace);
        try {
            await untilIcons(workbench, [], 'no icons in this workspace');
            await toggle();
            assert.equal(isEnabled(), true);
            await untilIcons(workbench, TYPESCRIPT_ICONS, 'the icons despite the workspace settings');
        } finally {
            await configuration.update(ENABLED, undefined, vscode.ConfigurationTarget.Workspace);
            await configuration.update(ENABLED, undefined, vscode.ConfigurationTarget.Global);
        }
    });
});

test('exits: lines behind cards have no icons', async () => {
    const editor = await openAnalyzed(TYPESCRIPT);
    const { cards } = await services();
    await withWorkbench(async (workbench) => {
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'all icons');
        const block = await blockNamed(editor, 'importOrders');
        await cards.collapse(editor, [block]);
        await untilIcons(workbench, TYPESCRIPT_ICONS.slice(-3), 'the icons of the other function');
        await workbench.screenshot('exits-cards');
        await cards.expand(editor, [block]);
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'the icons to return');
    });
});

test('exits: every visible editor has icons', async () => {
    const editor = await openAnalyzed(TYPESCRIPT);
    const { cards } = await services();
    const beside = { viewColumn: vscode.ViewColumn.Two, preview: false };
    const second = await vscode.window.showTextDocument(editor.document, beside);
    await withWorkbench(async (workbench) => {
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'the first editor', 1);
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'the second editor', 2);
        await cards.collapse(second, [await blockNamed(second, 'importOrders')]);
        await untilIcons(workbench, TYPESCRIPT_ICONS.slice(-3), 'cards in the second editor', 2);
        await untilIcons(workbench, TYPESCRIPT_ICONS, 'the first editor without cards', 1);
        await cards.expandAll(second);
        await vscode.window.showTextDocument(await vscode.workspace.openTextDocument(vscode.Uri.joinPath(editor.document.uri, '..', RUST)), beside);
        await untilIcons(workbench, RUST_ICONS, 'another file in the second editor', 2);
        await workbench.screenshot('exits-editors');
    });
});

test('exits: icons follow edits and the language of the document', async () => {
    const document = await vscode.workspace.openTextDocument({ language: 'typescript', content: 'function f(a: number) {\r\n    if (a > 1) {\r\n        return;\r\n    }\r\n}\r\n' });
    const editor = await vscode.window.showTextDocument(document);
    await withWorkbench(async (workbench) => {
        await untilIcons(workbench, ['3 return'], 'the icon');
        await editor.edit((edit) => edit.insert(new vscode.Position(0, 0), '// first\r\n'));
        await untilIcons(workbench, ['4 return'], 'the icon to move');
        await editor.edit((edit) => edit.insert(new vscode.Position(4, 5), '\r\n    throw a;'));
        await untilIcons(workbench, ['4 return', '6 throw'], 'the icon of the new statement');
        await editor.edit((edit) => edit.delete(document.lineAt(3).range));
        await untilIcons(workbench, ['6 throw'], 'the icon of the deleted statement to disappear');
        await vscode.languages.setTextDocumentLanguage(document, 'plaintext');
        await untilIcons(workbench, [], 'no icons in plain text');
        await vscode.languages.setTextDocumentLanguage(document, 'typescript');
        await untilIcons(workbench, ['6 throw'], 'the icon to return with the language');
    });
});
