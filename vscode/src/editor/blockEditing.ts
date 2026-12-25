import * as vscode from 'vscode';
import type { SemanticBlock } from '../core/blocks/models.ts';
import { planCollect } from '../core/edit/collect.ts';
import { type CaretPosition, planEmptyDescription, summaryCaret } from '../core/edit/insertion.ts';
import type { Services } from '../services.ts';
import { type AnalyzedEditor, analyzedEditor, blockTarget, parseReference, requireDescribable } from './editing/blockTarget.ts';
import { linesToCollect, markerSyntax } from './editing/collectTarget.ts';
import { type Direction, MOVE_OBSTACLES, planStep } from './editing/movement.ts';
import { moveBlock } from './editing/moveBlock.ts';
import { rangeOf } from './editing/outline.ts';
import { NotApplicable, reportProblems } from './editing/problems.ts';
import { applyEdits, placeCursor, uncoverLine } from './editing/textChanges.ts';

/**
 * Registers the commands that edit the descriptions and the order of blocks. All of them accept a `BlockReference` and
 * otherwise act on the block at the cursor or the selection.
 */
export function registerBlockEditing(services: Services): vscode.Disposable {
    const commands: Readonly<Record<string, (argument: unknown) => Promise<void>>> = {
        editDescription: (argument) => editDescription(services, argument),
        markAccurate: (argument) => markAccurate(services, argument),
        collect: (argument) => collect(services, argument),
        moveBlockUp: (argument) => step(services, argument, 'up'),
        moveBlockDown: (argument) => step(services, argument, 'down'),
    };
    // Holding a key down starts commands faster than they finish, and each one depends on the result of the one before
    let last: Promise<void> = Promise.resolve();
    return vscode.Disposable.from(
        ...Object.entries(commands).map(([name, run]) =>
            vscode.commands.registerCommand(`semanticUnderstanding.${name}`, (argument: unknown) => {
                last = last.then(() => reportProblems(services, () => run(argument)));
                return last;
            }),
        ),
    );
}

/** Puts the cursor to the end of the summary, or into a new comment if the block has no description of its own. */
async function editDescription(services: Services, argument: unknown): Promise<void> {
    const { editor, analysis, node } = await blockTarget(services, argument);
    const { block } = node;
    const { lines } = analysis.source;
    if (block.hasExplicitDescription) {
        const caret = behindMarker(summaryCaret(block, block.startLine, lines), lines);
        await uncoverLine(services.cards, editor, caret.line);
        await placeCursor(editor, caret);
        return;
    }
    requireDescribable(analysis, block, block.startLine);
    await uncoverLine(services.cards, editor, block.startLine);
    const insertion = planEmptyDescription({ block, live: rangeOf(block), lines, syntax: analysis.language.commentSyntax });
    await insertLines(editor, analysis, insertion.line, insertion.text);
    await placeCursor(editor, insertion.caret);
}

/** Leaves the space after the colon of a `@step:` without a summary in front of the cursor. */
function behindMarker({ line, column }: CaretPosition, lines: readonly string[]): CaretPosition {
    return { line, column: column + (lines[line]?.slice(column - 1, column + 1) === ': ' ? 1 : 0) };
}

/** Inserts complete lines before `line`. */
async function insertLines(editor: vscode.TextEditor, { source }: AnalyzedEditor['analysis'], line: number, text: string): Promise<void> {
    const start = { line: Math.min(line, source.lines.length - 1), column: 0 };
    await applyEdits(editor, [{ start, end: start, text }]);
}

/** Records that the description of the block matches its code. */
async function markAccurate(services: Services, argument: unknown): Promise<void> {
    const isDescribed = (block: SemanticBlock): boolean => block.hasExplicitDescription;
    const { editor, node } = await blockTarget(services, argument, isDescribed);
    if (!isDescribed(node.block)) {
        throw new NotApplicable('This block has no description yet.');
    }
    await services.analysis.markFresh(editor.document, node.block);
}

/** Wraps the selected lines in `@step` and `@end` comments and puts the cursor to where the summary is typed. */
async function collect(services: Services, argument: unknown): Promise<void> {
    const selection = vscode.window.activeTextEditor?.selection;
    const reference = parseReference(argument);
    const target = await analyzedEditor(services, reference);
    const { editor, analysis } = target;
    const { source } = analysis;
    const { start, end } = linesToCollect(services, target, reference, selection);
    const syntax = markerSyntax(analysis, { start, end });
    const { opening, closing, caret } = planCollect(source.lines, { start, end }, syntax);
    const endOfSelection = { line: end, column: source.line(end).length };
    await applyEdits(editor, [
        { start: { line: start, column: 0 }, end: { line: start, column: 0 }, text: opening },
        { start: endOfSelection, end: endOfSelection, text: closing },
    ]);
    await placeCursor(editor, caret);
}

/** Moves the block past the one above or below it, or past the adjacent statement if there is none. */
async function step(services: Services, argument: unknown, direction: Direction): Promise<void> {
    const target = await blockTarget(services, argument);
    const { analysis, outline, node } = target;
    const plan = planStep({ lines: analysis.source.lines, language: analysis.language, outline }, node, direction);
    if (typeof plan === 'string') {
        throw new NotApplicable(MOVE_OBSTACLES[plan]);
    }
    await moveBlock(services, target, plan);
}
