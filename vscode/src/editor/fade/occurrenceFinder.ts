import { type FadeSource, occurrencesByName, wordOccurrences } from '../../core/fade/fadeRanges.ts';
import type { LanguageSupport, OffsetRange } from '../../core/lang/languageSupport.ts';
import type { ParsedSource } from '../../core/source.ts';

/** How long to wait for the language server, which has to search the whole workspace for references. */
const REFERENCES_BUDGET_MS = 600;
/** Highlights are limited to the document. A server that is still busy with the references does not get this much longer. */
const HIGHLIGHTS_BUDGET_MS = 300;

/** Requests to the language server of a file, answered with ranges in that file. */
export interface LanguageServer {
    references(offset: number): Promise<readonly OffsetRange[]>;
    highlights(offset: number): Promise<readonly Highlight[]>;
}

export interface Highlight extends OffsetRange {
    /** Whether it is not known to read or write the symbol. */
    readonly isText: boolean;
}

/** The current version of a file. */
export interface SearchedFile {
    readonly fade: FadeSource;
    readonly source: ParsedSource;
    readonly language: LanguageSupport;
    readonly server: LanguageServer;
}

/**
 * Finds the occurrences of a symbol within its file: with the language's own search if it has one, else with the
 * language server if that answers quickly, and otherwise by name.
 */
export class OccurrenceFinder {
    /** Useful answers of language servers by the offset of the identifier they were asked about. */
    readonly #answers = new WeakMap<FadeSource, Map<number, readonly OffsetRange[]>>();
    /** Languages whose server has not finished searching for references. */
    readonly #busy = new Set<string>();

    async find(file: SearchedFile, identifier: OffsetRange): Promise<readonly OffsetRange[]> {
        const { fade, source, language } = file;
        const own = language.findRelatedOccurrences?.(source, identifier.start) ?? undefined;
        return own ?? (await this.#ask(file, identifier)) ?? occurrencesByName(fade, identifier);
    }

    async #ask({ fade, language, server }: SearchedFile, identifier: OffsetRange): Promise<readonly OffsetRange[] | undefined> {
        const answers = this.#answers.get(fade) ?? new Map<number, readonly OffsetRange[]>();
        this.#answers.set(fade, answers);
        const known = answers.get(identifier.start);
        if (known !== undefined) {
            return known;
        }
        const remember = async (request: Promise<readonly OffsetRange[]>): Promise<readonly OffsetRange[] | undefined> => {
            const answer = await request.catch(() => []);
            // A server that does not even find the place it was asked about does not understand the file
            const isUseful = answer.some(({ start, end }) => start < identifier.end && end > identifier.start);
            if (isUseful) {
                answers.set(identifier.start, answer);
            }
            return isUseful ? answer : undefined;
        };

        // Requests cannot be cancelled, so a slow server must not be given another one with every move of the cursor
        if (!this.#busy.has(language.id)) {
            this.#busy.add(language.id);
            // An answer that comes too late is still useful the next time
            const references = remember(server.references(identifier.start)).finally(() => this.#busy.delete(language.id));
            const found = await withinBudget(references, REFERENCES_BUDGET_MS);
            if (found !== undefined) {
                return found;
            }
        }
        const highlights = server.highlights(identifier.start).then((found) => (isTextSearch(fade, identifier, found) ? [] : found));
        return withinBudget(remember(highlights), HIGHLIGHTS_BUDGET_MS);
    }
}

/**
 * Whether `highlights` are the ones VS Code itself comes up with if no extension provides any: all places with the same
 * word, even in comments and unrelated functions. `occurrencesByName` does better.
 */
function isTextSearch({ source: { text } }: FadeSource, { start, end }: OffsetRange, highlights: readonly Highlight[]): boolean {
    const highlighted = new Set(highlights.map((highlight) => highlight.start));
    return highlights.every(({ isText }) => isText) && wordOccurrences(text, text.slice(start, end)).every((word) => highlighted.has(word.start));
}

/** Resolves like `promise`, or to `undefined` if that takes more than `budget` milliseconds. */
async function withinBudget<T>(promise: Promise<T>, budget: number): Promise<T | undefined> {
    let timer: NodeJS.Timeout | undefined;
    const timeout = new Promise<undefined>((resolve) => {
        timer = setTimeout(() => resolve(undefined), budget);
    });
    return Promise.race([promise, timeout]).finally(() => clearTimeout(timer));
}
