import type { SemanticBlock } from '../blocks/models.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { trim } from '../text.ts';
import { descriptionTime, freshnessFromBlame, type LineTimestamps } from './blame.ts';
import { blockBodyHash, codeKeyOf, codeLineFinder, commentLinesOf } from './hasher.ts';
import type { HiddenDescription } from './hidden.ts';
import { DescriptionHistory } from './history.ts';
import type { FreshnessStatus } from './models.ts';
import { type HashChanges, reassignHashes } from './siblings.ts';

/** What was found out about a description with certain code. */
export interface KnownDescription {
    /** Its lines without indentation. */
    readonly text: string;
    /** Hash of the code it was last verified against, if any. */
    readonly verifiedHash?: string;
    /** When its lines were last changed, if only that showed it to be older than the code. */
    readonly time?: number;
}

/** What a description was found to be when its code was the one hashed to `bodyHash`. */
export interface Judgement {
    readonly bodyHash: string;
    readonly status: FreshnessStatus;
    /** Hash of the code it was verified against before its block was renamed, as long as the `status` is unknown. */
    readonly formerHash?: string | undefined;
}

/** Everything needed to judge the descriptions of one version of a file. */
export interface FreshnessInput {
    /** All blocks of the file. */
    readonly blocks: readonly SemanticBlock[];
    /** Identity key of each block, see `identityKeys`. */
    readonly keys: readonly string[];
    readonly lines: readonly string[];
    readonly syntax: CommentSyntax;
    /** Hashes of the code against which the descriptions of the file were last verified, by identity key. */
    readonly storedHashes: ReadonlyMap<string, string>;
    /** Those verified since the last save, which replace the former. */
    readonly unsavedHashes: HashChanges;
    /** Age of the lines, empty for files without a history; `undefined` as long as it is unknown. */
    readonly blame: LineTimestamps | undefined;
    /** What earlier evaluations found out about a description with the given code, see `codeKeyOf`. */
    readonly known: (code: string) => KnownDescription | undefined;
    /** Outcome of the last evaluation by identity key. A status is kept until the age is known. */
    readonly previous: ReadonlyMap<string, Judgement>;
    /** Those found by the last evaluation, and those inserted since whose block was not found. */
    readonly hidden?: readonly HiddenDescription[];
}

/** Outcome of `evaluateFreshness`. */
export interface FreshnessResult {
    /** The given blocks with their `freshness`. */
    readonly blocks: readonly SemanticBlock[];
    /** Status of each description by identity key. */
    readonly judgements: ReadonlyMap<string, Judgement>;
    /**
     * Changes of the verified code hashes by identity key. Contains the baselines of hand-written descriptions that were
     * found to be fresh, so that the next change of the code makes them stale.
     */
    readonly verified: HashChanges;
    /** What has to be remembered about the descriptions by their code, see `codeKeyOf`. */
    readonly known: ReadonlyMap<string, KnownDescription>;
    /** Descriptions that are still in the file although their blocks were not found. */
    readonly hidden: readonly HiddenDescription[];
    /** Whether a description could not be judged without knowing the age of its lines. */
    readonly needsBlame: boolean;
}

/** The description of a block with what decides on whether it still matches the code. */
export interface Description {
    readonly block: SemanticBlock;
    readonly key: string;
    readonly bodyHash: string;
    /** Its lines without indentation. */
    readonly text: string;
}

/**
 * Determines whether the blocks' descriptions still match the code. A verified hash decides if there is one, otherwise
 * the age of the description compared to the code. Blocks without a description of their own have no status.
 */
export function evaluateFreshness(input: FreshnessInput): FreshnessResult {
    const { blocks, keys, lines, syntax, storedHashes, unsavedHashes, blame } = input;
    const descriptions = blocks.flatMap((block, index): Description[] => {
        if (!block.hasExplicitDescription) {
            return [];
        }
        const comment = commentLinesOf(block, lines, syntax);
        const text = comment === undefined ? '' : lines.slice(comment.start, comment.end + 1).map(trim).join('\n');
        return [{ block, key: keys[index] ?? '', bodyHash: blockBodyHash(block, lines, syntax), text }];
    });
    const history = new DescriptionHistory(descriptions, lines, input.previous, input.known, input.hidden ?? []);
    const inheritedHash = (description: Description, recorded: string | undefined): string | undefined => {
        const last = history.previousOf(description);
        const hash = last && recorded;
        // If nothing is recorded anymore about unchanged code, somebody wants it to be judged anew
        return last?.bodyHash === description.bodyHash ? hash : (hash ?? history.knownOf(description)?.verifiedHash);
    };
    const verified = new Map(reassignHashes(descriptions, storedHashes, unsavedHashes, inheritedHash));
    const hashes: HashChanges = new Map([...storedHashes, ...unsavedHashes, ...verified]);
    const known = new Map<string, KnownDescription>();
    let needsBlame = false;
    const codeLinesOf = codeLineFinder(lines, syntax);

    const statusOf = (description: Description): FreshnessStatus => {
        const { block, key, bodyHash, text } = description;
        const code = codeKeyOf(key, bodyHash);
        const verifiedHash = hashes.get(key);
        if (verifiedHash === bodyHash) {
            known.set(code, { text, verifiedHash });
            return 'FRESH';
        }
        // There may be several descriptions of the same code
        const remember = (facts: Partial<KnownDescription>): unknown => known.set(code, { ...known.get(code), text, ...facts });
        const outdatedTime = history.knownOf(description)?.time;
        if (outdatedTime !== undefined) {
            remember({ time: outdatedTime });
        }
        if (verifiedHash !== undefined) {
            remember({ verifiedHash });
            return 'STALE';
        }
        if (blame === undefined) {
            needsBlame = true;
            return outdatedTime === undefined ? (history.previousOf(description)?.status ?? 'UNKNOWN') : 'STALE';
        }
        const comment = commentLinesOf(block, lines, syntax);
        const time = descriptionTime(blame, comment) ?? Infinity;
        if (freshnessFromBlame(blame, comment, codeLinesOf(block)) === 'STALE') {
            remember({ time: outdatedTime ?? time });
            const formerHash = history.formerHashOf(description, hashes);
            if (formerHash !== undefined && formerHash !== bodyHash) {
                verified.set(key, formerHash);
            }
            return 'STALE';
        }
        // If the lines are newer although the text is the same, they were only moved or indented together with the code
        if (outdatedTime !== undefined && time > outdatedTime) {
            return 'STALE';
        }
        verified.set(key, bodyHash);
        known.set(code, { text, verifiedHash: bodyHash });
        return 'FRESH';
    };
    const judgements = new Map(
        descriptions.map((description): [string, Judgement] => {
            const status = statusOf(description);
            const formerHash = status === 'UNKNOWN' ? history.formerHashOf(description, hashes) : undefined;
            return [description.key, { bodyHash: description.bodyHash, status, formerHash }];
        }),
    );
    const annotated = blocks.map((block, index) => ({ ...block, freshness: judgements.get(keys[index] ?? '')?.status ?? 'UNKNOWN' }));
    return { blocks: annotated, judgements, verified, known, hidden: history.hidden, needsBlame };
}
