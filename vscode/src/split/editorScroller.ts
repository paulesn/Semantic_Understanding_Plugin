import * as vscode from 'vscode';
import type { EditorSettings } from './editorSettings.ts';
import type { Anchor, VisibleLines } from './viewLayout.ts';

/** Pause in scrolling after which the editor is moved to a whole line. */
const SETTLE_DELAY_MS = 150;

/** How long the effect of a scroll command may take to be reported back. */
const RESPONSE_TIME_MS = 60;

/** Period in which a change of the visible lines is taken as the effect of `#revealAtTop`. */
const REVEAL_TIME_MS = 250;

/** Automatic movements missing their target before they are given up for a while. */
const MAX_MISSES = 2;
const MISSES_FORGIVEN_AFTER_MS = 10_000;

/** Rows certain to reach the start of any file. */
const ALL_ROWS = 10_000_000;

/** What the scroller has to know about its editor. */
export interface ScrolledEditor {
    readonly editor: vscode.TextEditor;
    readonly settings: EditorSettings;
    readonly visible: VisibleLines;
    /** Height of the editor in pixels, if known. */
    readonly height: number | undefined;
    /** Columns at which the rows of a wrapped line start, except for the first one. */
    wrapColumns(line: number): readonly number[];
}

/**
 * Moves an editor in steps of whole lines, so that the pane can be aligned with it.
 *
 * Mouse wheels, touchpads, and commands like "Go to Definition" leave an editor between two lines, but extensions only
 * learn which lines are completely visible. Rather than being off by up to a line, the pane shows the lines as if the
 * first one was exactly at the top, and once scrolling pauses, the editor is moved there. That is a movement by less
 * than a line, continuing in the direction of the scrolling if it is known.
 *
 * Scrolling up by less than a line may go unnoticed, because the visible lines do not change. In that case the pane is
 * off by that distance until scrolling continues.
 */
export class EditorScroller implements vscode.Disposable {
    readonly #view: ScrolledEditor;
    readonly #onSettled: () => void;
    #anchor: Anchor | undefined;
    #settleTimer: NodeJS.Timeout | undefined;
    #isCreepingUp = false;
    /** Rows still to be scrolled on behalf of the pane. */
    #requestedRows = 0;
    #isScrolling = false;
    #revealedAt = 0;
    #misses = 0;
    #onMoved: (() => void) | undefined;

    /** @param onSettled Called when the editor has come to rest at a whole line. */
    constructor(view: ScrolledEditor, onSettled: () => void) {
        this.#view = view;
        this.#onSettled = onSettled;
    }

