import * as vscode from 'vscode';
import type { LineRange } from '../../core/blocks/models.ts';

const REPORT_TIMEOUT_MS = 150;

/** Setting that keeps cards from working in `document`, or `undefined` if there is none. */
export function foldingObstacle(document: vscode.TextDocument): string | undefined {
    const settings = vscode.workspace.getConfiguration('editor', document);
    if (settings.get('folding') === false) {
        return 'editor.folding';
    }
    if (settings.get('foldingStrategy') === 'indentation') {
        return 'editor.foldingStrategy';
    }
    const provider = settings.get<string | null>('defaultFoldingRangeProvider', null);
    return provider === null || provider === 'semanticunderstanding.semantic-understanding' ? undefined : 'editor.defaultFoldingRangeProvider';
}

/** Visible ranges of `editor` as lines. Folded lines are missing. */
export function visibleRangesOf({ visibleRanges }: vscode.TextEditor): LineRange[] {
    return visibleRanges.map(({ start, end }) => ({ start: start.line, end: end.line }));
}

/** What is folded and unfolded in the active editor. */
export interface FoldingEditor {
    readonly editor: vscode.TextEditor;
    /** Whether the cursor is in view, if that is known better than from the visible lines reported by VS Code. */
    readonly isCursorSeen: boolean | undefined;
}

/**
 * Folds or unfolds the ranges starting on `lines` in the active editor, which has to be `target`. If no range starts on a
 * line, the command acts on the innermost one around it.
 *
 * @param hidden Ranges that will be folded, from their last visible to their last hidden line.
 */
export async function foldLines(
    target: FoldingEditor,
    { fold = [], unfold = [] }: { readonly fold?: readonly number[]; readonly unfold?: readonly number[] },
    hidden: readonly LineRange[] = [],
): Promise<void> {
    // Folding first keeps the code from being visible in between. Without lines, the commands would affect all code.
    const commands = [
        { command: 'editor.fold', lines: fold },
        { command: 'editor.unfold', lines: unfold },
    ].filter(({ lines }) => lines.length > 0);
    if (commands.length > 0) {
        await withoutScrolling(target, unfold, hidden, async () => {
            await Promise.all(
                commands.map(({ command, lines }) => vscode.commands.executeCommand(command, { selectionLines: lines, levels: 1, direction: 'down' })),
            );
        });
    }
}

/**
 * Waits until VS Code has applied the folds offered last to the active editor, which has to be `target`. All folding commands
 * do so, but the user may type meanwhile, and the lines given to them would be others then.
 */
export async function untilFoldsApplied(target: FoldingEditor): Promise<void> {
    // There is nothing to unfold behind the end of the document
    await foldLines(target, { unfold: [Number.MAX_SAFE_INTEGER - 1] });
}

/** Unfolds everything in the active editor, which has to be `target`. */
export async function unfoldAll(target: FoldingEditor): Promise<void> {
    await withoutScrolling(target, foldsInView(target), [], async () => {
        await vscode.commands.executeCommand('editor.unfoldAll');
    });
}

/** Unfolds all ranges that hide one of the `lines`, or start on one, in the active editor, which has to be `target`. */
export async function revealLines(target: FoldingEditor, lines: readonly number[]): Promise<void> {
    await withoutScrolling(target, foldsInView(target), [], async () => {
        await vscode.commands.executeCommand('editor.unfold', { selectionLines: lines, levels: Number.MAX_SAFE_INTEGER, direction: 'up' });
    });
}

/** Lines after which there may be hidden ones. */
function foldsInView({ editor }: FoldingEditor): number[] {
    return visibleRangesOf(editor).map(({ end }) => end);
}

/**
 * Runs a folding command without changing the scroll position. The commands scroll to the cursor, so it is moved into view
 * for that time if it is not.
 *
 * @param unfolded Lines at the start of ranges that will be unfolded.
 * @param hidden Ranges that will be folded.
 */
