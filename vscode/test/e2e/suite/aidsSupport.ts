import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { Services } from '../../../src/services.ts';
import { delay, open, report, until, Workbench } from './harness.ts';

export const THEMES: Readonly<Record<string, string>> = { dark: 'Default Dark Modern', light: 'Default Light Modern' };

export async function services(): Promise<Services> {
    const extension = vscode.extensions.getExtension<Services>('semanticunderstanding.semantic-understanding');
    assert.ok(extension, 'the extension must be installed');
    return extension.activate();
}

/** Opens a file with nothing collapsed in it, scrolled to the top, and waits for its analysis. */
export async function openAnalyzed(relativePath: string): Promise<vscode.TextEditor> {
    const editor = await open(relativePath);
    const { analysis, cards } = await services();
    assert.ok(await analysis.get(editor.document));
    await cards.expandAll(editor);
    // VS Code remembers the position of files that were open before
    editor.revealRange(new vscode.Range(0, 0, 0, 0), vscode.TextEditorRevealType.AtTop);
    return editor;
}

export async function blockNamed({ document }: vscode.TextEditor, name: string): Promise<SemanticBlock> {
    const blocks = (await (await services()).analysis.get(document))?.blocks ?? [];
    const block = blocks.find(({ symbolName, summary }) => symbolName === name || summary === name);
    assert.ok(block, `there must be a block "${name}" among: ${blocks.map(({ summary }) => summary).join(', ')}`);
    return block;
}

/** Position of the `occurrence`th place where the file contains `text`, moved by `shift` characters. */
export function positionOf({ document }: vscode.TextEditor, text: string, { occurrence = 1, shift = 0 } = {}): vscode.Position {
    let offset = -1;
    for (let count = 0; count < occurrence; count++) {
        offset = document.getText().indexOf(text, offset + 1);
        assert.ok(offset >= 0, `the file must contain "${text}"`);
    }
    return document.positionAt(offset + shift);
}

export function putCursor(editor: vscode.TextEditor, text: string, options?: { readonly occurrence?: number; readonly shift?: number }): void {
    const position = positionOf(editor, text, options);
    editor.selection = new vscode.Selection(position, position);
}

/** Runs `action` with changed user settings. */
export async function withSettings(settings: Readonly<Record<string, unknown>>, action: () => Promise<void>): Promise<void> {
    const update = async (valueOf: (key: string) => unknown): Promise<void> => {
        for (const key of Object.keys(settings)) {
            await vscode.workspace.getConfiguration().update(key, valueOf(key), vscode.ConfigurationTarget.Global);
        }
    };
    await update((key) => settings[key]);
    try {
        await action();
    } finally {
        await update(() => undefined);
    }
}

export async function withWorkbench<T>(action: (workbench: Workbench) => Promise<T>): Promise<T> {
    const workbench = await Workbench.connect();
    try {
        return await action(workbench);
    } finally {
        workbench.close();
    }
}

/** Takes a screenshot in the default dark and light themes. */
export async function shootThemes(workbench: Workbench, name: string): Promise<void> {
    for (const [suffix, theme] of Object.entries(THEMES)) {
        await withSettings({ 'workbench.colorTheme': theme }, async () => {
            await delay(700);
            report(`shot  ${await workbench.screenshot(`${name}-${suffix}`)}`);
        });
    }
    await delay(300);
}

/** Saves an enlarged part of the window. */
export async function shootDetail(workbench: Workbench, name: string, clip: { readonly x: number; readonly y: number; readonly width: number; readonly height: number }, scale = 1): Promise<void> {
    const { data } = (await workbench.send('Page.captureScreenshot', { format: 'png', clip: { ...clip, scale } })) as { data: string };
    await vscode.workspace.fs.writeFile(vscode.Uri.file(`${process.env['E2E_ARTIFACTS'] ?? '.'}/${name}.png`), Buffer.from(data, 'base64'));
}

/** Script finding the editor displayed in the given column and the lines in it. Defines `editor` and `lineAt(element)`. */
export function editorScript(column: number): string {
    return `
        const editor = [...document.querySelectorAll('.editor-instance .monaco-editor')].sort((a, b) => a.getBoundingClientRect().x - b.getBoundingClientRect().x)[${column - 1}];
        const numbers = [...editor.querySelectorAll('.margin .line-numbers')].map((element) => ({ top: element.getBoundingClientRect().top, line: Number(element.textContent) }));
        const lineAt = (element) => numbers.find(({ top }) => Math.abs(top - element.getBoundingClientRect().top) < 2)?.line;
    `;
}

/** Point in the middle of the character at `position`, which has to be visible in the given column. */
export async function pointAt(workbench: Workbench, position: vscode.Position, column = 1): Promise<{ readonly x: number; readonly y: number }> {
    const find = (): Promise<{ x: number; y: number } | undefined> =>
        workbench.evaluate(`(() => {
            ${editorScript(column)}
            const row = [...editor.querySelectorAll('.view-line')].find((element) => lineAt(element) === ${position.line + 1});
            if (row === undefined) return undefined;
            const walker = document.createTreeWalker(row, NodeFilter.SHOW_TEXT);
            let rest = ${position.character};
            for (let node = walker.nextNode(); node !== null; node = walker.nextNode()) {
                if (rest < node.length) {
                    const range = document.createRange();
                    range.setStart(node, rest);
                    range.setEnd(node, rest + 1);
                    const { left, top, width, height } = range.getBoundingClientRect();
                    return { x: left + width / 2, y: top + height / 2 };
                }
                rest -= node.length;
            }
            return undefined;
        })()`);
    return until(find, `line ${position.line + 1} to be displayed`);
}

/** Moves the mouse pointer to a place where it has no effect. */
export async function parkPointer(workbench: Workbench): Promise<void> {
    await workbench.hover(620, 18);
}

/** Waits until `probe` returns `expected`, showing the difference if it does not. */
export async function untilEqual<T>(probe: () => Promise<T>, expected: T, message: string, timeoutMs = 4000): Promise<void> {
    let actual: T | undefined;
    const isReached = async (): Promise<boolean> => {
        actual = await probe();
        return JSON.stringify(actual) === JSON.stringify(expected);
    };
    await until(isReached, message, timeoutMs).catch(() => assert.deepEqual(actual, expected, message));
}
