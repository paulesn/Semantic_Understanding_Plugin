import { trim } from '../../text.ts';
import { CodeNormalizer, setOf, withDoubleQuotes, withoutCommonIndentation } from './codeNormalizer.ts';
import { type BracketPair, type CodeToken, LITERAL } from './codeTokens.ts';

/** Words that an operand or a statement follows, so that parentheses behind them do not contain arguments. */
const OPERATORS = setOf(
    'as await by case default delete do else extends if in instanceof is keyof new return satisfies throw typeof void when while yield',
);

/** Words that end a statement if a line break or semicolon follows, although an expression may do so. */
const JUMPS = setOf('break continue return yield');

/** Tokens that would continue the statement in front of them if there was no semicolon. */
const CONTINUATIONS = setOf('( [ { + - ++ -- * / .');

/** Normalizes languages in which a line break may end a statement as well as a semicolon. */
abstract class ScriptNormalizer extends CodeNormalizer {
    /** Whether a line starting with `code` starts a statement although the previous one could go on with it. */
    protected abstract startsStatement(code: string): boolean;

    protected override visit(index: number, token: CodeToken): void {
        if (this.#isStatementAfterLineBreak(index, token)) {
            this.append(';');
        }
        super.visit(index, token);
    }

    #isStatementAfterLineBreak(index: number, { code, parent, pair }: CodeToken): boolean {
        if (index === 0 || !this.startsLine(index) || (parent !== undefined && parent.bracket !== '{')) {
            return false;
        }
        if (code === ';' || pair?.close === index) {
            return false; // Something ends here anyway
        }
        return this.#isJump(index - 1) || (this.startsStatement(code) && this.endsOperand(index - 1));
    }

    /** Whether the token at `index` may be the last one of an expression. */
    protected endsOperand(index: number): boolean {
        const token = this.tokens[index];
        if (token?.isWord) {
            return !OPERATORS.has(token.code);
        }
        return [LITERAL, ')', ']', '}', '!!', '++', '--'].includes(this.at(index)) && !this.#endsCondition(index);
    }

    protected override isRedundant(index: number, token: CodeToken): boolean {
        return token.code === ';' ? this.#isRedundantSemicolon(index, token) : super.isRedundant(index, token);
    }

    /** Whether the statement would also end without the semicolon at `index`. */
    #isRedundantSemicolon(index: number, { parent }: CodeToken): boolean {
        const previous = this.at(index - 1);
        // `for (;;)`, `if (a); else;`
        if (parent?.bracket === '(' || previous === 'else' || previous === 'do' || this.#endsCondition(index - 1)) {
            return false;
        }
        const next = this.tokens[index + 1];
        if (next === undefined || next.code === '}' || previous === '{') {
            return true;
        }
        return !this.#isJump(index - 1) && !CONTINUATIONS.has(next.code) && !/^[`/]/.test(next.literal);
    }

    /** Whether the token at `index` is a `return` or the like, or its label (`return@forEach`). */
    #isJump(index: number): boolean {
        return JUMPS.has(this.at(this.at(index - 1) === '@' ? index - 2 : index));
    }

    /** Whether the token at `index` ends `if (...)`, `while (...)`, or `for (...)`, so that a statement has to follow. */
    #endsCondition(index: number): boolean {
        const pair = this.tokens[index]?.pair;
        const isCondition = pair?.close === index && ['if', 'while', 'for'].includes(this.at(pair.open - 1));
        return isCondition && this.at(pair.open - 2) !== '.';
    }
}

/** Normalizes Kotlin. */
export class KotlinNormalizer extends ScriptNormalizer {
    protected override startsStatement(code: string): boolean {
        return ['(', '[', '+', '-', '++', '--'].includes(code);
    }

    /** The name of an infix function (`a or b`) does not end an expression. */
    protected override endsOperand(index: number): boolean {
        // Behind an operand on the same line, every other word is such a name
        let first = index;
        while (this.tokens[first]?.isWord && !this.startsLine(first) && super.endsOperand(first - 1)) {
            first--;
        }
        return super.endsOperand(index) && (index - first) % 2 === 0;
    }

