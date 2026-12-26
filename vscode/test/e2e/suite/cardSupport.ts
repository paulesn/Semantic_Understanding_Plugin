import { strict as assert } from 'node:assert';
import * as vscode from 'vscode';
import { services } from './editingSupport.ts';
import { open, until } from './harness.ts';

/** Time without any changes after which cards have come to rest. Folding takes less than that. */
const SETTLING_MS = 700;

/** Opens a file with all blocks expanded, whatever an earlier test left behind. */
export async function openExpanded(path: string): Promise<vscode.TextEditor> {
    const editor = await open(path);
    editor.selection = new vscode.Selection(0, 0, 0, 0);
    editor.revealRange(editor.selection, vscode.TextEditorRevealType.AtTop);
    await expandAll(editor);
    return editor;
}

export async function expandAll(editor: vscode.TextEditor): Promise<void> {
    const { analysis, cards } = await services();
    await analysis.get(editor.document);
    await cards.expandAll(editor);
    await until(() => cards.collapsedBlocks(editor).length === 0, 'all cards to be expanded');
}

/** Names of the blocks shown as cards. */
export async function cardNames(editor: vscode.TextEditor): Promise<string[]> {
    const { cards } = await services();
    return cards.collapsedBlocks(editor).map(({ symbolName, summary }) => symbolName ?? summary);
}

export async function untilCards(editor: vscode.TextEditor, expected: readonly string[], message = 'the cards'): Promise<void> {
    let names: string[] = [];
    const isReached = async (): Promise<boolean> => {
        names = await cardNames(editor);
        return names.join() === expected.join();
    };
    await until(isReached, message).catch(() => assert.deepEqual(names, expected, message));
}

/** Waits until cards and folds do not change anymore. Fails if VS Code and the extension keep working against each other. */
export async function assertSettled(editor: vscode.TextEditor): Promise<void> {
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
