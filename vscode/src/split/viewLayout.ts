import type { PaneLine } from './protocol.ts';
import type { TextPosition } from './trackedComments.ts';

/** Consecutive visible lines; `vscode.Range` satisfies it. Folded lines lie between two spans. */
export interface VisibleSpan {
    readonly start: TextPosition;
    readonly end: TextPosition;
}

/** Known position of one line, in pixels below the top of the code area. */
export interface Anchor {
    readonly line: number;
    readonly top: number;
}

/** Heights in the editor, in pixels. */
export interface LineMetrics {
    readonly lineHeight: number;
    /** Space above the first line of the file. */
    readonly paddingTop: number;
    /** Height of the code lenses above a line. */
    spaceAbove(line: number): number;
    /** Columns at which a wrapped line continues on a new row. */
    wrapColumns(line: number): readonly number[];
}

/** The part of the file next to the pane. */
export interface VisibleLines {
    /** Visible lines from top to bottom; the first and the last may be cut off if they are wrapped. */
    readonly lines: readonly PaneLine[];
    /** Rows of the first line that are scrolled out of view. */
    readonly rowsAbove: number;
    /** Whether the positions are those given by the anchor. */
    readonly isAnchored: boolean;
}

/**
 * Computes where the visible lines of an editor are.
 *
 * Extensions only learn which lines are completely visible, not the exact scroll position. The first visible row is
 * therefore taken to be exactly at the top, which `EditorScroller` ensures by moving the editor there as soon as
 * scrolling pauses. Where it had to leave the editor elsewhere, it knows the position of another line: the `anchor`,
 * which is ignored once it contradicts what is visible.
 */
export function layOutLines(spans: readonly VisibleSpan[], metrics: LineMetrics, anchor?: Anchor): VisibleLines {
    const { lineHeight } = metrics;
    const first = spans[0]?.start;
    if (first === undefined) {
        return { lines: [], rowsAbove: 0, isAnchored: false };
    }
    const lines: PaneLine[] = [];
    let top = 0;
    for (const { start, end } of spans) {
        for (let { line } = start; line <= end.line; line++) {
            const height = (metrics.wrapColumns(line).length + 1) * lineHeight;
            top += line === first.line ? 0 : metrics.spaceAbove(line);
            lines.push({ line, top, height });
            top += height;
        }
    }
    const knownRowsAbove = metrics.wrapColumns(first.line).filter((column) => column <= first.character).length;
    const rowsAbove = first.character > 0 ? Math.max(knownRowsAbove, 1) : 0;
    const isAtStart = first.line === 0 && rowsAbove === 0;
    const shift = isAtStart ? metrics.paddingTop + metrics.spaceAbove(0) : -rowsAbove * lineHeight;
    const anchoredShift = shiftToAnchor(lines, anchor);
    const firstRowTop = anchoredShift + rowsAbove * lineHeight;
    const isAnchored = firstRowTop >= 0 && firstRowTop < lineHeight + metrics.spaceAbove(first.line);
    const moveBy = isAnchored ? anchoredShift : shift;
    return { lines: lines.map((line) => ({ ...line, top: line.top + moveBy })), rowsAbove, isAnchored };
}

/** How far down `lines` have to be moved to agree with the anchor, or `NaN` if it is not one of them. */
function shiftToAnchor(lines: readonly PaneLine[], anchor: Anchor | undefined): number {
    const line = lines.find((candidate) => candidate.line === anchor?.line);
    return line === undefined || anchor === undefined ? NaN : anchor.top - line.top;
}

/**
 * Whether an editor was scrolled up by less than a line: the first visible line is the same, but the last one is no
 * longer completely visible.
 */
export function hasCreptUp(before: readonly PaneLine[], after: readonly PaneLine[]): boolean {
    return after.length > 0 && after.length === before.length - 1 && after.every(({ line }, index) => line === before[index]?.line);
}

/** Settings deciding on the height of a line. */
export interface LineHeightSettings {
    readonly fontSize: number;
    /** `editor.lineHeight`: 0 for automatic, a factor below 8, or pixels. */
    readonly lineHeight: number;
}

const MIN_LINE_HEIGHT = 8;

/** Height of a line, computed like VS Code does it. */
export function effectiveLineHeight({ fontSize, lineHeight }: LineHeightSettings, isMac: boolean): number {
    const automaticFactor = isMac ? 1.5 : 1.35;
    const factor = lineHeight === 0 ? automaticFactor : lineHeight;
    return Math.max(Math.round(factor < MIN_LINE_HEIGHT ? factor * fontSize : factor), MIN_LINE_HEIGHT);
}

/** Height of the code lenses above a line, computed like VS Code does it. `lensFontSize` is 0 for automatic. */
export function effectiveLensHeight(fontSize: number, lineHeight: number, lensFontSize: number): number {
    const size = lensFontSize < 5 ? Math.floor(fontSize * 0.9) : lensFontSize;
    return Math.floor(size * Math.max(1.3, lineHeight / fontSize));
}

/** Sizes of the editor groups, as returned by the command `vscode.getEditorLayout`. */
export interface GroupLayout {
    /** 0 if the groups on the first level are next to each other, 1 if they are below each other. */
    readonly orientation: number;
    readonly groups: readonly GroupSize[];
}

interface GroupSize {
    readonly size?: number;
    readonly groups?: readonly GroupSize[];
}

/** Width of the group at `index`, counted like view columns but from 0. Unknown for groups spanning the whole width. */
export function widthOfGroup(layout: GroupLayout, index: number): number | undefined {
    const path = pathToGroup(layout.groups, index);
    const isHorizontal = (level: number): boolean => (layout.orientation + level) % 2 === 0;
    const level = path.findLastIndex((_, depth) => isHorizontal(depth));
    return path[level]?.size;
}

/**
 * Gives the group at `index` the given width at the expense of the group before it, which keeps at least half of the
 * space both have. Returns `undefined` if they are not next to each other.
 */
export function withGroupWidth(layout: GroupLayout, index: number, width: number): GroupLayout | undefined {
    let position = 0;
    let isDone = false;
    const visit = (groups: readonly GroupSize[], isHorizontal: boolean): readonly GroupSize[] => {
        const sizes = groups.map(({ size }) => size);
        const resized = groups.map((group, child): GroupSize => {
            if (group.groups !== undefined) {
                return { ...group, groups: visit(group.groups, !isHorizontal) };
            }
            const [size, sizeBefore] = [sizes[child], sizes[child - 1]];
            if (position++ === index && isHorizontal && size !== undefined && sizeBefore !== undefined) {
                const newSize = Math.min(width, Math.floor((size + sizeBefore) / 2));
                sizes[child] = newSize;
                sizes[child - 1] = size + sizeBefore - newSize;
                isDone = true;
            }
            return group;
        });
        return resized.map((group, child) => ({ ...group, size: sizes[child] ?? 0 }));
    };
    const groups = visit(layout.groups, layout.orientation === 0);
    return isDone ? { orientation: layout.orientation, groups } : undefined;
}

/** The groups containing the one at `index`, from the outermost one to itself. */
function pathToGroup(groups: readonly GroupSize[], index: number): GroupSize[] {
    let position = 0;
    const search = (candidates: readonly GroupSize[]): GroupSize[] | undefined => {
        for (const group of candidates) {
            const path = group.groups === undefined ? (position++ === index ? [] : undefined) : search(group.groups);
            if (path !== undefined) {
                return [group, ...path];
            }
        }
        return undefined;
    };
    return search(groups) ?? [];
}