    protected override visitLiteral(index: number, text: string): void {
        const lines = text.split('\n');
        const isBare = (line = ''): boolean => trim(line) === '"""';
        const trimming = lines.length > 1 && text.startsWith('"""') ? this.at(index + 2) : '';
        // To `trimIndent`, text behind the opening quotes is a line without indentation
        if (trimming !== 'trimMargin' && !(trimming === 'trimIndent' && isBare(lines[0]))) {
            this.append(text);
        } else if (isBare(lines.at(-1))) {
            // Only closing quotes on the last line do not count as content
            this.append(`${withoutCommonIndentation(lines.slice(0, -1))}\n"""`);
        } else {
            this.append(withoutCommonIndentation(lines));
        }
    }
}

/** Normalizes JavaScript and TypeScript including JSX, in which white space next to tags and braces is ignored, too. */
export class JavaScriptNormalizer extends ScriptNormalizer {
    protected override startsStatement(code: string): boolean {
        return code === '++' || code === '--';
    }

    protected override visitLiteral(index: number, text: string): void {
        const { parent, isSpaced } = this.tokens[index] ?? {};
        if (parent?.close === undefined || !this.isRedundantPair(parent, parent.close) || !this.#isSpace(index)) {
            // What is between two `${...}` may have quotes at both ends, too
            const isPart = this.at(index - 1) === '}' && !isSpaced;
            this.append(isPart ? text : withDoubleQuotes(text));
        }
    }

    #isSpace(index: number): boolean {
        return /^(["']) \1$/.test(this.tokens[index]?.literal ?? '');
    }

    protected override isRedundant(index: number, token: CodeToken): boolean {
        const isTypeOperator = token.code === '|' || token.code === '&';
        return isTypeOperator ? this.#isLeadingOperator(index) : super.isRedundant(index, token);
    }

    /** Whether nothing precedes the `|` or `&` at `index`, which is how Prettier wraps `type A = B | C`. */
    #isLeadingOperator(index: number): boolean {
        const before = this.at(index - 1);
        return ['=', ':', '(', '<', ',', '[', '{', '=>', '?'].includes(before) || OPERATORS.has(before);
    }

    /**
     * The braces of a comment between JSX tags. In front of text, they are not redundant because they could be anything there,
     * but nothing else is on their lines.
     */
    protected override belongsToComment(index: number): boolean {
        const pair = this.tokens[index]?.pair;
        if (pair?.bracket !== '{' || pair.close !== pair.open + 1 || this.tokens[pair.close]?.isBehindComment !== true) {
            return false;
        }
        const next = pair.close + 1;
        return this.startsLine(pair.open) && (next >= this.tokens.length || this.startsLine(next));
    }

    protected override isRedundantPair(pair: BracketPair, close: number): boolean {
        switch (pair.bracket) {
            case '(':
                return close > pair.open + 1 && this.#isRedundantParenthesis(pair, close);
            case '{':
                return this.#isJsxSpace(pair, close);
            default:
                return false;
        }
    }

    /** `{" "}`, by which Prettier preserves a space at the end of a line, or the braces of a comment between JSX tags. */
    #isJsxSpace({ open }: BracketPair, close: number): boolean {
        if (close === open + 2) {
            return this.#isSpace(open + 1);
        }
        const [before, after] = [this.at(open - 1), this.at(close + 1)];
        return close === open + 1 && (after === '<' || open === 0 || (after === '{' && (before === '>' || before === '}')));
    }

    #isRedundantParenthesis(pair: BracketPair, close: number): boolean {
        const [before, first, after] = [this.at(pair.open - 1), this.at(pair.open + 1), this.at(close + 1)];
        if (this.tokens[pair.open + 1]?.isWord && close === pair.open + 2 && after === '=>') {
            return true; // `(a) => b`
        }
        if ((before === '?' && after === ':') || (first === '<' && this.at(close - 1) === '>' && !this.isAttached(pair, OPERATORS))) {
            return true; // `a ? (b) : c`, `(<div></div>)`
        }
        const isOperand = before === 'return' || before === 'throw' || (before === '=>' && first !== '{');
        return isOperand && !pair.isList && this.#endsExpression(close + 1);
    }

    /** Whether an expression ends in front of the token at `index`. */
    #endsExpression(index: number): boolean {
        const after = this.at(index);
        const isNextStatement = this.startsLine(index) && this.tokens[index]?.isWord === true;
        const isOperator = ['as', 'in', 'instanceof', 'satisfies'].includes(after);
        return index >= this.tokens.length || [',', ';', ')', ']', '}'].includes(after) || (isNextStatement && !isOperator);
    }
}
