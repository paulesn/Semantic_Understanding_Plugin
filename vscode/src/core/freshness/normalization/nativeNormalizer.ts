import { CodeNormalizer, setOf } from './codeNormalizer.ts';
import { type BracketPair, type CodeToken, LITERAL } from './codeTokens.ts';

/** Words before parentheses that contain a tuple instead of arguments. */
const RUST_OPERATORS = setOf('as break else for if in let match mut ref return where while');

/** Preprocessor directives, which end with the line. */
const DIRECTIVES = setOf(
    'define elif elifdef elifndef else embed endif error if ifdef ifndef include include_next line pragma undef warning',
);

/** Normalizes Rust, C, and C++, which share a `CommentSyntax`. */
export class NativeNormalizer extends CodeNormalizer {
    #isInDirective = false;

    protected override visit(index: number, token: CodeToken): void {
        this.#separateDirective(index, token);
        super.visit(index, token);
        // rustfmt drops the comma after `=> { ... }`, but adds one when it removes the braces
        if (token.code === '}' && this.at((token.pair?.open ?? 0) - 1) === '=>' && !this.endsList(index + 1) && this.at(index + 1) !== ',') {
            this.append(',');
        }
    }

    /** Marks the end of preprocessor directives, and `#define F (x)` as opposed to `#define F(x)`. */
    #separateDirective(index: number, { code, isSpaced }: CodeToken): void {
        if (this.startsLine(index)) {
            if (this.#isInDirective) {
                this.append('');
            }
            this.#isInDirective = code === '#' && DIRECTIVES.has(this.at(index + 1));
        } else if (this.#isInDirective && code === '(' && isSpaced && this.at(index - 2) === 'define') {
            this.append(' ');
        }
    }

    /** clang-format breaks long strings into several literals. */
    protected override visitLiteral(index: number, text: string): void {
        const start = this.#isString(index) && this.#isString(index - 1) ? 1 : 0;
        const end = this.#isString(index) && this.#isString(index + 1) ? -1 : undefined;
        this.append(text.slice(start, end), start === 0);
    }

    #isString(index: number): boolean {
        const text = this.tokens[index]?.literal ?? '';
        return text.length > 1 && text.startsWith(LITERAL) && text.endsWith(LITERAL);
    }

    protected override isRedundant(index: number, token: CodeToken): boolean {
        return token.code === ';' ? this.#isBehindLastJump(index) : super.isRedundant(index, token);
    }

    /** rustfmt ends `return a` with a semicolon even if nothing follows in the block. */
    #isBehindLastJump(index: number): boolean {
        return this.at(index + 1) === '}' && this.#isBehind(index, ['break', 'continue', 'return'], [';']);
    }

    /** The braces around a match arm or closure that consists of a single expression. */
    protected override isRedundantPair({ open, bracket, hasSemicolon }: BracketPair, close: number): boolean {
        const before = this.at(open - 1);
        return bracket === '{' && (before === '=>' || before === '|') && !hasSemicolon && close > open + 1;
    }

    protected override isTrailingComma(index: number): boolean {
        if (this.at(index + 1) === '{') {
            return this.#isBehind(index, ['where'], ['{', ';']); // rustfmt puts a comma between a `where` clause and the body
        }
        const pair = this.tokens[index + 1]?.pair;
        if (pair !== undefined && this.at(pair.open - 1) === '$') {
            return false; // `$($name:expr,)*` in the pattern of a macro
        }
        const isTuple = pair?.bracket === '(' && !pair.isList && !this.isAttached(pair, RUST_OPERATORS);
        return !isTuple && super.isTrailingComma(index);
    }

    /** Whether one of the `words` precedes `index` within the same brackets, and none of the `ends` in between. */
    #isBehind(index: number, words: readonly string[], ends: readonly string[]): boolean {
        const start = this.tokens[index]?.parent?.open ?? -1;
        for (let i = index - 1; i > start; i--) {
            i = this.tokens[i]?.pair?.open ?? i; // Skips what is in nested brackets
            const code = this.at(i);
            if (words.includes(code) || ends.includes(code)) {
                return words.includes(code);
            }
        }
        return false;
    }
}
