import { codeKeyOf } from './hasher.ts';

/** Verified code hashes by identity key, `undefined` for those to be forgotten. */
export type HashChanges = ReadonlyMap<string, string | undefined>;

/** A description to which hashes are assigned. */
interface HashOwner {
    readonly key: string;
    readonly bodyHash: string;
}

/**
 * Gives verified hashes back to the descriptions they were recorded for.
 *
 * Descriptions in one file with the same name and wording, called siblings, have identity keys that only differ in a
 * counter. As soon as one of them is added, removed, or moved, others get a key that was used for another one before.
 * Returns what has to be changed about the recorded hashes so that each description has its own again.
 *
 * @param storedHashes Verified hashes in the hash file by identity key.
 * @param unsavedHashes Those verified since the last save, which replace the former.
 * @param inheritedHash Hash of a description whose current code is not a recorded one, given the hash recorded for its key.
 */
export function reassignHashes<T extends HashOwner>(
    descriptions: readonly T[],
    storedHashes: ReadonlyMap<string, string>,
    unsavedHashes: HashChanges,
    inheritedHash: (description: T, recorded: string | undefined) => string | undefined,
): HashChanges {
    const hashes: HashChanges = new Map([...storedHashes, ...unsavedHashes]);
    const verifiedCodes = codesOf([...storedHashes, ...unsavedHashes]);
    const owned: HashChanges = new Map(
        descriptions.map((description) => {
            const { key, bodyHash } = description;
            return [key, verifiedCodes.has(codeKeyOf(key, bodyHash)) ? bodyHash : inheritedHash(description, hashes.get(key))];
        }),
    );
    const moved = [...owned].filter(([key, hash]) => hash !== undefined && hash !== hashes.get(key));
    const codesOfMoved = codesOf(moved);
    const codesOfAll = codesOf(owned);
    const isForgotten = ([key, hash]: readonly [string, string | undefined]): boolean => {
        // Hashes under keys without a description stay for the case that it comes back, unless they have moved
        const codesOfOthers = owned.has(key) ? codesOfMoved : codesOfAll;
        return hash !== undefined && owned.get(key) === undefined && codesOfOthers.has(codeKeyOf(key, hash));
    };
    const forgotten = [...hashes].filter(isForgotten).map(([key]) => [key, undefined] as const);
    return new Map([...moved, ...forgotten]);
}

function codesOf(hashes: Iterable<readonly [string, string | undefined]>): ReadonlySet<string> {
    return new Set([...hashes].flatMap(([key, hash]) => (hash === undefined ? [] : [codeKeyOf(key, hash)])));
}
