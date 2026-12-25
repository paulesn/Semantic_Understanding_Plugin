import { containsLine, type LineRange } from '../blocks/models.ts';
import type { FreshnessStatus } from './models.ts';

/** Seconds since the epoch at which each 1-based line was last changed; `Infinity` for uncommitted lines. */
export type LineTimestamps = ReadonlyMap<number, number>;

/** Parses the output of `git blame --porcelain`, which describes every commit only once. */
export function parsePorcelainTimestamps(porcelain: string): LineTimestamps {
    const timestamps = new Map<number, number>();
    const timesByCommit = new Map<string, number>();
    let commit = '';
    let currentLine: number | undefined;
    for (const line of porcelain.split(/\r*\n/)) {
        const header = /^([0-9a-f]{40,})[ \t]+\d+[ \t]+(\d+)(?:[ \t]+\d+)?$/.exec(line);
        if (header !== null) {
            commit = header[1] ?? '';
            const knownTime = /^0+$/.test(commit) ? Infinity : timesByCommit.get(commit);
            currentLine = knownTime === undefined ? Number(header[2]) : undefined;
            if (knownTime !== undefined) {
                timestamps.set(Number(header[2]), knownTime);
            }
            continue;
        }
        const time = /^author-time[ \t]+(-?\d+)[ \t]*$/.exec(line);
        if (time !== null && currentLine !== undefined) {
            timesByCommit.set(commit, Number(time[1]));
            timestamps.set(currentLine, Number(time[1]));
        }
    }
    return timestamps;
}

/**
 * Judges a description by the age of its lines: it is stale when code was changed after it. Without enough
 * information, descriptions are trusted.
 *
 * @param comment Lines of the description.
 * @param codeLines Lines of the code, see `codeLineFinder`. Comments on parts of it must not be among them, as adding one
 *   says nothing about the description.
 */
export function freshnessFromBlame(
    timestamps: LineTimestamps,
    comment: LineRange | undefined,
    codeLines: readonly number[],
): FreshnessStatus {
    const commentTime = descriptionTime(timestamps, comment);
    // Lines of the description may contain code, too, but whoever changed one has seen the other
    const codeTime = newest(timestamps, codeLines.filter((line) => comment === undefined || !containsLine(comment, line)));
    return commentTime !== undefined && codeTime !== undefined && codeTime > commentTime ? 'STALE' : 'FRESH';
}

/** When the lines of the description were last changed, if they have a history. */
export function descriptionTime(timestamps: LineTimestamps, comment: LineRange | undefined): number | undefined {
    const { start, end } = comment ?? { start: 0, end: -1 };
    return newest(timestamps, Array.from({ length: Math.max(end - start + 1, 0) }, (_, index) => start + index));
}

function newest(timestamps: LineTimestamps, lines: readonly number[]): number | undefined {
    let result: number | undefined;
    for (const line of lines) {
        const time = timestamps.get(line + 1);
        if (time !== undefined) {
            result = Math.max(result ?? time, time);
        }
    }
    return result;
}
