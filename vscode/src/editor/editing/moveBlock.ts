import * as vscode from 'vscode';
import { containsLine, type SemanticBlock } from '../../core/blocks/models.ts';
import type { Services } from '../../services.ts';
import type { AnalyzedEditor } from './blockTarget.ts';
import { type BlockMove, editsFor, lineAfterMove, positionAfterMove } from './movement.ts';
import { applyEdits } from './textChanges.ts';

/** An editor and the blocks it shows as cards. */
interface CardState {
    readonly editor: vscode.TextEditor;
    readonly collapsed: readonly SemanticBlock[];
}

/** Carries out `move` as a single undo step. Collapsed cards stay collapsed, and a cursor in the block moves with it. */
export async function moveBlock(services: Services, { editor, analysis }: AnalyzedEditor, move: BlockMove): Promise<void> {
    const { document } = editor;
    const before: readonly CardState[] = vscode.window.visibleTextEditors
        .filter((candidate) => candidate.document === document)
        .map((candidate) => ({ editor: candidate, collapsed: services.cards.collapsedBlocks(candidate) }));
    const { selection } = editor;

    await applyEdits(editor, editsFor(analysis.source.lines, move));
    if (containsLine(move.source, selection.active.line)) {
        const follow = ({ line, character }: vscode.Position): vscode.Position => {
            const moved = positionAfterMove(analysis.source.lines, move, { line, column: character });
            return document.validatePosition(new vscode.Position(moved.line, moved.column));
        };
        const active = follow(selection.active);
        const moved = new vscode.Selection(containsLine(move.source, selection.anchor.line) ? follow(selection.anchor) : active, active);
        editor.selection = moved;
        editor.revealRange(moved, vscode.TextEditorRevealType.InCenterIfOutsideViewport);
    }
    await restoreCards(services, document, before, move);
}

/** Shows the blocks again as cards that were shown as such before `move`, as far as they are not anyway. */
async function restoreCards(services: Services, document: vscode.TextDocument, before: readonly CardState[], move: BlockMove): Promise<void> {
    const analysis = await services.analysis.get(document);
    for (const { editor, collapsed } of before) {
        const shown = new Set(services.cards.collapsedBlocks(editor).map(({ startLine, endLine }) => `${startLine}-${endLine}`));
        const missing = collapsed
            .flatMap((block) => findMoved(analysis?.blocks ?? [], block, move) ?? [])
            .filter(({ startLine, endLine }) => !shown.has(`${startLine}-${endLine}`));
        if (missing.length > 0) {
            await services.cards.collapse(editor, missing);
        }
    }
}

/** The version of `block` after `move`. Blocks around the moved one may have changed their size. */
function findMoved(blocks: readonly SemanticBlock[], block: SemanticBlock, move: BlockMove): SemanticBlock | undefined {
    const start = lineAfterMove(move, block.startLine);
    const end = lineAfterMove(move, block.endLine);
    const candidates = blocks.filter((candidate) => candidate.startLine === start && candidate.kind === block.kind);
    return candidates.find((candidate) => candidate.endLine === end) ?? candidates.find((candidate) => candidate.symbolName === block.symbolName);
}
