import type { LineRange } from '../../core/blocks/models.ts';

/** A block whose lines can be folded. */
export interface Foldable {
    readonly startLine: number;
    readonly endLine: number;
    readonly isCollapsed: boolean;
    /** Lines the card of the block would like to occupy. */
    readonly wantedRows: number;
    /**
     * Lines at the top of the card on which another extension offers to fold lines reaching into the hidden part of the
     * block. VS Code would drop the fold of the card in favor of that one, so the whole block has to be offered there.
     */
    readonly guards: readonly number[];
    /** Whether a range of another extension is folded on the first line of the block, which is not to be replaced. */
    readonly hasForeignFold?: boolean;
}

/** Card of a collapsed block. */
export interface PlannedCard<T extends Foldable> {
    readonly entry: T;
    /** Last visible line, on which the hidden lines are folded. */
    readonly foldLine: number;
    /** Last hidden line. */
    readonly foldEnd: number;
    /** Whether the card is not hidden inside another one. */
    readonly isOutermost: boolean;
    /** Whether the lines can be folded now, as opposed to when the card around them is expanded. */
    readonly isFoldable: boolean;
}

/** A range that can be folded, from its last visible to its last hidden line. */
export interface OfferedFold<T extends Foldable> extends LineRange {
    readonly entry: T;
    readonly role: 'card' | 'guard' | 'expanded';
}

/** How the blocks of a document are to be folded in one editor. */
export interface FoldPlan<T extends Foldable> {
    /** Cards of all collapsed blocks. */
    readonly cards: ReadonlyMap<T, PlannedCard<T>>;
    /** At most one per start line, because VS Code does not support more. */
    readonly folds: readonly OfferedFold<T>[];
}

/**
 * Decides on which line each block is folded.
 *
 * Expanded blocks are folded on their first line, just like VS Code does. The rows of a card however are real lines of
 * the document whose text is replaced, so a collapsed block is folded on the line of its last row. Only one fold can
 * start on each line: cards take precedence over expanded blocks and enclosing blocks over those inside.
 *
 * @param entries ordered by start line, enclosing blocks first.
 */
export function planFolds<T extends Foldable>(entries: readonly T[]): FoldPlan<T> {
    const longestFrom = new Map<number, number>();
    for (const { startLine, endLine } of entries) {
        longestFrom.set(startLine, Math.max(endLine, longestFrom.get(startLine) ?? 0));
    }
    // A line like `} else {` belongs to the block starting on it
    const foldEndOf = ({ endLine }: T): number => ((longestFrom.get(endLine) ?? 0) > endLine ? endLine - 1 : endLine);

    const cards = new Map<T, PlannedCard<T>>();
    const folds = new Map<number, OfferedFold<T>>();
    const guards: OfferedFold<T>[] = [];
    const rows = new RowIndex();
    const enclosing: PlannedCard<T>[] = [];
    for (const entry of entries) {
        const foldEnd = foldEndOf(entry);
        if (!entry.isCollapsed || foldEnd <= entry.startLine) {
            continue;
        }
        while ((enclosing.at(-1)?.foldEnd ?? Number.MAX_VALUE) < entry.startLine) {
            enclosing.pop();
        }
        const foldLine = entry.startLine + Math.min(Math.max(entry.wantedRows, 1), foldEnd - entry.startLine) - 1;
        const isFoldable = !folds.has(foldLine) && enclosing.every((outer) => foldLine > outer.foldLine);
        const card = { entry, foldLine, foldEnd, isOutermost: enclosing.length === 0, isFoldable };
        cards.set(entry, card);
        enclosing.push(card);
        if (isFoldable) {
            folds.set(foldLine, { start: foldLine, end: foldEnd, entry, role: 'card' });
            const lastOuterRow = Math.max(-1, ...enclosing.slice(0, -1).map((outer) => outer.foldLine));
            guards.push(...entry.guards.filter((line) => line > lastOuterRow).map((line) => ({ start: line, end: foldEnd, entry, role: 'guard' as const })));
        }
        if (card.isOutermost) {
            rows.add(entry, foldLine);
        }
    }
    for (const guard of guards.filter(({ start }) => !folds.has(start))) {
        folds.set(guard.start, guard);
    }
    for (const entry of entries) {
        const end = foldEndOf(entry);
        const isOffered = !entry.isCollapsed && entry.hasForeignFold !== true && end > entry.startLine;
        if (isOffered && !folds.has(entry.startLine) && !rows.coversStartOf(entry)) {
            folds.set(entry.startLine, { start: entry.startLine, end, entry, role: 'expanded' });
        }
    }
    return { cards, folds: [...folds.values()].sort((a, b) => a.start - b.start) };
}

