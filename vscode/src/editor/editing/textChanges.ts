import * as vscode from 'vscode';
import { containsLine } from '../../core/blocks/models.ts';
import type { CardService } from '../../services.ts';
import type { TextEdit } from './movement.ts';

/** Applies `edits`, which refer to the current text, as a single undo step. */
export async function applyEdits(editor: vscode.TextEditor, edits: readonly TextEdit[]): Promise<void> {
    const { document } = editor;
    const { version } = document;
    const isApplied = await editor.edit((builder) => {
        for (const { start, end, text } of edits) {
            builder.replace(new vscode.Range(start.line, start.column, end.line, end.column), text);
        }
    });
    // Editing a read-only editor is reported as a success
    if (!isApplied || document.version === version) {
        throw new Error(`${vscode.workspace.asRelativePath(document.uri)} could not be changed. It may be read-only.`);
    }
}

/** Expands all cards hiding `line`, from the outermost one to the innermost one. */
export async function uncoverLine(cards: CardService, editor: vscode.TextEditor, line: number): Promise<void> {
    const uncovered = new Set<string>();
    for (;;) {
        const hiding = cards
            .collapsedBlocks(editor)
            .filter((block) => containsLine({ start: block.startLine, end: block.endLine }, line))
            .filter((block) => !uncovered.has(`${block.startLine}-${block.endLine}`));
        if (hiding.length === 0) {
            return;
        }
        hiding.forEach((block) => uncovered.add(`${block.startLine}-${block.endLine}`));
        await cards.expand(editor, hiding);
    }
}

/** Puts the cursor to `position` in `editor`, which receives the focus. */
export async function placeCursor(editor: vscode.TextEditor, position: { readonly line: number; readonly column: number }): Promise<void> {
    const cursor = new vscode.Position(position.line, position.column);
    const focused = await vscode.window.showTextDocument(editor.document, editor.viewColumn);
    focused.selection = new vscode.Selection(cursor, cursor);
    focused.revealRange(new vscode.Range(cursor, cursor), vscode.TextEditorRevealType.InCenterIfOutsideViewport);
}
