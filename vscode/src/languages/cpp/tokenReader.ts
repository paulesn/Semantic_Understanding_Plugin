import { CPP_KEYWORDS, joinTokens, type Token, type TokenRange } from './tokens.ts';

/** Stands for a position that does not exist. */
export const NONE = -1;

/** Keeps the search for a `>` short after a `<` that is a comparison. */
const MAX_TEMPLATE_ARGUMENT_TOKENS = 1000;

/** Keywords that only occur at the start of a statement. */
export const STATEMENT_KEYWORDS: ReadonlySet<string> = new Set([
    ...['if', 'else', 'for', 'while', 'do', 'switch', 'case', 'try', 'catch', 'return', 'co_return', 'break'],
    ...['continue', 'goto'],
]);

export const MEMBER_ACCESS: ReadonlySet<string> = new Set(['.', '->']);

/** Whether `name` is spelled like a macro: upper-case and at least two characters long. */
export function isMacroName(name: string): boolean {
    return /^_*[A-Z][A-Z0-9_]+$/.test(name);
}

/** Whether `token` is an identifier that may name something. */
export function isNameToken(token: Token | undefined): boolean {
    return token?.type === 'IDENTIFIER' && !CPP_KEYWORDS.has(token.text);
}

/**
 * Look-ahead over a sequence of tokens. Positions are token indices; every position outside of the sequence reads as an
 * empty token, so callers need no bounds checks.
 */
export class TokenReader {
    protected readonly tokens: readonly Token[];
    /** Index of the bracket paired with the one at each index. */
    protected readonly match: Int32Array;

    /** @param match Result of `matchBrackets` for `tokens`, if it is known already. */
    constructor(tokens: readonly Token[], match: Int32Array = matchBrackets(tokens)) {
        this.tokens = tokens;
        this.match = match;
    }

    protected text(index: number): string {
        return this.tokens[index]?.text ?? '';
    }

    /** Index of the bracket paired with the one at `index`, or `NONE`. */
    protected pairOf(index: number): number {
        return this.match[index] ?? NONE;
    }

    protected isIdentifier(index: number): boolean {
        return this.tokens[index]?.type === 'IDENTIFIER';
    }

    /** Whether the token at `index` is an identifier that may name something. */
    protected isName(index: number): boolean {
        return isNameToken(this.tokens[index]);
    }

    /** Source of the tokens `from` until `to` on one line; indices outside of the file are ignored. */
    protected source(from: number, to: number): string {
        const start = Math.max(from, 0);
        return joinTokens(this.tokens.slice(start, Math.max(to, start)));
    }

    /** Like `source`, leaving out the tokens in `excluded`. */
    protected sourceWithout(from: number, to: number, excluded: readonly TokenRange[]): string {
        const isExcluded = (index: number): boolean => excluded.some(({ start, end }) => start <= index && index < end);
        return joinTokens(this.tokens.slice(from, to).filter((_token, index) => !isExcluded(from + index)));
    }

    /** Index after the token or bracket group at `index`. */
    protected skip(index: number): number {
        const symbol = this.text(index);
        if (symbol === '(' || symbol === '[' || symbol === '{') {
            const close = this.pairOf(index);
            return close === NONE ? index + 1 : close + 1;
        }
        return index + 1;
    }

    /** Index of the `>` closing the template argument list opened at `open`, or `NONE` for a comparison. */
    protected closeAngle(open: number): number {
        const limit = Math.min(this.tokens.length, open + MAX_TEMPLATE_ARGUMENT_TOKENS);
        let level = 1;
        let index = open + 1;
        while (index < limit) {
            switch (this.text(index)) {
                case '<':
                    if (this.isIdentifier(index - 1)) {
                        level++;
                    }
                    break;
                case '>':
                    if (--level === 0) {
                        return index;
                    }
                    break;
                case ';':
                case ')':
                case ']':
                case '}':
                    return NONE;
            }
            index = this.skip(index);
        }
        return NONE;
    }

    /** Index after the token, bracket group, or template argument list at `index`. */
    protected skipType(index: number): number {
        const angle = this.text(index) === '<' ? this.closeAngle(index) : NONE;
        return angle === NONE ? this.skip(index) : angle + 1;
    }

    /** Whether `[[` at `index` starts an attribute. */
    protected isAttribute(index: number): boolean {
        return (
            this.text(index) === '[' &&
            this.text(index + 1) === '[' &&
            this.pairOf(index) !== NONE &&
            this.pairOf(index) === this.pairOf(index + 1) + 1
        );
    }

    /** Index after the attributes starting at `from`, whose positions are added to `found`. */
    protected skipAttributes(from: number, found?: TokenRange[]): number {
        let index = from;
        while (this.isAttribute(index)) {
            const end = this.pairOf(index) + 1;
            found?.push({ start: index, end });
            index = end;
        }
        return index;
    }

    /** Splits the tokens `from` until `to` at commas outside of brackets and template arguments; empty for no tokens. */
    protected splitByComma(from: number, to: number): TokenRange[] {
        if (from >= to) {
            return [];
        }
        const parts: TokenRange[] = [];
        let start = from;
        let index = from;
        while (index < to) {
            if (this.text(index) === ',') {
                parts.push({ start, end: index });
                start = index + 1;
            }
            index = this.skipType(index);
        }
        parts.push({ start, end: to });
        return parts;
    }

    /** Index after the possibly qualified name at `from`, including template arguments. */
    protected qualifiedId(from: number): number {
        let index = this.text(from) === '::' ? from + 1 : from;
        while (this.isIdentifier(index)) {
            index++;
            if (this.text(index) === '<') {
                index = this.skipType(index);
            }
            if (this.text(index) !== '::') {
                break;
            }
            index++;
            if (this.text(index) === 'template') {
                index++;
            }
        }
        return index;
    }
}

/**
 * Pairs the brackets of `tokens`. An unclosed `{` is paired with the end of the tokens; other brackets without a
 * counterpart are marked with `NONE`.
 */
function matchBrackets(tokens: readonly Token[]): Int32Array {
    const match = new Int32Array(tokens.length).fill(NONE);
    const open: { readonly index: number; readonly text: string }[] = [];
    let openBraces = 0;
    const pairWithLast = (close: number): void => {
        const last = open.pop();
        if (last !== undefined) {
            match[last.index] = close;
            match[close] = last.index;
        }
    };

    for (const [index, { text }] of tokens.entries()) {
        switch (text) {
            case '(':
            case '[':
                open.push({ index, text });
                break;
            case '{':
                open.push({ index, text });
                openBraces++;
                break;
            case '}':
                if (openBraces > 0) {
                    openBraces--;
                    // A brace also ends parentheses that were left open inside of it
                    while (open.at(-1)?.text !== '{') {
                        open.pop();
                    }
                    pairWithLast(index);
                }
                break;
            case ')':
            case ']': {
                const counterpart = text === ')' ? '(' : '[';
                const position = open.findLastIndex((bracket) => bracket.text === counterpart || bracket.text === '{');
                if (open[position]?.text === counterpart) {
                    open.length = position + 1;
                    pairWithLast(index);
                }
                break;
            }
        }
    }
    for (const { index, text } of open) {
        if (text === '{') {
            match[index] = tokens.length;
        }
    }
    return match;
}
