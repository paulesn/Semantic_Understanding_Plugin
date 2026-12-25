import { containsLine, type LineRange, type SemanticBlock } from '../../core/blocks/models.ts';
import {
    blockWithHeadAt,
    fadedLineRanges,
    type FadeSource,
    identifierAt,
    linesRelatedToOccurrences,
    wordAt,
} from '../../core/fade/fadeRanges.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';

/** A place the reader may be looking at. */
export interface Focus {
    readonly offset: number;
    /** Lines hidden behind the collapsed card at this place, or `undefined` when it shows code. */
    readonly cardLines: LineRange | undefined;
}

/** Finds all occurrences of the symbol named by `identifier`. */
export type OccurrenceSearch = (identifier: OffsetRange) => Promise<readonly OffsetRange[]>;

/**
 * Returns the lines related to the first of `candidates` that has something to focus: a card, a symbol, or a block whose
 * head is there. Returns an empty set if there is none.
 */
export async function findRelatedLines(file: FadeSource, candidates: readonly Focus[], search: OccurrenceSearch): Promise<ReadonlySet<number>> {
    for (const { offset, cardLines } of candidates) {
        const related = cardLines === undefined ? await linesRelatedTo(file, offset, search) : new Set(linesOf(cardLines));
        if (related.size > 0) {
            return related;
        }
    }
    return new Set();
}

async function linesRelatedTo(file: FadeSource, offset: number, search: OccurrenceSearch): Promise<ReadonlySet<number>> {
    const identifier = identifierAt(file, offset);
    const occurrences = identifier === undefined ? [] : await search(identifier);
    if (occurrences.length > 0) {
        return linesRelatedToOccurrences(file, occurrences);
    }
    const block = blockWithHeadAt(file, file.source.lineAt(offset));
    return new Set(block === undefined ? [] : linesOf(rangeOf(block)));
}

/** Whether both places are on the same card or word, so that moving between them does not change the focus. */
export function isSameTarget(text: string, first: Focus | undefined, second: Focus | undefined): boolean {
    if (first === undefined || second === undefined) {
        return first === second;
    }
    if (first.cardLines !== undefined || second.cardLines !== undefined) {
        return first.cardLines?.start === second.cardLines?.start && first.cardLines?.end === second.cardLines?.end;
    }
    const word = wordAt(text, first.offset);
    return first.offset === second.offset || (word !== undefined && word.start === wordAt(text, second.offset)?.start);
}

/**
 * Returns the ranges of lines whose text is to be dimmed. The text behind `cards` is left alone: it is not visible, and
 * the cards are dimmed by themselves.
 */
export function dimmedLines(related: ReadonlySet<number>, lineCount: number, cards: readonly SemanticBlock[]): LineRange[] {
    return related.size === 0 ? [] : fadedLineRanges(new Set([...related, ...cards.flatMap((card) => linesOf(rangeOf(card)))]), lineCount);
}

/** Whether `block` contains a `related` line. */
export function hasRelatedLine(block: SemanticBlock, related: ReadonlySet<number>): boolean {
    return [...related].some((line) => containsLine(rangeOf(block), line));
}

function rangeOf({ startLine, endLine }: SemanticBlock): LineRange {
    return { start: startLine, end: endLine };
}

function linesOf({ start, end }: LineRange): number[] {
    return Array.from({ length: Math.max(end - start + 1, 0) }, (_, index) => start + index);
}
