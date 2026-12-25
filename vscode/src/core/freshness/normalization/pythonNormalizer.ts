import { CodeNormalizer, setOf, withDoubleQuotes } from './codeNormalizer.ts';
import { type BracketPair, type CodeToken, LITERAL } from './codeTokens.ts';

/** Words before parentheses that contain an expression instead of arguments. */
const OPERATORS = setOf('and as assert await case del elif else except for if in is lambda match not or raise return while with yield');

/** Words before an expression that Black parenthesizes to wrap it. */
const WRAPPING_KEYWORDS = setOf('del elif if import return while with yield');

/** First words of statements that contain others. */
const COMPOUND_STATEMENTS = setOf('async case class def elif else except finally for if match try while with');

/** Normalizes Python, where line breaks and indentation matter outside of brackets. */
export class PythonNormalizer extends CodeNormalizer {
    /** Indentation of the current statement and the ones around it. */
    readonly #indentations: number[] = [];
    #statementStart = 0;
    #isInDocstring = false;

    protected override visit(index: number, token: CodeToken): void {
        const indentation = this.#indentationOfStatement(index, token);
        if (indentation !== undefined) {
            this.#isInDocstring = this.#isDocstring(index);
            if (!this.#isInDocstring) {
                this.#startStatement(index, indentation);
            }
        }
        if (!this.#isInDocstring) {
            super.visit(index, token);
        }
    }

    /** How far the statement starting with the token at `index` is indented, or `undefined` if none starts there. */
    #indentationOfStatement(index: number, { indentation, parent, pair }: CodeToken): number | undefined {
        if (parent !== undefined || pair?.close === index) {
            return undefined;
        }
        const current = this.#indentations.at(-1) ?? 0;
        if (this.at(index - 1) === ';') {
            return indentation ?? current;
        }
        // `if done: return`
        const isSuite = this.at(index - 1) === ':' && COMPOUND_STATEMENTS.has(this.at(this.#statementStart));
        return indentation ?? (isSuite ? current + 1 : undefined);
    }

    /** Whether the statement starting at `start` is nothing but a string, i.e. a comment on the code around it. */
    #isDocstring(start: number): boolean {
        const literal = this.#isPrefix(start) ? start + 1 : start;
        return this.at(literal) === LITERAL && this.#endsStatement(literal + 1);
    }

    /** Whether the token at `index` is the prefix of a string literal, such as `rb`. */
    #isPrefix(index: number): boolean {
        const next = this.tokens[index + 1];
        return this.tokens[index]?.isWord === true && this.at(index).length <= 2 && next?.code === LITERAL && !next.isSpaced;
    }

    #endsStatement(index: number): boolean {
        return index >= this.tokens.length || this.startsLine(index) || this.at(index) === ';';
    }

    /** Separates the statement at `index` from the previous one, and marks where a block starts or ends in between. */
    #startStatement(index: number, indentation: number): void {
        let separator = '\n';
        while ((this.#indentations.at(-1) ?? 0) > indentation) {
            this.#indentations.pop();
            separator += '<';
        }
        if (this.#indentations.at(-1) !== indentation) {
            separator += this.#indentations.length > 0 ? '>' : '';
            this.#indentations.push(indentation);
        }
        if (index > 0) {
            this.append(separator);
        }
        this.#statementStart = index;
    }

    protected override visitLiteral(index: number, text: string): void {
        const isRaw = this.#isPrefix(index - 1) && /r/i.test(this.at(index - 1));
        this.append(withDoubleQuotes(text, isRaw));
    }

    protected override isRedundant(index: number, token: CodeToken): boolean {
        return (token.code === ';' && token.parent === undefined) || super.isRedundant(index, token);
    }

    /** Parentheses around a whole expression, without which it could not be wrapped. */
    protected override isRedundantPair({ open, bracket, isList }: BracketPair, close: number): boolean {
        const [before, after] = [this.at(open - 1), this.at(close + 1)];
        const isAtEnd = this.#endsStatement(close + 1);
        if (bracket !== '(' || close === open + 1 || this.tokens[open]?.parent !== undefined) {
            return false;
        }
        const statement = this.at(this.#statementStart);
        if (statement === 'assert') {
            return !isList && (before === 'assert' ? isAtEnd || after === ',' : before === ',' && isAtEnd);
        }
        const isWhole =
            WRAPPING_KEYWORDS.has(before) ||
            (before === 'in' && (statement === 'for' || statement === 'async')) ||
            // An assignment, but no comparison
            (before === '=' && !['=', '<', '>'].includes(this.at(open - 2)));
        return isWhole && (isAtEnd || after === ':');
    }

    protected override isTrailingComma(index: number): boolean {
        const pair = this.tokens[index + 1]?.pair;
        // `(a,)` is a tuple, and `a[b,]` is indexed by one
        const isTuple = pair !== undefined && pair.bracket !== '{' && !pair.isList && this.isAttached(pair, OPERATORS) === (pair.bracket === '[');
        return !isTuple && super.isTrailingComma(index);
    }
}
