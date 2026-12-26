import type { SemanticBlock } from '../blocks/models.ts';

/** Up to this number of removed functions and types, all of them are named in the message about the changes. */
const MAX_NAMES = 4;

/** What has become of the blocks of a file. */
export interface BlockChanges {
    /** Blocks that were added or changed, and all blocks around them. */
    readonly changed: readonly SemanticBlock[];
    /** Unchanged blocks that can be shown as cards without hiding a change. */
    readonly cards: readonly SemanticBlock[];
    /**
     * Lines on which something has changed, including all lines of the `changed` blocks that are not in one of the `cards`. If
     * lines were deleted, these are the ones that were next to them.
     */
    readonly openLines: readonly number[];
    /** Number of the `changed` blocks that are not only changed because of a block inside of them. */
    readonly changeCount: number;
    /** Whether code outside of all blocks has changed. */
    readonly isOtherCodeChanged: boolean;
    /** Names of the functions and types that are not in the file anymore, except for those inside of one that is not either. */
    readonly removed: readonly string[];
    /** Whether unchanged blocks are in another order, or blocks without a name are gone, which nothing else tells. */
    readonly isRearranged: boolean;
}

/**
 * Tells the user what changes there were since the former version. Nothing in the editor shows what is not there anymore, so this
 * has to mention it.
 *
 * @param base Completes "since", for example `the last commit`.
 */
export function describeChanges({ changeCount, isOtherCodeChanged, removed, isRearranged }: BlockChanges, base: string): string {
    const blocks = changeCount === 1 ? '1 block' : `${changeCount} blocks`;
    let what = isOtherCodeChanged ? `${blocks} and other code changed` : `${blocks} changed`;
    if (changeCount === 0) {
        what = isOtherCodeChanged ? 'Code outside of blocks changed' : 'No block changed';
    }
    const sentences = [`${what} since ${base}.`];
    if (removed.length > 0) {
        const names = removed.length > MAX_NAMES ? [...removed.slice(0, MAX_NAMES - 1), `${removed.length - MAX_NAMES + 1} more`] : removed;
        sentences.push(`Removed: ${names.length > 1 ? `${names.slice(0, -1).join(', ')} and ${names.at(-1)}` : names.join('')}.`);
    }
    if (isRearranged) {
        sentences.push(`${changeCount > 0 || removed.length > 0 ? 'Other' : 'Some'} blocks were moved or removed.`);
    }
    return sentences.join(' ');
}
