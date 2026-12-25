import { containsLine, type LineRange } from '../../core/blocks/models.ts';

/**
 * The lines an editor currently shows.
 *
 * VS Code does not tell extensions what is folded, but folded lines are missing in the visible ranges of an editor. That
 * reveals the folds as far as they are scrolled into view.
 */
export class VisibleLines {
    readonly #ranges: readonly LineRange[];
    /** Folds from their last visible to their last hidden line. */
    readonly folds: readonly LineRange[];

    /** @param hiddenEnd Last line of the document that is hidden by a fold on the last visible line, if there is one. */
    constructor(ranges: readonly LineRange[], hiddenEnd?: number) {
        this.#ranges = ranges;
        this.folds = ranges.flatMap(({ end }, index) => {
            const next = ranges[index + 1]?.start ?? (hiddenEnd ?? end) + 1;
            return next <= end + 1 ? [] : [{ start: end, end: next - 1 }];
        });
    }

    /** Number of visible lines. */
    get count(): number {
        return this.#ranges.reduce((sum, { start, end }) => sum + end - start + 1, 0);
    }

    /** First and last visible line, or `undefined` if there is none. */
    get extent(): LineRange | undefined {
        const first = this.#ranges[0];
        const last = this.#ranges.at(-1);
        return first === undefined || last === undefined ? undefined : { start: first.start, end: last.end };
    }

    includes(line: number): boolean {
        return this.#ranges.some((range) => containsLine(range, line));
    }

    /**
     * Finds out how the lines after `startLine` up to `foldEnd` are folded.
     *
     * @returns the last line before the hidden ones, `'unfolded'`, or `undefined` if the part of the document that would
     *   tell is not in view.
     */
    foldLineOf(startLine: number, foldEnd: number): number | 'unfolded' | undefined {
        const range = this.#ranges.find((candidate) => containsLine(candidate, startLine));
        if (range === undefined) {
            return undefined;
        }
        if (range.end >= foldEnd) {
            return 'unfolded';
        }
        const fold = this.folds.find(({ start }) => start === range.end);
        if (fold === undefined || fold.end > foldEnd) {
            return undefined;
        }
        return fold.end === foldEnd ? fold.start : 'unfolded';
    }
}
