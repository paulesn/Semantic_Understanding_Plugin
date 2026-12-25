import type { LineRange, SemanticBlock } from '../core/blocks/models.ts';
import { hasLetterOrDigit, trim } from '../core/text.ts';
import { findSuccessors, type LineChange, shiftRange, type TrackedBlock } from '../editor/cards/trackedLines.ts';
import type { DocumentAnalysis } from '../services.ts';

/**
 * Lines of code that are found again after the user has edited the file. A model may take a minute to answer, and nobody
 * wants to wait for it with their hands off the keyboard.
 */
export class CodeAnchor {
    /** Trimmed lines, because moving code often changes its indentation. */
    readonly #code: readonly string[];
    #lines: LineRange;

    constructor(source: readonly string[], lines: LineRange) {
        this.#code = trimmedLines(source, lines);
        this.#lines = lines;
    }

    onEdited(changes: readonly LineChange[]): void {
        this.#lines = shiftRange(this.#lines, changes);
    }

    /** Where the code is in the current text, or `undefined` if it was deleted or rewritten. */
    locate(source: readonly string[]): LineRange | undefined {
        return this.isIn(source, this.#lines) ? this.#lines : this.#findCopy(source);
    }

    /** Whether at least half of the code is still in the given lines. */
    isIn(source: readonly string[], lines: LineRange): boolean {
        const code = distinctiveLines(this.#code);
        const current = new Set(trimmedLines(source, lines));
        const kept = code.filter((line) => current.has(line));
        return kept.length > 0 && kept.length * 2 >= code.length;
    }

    /** Finds code that was moved, e.g. by cutting and pasting it, unless there are several copies of it now. */
    #findCopy(source: readonly string[]): LineRange | undefined {
        const lines = source.map(trim);
        const starts = [...lines.keys()].filter((start) => this.#code.every((line, index) => lines[start + index] === line));
        const [start] = starts;
        return start === undefined || starts.length > 1 ? undefined : { start, end: start + this.#code.length - 1 };
    }
}

function trimmedLines(source: readonly string[], { start, end }: LineRange): readonly string[] {
    return source.slice(start, end + 1).map(trim);
}

/** Those of `lines` that say more than a closing bracket, or all with any text if there are none. */
function distinctiveLines(lines: readonly string[]): readonly string[] {
    const distinctive = lines.filter(hasLetterOrDigit);
    return distinctive.length > 0 ? distinctive : lines.filter((line) => line !== '');
}

/** A block in the current text. */
export interface LocatedBlock {
    readonly block: SemanticBlock;
    /** Lines it covers now, which differ from those of `block` if the latter comes from an earlier analysis. */
    readonly live: LineRange;
}

type Analysis = Pick<DocumentAnalysis, 'blocks'> & { readonly source: Pick<DocumentAnalysis['source'], 'lines'> };

/** Follows a block through the edits of the user. */
export class BlockTracker {
    readonly #block: SemanticBlock;
    readonly #anchor: CodeAnchor;
    /** All blocks of the file, because each of them claims its successor; see `findSuccessors`. */
    #tracked: readonly TrackedBlock[];

    /** `block` has to be one of the blocks of `analysis`, which has to be that of the current text. */
    constructor({ blocks, source }: Analysis, block: SemanticBlock) {
        this.#block = block;
        this.#anchor = new CodeAnchor(source.lines, { start: block.annotationTargetLine, end: block.endLine });
        this.#tracked = blocks.map((tracked) => ({ block: tracked, lines: { start: tracked.startLine, end: tracked.endLine } }));
    }

    onEdited(changes: readonly LineChange[]): void {
        this.#anchor.onEdited(changes);
        this.#tracked = this.#tracked.map(({ block, lines }) => ({ block, lines: shiftRange(lines, changes) }));
    }

    /** The current version of the block, or `undefined` if it was deleted or replaced by something else. */
    locate({ blocks, source }: Analysis): LocatedBlock | undefined {
        const index = this.#tracked.findIndex(({ block }) => block === this.#block);
        const successor = findSuccessors(this.#tracked, blocks)[index];
        if (successor !== undefined) {
            const live = { start: successor.startLine, end: successor.endLine };
            return this.#anchor.isIn(source.lines, live) ? { block: successor, live } : undefined;
        }
        // A bracket that is missing for the moment can hide the block from the analysis although its code is still there
        const code = this.#anchor.locate(source.lines);
        const offset = this.#block.annotationTargetLine - this.#block.startLine;
        return code && { block: this.#block, live: { start: Math.max(code.start - offset, 0), end: code.end } };
    }
}
