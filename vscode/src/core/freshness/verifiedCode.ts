import type { Judgement } from './evaluate.ts';
import { siblingKeyOf } from './hasher.ts';

/**
 * Finds the descriptions that did match their code in the `former` version of a file, but have other code or none in the `current`
 * one. Takes the judgements of both by identity key and returns the keys.
 *
 * It does not matter whether the description counts as outdated already: while somebody is typing, the block often cannot be
 * found for a moment, and by the time it is back, the former code would be gone.
 */
export function findAbandonedCode(former: ReadonlyMap<string, Judgement>, current: ReadonlyMap<string, Judgement>): string[] {
    const descriptions = new Set([...current.keys()].map(siblingKeyOf));
    const added = [...current].filter(([key, { status }]) => !former.has(key) && status !== 'STALE');
    const newlyDescribed = new Set(added.map(([, { bodyHash }]) => bodyHash));
    const isAbandoned = ([key, { status, bodyHash }]: readonly [string, Judgement]): boolean => {
        // Otherwise there would be a copy for every pause while typing a description
        const isReworded = !descriptions.has(siblingKeyOf(key)) && newlyDescribed.has(bodyHash);
        return status === 'FRESH' && current.get(key)?.bodyHash !== bodyHash && !isReworded;
    };
    return [...former].filter(isAbandoned).map(([key]) => key);
}
