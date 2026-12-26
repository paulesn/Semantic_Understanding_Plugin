import type { LineRange } from '../../src/core/blocks/models.ts';

/** Shortens `lines`, which are in ascending order, to ranges. */
export function rangesOf(lines: readonly number[]): LineRange[] {
    const ranges: { start: number; end: number }[] = [];
    for (const line of lines) {
        const last = ranges.at(-1);
        if (last !== undefined && last.end === line - 1) {
            last.end = line;
        } else {
            ranges.push({ start: line, end: line });
        }
    }
    return ranges;
}
