import type { SemanticBlock } from '../../core/blocks/models.ts';
import { findSuccessors, type LineChange, shiftRange, type TrackedBlock } from './trackedLines.ts';

/** Blocks of a document waiting for a description, which keep that state while the document is edited. */
export class BusyBlocks {
    #blocks: (TrackedBlock & { readonly requested: SemanticBlock })[] = [];

    has(block: SemanticBlock): boolean {
        return this.#blocks.some((busy) => busy.block === block);
    }

    /** `block` may also come from an earlier analysis than `current`. */
    set(block: SemanticBlock, isBusy: boolean, current: readonly SemanticBlock[]): void {
        const known = this.#blocks.find((busy) => busy.requested === block || busy.block === block);
        const [successor] = findSuccessors([trackedBlock(block)], current);
        this.#blocks = this.#blocks.filter((busy) => busy !== known && busy.block !== successor);
        if (isBusy) {
            this.#blocks.push({ ...trackedBlock(successor ?? block), requested: block });
        }
    }

    onEdited(changes: readonly LineChange[]): void {
        this.#blocks = this.#blocks.map((busy) => ({ ...busy, lines: shiftRange(busy.lines, changes) }));
    }

    onAnalyzed(blocks: readonly SemanticBlock[]): void {
        const successors = findSuccessors(this.#blocks, blocks);
        this.#blocks = this.#blocks.map((busy, index) => ({ ...busy, ...trackedBlock(successors[index] ?? busy.block) }));
    }
}

function trackedBlock(block: SemanticBlock): TrackedBlock {
    return { block, lines: { start: block.startLine, end: block.endLine } };
}