/** The lines showing rows of cards. */
class RowIndex {
    readonly #cardEnds = new Map<number, number>();

    add({ startLine, endLine }: { readonly startLine: number; readonly endLine: number }, foldLine: number): void {
        for (let line = startLine; line <= foldLine; line++) {
            this.#cardEnds.set(line, endLine);
        }
    }

    /** Whether `block` starts on a row of a card that contains the block. */
    coversStartOf({ startLine, endLine }: { readonly startLine: number; readonly endLine: number }): boolean {
        return endLine <= (this.#cardEnds.get(startLine) ?? -1);
    }
}

const PRECEDENCE = ['card', 'guard', 'expanded'] as const;

/**
 * Merges the plans for all editors showing the same document, because VS Code asks for the folds of documents rather
 * than editors. Earlier plans win if two editors need different folds on the same line.
 */
export function mergeFolds<T extends Foldable>(plans: readonly FoldPlan<T>[]): OfferedFold<T>[] {
    if (plans.length === 1) {
        return [...(plans[0]?.folds ?? [])];
    }
    const merged = new Map<number, OfferedFold<T>>();
    for (const role of PRECEDENCE) {
        for (const fold of plans.flatMap(({ folds }) => folds)) {
            if (fold.role === role && !merged.has(fold.start)) {
                merged.set(fold.start, fold);
            }
        }
    }
    return [...merged.values()].sort((a, b) => a.start - b.start);
}

/** Why VS Code cannot fold a range. */
export interface FoldObstacle<T extends LineRange> {
    readonly fold: T;
    /** The range of another extension that is used instead, or `undefined` if the fold was not requested at all. */
    readonly blockedBy: LineRange | undefined;
}

/**
 * Finds the `wanted` folds that VS Code will not create, given the ranges `offered` by all extensions together in the
 * order in which VS Code considers them. It accepts only one range per start line, and only ranges that are properly
 * nested in those accepted before.
 */
export function findObstacles<T extends LineRange>(offered: readonly LineRange[], wanted: readonly T[]): FoldObstacle<T>[] {
    const accepted = new Map<number, LineRange>();
    /** For each range that is not nested, the one before it that it overlaps with. */
    const crossed = new Map<string, LineRange>();
    const enclosing: LineRange[] = [];
    for (const range of offered) {
        while ((enclosing.at(-1)?.end ?? Number.MAX_VALUE) < range.start) {
            enclosing.pop();
        }
        const parent = enclosing.findLast(({ start }) => start < range.start);
        if (parent !== undefined && parent.end < range.end) {
            crossed.set(`${range.start}-${range.end}`, parent);
        } else if (!accepted.has(range.start)) {
            accepted.set(range.start, range);
            enclosing.push(range);
        }
    }
    return wanted.flatMap((fold) => {
        const actual = accepted.get(fold.start);
        // Another range on the same line may only have been accepted because the wanted one crosses a third one
        return actual?.end === fold.end ? [] : [{ fold, blockedBy: crossed.get(`${fold.start}-${fold.end}`) ?? actual }];
    });
}
