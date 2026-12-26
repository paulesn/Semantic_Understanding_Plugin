import { countEach } from './counts.ts';

/** Former lines and those that have taken their place, each from its start up to its end, which is not included. */
export interface Hunk {
    readonly formerStart: number;
    readonly formerEnd: number;
    readonly start: number;
    readonly end: number;
}

/** Texts made of the same lines over and over again may have to be divided many times. */
const MAX_DEPTH = 50;

/** Up to this product of their numbers, lines without anything unique are compared one by one. Beyond, they count as one place. */
const MAX_COMPARISONS = 250_000;

/** Compares two texts line by line and returns the places that differ, in ascending order. The lines between them are the same. */
export function findHunks(former: readonly string[], current: readonly string[]): Hunk[] {
    const hunks: Hunk[] = [];
    const compare = ({ formerStart, formerEnd, start, end }: Hunk, depth: number): void => {
        while (formerStart < formerEnd && start < end && former[formerStart] === current[start]) {
            formerStart++;
            start++;
        }
        while (formerStart < formerEnd && start < end && former[formerEnd - 1] === current[end - 1]) {
            formerEnd--;
            end--;
        }
        const hunk = { formerStart, formerEnd, start, end };
        const isOneSided = formerStart === formerEnd || start === end;
        const anchors = isOneSided || depth === MAX_DEPTH ? [] : findAnchors(former.slice(formerStart, formerEnd), current.slice(start, end));
        if (anchors.length > 0) {
            let [nextFormer, next] = [formerStart, start];
            for (const anchor of anchors) {
                const [formerLine, line] = [formerStart + anchor.formerLine, start + anchor.line];
                compare({ formerStart: nextFormer, formerEnd: formerLine, start: next, end: line }, depth + 1);
                [nextFormer, next] = [formerLine + 1, line + 1];
            }
            compare({ formerStart: nextFormer, formerEnd, start: next, end }, depth + 1);
        } else if (isOneSided || (formerEnd - formerStart) * (end - start) > MAX_COMPARISONS) {
            if (formerStart < formerEnd || start < end) {
                hunks.push(hunk);
            }
        } else {
            hunks.push(...compareEachLine(former, current, hunk));
        }
    };
    compare({ formerStart: 0, formerEnd: former.length, start: 0, end: current.length }, 0);
    return hunks;
}

/** Leaves as many lines as possible out of `hunk`. */
function compareEachLine(former: readonly string[], current: readonly string[], { formerStart, formerEnd, start, end }: Hunk): Hunk[] {
    // For each pair of lines, how many can be left out from there on
    const width = end - start + 1;
    const same = new Uint32Array((formerEnd - formerStart + 1) * width);
    const at = (formerLine: number, line: number): number => (formerLine - formerStart) * width + line - start;
    for (let formerLine = formerEnd - 1; formerLine >= formerStart; formerLine--) {
        for (let line = end - 1; line >= start; line--) {
            same[at(formerLine, line)] =
                former[formerLine] === current[line]
                    ? (same[at(formerLine + 1, line + 1)] ?? 0) + 1
                    : Math.max(same[at(formerLine + 1, line)] ?? 0, same[at(formerLine, line + 1)] ?? 0);
        }
    }
    const hunks: Hunk[] = [];
    let [formerLine, line] = [formerStart, start];
    while (formerLine < formerEnd || line < end) {
        const [first, firstNew] = [formerLine, line];
        while ((formerLine < formerEnd || line < end) && (formerLine === formerEnd || line === end || former[formerLine] !== current[line])) {
            const isFormerNext = line === end || (formerLine < formerEnd && (same[at(formerLine + 1, line)] ?? 0) >= (same[at(formerLine, line + 1)] ?? 0));
            isFormerNext ? formerLine++ : line++;
        }
        if (formerLine > first || line > firstNew) {
            hunks.push({ formerStart: first, formerEnd: formerLine, start: firstNew, end: line });
        }
        while (formerLine < formerEnd && line < end && former[formerLine] === current[line]) {
            formerLine++;
            line++;
        }
    }
    return hunks;
}

/** Where a former line is now: at the index of the current one that is the same, or somewhere in the hunk with that index. */
export type Place = { readonly line: number } | { readonly hunk: number };

/** Returns the places of all `lineCount` former lines. */
export function placesIn(hunks: readonly Hunk[], lineCount: number): Place[] {
    const places: Place[] = [];
    let offset = 0;
    hunks.forEach(({ formerStart, formerEnd, end }, hunk) => {
        while (places.length < formerStart) {
            places.push({ line: places.length + offset });
        }
        while (places.length < formerEnd) {
            places.push({ hunk });
        }
        offset = end - formerEnd;
    });
    while (places.length < lineCount) {
        places.push({ line: places.length + offset });
    }
    return places;
}

/** Two lines that belong together. */
interface Anchor {
    readonly formerLine: number;
    readonly line: number;
    readonly previous: Anchor | undefined;
}

/** Finds the longest sequence of lines that occur exactly once in both texts and are in the same order in both. */
function findAnchors(former: readonly string[], current: readonly string[]): Anchor[] {
    const formerCounts = countEach(former);
    const counts = countEach(current);
    const formerLines = new Map(former.map((key, line) => [key, line]));
    /** For each length, the sequence ending as early as possible in the former text. */
    const ends: Anchor[] = [];
    current.forEach((key, line) => {
        const formerLine = formerLines.get(key);
        if (formerLine === undefined || formerCounts.get(key) !== 1 || counts.get(key) !== 1) {
            return;
        }
        let low = 0;
        let high = ends.length;
        while (low < high) {
            const middle = (low + high) >> 1;
            if ((ends[middle]?.formerLine ?? 0) < formerLine) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        ends[low] = { formerLine, line, previous: ends[low - 1] };
    });
    const anchors: Anchor[] = [];
    for (let anchor = ends.at(-1); anchor !== undefined; anchor = anchor.previous) {
        anchors.push(anchor);
    }
    return anchors.reverse();
}
