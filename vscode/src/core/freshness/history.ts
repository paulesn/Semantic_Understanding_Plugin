import type { Description, Judgement, KnownDescription } from './evaluate.ts';
import { codeKeyOf, summaryHashOf } from './hasher.ts';
import { type HiddenDescription, HiddenDescriptions } from './hidden.ts';
import type { HashChanges } from './siblings.ts';

/** What is known from earlier evaluations about the descriptions of a file. */
export class DescriptionHistory {
    /** Descriptions that are still in the file although their blocks were not found. */
    readonly hidden: readonly HiddenDescription[];
    readonly #previous: ReadonlyMap<string, Judgement>;
    readonly #known = new Map<string, KnownDescription | undefined>();
    /** Codes found under a key that they did not have before, see `codeKeyOf`. */
    readonly #newCodes: ReadonlySet<string>;
    /** Codes that are no longer found under their former key. */
    readonly #lostCodes: ReadonlySet<string>;
    /** Judgements of descriptions whose key does not exist anymore. */
    readonly #gone: readonly (readonly [key: string, judgement: Judgement])[];
    /** Keys that did not exist before, if any are gone. */
    readonly #added: ReadonlySet<string>;

    /**
     * @param lines Lines of the file.
     * @param previous Outcome of the last evaluation by identity key.
     * @param known What earlier evaluations found out about a description with the given code.
     * @param hidden Descriptions whose blocks were not found before.
     */
    constructor(
        descriptions: readonly Description[],
        lines: readonly string[],
        previous: ReadonlyMap<string, Judgement>,
        known: (code: string) => KnownDescription | undefined,
        hidden: readonly HiddenDescription[],
    ) {
        this.#previous = previous;
        const current = new Map(descriptions.map((description) => [description.key, description]));
        this.#newCodes = codesOnlyIn(current, previous);
        this.#lostCodes = codesOnlyIn(previous, current);
        this.#gone = [...previous].filter(([key]) => !current.has(key));
        this.#added = new Set(this.#gone.length === 0 ? [] : [...current.keys()].filter((key) => !previous.has(key)));

        const lastCodes = descriptions.map((description) => {
            const { key, text } = description;
            const lastCode = codeKeyOf(key, (this.previousOf(description) ?? description).bodyHash);
            const last = known(lastCode);
            this.#known.set(key, last?.text === text ? last : undefined);
            return lastCode;
        });
        const hiddenOnes = new HiddenDescriptions(hidden, lines, descriptions);
        const added = descriptions
            .filter((description) => this.previousOf(description) === undefined)
            .filter((description) => !this.#lostCodes.has(codeOf(description)));
        const refound = added.filter((description) => this.knownOf(description) !== undefined);
        refound.forEach((description) => hiddenOnes.take(description, this.knownOf(description)));
        // Those that are left belong to descriptions whose code was changed
        const others = added.filter((description) => !refound.includes(description));
        others.forEach((description) => this.#known.set(description.key, hiddenOnes.take(description)));

        for (const [key, { bodyHash }] of previous) {
            const code = codeKeyOf(key, bodyHash);
            const index = lastCodes.indexOf(code);
            if (index >= 0) {
                lastCodes.splice(index, 1);
            } else {
                hiddenOnes.add(key, known(code));
            }
        }
        this.hidden = hiddenOnes.remaining();
    }

    /** The last judgement of a description, unless it is new or its key was that of a sibling then. */
    previousOf(description: Description): Judgement | undefined {
        const { key, bodyHash } = description;
        const last = this.#previous.get(key);
        if (last === undefined || last.bodyHash === bodyHash) {
            return last;
        }
        const isMoved = this.#newCodes.has(codeKeyOf(key, last.bodyHash)) || this.#lostCodes.has(codeOf(description));
        return isMoved ? undefined : last;
    }

    /**
     * Hash of the code that a description was verified against before its block was renamed, which has given it another key.
     * `undefined` if it was not renamed just now, or if several descriptions with the same text have come and gone.
     *
     * @param hashes Verified hashes by identity key.
     */
    formerHashOf(description: Description, hashes: HashChanges): string | undefined {
        if (!this.#added.has(description.key)) {
            return this.previousOf(description)?.formerHash;
        }
        const hasSameText = (key: string): boolean => summaryHashOf(key) === summaryHashOf(description.key);
        const [former, ...others] = this.#gone.filter(([key]) => hasSameText(key));
        if (former === undefined || others.length > 0 || [...this.#added].filter(hasSameText).length > 1) {
            return undefined;
        }
        const [key, last] = former;
        return hashes.get(key) ?? last.formerHash;
    }

    /** What was last found out about a description, wherever it was. */
    knownOf({ key }: Description): KnownDescription | undefined {
        return this.#known.get(key);
    }
}

function codeOf({ key, bodyHash }: Description): string {
    return codeKeyOf(key, bodyHash);
}

type HashesByKey = ReadonlyMap<string, { readonly bodyHash: string }>;

/** The codes in `hashes` that `others` do not have under the same identity key. */
function codesOnlyIn(hashes: HashesByKey, others: HashesByKey): ReadonlySet<string> {
    const different = [...hashes].filter(([key, { bodyHash }]) => others.get(key)?.bodyHash !== bodyHash);
    return new Set(different.map(([key, { bodyHash }]) => codeKeyOf(key, bodyHash)));
}
