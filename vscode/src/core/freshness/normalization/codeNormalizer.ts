import { isBlank, trimStart } from '../../text.ts';
import { type BracketPair, type CodeToken, LITERAL } from './codeTokens.ts';

/** What a trailing comma may precede. `;` ends the constants of an enum, and `->` the conditions of a `when` branch. */
const LIST_ENDS: ReadonlySet<string> = new Set([')', ']', '}', '>', ';', '->']);

/** Outcome of `CodeNormalizer.normalize`. */
export interface NormalizedCode {
    readonly text: string;
    readonly codeLines: ReadonlySet<number>;
}

/**
 * Reduces code to what matters to the program: its tokens, one per line. White space, line breaks, and comments are left
 * out, and so is the punctuation that formatters add or remove when they wrap code, which depends on the language.
 */
export class CodeNormalizer {
    protected readonly tokens: readonly CodeToken[];
    readonly #codeLines = new Set<number>();
    #result = '';

    constructor(tokens: readonly CodeToken[]) {
        this.tokens = tokens;
    }

    /** Returns the normalized code, and the positions of the lines containing code. May be called once. */
    normalize(): NormalizedCode {
        for (const [index, token] of this.tokens.entries()) {
            const { length } = this.#result;
            this.visit(index, token);
            if (this.#result.length > length && !this.isRedundant(index, token) && !this.belongsToComment(index)) {
                for (let line = token.line; line <= token.lastLine; line++) {
                    this.#codeLines.add(line);
                }
            }
        }
        return { text: this.#result, codeLines: this.#codeLines };
    }

    /** Adds what the `token` at `index` contributes to the result. */
    protected visit(index: number, token: CodeToken): void {
        if (token.code === LITERAL) {
            this.visitLiteral(index, token.literal);
        } else if (!this.isRedundant(index, token)) {
            this.append(token.code);
        }
    }

    protected visitLiteral(_index: number, text: string): void {
        this.append(text);
    }

    /** Whether the token at `index`, although part of the result, is on its line only because of a comment. */
    protected belongsToComment(_index: number): boolean {
        return false;
    }

    /** Adds `text` to the result, by default as a token of its own. */
    protected append(text: string, isSeparate = true): void {
        this.#result += isSeparate && this.#result !== '' ? `\n${text}` : text;
    }

    /** Whether the word or symbol at `index` could be missing without changing the program. */
    protected isRedundant(index: number, { code, pair }: CodeToken): boolean {
        return code === ',' ? this.isTrailingComma(index) : pair?.close !== undefined && this.isRedundantPair(pair, pair.close);
    }

    /** Whether the brackets of `pair`, which end at `close`, could be missing without changing the program. */
    protected isRedundantPair(_pair: BracketPair, _close: number): boolean {
        return false;
    }

    protected isTrailingComma(index: number): boolean {
        // `[a, , b]` and `[, ]` have empty elements
        const isEmptyElement = index === 0 || this.at(index - 1) === ',' || this.tokens[index - 1]?.pair?.open === index - 1;
        return !isEmptyElement && LIST_ENDS.has(this.at(index + 1));
    }

    /** Whether a list ends in front of the token at `index`. */
    protected endsList(index: number): boolean {
        return index >= this.tokens.length || LIST_ENDS.has(this.at(index));
    }

    /** The word or symbol at `index`, `LITERAL`, or an empty string outside of the code. */
    protected at(index: number): string {
        return this.tokens[index]?.code ?? '';
    }

    /** Whether the token at `index` is the first one of a line that does not continue the previous one. */
    protected startsLine(index: number): boolean {
        return this.tokens[index]?.indentation !== undefined;
    }

    /** Whether brackets belong to what is in front of them, like those of a call, given words after which they do not. */
    protected isAttached({ open }: BracketPair, operators: ReadonlySet<string>): boolean {
        const before = this.at(open - 1);
        if (this.tokens[open - 1]?.isWord) {
            return !operators.has(before) || this.at(open - 2) === '.';
        }
        return before === ')' || before === ']' || before === '>' || before === '!';
    }
}

/** Creates a set of the tokens in `text`, which are separated by spaces. */
export function setOf(text: string): ReadonlySet<string> {
    return new Set(text.split(' '));
}

/**
 * Text of a string literal with `'` or `"` delimiters in the form with `"`, which Black and Prettier prefer. Backslashes
 * belong to the content of a raw one.
 */
export function withDoubleQuotes(literal: string, isRaw = false): string {
    if (literal.startsWith("'''")) {
        return `"""${literal.slice(3, -3)}"""`;
    }
    const quote = literal.charAt(0);
    if ((quote !== "'" && quote !== '"') || literal.length < 2 || !literal.endsWith(quote) || literal.startsWith('"""')) {
        return literal;
    }
    const content = literal.slice(1, -1);
    return `"${isRaw ? content : content.replace(/\\[^]|"/g, (match) => (match === "\\'" ? "'" : match === '"' ? '\\"' : match))}"`;
}

/** Removes the indentation that all `lines` of a `"""` literal but the first one have in common. */
export function withoutCommonIndentation(lines: readonly string[]): string {
    const content = lines.slice(1).filter((line) => !isBlank(line));
    const width = content.reduce((least, line) => Math.min(least, line.length - trimStart(line).length), Infinity);
    return lines.map((line, index) => (index === 0 ? line : isBlank(line) ? '' : line.slice(width))).join('\n');
}
