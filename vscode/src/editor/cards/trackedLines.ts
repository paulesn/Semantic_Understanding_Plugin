import type { LineRange, SemanticBlock } from '../../core/blocks/models.ts';
import { summaryHash } from '../../core/freshness/hasher.ts';
import { trim } from '../../core/text.ts';

/** Place in the text; compatible with VS Code's `Position`. */
export interface Position {
    readonly line: number;
    readonly character: number;
}

/** Replacement of the text between two positions; compatible with VS Code's `TextDocumentContentChangeEvent`. */
export interface LineChange {
    readonly range: { readonly start: Position; readonly end: Position };
    readonly text: string;
}

/**
 * Line on which the text of `line` is after `change`. Text inserted in front of the line moves it, as does replacing the
 * end of the line before it.
 */
function shiftStart(line: number, { range: { start, end }, text }: LineChange): number {
    if (end.line < line || (end.line === line && end.character === 0)) {
        return line + addedLines(start, end, text);
    }
    return Math.min(line, start.line);
}

/** Line on which the end of `line` is after `change`. Text appended on new lines behind it does not belong to it. */
export function shiftEnd(line: number, { range: { start, end }, text }: LineChange): number {
    if (start.line > line) {
        return line;
    }
    if (end.line < line) {
        return line + addedLines(start, end, text);
    }
    if (start.line === line) {
        const isAppended = start.character > 0 && /^\r?\n/.test(text);
        return isAppended ? line : line + (end.line === line ? countLineBreaks(text) : 0);
    }
    return start.line + countLineBreaks(text);
}

/** Lines covered by the text of `range` after `changes`, which are applied one after another. */
export function shiftRange(range: LineRange, changes: readonly LineChange[]): LineRange {
    let { start, end } = range;
    for (const change of changes) {
        end = shiftEnd(end, change);
        start = shiftStart(start, change);
    }
    return { start, end: Math.max(start, end) };
}

/** Whether `change` modifies or moves lines of `range`, as opposed to adding lines before or after them. */
export function affectsLines({ range: { start, end }, text }: LineChange, range: LineRange): boolean {
    const isBefore = end.line < range.start || (end.line === range.start && end.character === 0);
    const isAfter = start.line > range.end || (start.line === range.end && start.character > 0 && /^\r?\n/.test(text) && end.line === start.line);
    return !isBefore && !isAfter;
}

/**
 * Whether `change` replaces the text around the end of `range`. VS Code ties folds to the ends of lines and leaves them at the
 * same distance from the start of replaced text, so that they may end on any other line afterwards.
 */
export function replacesEnd({ range: { start, end } }: LineChange, range: LineRange): boolean {
    return start.line < end.line && start.line <= range.end && range.end <= end.line;
}

function addedLines(start: { readonly line: number }, end: { readonly line: number }, text: string): number {
    return countLineBreaks(text) - (end.line - start.line);
}

function countLineBreaks(text: string): number {
    return text.match(/\r\n|\r|\n/g)?.length ?? 0;
}

/** A block of an earlier version of a document. */
export interface TrackedBlock {
    readonly block: SemanticBlock;
    /** Lines it covers now, after the edits made since. */
    readonly lines: LineRange;
}

/**
 * Finds the current version of blocks among the freshly extracted `blocks`.
 *
 * All known blocks have to be given in `tracked`, not only those of interest: each of them claims its successor, so that
 * a block is not mistaken for a similar one elsewhere. Blocks may have moved, changed their description, or both, but in
 * the latter case only if they are still on the same lines.
 *
 * @returns the successor of each tracked block, in the same order.
 */
export function findSuccessors(tracked: readonly TrackedBlock[], blocks: readonly SemanticBlock[]): (SemanticBlock | undefined)[] {
    return matchBlocks(tracked, blocks, [
        ...UNCHANGED,
        (block, { start, end }) => `${start}-${end} ${block.kind}`,
        // The first line of a block changes when a comment above it is added or removed
        (block, { end }) => `${end} ${block.kind} ${block.symbolName ?? ''}`,
        (block, { start }) => `${start} ${block.kind} ${block.symbolName ?? ''}`,
    ]);
}

/** A block that has disappeared from a document. */
export interface LostBlock extends TrackedBlock {
    /** Its last code as returned by `codeOf`. `undefined` if it is of no interest anymore. */
    readonly code: string | undefined;
}

