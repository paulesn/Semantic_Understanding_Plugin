import { trim } from '../text.ts';
import type { KnownDescription } from './evaluate.ts';
import { siblingKeyOf } from './hasher.ts';

/** A description whose block cannot be found because its code is incomplete for the moment. */
export interface HiddenDescription {
    /** What is known about it. The text may be only a part of the comment. */
    readonly known: KnownDescription;
    /** Name and wording, see `siblingKeyOf`; missing if the block has never been found. */
    readonly siblingKey?: string;
    /** How many comments with this text describe no block of this name. As soon as there are fewer, it has reappeared. */
    readonly count: number;
}

/** A description of a block that was found. */
interface FoundDescription {
    readonly key: string;
    /** Its lines without indentation. */
    readonly text: string;
}

/** Keeps track of the hidden descriptions of a file. Their comments are still there. */
export class HiddenDescriptions {
    #hidden: readonly HiddenDescription[];
    readonly #file: string;
    readonly #found: readonly FoundDescription[];

    /**
     * @param hidden Those of the last version of the file.
     * @param lines Lines of the file.
     * @param found Descriptions of all blocks of the file.
     */
    constructor(hidden: readonly HiddenDescription[], lines: readonly string[], found: readonly FoundDescription[]) {
        this.#hidden = hidden;
        this.#file = lines.map(trim).join('\n');
        this.#found = found;
    }

    /** Adds what is known about the description with the given identity key, which was either removed or is hidden now. */
    add(key: string, known: KnownDescription | undefined): void {
        this.#hidden = known === undefined ? this.#hidden : [...this.#hidden, { known, siblingKey: siblingKeyOf(key), count: 0 }];
    }

    /**
     * Returns what is known about a new `description` if it was hidden until now, but only once.
     *
     * @param known What is known about it anyway. Otherwise, it could be any of those with the same text.
     */
    take(description: FoundDescription, known?: KnownDescription): KnownDescription | undefined {
        const candidates = this.#hidden.filter((hidden) => isSame(hidden, description));
        const taken = candidates.find((hidden) => known === undefined || hidden.known.verifiedHash === known.verifiedHash);
        if (taken === undefined || this.#count(taken) >= taken.count) {
            return undefined;
        }
        this.#hidden = this.#hidden
            .filter((hidden) => hidden !== taken)
            .map((hidden) => (candidates.includes(hidden) ? { ...hidden, count: hidden.count - 1 } : hidden));
        return taken.known;
    }

    /** Those that are hidden in the current version of the file. */
    remaining(): readonly HiddenDescription[] {
        return this.#hidden.map((hidden) => ({ ...hidden, count: this.#count(hidden) })).filter(({ count }) => count > 0);
    }

    #count(hidden: HiddenDescription): number {
        const { text } = hidden.known;
        return text === '' ? 0 : countLines(this.#file, text) - this.#found.filter((description) => isSame(hidden, description)).length;
    }
}

function isSame({ known, siblingKey }: HiddenDescription, { key, text }: FoundDescription): boolean {
    return (siblingKey ?? siblingKeyOf(key)) === siblingKeyOf(key) && countLines(text, known.text) > 0;
}

/** How often `text` contains the given `lines`. */
function countLines(text: string, lines: string): number {
    return `\n${text}\n`.split(`\n${lines}\n`).length - 1;
}
