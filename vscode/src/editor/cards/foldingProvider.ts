import * as vscode from 'vscode';
import type { LineRange } from '../../core/blocks/models.ts';
import { LANGUAGES } from '../../languages/registry.ts';

/** A range to be folded, from its last visible to its last hidden line. */
export interface ProvidedFold extends LineRange {
    readonly kind?: vscode.FoldingRangeKind;
}

/** What `FoldingProvider` needs to know about documents. */
export interface FoldSource {
    /** Folds of blocks in the current version of `document`, or `undefined` if it is not supported. */
    blockFolds(document: vscode.TextDocument): Promise<readonly ProvidedFold[] | undefined>;
    /** Folds of other code, used where neither a block nor another extension has a fold. */
    otherFolds(document: vscode.TextDocument): Promise<readonly ProvidedFold[] | undefined>;
}

const EXTENSIONS = LANGUAGES.flatMap(({ fileExtensions }) => fileExtensions);
/** Selects the documents that may contain blocks. */
export const BLOCK_DOCUMENTS: vscode.DocumentSelector = [
    ...LANGUAGES.flatMap(({ languageIds }) => languageIds),
    { pattern: `**/*.{${EXTENSIONS.flatMap((extension) => [extension, extension.toUpperCase()]).join(',')}}` },
];

const REQUEST_TIMEOUT_MS = 600;
const COMPARISON_TIMEOUT_MS = 2000;

/** Offers folds to VS Code. */
export class FoldingProvider {
    readonly #source: FoldSource;
    readonly #changes = new vscode.EventEmitter<void>();
    readonly #otherFolds: vscode.Disposable;
    #blockFolds: vscode.Disposable;
    /** Folds last given to VS Code by document, in a form that can be compared. */
    readonly #known = new WeakMap<vscode.TextDocument, string>();
    /** Folds offered instead of all others while VS Code is made to forget some. */
    readonly #sweeps = new WeakMap<vscode.TextDocument, readonly ProvidedFold[]>();
    /**
     * Documents whose editors may still have the folds of a sweep. That VS Code has asked for others since does not tell,
     * because it also does so for sticky scrolling.
     */
    readonly #swept = new WeakSet<vscode.TextDocument>();
    /** Called when VS Code has asked for the folds of a document. */
    readonly #waiting = new Map<vscode.TextDocument, Set<() => void>>();

    constructor(source: FoldSource) {
        this.#source = source;
        this.#blockFolds = this.#register();
        // The selector "*" gives these folds the lowest priority, whenever other extensions register theirs
        this.#otherFolds = vscode.languages.registerFoldingRangeProvider('*', {
            provideFoldingRanges: async (document) => (await source.otherFolds(document))?.map(toFoldingRange),
        });
    }

    dispose(): void {
        this.#changes.dispose();
        this.#blockFolds.dispose();
        this.#otherFolds.dispose();
    }

    /** Makes VS Code ask again for the folds of `document` if `folds` are not the ones it knows. */
    announce(document: vscode.TextDocument, folds: readonly ProvidedFold[]): boolean {
        const isKnown = !this.#swept.has(document) && this.#known.get(document) === serialize(folds);
        if (!isKnown) {
            this.#swept.delete(document);
            this.#changes.fire();
        }
        return !isKnown;
    }

    /**
     * Registers the provider again. Of several extensions providing a fold for the same line, VS Code prefers the one
     * that registered last, and language servers register when they have finished starting.
     */
    takePrecedence(): void {
        this.#blockFolds.dispose();
        this.#blockFolds = this.#register();
    }

    /**
     * Makes VS Code forget the folds it has kept in `lines` although nobody offers them. It never drops what is or was folded
     * there on its own, but gives precedence to offered folds that start on the same line, or before it and end in between.
     * So each pair of lines is offered as a fold for a moment.
     *
     * @param unfold Unfolds what starts on the given lines after VS Code has processed the folds offered last.
     */
    async sweep(document: vscode.TextDocument, { start, end }: LineRange, unfold: (lines: readonly number[]) => Promise<void>): Promise<void> {
        const pairs = Array.from({ length: Math.ceil((end - start) / 2) }, (_, index) => ({ start: start + 2 * index, end: start + 2 * index + 1 }));
        this.#sweeps.set(document, pairs);
        try {
            this.takePrecedence();
            await this.nextRequest(document);
            // A pair is folded if there was a fold on its first line
            await unfold(pairs.map((pair) => pair.start));
        } finally {
            this.#sweeps.delete(document);
            this.#swept.add(document);
        }
    }

    /** Resolves when VS Code has asked for the folds of `document` once more, or after a while if it does not. */
    async nextRequest(document: vscode.TextDocument): Promise<void> {
        const waiting = this.#waiting.get(document) ?? new Set();
        this.#waiting.set(document, waiting);
        await new Promise<void>((resolve) => {
            const finish = (): void => {
                clearTimeout(timer);
                waiting.delete(finish);
                resolve();
            };
            const timer = setTimeout(finish, REQUEST_TIMEOUT_MS);
            waiting.add(finish);
        });
    }

    /**
     * The folds that all extensions offer together, at most one per line, or `undefined` if they take too long or the
     * document is closed.
     */
    async offeredFolds(document: vscode.TextDocument): Promise<LineRange[] | undefined> {
        const request = vscode.commands.executeCommand<vscode.FoldingRange[] | undefined>('vscode.executeFoldingRangeProvider', document.uri);
        const timeout = new Promise<undefined>((resolve) => setTimeout(() => resolve(undefined), COMPARISON_TIMEOUT_MS));
        const folds = await Promise.race([request, timeout]).catch(() => undefined);
        return folds?.map(({ start, end }) => ({ start, end }));
    }

    #register(): vscode.Disposable {
        return vscode.languages.registerFoldingRangeProvider(BLOCK_DOCUMENTS, {
            onDidChangeFoldingRanges: this.#changes.event,
            provideFoldingRanges: async (document) => {
                // Requests in progress may be about the folds of before
                const waiting = [...(this.#waiting.get(document) ?? [])];
                const folds = this.#sweeps.get(document) ?? (await this.#source.blockFolds(document));
                this.#known.set(document, serialize(folds ?? []));
                waiting.forEach((finish) => finish());
                return folds?.map(toFoldingRange);
            },
        });
    }
}

function toFoldingRange({ start, end, kind }: ProvidedFold): vscode.FoldingRange {
    return new vscode.FoldingRange(start, end, kind);
}

function serialize(folds: readonly LineRange[]): string {
    return folds.map(({ start, end }) => `${start}-${end}`).join();
}