async function withoutScrolling(
    target: FoldingEditor,
    unfolded: readonly number[],
    hidden: readonly LineRange[],
    run: () => Promise<void>,
): Promise<void> {
    const isInView = await isCursorInView(target);
    const { editor } = target;
    const { selections } = editor;
    const visible = visibleRangesOf(editor).flatMap(({ start, end }) => Array.from({ length: end - start + 1 }, (_, index) => start + index));
    const [first] = visible;
    const middle = visible[visible.length >> 1];
    if (first === undefined || middle === undefined || isInView) {
        await run();
        return;
    }
    // The line must still be in view afterwards, and neither be hidden nor be below code that is unfolded
    const foldOver = (line: number): LineRange | undefined => hidden.find(({ start, end }) => start < line && line <= end);
    const topmost = Math.min(middle, ...unfolded.filter((line) => line >= first));
    const line = foldOver(topmost)?.start ?? topmost;
    editor.selection = new vscode.Selection(line, 0, line, 0);
    await run();
    if (editor.selections.length === 1 && editor.selection.active.line === line) {
        // A cursor in folded lines would unfold them
        const follow = (position: vscode.Position): vscode.Position => {
            const fold = foldOver(position.line);
            return fold === undefined ? position : editor.document.lineAt(fold.start).range.end;
        };
        editor.selections = selections.map(({ anchor, active }) => new vscode.Selection(follow(anchor), follow(active)));
    }
}

async function isCursorInView({ editor, isCursorSeen }: FoldingEditor): Promise<boolean> {
    if (isCursorSeen !== undefined) {
        return isCursorSeen;
    }
    if (!isCursorReported(editor)) {
        await requestVisibleRanges(editor);
    }
    return isCursorReported(editor);
}

/** Whether the cursor is in view according to the visible lines reported last. */
export function isCursorReported(editor: vscode.TextEditor): boolean {
    const ranges = visibleRangesOf(editor);
    const { line } = editor.selection.start;
    return (ranges[0]?.start ?? Number.MAX_VALUE) <= line && line <= (ranges.at(-1)?.end ?? -1);
}

/**
 * Makes VS Code report the visible ranges of `editor`. It only does so when an editor is scrolled, which folding does not
 * cause if all lines fit and `editor.scrollBeyondLastLine` is off. Any change to the options of the editor helps as well.
 */
export async function requestVisibleRanges(editor: vscode.TextEditor): Promise<void> {
    // While one request is in progress, another one would take the wrong style for the usual one
    const request = (requests.get(editor) ?? Promise.resolve()).then(() => changeOptions(editor));
    requests.set(editor, request);
    await request;
}

/** The last request for the visible ranges of each editor. */
const requests = new WeakMap<vscode.TextEditor, Promise<void>>();

/** Changes the style of the cursor and back again. Resolves when VS Code has reported that. */
async function changeOptions(editor: vscode.TextEditor): Promise<void> {
    const { cursorStyle } = editor.options;
    if (cursorStyle === undefined) {
        return;
    }
    await new Promise<void>((resolve) => {
        const finish = (): void => {
            clearTimeout(timer);
            subscription.dispose();
            resolve();
        };
        const timer = setTimeout(finish, REPORT_TIMEOUT_MS);
        // Visible ranges that have changed are reported together with the options
        const subscription = vscode.window.onDidChangeTextEditorOptions(({ textEditor, options }) => {
            if (textEditor === editor && options.cursorStyle === cursorStyle) {
                finish();
            }
        });
        const { Line, LineThin } = vscode.TextEditorCursorStyle;
        editor.options = { cursorStyle: cursorStyle === Line ? LineThin : Line };
        editor.options = { cursorStyle };
    });
}

/**
 * Finds out whether the code after the last visible line of the active editor, which has to be `editor`, is folded. The only
 * way is to scroll by a line for a moment: that reveals another line unless it is folded.
 */
export async function isEndFolded(editor: vscode.TextEditor): Promise<boolean> {
    const before = visibleRangesOf(editor);
    const last = before.at(-1)?.end;
    const isAnimated = vscode.workspace.getConfiguration('editor', editor.document).get('smoothScrolling', false);
    const isRevealed = (): boolean => visibleRangesOf(editor).at(-1)?.end !== last;
    const scroll = (to: 'up' | 'down'): Thenable<unknown> =>
        vscode.commands.executeCommand('editorScroll', { to, by: 'line', value: 1, revealCursor: false });

    await new Promise<void>((resolve) => {
        const finish = (): void => {
            clearTimeout(timer);
            subscription.dispose();
            resolve();
        };
        const timer = setTimeout(finish, isAnimated ? 2 * REPORT_TIMEOUT_MS : REPORT_TIMEOUT_MS);
        const subscription = vscode.window.onDidChangeTextEditorVisibleRanges(({ textEditor }) => {
            // While scrolling is animated, the first line disappears before the next one is completely visible
            if (textEditor === editor && (isRevealed() || !isAnimated)) {
                finish();
            }
        });
        void scroll('down');
    });
    const isFolded = !isRevealed();
    // At the end of the document, there may have been nothing to scroll
    if (visibleRangesOf(editor)[0]?.start !== before[0]?.start) {
        await scroll('up');
    }
    return isFolded;
}
