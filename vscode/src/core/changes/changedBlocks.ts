import { isTwoLineCard, lineCountOf, type SemanticBlock } from '../blocks/models.ts';
import type { BlockChanges } from './blockChanges.ts';
import { countEach } from './counts.ts';
import { findHunks, type Hunk } from './hunks.ts';
import { findMissingBlocks } from './missingBlocks.ts';
import { codeOf, type TextVersion } from './textVersion.ts';

/** Up to this number of lines, the card of a block says less than its code, unless it has a description or a signature. */
const MAX_PLAIN_LINES = 5;

/**
 * Finds out which blocks of the `current` version were not in the `former` one, or were different.
 *
 * Blocks are compared as a whole rather than line by line: a deleted annotation leaves no line behind that has changed, but
 * the block is another one without it.
 */
export function findChangedBlocks(former: TextVersion, current: TextVersion): BlockChanges {
    const formerCounts = countEach(former.blocks.map((block) => codeOf(former, block)));
    const codes = current.blocks.map((block) => codeOf(current, block));
    const counts = countEach(codes);
    // Of several copies, nobody can tell which one is new
    const isKnown = (code: string): boolean => (counts.get(code) ?? 0) <= (formerCounts.get(code) ?? 0);

    const changed = new Set<SemanticBlock>();
    let knownEnd = -1;
    current.blocks.forEach((block, index) => {
        if (isKnown(codes[index] ?? '')) {
            knownEnd = Math.max(knownEnd, block.endLine);
        }
        // Blocks around this one come first, and nothing inside of an unchanged one has changed
        if (block.endLine > knownEnd) {
            changed.add(block);
        }
    });

    // For example `}, |error| {` in Rust, which belongs to two blocks
    const isEntangled = (block: SemanticBlock): boolean => [...changed].some((other) => overlaps(block, other) && !contains(other, block));
    const isCard = (block: SemanticBlock): boolean => block.startLine < block.endLine && isWorthACard(block) && !isEntangled(block);
    const cards = current.blocks.filter((block) => !changed.has(block) && isCard(block));
    const hunks = findHunks(former.lines, current.lines);
    const owners = ownersIn(current);
    const formerOwners = ownersIn(former);
    // Without the code of the blocks inside, it shows whether a block has changed itself, also if it has only lost a line
    const ownCode = ownCodeOf(current, owners);
    const ownCounts = countEach([...ownCode.values()]);
    const formerOwnCounts = countEach([...ownCodeOf(former, formerOwners).values()]);
    const isChangedItself = (block: SemanticBlock): boolean => {
        const code = ownCode.get(block) ?? '';
        return (ownCounts.get(code) ?? 0) > (formerOwnCounts.get(code) ?? 0);
    };
    const isAroundOther = (block: SemanticBlock): boolean => [...changed].some((other) => other !== block && contains(block, other));
    return {
        changed: [...changed],
        cards,
        openLines: findOpenLines(hunks, current, changed, cards),
        changeCount: [...changed].filter((block) => isChangedItself(block) || !isAroundOther(block)).length,
        isOtherCodeChanged: hunks.some(
            ({ formerStart, formerEnd, start, end }) =>
                formerOwners.slice(formerStart, formerEnd).includes(undefined) || owners.slice(start, end).includes(undefined),
        ),
        ...findMissingBlocks(former, current, hunks, (block) => changed.has(block)),
    };
}

/** Whether the card of `block` says more than its code. */
function isWorthACard(block: SemanticBlock): boolean {
    const isDescribed = block.hasExplicitDescription || block.externalDescriptionSource !== undefined;
    return isDescribed || isTwoLineCard(block) || lineCountOf(block) > MAX_PLAIN_LINES;
}

/** The innermost block around each of the lines that count. */
function ownersIn({ keys, lineNumbers, blocks }: TextVersion): (SemanticBlock | undefined)[] {
    const owners = keys.map((): SemanticBlock | undefined => undefined);
    // Blocks inside of others come later
    blocks.forEach((block) => owners.fill(block, block.startLine, block.endLine + 1));
    return lineNumbers.map((line) => owners[line]);
}

/** The code directly in each block, without that of blocks inside of it. */
function ownCodeOf({ lines, blocks }: TextVersion, owners: readonly (SemanticBlock | undefined)[]): ReadonlyMap<SemanticBlock, string> {
    const own = new Map(blocks.map((block): [SemanticBlock, string[]] => [block, []]));
    owners.forEach((owner, line) => owner && own.get(owner)?.push(lines[line] ?? ''));
    return new Map([...own].map(([block, code]) => [block, code.join('\n')]));
}

/** See `BlockChanges.openLines`. */
function findOpenLines(
    hunks: readonly Hunk[],
    { keys, lineNumbers }: TextVersion,
    changed: Iterable<SemanticBlock>,
    cards: readonly SemanticBlock[],
): number[] {
    const isOpen = keys.map(() => false);
    for (const { startLine, endLine } of changed) {
        isOpen.fill(true, startLine, endLine + 1);
    }
    for (const { start, end } of hunks) {
        // Next to a place where lines were deleted
        const lines = start === end ? lineNumbers.slice(Math.max(start - 1, 0), start + 1) : lineNumbers.slice(start, end);
        lines.forEach((line) => (isOpen[line] = true));
    }
    cards.forEach(({ startLine, endLine }) => isOpen.fill(false, startLine, endLine + 1));
    return isOpen.flatMap((open, line) => (open ? [line] : []));
}

/** Whether all lines of `inner` belong to `outer` as well. */
function contains(outer: SemanticBlock, inner: SemanticBlock): boolean {
    return outer.startLine <= inner.startLine && inner.endLine <= outer.endLine;
}

function overlaps(a: SemanticBlock, b: SemanticBlock): boolean {
    return a.startLine <= b.endLine && b.startLine <= a.endLine;
}