/**
 * Finds blocks that had disappeared from the document, for example because their code was deleted or did not parse, among
 * `blocks`, which must not be the successors of others. They count as being back only if they are still the same,
 * including their code.
 *
 * @param lines Text of the document `blocks` belong to.
 */
export function findReturned(lost: readonly LostBlock[], blocks: readonly SemanticBlock[], lines: readonly string[]): (SemanticBlock | undefined)[] {
    if (lost.length === 0) {
        return [];
    }
    const codes = new Map(lost.map(({ block, code }) => [block, code]));
    return matchBlocks(lost, blocks, UNCHANGED.map((keyOf) => (block, range) => `${keyOf(block, range)} ${codes.get(block) ?? codeOf(block, lines)}`));
}

/** Which of the `lost` blocks still have an identical copy among `blocks`, which are all blocks of a document with the text `lines`. */
export function findCopies(lost: readonly LostBlock[], blocks: readonly SemanticBlock[], lines: readonly string[]): boolean[] {
    return lost.map((entry) => blocks.some((block) => identityOf(block) === identityOf(entry.block) && codeOf(block, lines) === entry.code));
}

/** Code of `block` without white space, because code is indented again where it is pasted. */
export function codeOf({ startLine, endLine }: SemanticBlock, lines: readonly string[]): string {
    return withoutSpace(lines.slice(startLine, endLine + 1));
}

/** Text of `lines` without white space. */
export function withoutSpace(lines: readonly string[]): string {
    return lines.join('').replace(/\s+/g, '');
}

type MatchKey = (block: SemanticBlock, lines: LineRange) => string;

const UNCHANGED: readonly MatchKey[] = [
    (block, { start, end }) => `${start}-${end} ${identityOf(block)}`,
    (block) => identityOf(block),
];

/** Pairs blocks with equal keys. Later keys are only used for blocks left over by the ones before. */
function matchBlocks(tracked: readonly TrackedBlock[], blocks: readonly SemanticBlock[], keys: readonly MatchKey[]): (SemanticBlock | undefined)[] {
    const successors: (SemanticBlock | undefined)[] = tracked.map(() => undefined);
    const free = new Set(blocks);
    for (const keyOf of keys) {
        const candidates = new Map<string, SemanticBlock[]>();
        for (const block of free) {
            const key = keyOf(block, linesOf(block));
            candidates.set(key, [...(candidates.get(key) ?? []), block]);
        }
        const pairs = tracked.flatMap(({ block, lines }, index) =>
            successors[index] === undefined
                ? (candidates.get(keyOf(block, lines)) ?? []).map((candidate) => ({ index, candidate, distance: distanceTo(candidate, lines) }))
                : [],
        );
        // Of several similar blocks, those that moved the least belong together
        for (const { index, candidate } of pairs.sort((a, b) => a.distance - b.distance)) {
            if (successors[index] === undefined && free.delete(candidate)) {
                successors[index] = candidate;
            }
        }
    }
    return successors;
}

function linesOf({ startLine, endLine }: SemanticBlock): LineRange {
    return { start: startLine, end: endLine };
}

function distanceTo({ startLine }: SemanticBlock, { start }: LineRange): number {
    return Math.abs(startLine - start);
}

const identities = new WeakMap<SemanticBlock, string>();

/** What a block is, regardless of where it is. */
function identityOf(block: SemanticBlock): string {
    let identity = identities.get(block);
    if (identity === undefined) {
        const { kind, symbolName, summary, description } = block;
        identity = `${kind} ${trim(symbolName ?? '')} ${summaryHash(summary, description)}`;
        identities.set(block, identity);
    }
    return identity;
}

/** `block` moved down by `offset` lines. */
export function moveLines(block: SemanticBlock, offset: number): SemanticBlock {
    if (offset === 0) {
        return block;
    }
    const { docLines, insertionLine } = block;
    return {
        ...block,
        startLine: block.startLine + offset,
        endLine: block.endLine + offset,
        annotationTargetLine: block.annotationTargetLine + offset,
        ...(docLines !== undefined && { docLines: { start: docLines.start + offset, end: docLines.end + offset } }),
        ...(insertionLine !== undefined && { insertionLine: insertionLine + offset }),
    };
}
