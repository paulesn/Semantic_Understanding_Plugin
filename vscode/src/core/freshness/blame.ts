import { containsLine, type LineRange } from '../blocks/models.ts';
import type { FreshnessStatus } from './models.ts';
import type { BlockParts } from './hasher.ts';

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
 */
export function freshnessFromBlame(timestamps: LineTimestamps, parts: BlockParts): FreshnessStatus {
    const { comment, body } = parts;
    const commentTime = descriptionTime(timestamps, parts);
    // Docstrings live inside of the body, so their own lines must not count as code changes
    const bodyTime = body && newest(timestamps, body, comment);
    return commentTime !== undefined && bodyTime !== undefined && bodyTime > commentTime ? 'STALE' : 'FRESH';
}

/** When the lines of the description were last changed, if they have a history. */
export function descriptionTime(timestamps: LineTimestamps, { comment }: BlockParts): number | undefined {
    return comment && newest(timestamps, comment);
}

function newest(timestamps: LineTimestamps, range: LineRange, excluded?: LineRange): number | undefined {
    let result: number | undefined;
    for (let line = range.start; line <= range.end; line++) {
        const time = timestamps.get(line + 1);
        if (time !== undefined && !(excluded !== undefined && containsLine(excluded, line))) {
            result = Math.max(result ?? time, time);
        }
    }
    return result;
}
