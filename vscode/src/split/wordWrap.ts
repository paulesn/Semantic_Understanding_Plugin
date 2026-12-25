import type { VisibleSpan } from './viewLayout.ts';

/** Settings deciding on where lines are wrapped, named like those of the editor. */
export interface WrapSettings {
    readonly tabSize: number;
    readonly wrappingIndent: 'none' | 'same' | 'indent' | 'deepIndent';
    readonly wordBreak: 'normal' | 'keepAll';
    readonly breakBefore: string;
    readonly breakAfter: string;
}

const NO_BREAK = 0;
const BREAK_BEFORE = 1;
const BREAK_AFTER = 2;
const BREAK_IDEOGRAPHIC = 3;

type BreakClass = typeof NO_BREAK | typeof BREAK_BEFORE | typeof BREAK_AFTER | typeof BREAK_IDEOGRAPHIC;

/** Characters taking up two columns according to VS Code, apart from those outside of the basic plane, which all do. */
const WIDE = /[\u2e80-\ud7af\uf900-\ufaff\uff01-\uff5e\uffe0-\uffe6]/;

/** CJK characters, around which lines may be broken without a space: kana and ideographs. */
const IDEOGRAPHIC = /[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]/;

/**
 * Columns at which `text` continues on a new row when it is wrapped at `wrapColumn`. This follows the algorithm of VS
 * Code's `"editor.wrappingStrategy": "simple"`, which assumes that all characters have the same width.
 */
export function wrapColumnsOf(text: string, wrapColumn: number, settings: WrapSettings): number[] {
    if (text.length <= 1 || (text.length <= wrapColumn && !/[\t\u2e80-\uffff]/.test(text))) {
        return [];
    }
    const { tabSize, wordBreak } = settings;
    const widthOf = (char: string, column: number): number =>
        char === '\t' ? tabSize - (column % tabSize) : char.length > 1 || WIDE.test(char) ? 2 : 1;
    const continuationWidth = wrapColumn - continuationIndent(text, wrapColumn, settings);
    const columns: number[] = [];
    let limit = wrapColumn;
    let column = 0;
    let offset = 0;
    /** Last offset at which the current row could end, with its column; 0 if there is none. */
    let candidate = 0;
    let candidateColumn = 0;
    let previousClass: BreakClass = NO_BREAK;
    for (const char of text) {
        const width = widthOf(char, column);
        const breakClass = classify(char, settings);
        if (offset > 0 && char !== ' ' && canBreak(previousClass, breakClass, wordBreak === 'keepAll')) {
            candidate = offset;
            candidateColumn = column;
        }
        column += width;
        if (column > limit && offset > 0) {
            if (candidate === 0 || column - candidateColumn > continuationWidth) {
                candidate = offset;
                candidateColumn = column - width;
            }
            if (candidate > (columns.at(-1) ?? 0)) {
                columns.push(candidate);
                limit = candidateColumn + continuationWidth;
                candidate = 0;
            }
        }
        previousClass = breakClass;
        offset += char.length;
    }
    return columns;
}

/** Width of `text` in columns, for text without tabs. */
export function columnsOf(text: string): number {
    let columns = 0;
    for (const char of text) {
        columns += char.length > 1 || WIDE.test(char) ? 2 : 1;
    }
    return columns;
}

function classify(char: string, { breakBefore, breakAfter }: WrapSettings): BreakClass {
    if (char.length > 1) {
        return NO_BREAK;
    }
    if (IDEOGRAPHIC.test(char)) {
        return BREAK_IDEOGRAPHIC;
    }
    return breakAfter.includes(char) ? BREAK_AFTER : breakBefore.includes(char) ? BREAK_BEFORE : NO_BREAK;
}

function canBreak(previous: BreakClass, next: BreakClass, keepIdeographs: boolean): boolean {
    return (
        (previous === BREAK_AFTER && next !== BREAK_AFTER) ||
        (previous !== BREAK_BEFORE && next === BREAK_BEFORE) ||
        (!keepIdeographs && previous === BREAK_IDEOGRAPHIC && next !== BREAK_AFTER) ||
        (!keepIdeographs && next === BREAK_IDEOGRAPHIC && previous !== BREAK_BEFORE)
    );
}

/** Width of the indentation of all rows but the first. */
function continuationIndent(text: string, wrapColumn: number, { wrappingIndent, tabSize }: WrapSettings): number {
    const firstCharacter = text.search(/[^ \t]/);
    if (wrappingIndent === 'none' || firstCharacter === -1) {
        return 0;
    }
    const nextTabStop = (column: number): number => column + tabSize - (column % tabSize);
    let indent = 0;
    for (const char of text.slice(0, firstCharacter)) {
        indent = char === '\t' ? nextTabStop(indent) : indent + 1;
    }
    for (let level = wrappingIndent === 'deepIndent' ? 2 : wrappingIndent === 'indent' ? 1 : 0; level > 0; level--) {
        indent = nextTabStop(indent);
    }
    // VS Code gives up on the indentation if no character would fit behind it
    return indent + 2 > wrapColumn ? 0 : indent;
}

