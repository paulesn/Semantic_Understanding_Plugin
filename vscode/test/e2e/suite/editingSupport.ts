import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import type { Services } from '../../../src/services.ts';
import { open, until, Workbench } from './harness.ts';

export async function services(): Promise<Services> {
    const extension = vscode.extensions.getExtension<Services>('semanticunderstanding.semantic-understanding');
    assert.ok(extension, 'the extension must be installed');
    return extension.activate();
}

/** Opens a file at its beginning, with nothing collapsed in it, and waits for its blocks. */
export async function openAnalyzed(relativePath: string): Promise<vscode.TextEditor> {
    const editor = await open(relativePath);
    const { analysis, cards } = await services();
    assert.ok(await analysis.get(editor.document));
    await cards.expandAll(editor);
    // VS Code restores the cursor and the scroll position from the last time
    editor.selection = new vscode.Selection(0, 0, 0, 0);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.AtTop);
    return editor;
}

/** The current version of the block with the given summary. */
export async function blockIn(editor: vscode.TextEditor, summary: string): Promise<SemanticBlock> {
    const analysis = await (await services()).analysis.get(editor.document);
    const block = analysis?.blocks.find((candidate) => candidate.summary === summary);
    assert.ok(block, `there must be a block "${summary}" among: ${analysis?.blocks.map((candidate) => candidate.summary).join(', ')}`);
    return block;
}

/** Runs a command of this extension. */
export async function run(command: string, ...args: readonly unknown[]): Promise<void> {
    await vscode.commands.executeCommand(`semanticUnderstanding.${command}`, ...args);
}

/** Puts the cursor to the beginning of `text`, which has to occur in the file. */
export function putCursor(editor: vscode.TextEditor, text: string): void {
    const position = positionOf(editor, text);
    editor.selection = new vscode.Selection(position, position);
}

export function positionOf({ document }: vscode.TextEditor, text: string): vscode.Position {
    const offset = document.getText().indexOf(text);
    assert.ok(offset >= 0, `the file must contain "${text}"`);
    return document.positionAt(offset);
}

/** Checks that the given texts occur in the file in this order. */
export function assertOrder(editor: vscode.TextEditor, ...texts: readonly string[]): void {
    const offsets = texts.map((text) => editor.document.offsetAt(positionOf(editor, text)));
    assert.deepEqual(offsets, offsets.toSorted((a, b) => a - b), editor.document.getText());
}

/** The text of the editor with `|` at the cursor, limited to the lines around it. */
export function textAtCursor({ document, selection }: vscode.TextEditor, before = 1, after = 1): string {
    const { line, character } = selection.active;
    const lines = document.getText().split(/\r?\n/);
    lines[line] = `${lines[line]?.slice(0, character)}|${lines[line]?.slice(character)}`;
    return lines.slice(Math.max(line - before, 0), line + after + 1).join('\n');
}

/** Checks that undoing once restores `original`. */
export async function assertUndone({ document }: vscode.TextEditor, original: string): Promise<void> {
    assert.notEqual(document.getText(), original, 'the command must have changed something');
    await vscode.commands.executeCommand('undo');
    assert.equal(document.getText(), original, 'a single undo must restore the text');
}

/** Waits for a notification containing `message` and closes it. */
export async function untilNotified(message: string): Promise<void> {
    const workbench = await Workbench.connect();
    try {
        // Only a few notifications per second pop up, but all of them are in the list
        await vscode.commands.executeCommand('notifications.showList');
        const texts = () => workbench.evaluate<string[]>(`[...document.querySelectorAll('.notification-list-item-message')].map((item) => item.textContent)`);
        await until(async () => (await texts()).some((text) => text.includes(message)), `the notification "${message}"`);
    } finally {
        await vscode.commands.executeCommand('notifications.clearAll');
        workbench.close();
    }
}
