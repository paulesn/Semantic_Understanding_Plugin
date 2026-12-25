import { Language, type ParseState, Parser, type Tree } from 'web-tree-sitter';
import { join } from 'node:path';
import type { GrammarName } from '../core/lang/languageSupport.ts';

/**
 * Parses `text`, or returns `undefined` if that takes longer than `timeLimit` milliseconds or the parser does not get past
 * some place in it. That happens where a grammar handles unexpected characters badly, and would go on until the memory is
 * exhausted, which no parser survives.
 */
export function parseText(parser: Parser, text: string, timeLimit = 5000 + text.length / 100): Tree | undefined {
    // Ordinary code needs at most one step per 100 characters without progress, most of them after its end
    const patience = 5000 + text.length / 20;
    const deadline = performance.now() + timeLimit;
    let offset = -1;
    let idleSteps = 0;
    const progressCallback = ({ currentOffset }: ParseState): boolean => {
        idleSteps = currentOffset === offset ? idleSteps + 1 : 0;
        offset = currentOffset;
        return idleSteps > patience || performance.now() > deadline;
    };
    const tree = parser.parse(text, null, { progressCallback });
    if (tree === null) {
        // Otherwise, the next call would resume here
        parser.reset();
        return undefined;
    }
    return tree;
}

/** Loads tree-sitter grammars on demand and parses source text with them. */
export class GrammarLoader {
    readonly #directory: string;
    readonly #parsers = new Map<GrammarName, Promise<Parser>>();
    #runtime: Promise<void> | undefined;

    /** @param directory Folder holding `web-tree-sitter.wasm` and the `tree-sitter-<name>.wasm` grammars. */
    constructor(directory: string) {
        this.#directory = directory;
    }

    /**
     * Parses newline-normalized `text`, which `LanguageSupport.toGrammarText` may have rewritten. The caller owns the returned
     * tree and must `delete()` it.
     */
    async parse(grammar: GrammarName, text: string): Promise<Tree> {
        const parser = await this.#parserFor(grammar);
        // The scanner of the Kotlin grammar never returns if the last line is an annotation without a line break
        const tree = parseText(parser, grammar === 'kotlin' ? `${text}\n` : text);
        if (tree === undefined) {
            throw new Error(`tree-sitter could not parse the ${grammar} source.`);
        }
        return tree;
    }

    #parserFor(grammar: GrammarName): Promise<Parser> {
        let parser = this.#parsers.get(grammar);
        if (parser === undefined) {
            parser = this.#load(grammar);
            this.#parsers.set(grammar, parser);
        }
        return parser;
    }

    async #load(grammar: GrammarName): Promise<Parser> {
        this.#runtime ??= Parser.init({ locateFile: (name: string) => join(this.#directory, name) });
        await this.#runtime;
        const parser = new Parser();
        parser.setLanguage(await Language.load(join(this.#directory, `tree-sitter-${grammar}.wasm`)));
        return parser;
    }
}