    dispose(): void {
        clearTimeout(this.#settleTimer);
        this.#requestedRows = 0;
    }

    /** Position of a line that is known because the editor was moved to it. */
    get anchor(): Anchor | undefined {
        return this.#anchor;
    }

    /** Has to be called after the visible lines changed for whatever reason. */
    noteMovement(isCreepingUp: boolean): void {
        this.#isCreepingUp = isCreepingUp;
        if (Date.now() - this.#revealedAt < REVEAL_TIME_MS) {
            this.#misses = this.#view.visible.isAnchored ? 0 : this.#misses + 1;
        }
        this.#onMoved?.();
        this.settle();
    }

    /** Moves the editor to a whole line as soon as it is at rest. */
    settle(): void {
        clearTimeout(this.#settleTimer);
        this.#settleTimer = setTimeout(() => void this.#alignFirstRow(), SETTLE_DELAY_MS);
    }

    /** Scrolls by a number of rows, up if it is negative. Requests arriving faster than the editor moves are combined. */
    async scrollBy(rows: number): Promise<void> {
        this.#requestedRows += rows;
        if (this.#isScrolling) {
            return;
        }
        this.#isScrolling = true;
        while (this.#requestedRows !== 0) {
            const requested = this.#requestedRows;
            this.#requestedRows = 0;
            const moved = new Promise<void>((resolve) => (this.#onMoved = resolve));
            await this.#scroll(requested);
            await Promise.race([moved, new Promise((resolve) => setTimeout(resolve, RESPONSE_TIME_MS))]);
        }
        this.#onMoved = undefined;
        this.#isScrolling = false;
    }

    /** Scrolls to `line` unless it is visible already. */
    reveal(line: number): void {
        const { editor, visible } = this.#view;
        if (!visible.lines.some((candidate) => candidate.line === line && candidate.top >= 0)) {
            editor.revealRange(new vscode.Range(line, 0, line, 0), vscode.TextEditorRevealType.InCenterIfOutsideViewport);
        }
    }

    /** Whether the command `editorScroll` acts on this editor. It has no effect on the horizontal position, unlike `revealRange`. */
    get #isActive(): boolean {
        const { activeTextEditor, tabGroups } = vscode.window;
        const { editor } = this.#view;
        // `activeTextEditor` may still be set after the pane was given the focus by a command
        return activeTextEditor === editor && tabGroups.activeTabGroup.viewColumn === editor.viewColumn;
    }

    async #scroll(rows: number): Promise<void> {
        if (this.#isActive) {
            await scrollEditor(rows < 0 ? 'up' : 'down', 'wrappedLine', Math.abs(rows));
            return;
        }
        this.#revealAtTop(this.#view.visible.rowsAbove + rows, true);
    }

    async #alignFirstRow(): Promise<void> {
        const { visible } = this.#view;
        const first = visible.lines[0];
        const isRevealed = visible.isAnchored && Date.now() - this.#revealedAt < REVEAL_TIME_MS;
        if (first === undefined || isRevealed) {
            this.#onSettled();
            return;
        }
        const isAtStart = first.line === 0 && visible.rowsAbove === 0;
        if (this.#isActive && isAtStart) {
            if (first.top > 0) {
                await scrollEditor('up', 'wrappedLine', ALL_ROWS);
            }
        } else if (this.#isActive && visible.rowsAbove === 0) {
            // By model lines, `editorScroll` goes to the top of a line. Rounding turns 0.5 into the first visible one.
            await (this.#isCreepingUp ? scrollEditor('up', 'line', 1) : scrollEditor('down', 'line', 0.5));
        } else if (!isAtStart || first.top > 0) {
            this.#revealAtTop(visible.rowsAbove, false);
        }
        this.#isCreepingUp = false;
        this.#onSettled();
    }

    /**
     * Scrolls the row at `index`, counted from the beginning of the first visible line, to the top without the help of
     * `editorScroll`. The editor always leaves some rows above a revealed one, so a row further down is revealed.
     */
    #revealAtTop(index: number, isRequested: boolean): void {
        const { editor, visible, settings, height } = this.#view;
        if (visible.lines.length === 0 || (!isRequested && !this.#mayRevealAgain())) {
            return;
        }
        const { lineHeight, linesAboveRevealed } = settings;
        const rowsInEditor = (height ?? visible.lines.length * lineHeight) / lineHeight;
        const space = Math.floor(Math.min(rowsInEditor / 2, linesAboveRevealed) * lineHeight);
        const row = this.#rowBelow(index, space, isRequested);
        if (row !== undefined) {
            const position = new vscode.Position(row.line, row.column);
            this.#anchor = row.line === 0 ? undefined : { line: row.line, top: space - row.index * lineHeight };
            this.#revealedAt = Date.now();
            editor.revealRange(new vscode.Range(position, position), vscode.TextEditorRevealType.AtTop);
        }
    }

    /**
     * The row to be revealed so that the one at `index` ends up `space` pixels above it. Rows out of view are guessed:
     * lines there may be folded without us knowing, and revealing one of those goes to the line showing the fold.
     */
    #rowBelow(index: number, space: number, isRequested: boolean): Row | undefined {
        const rows = this.#rows();
        const [first, last] = [rows[0], rows.at(-1)];
        const lineCount = this.#view.editor.document.lineCount;
        if (first === undefined || last === undefined || first.line + index <= 0) {
            return { line: 0, index: 0, column: 0, top: 0 };
        }
        const row = rows[index];
        const known = row && rows.find(({ top }) => top - row.top >= space);
        const below = index + Math.floor(space / this.#view.settings.lineHeight);
        const line = below < 0 ? first.line + below : last.line + 1 + below - rows.length;
        if (known !== undefined || (line >= lineCount && !isRequested)) {
            // Close to the end of the file there is no such row, and the position cannot be reached without the user's help
            return known;
        }
        return rows[below] ?? { line: Math.min(line, lineCount - 1), index: 0, column: 0, top: 0 };
    }

    /** Guards against moving the editor on and on in case it does not end up where it is expected to. */
    #mayRevealAgain(): boolean {
        if (Date.now() - this.#revealedAt > MISSES_FORGIVEN_AFTER_MS) {
            this.#misses = 0;
        }
        return this.#misses < MAX_MISSES;
    }

    /** All rows of the visible lines, including those of the first line that are out of view. */
    #rows(): Row[] {
        const { visible, settings } = this.#view;
        return visible.lines.flatMap(({ line, top }) =>
            [0, ...this.#view.wrapColumns(line)].map((column, index) => ({ line, index, column, top: top + index * settings.lineHeight })),
        );
    }
}

/** A row on the screen: a line, or a part of it if it is wrapped. */
interface Row {
    readonly line: number;
    /** Index among the rows of its line. */
    readonly index: number;
    /** Column of the line at which the row starts. */
    readonly column: number;
    readonly top: number;
}

async function scrollEditor(to: 'up' | 'down', by: 'line' | 'wrappedLine', value: number): Promise<void> {
    await vscode.commands.executeCommand('editorScroll', { to, by, value, revealCursor: false });
}
