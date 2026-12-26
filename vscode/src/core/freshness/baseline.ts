import type { LineRange, SemanticBlock } from '../blocks/models.ts';
import type { FileVersion } from '../git/fileHistory.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { trim } from '../text.ts';
import { blockBodyHash, identityKeys, siblingKeyOf, summaryHashOf } from './hasher.ts';

/** The code that an outdated description did match. */
export type Baseline =
    | {
          /** Somebody has verified the description. */
          readonly status: 'verified';
          /** Hash of the code back then. */
          readonly bodyHash: string;
          /** When that was recorded, in seconds since the epoch, or `undefined` if it is not stored yet. */
          readonly time: number | undefined;
      }
    | {
          /** Nobody has, but its lines are older than the code. So it is about the code of the commit in which it was written. */
          readonly status: 'written';
          /** When the author of that commit has made it, in seconds since the epoch. */
          readonly time: number;
      };

/** A block whose description is outdated. */
export interface OutdatedBlock {
    /** Its identity key without the path of the file. */
    readonly key: string;
    /** Its current lines. */
    readonly code: readonly string[];
}

/**
 * Sorts `versions` of a file by how likely they contain the code of `baseline`, and leaves out those that cannot.
 *
 * Verified code was in the working tree at the recorded time. So it is probably that of the last commit before, or of the next
 * one if it was not committed yet.
 */
export function versionsToSearch(versions: readonly FileVersion[], baseline: Baseline): FileVersion[] {
    const newestFirst = versions.toSorted((a, b) => b.time - a.time);
    let sorted: FileVersion[];
    if (baseline.status === 'written') {
        // Of several commits in the same second, the first one with the description is the one in which it was written
        sorted = newestFirst.filter(({ time }) => time === baseline.time).reverse();
    } else {
        const verifiedAt = baseline.time ?? Infinity;
        const before = newestFirst.filter(({ time }) => time <= verifiedAt);
        const after = newestFirst.filter(({ time }) => time > verifiedAt).reverse();
        sorted = Array.from({ length: Math.max(before.length, after.length) }, (_, index) => [before[index], after[index]])
            .flat()
            .filter((version) => version !== undefined);
    }
    // Merges and reverted changes lead to the same content again
    const blobs = new Set<string>();
    return sorted.filter(({ blob }) => !blobs.has(blob) && blobs.add(blob));
}

/**
 * Finds the block that the description of `outdated` did match in a former version of the file.
 *
 * @param lines Lines of that version.
 * @param blocks All of its blocks.
 */
export function findFormerBlock(
    lines: readonly string[],
    blocks: readonly SemanticBlock[],
    syntax: CommentSyntax,
    baseline: Baseline,
    outdated: OutdatedBlock,
): SemanticBlock | undefined {
    const collapsible = blocks.filter(({ startLine, endLine }) => startLine < endLine);
    const keys = identityKeys('', collapsible);
    const candidates = collapsible.map((block, index) => ({ block, key: keys[index] ?? '' }));
    const siblings = candidates.filter(({ key }) => siblingKeyOf(key) === siblingKeyOf(outdated.key));
    if (baseline.status === 'verified') {
        // The code decides, whatever its description was back then
        const isVerified = ({ block }: { readonly block: SemanticBlock }): boolean => blockBodyHash(block, lines, syntax) === baseline.bodyHash;
        return (siblings.find(isVerified) ?? candidates.find(isVerified))?.block;
    }
    // The block may have got another name since
    const isSameText = ({ key }: { readonly key: string }): boolean => summaryHashOf(key) === summaryHashOf(outdated.key);
    const described = (siblings.length > 0 ? siblings : candidates.filter(isSameText)).filter(({ block }) => block.hasExplicitDescription);
    // Nothing but the code and the order tells apart several blocks with the same description
    const isSameKey = ({ key }: { readonly key: string }): number => (key === outdated.key ? 1 : 0);
    const similarity = ({ block }: { readonly block: SemanticBlock }): number =>
        countCommonLines(lines.slice(block.startLine, block.endLine + 1), outdated.code);
    const ranked = described.map((candidate) => ({ ...candidate, common: similarity(candidate) }));
    return ranked.sort((a, b) => b.common - a.common || isSameKey(b) - isSameKey(a))[0]?.block;
}

/** How many of the lines occur in both texts, no matter how they are indented. */
function countCommonLines(a: readonly string[], b: readonly string[]): number {
    const counts = new Map<string, number>();
    a.map(trim).forEach((line) => counts.set(line, (counts.get(line) ?? 0) + 1));
    return b.map(trim).filter((line) => {
        const count = counts.get(line) ?? 0;
        counts.set(line, count - 1);
        return line !== '' && count > 0;
    }).length;
}

/** The `lines` of a file with the `code` of a block in the place of those in `range`. */
export function withFormerCode(lines: readonly string[], range: LineRange, code: readonly string[]): string[] {
    return [...lines.slice(0, range.start), ...code, ...lines.slice(range.end + 1)];
}