/** Sizes deciding on how many characters fit into a row of the editor, in pixels unless noted otherwise. */
export interface EditorWidths {
    readonly groupWidth: number;
    readonly characterWidth: number;
    readonly lineHeight: number;
    readonly lineCount: number;
    readonly hasGlyphMargin: boolean;
    readonly hasLineNumbers: boolean;
    readonly hasFoldingControls: boolean;
    readonly hasMinimap: boolean;
    readonly minimapMaxColumn: number;
    readonly scrollBarWidth: number;
}

const LINE_DECORATIONS_WIDTH = 10;
const FOLDING_CONTROLS_WIDTH = 16;
const MIN_LINE_NUMBER_DIGITS = 5;
const MINIMAP_GUTTER_WIDTH = 8;

/** Computes the column at which an editor wraps its lines from its size, following VS Code's layout. */
export function estimateWrapColumn(widths: EditorWidths): number {
    const { characterWidth, scrollBarWidth } = widths;
    const lineNumbers = widths.hasLineNumbers
        ? Math.round(Math.max(String(widths.lineCount).length, MIN_LINE_NUMBER_DIGITS) * characterWidth)
        : 0;
    const margin =
        (widths.hasGlyphMargin ? widths.lineHeight : 0) +
        lineNumbers +
        LINE_DECORATIONS_WIDTH +
        (widths.hasFoldingControls ? FOLDING_CONTROLS_WIDTH : 0);
    const remaining = widths.groupWidth - margin;
    const minimap = widths.hasMinimap
        ? Math.min(widths.minimapMaxColumn, Math.floor((remaining - scrollBarWidth - 2) / (characterWidth + 1)) + MINIMAP_GUTTER_WIDTH)
        : 0;
    return Math.max(1, Math.floor((remaining - minimap - scrollBarWidth - 2) / characterWidth));
}

const MIN_WRAP_COLUMN = 10;
const MAX_WRAP_COLUMN = 500;

/** Stands for lines that are not wrapped at all. */
const NO_WRAP = Number.MAX_SAFE_INTEGER;

const ALL_COLUMNS: readonly number[] = [
    ...Array.from({ length: MAX_WRAP_COLUMN - MIN_WRAP_COLUMN + 1 }, (_, index) => MIN_WRAP_COLUMN + index),
    NO_WRAP,
];

/** What is known about the visible part of an editor. */
export interface WrapObservation {
    readonly spans: readonly VisibleSpan[];
    /** Rows that fit into the editor, if it is known and there are lines below the visible ones. */
    readonly rows: number | undefined;
    lineText(line: number): string;
}

/**
 * Finds out at which column an editor wraps its lines.
 *
 * Extensions are not told. The setting only says whether lines are wrapped at all, and not even that if the user has
 * toggled it for an editor ("View: Toggle Word Wrap"). What is visible, however, limits the possible columns: a row can only begin or end
 * where the line would be broken, and the lines must fill the height of the editor. Each part of the file seen narrows
 * the choice further; among the remaining columns the one closest to the estimate is used.
 *
 * Until enough was seen, rows below a wrapped line may be off by some lines. The same is true for what the API hides
 * altogether: inlay hints making lines longer, `"editor.wrappingStrategy": "advanced"`, and proportional fonts.
 */
export class WrapColumnFinder {
    #candidates: readonly number[] = ALL_COLUMNS;

    /** Forgets all observations, because the size of the editor has changed. */
    reset(): void {
        this.#candidates = ALL_COLUMNS;
    }

    /** Takes what is visible into account. Returns `false` if no column explains it, which leaves everything as it was. */
    observe(observation: WrapObservation, settings: WrapSettings): boolean {
        const isPossible = (column: number): boolean => explains(column, observation, settings);
        for (const candidates of [this.#candidates, ALL_COLUMNS]) {
            const possible = candidates.filter(isPossible);
            if (possible.length > 0) {
                this.#candidates = possible;
                return true;
            }
        }
        return false;
    }

    /** The possible column closest to `expected`, or `undefined` if lines do not seem to be wrapped, as is expected by default. */
    find(expected: number | undefined): number | undefined {
        const target = expected ?? NO_WRAP;
        const [closest = NO_WRAP] = this.#candidates.toSorted((a, b) => Math.abs(a - target) - Math.abs(b - target));
        return closest === NO_WRAP ? undefined : closest;
    }
}

/** Whether exactly the observed text would be visible if lines were wrapped at `column`. */
function explains(column: number, { spans, rows, lineText }: WrapObservation, settings: WrapSettings): boolean {
    const [first, last] = [spans[0]?.start, spans.at(-1)?.end];
    if (first === undefined || last === undefined) {
        return true;
    }
    const breaksOf = (line: number): number[] => wrapColumnsOf(lineText(line), column, settings);
    const isRowStart = first.character === 0 || breaksOf(first.line).includes(first.character);
    const isRowEnd = last.character >= lineText(last.line).length || breaksOf(last.line).includes(last.character);
    if (!isRowStart || !isRowEnd || rows === undefined) {
        return isRowStart && isRowEnd;
    }
    let count = 0;
    for (const { start, end } of spans) {
        for (let { line } = start; line <= end.line && count <= rows; line++) {
            const from = line === first.line ? first.character : 0;
            const to = line === last.line ? last.character : Infinity;
            count += 1 + breaksOf(line).filter((offset) => offset > from && offset < to).length;
        }
    }
    return count === rows;
}
