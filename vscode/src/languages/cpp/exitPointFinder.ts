import { type ExitPoint, type ExitPointKind, exitLabel } from '../../core/exits/models.ts';
import type { Context } from './statementParser.ts';
import { isMacroName, MEMBER_ACCESS, NONE, STATEMENT_KEYWORDS, TokenReader } from './tokenReader.ts';
import { joinTokens, type Token } from './tokens.ts';

/** More than enough source for a label, which is clipped anyway. */
const LABEL_SOURCE_LENGTH = 200;
const ASSIGNMENT_OR_END: ReadonlySet<string> = new Set(['=', ',', ')', ']', '.', '->']);
const PREFIX_OPERATORS: ReadonlySet<string> = new Set(['*', '&', '!', '-', '+', '~', 'co_await']);
const TEMPLATE_CALL_FOLLOWERS: ReadonlySet<string> = new Set(['(', '{', '::']);
const CLOSERS: ReadonlySet<string> = new Set([')', ']', '}', '>']);
const EXPRESSION_ENDS: ReadonlySet<string> = new Set([';', ')', ']', '}']);

/** What the statement parser found out about the code whose exits are looked for. */
export interface ExitSurroundings {
    /** Returns the syntactic surroundings of an offset. */
    contextAt(offset: number): Context;
    /** Indices of the `throw` keywords that belong to a function signature. */
    readonly exceptionSpecifications: ReadonlySet<number>;
}

/**
 * Finds all exit points except `break`, whose meaning depends on the enclosing statement and which is therefore left to
 * the statement parser.
 */
export class ExitPointFinder extends TokenReader {
    readonly #surroundings: ExitSurroundings;
    readonly #exits: ExitPoint[];

    /** @param exits Receives the exit points. */
    constructor(tokens: readonly Token[], match: Int32Array, surroundings: ExitSurroundings, exits: ExitPoint[]) {
        super(tokens, match);
        this.#surroundings = surroundings;
        this.#exits = exits;
    }

    /** Adds the exit points among the tokens. */
    find(): void {
        for (const [index, token] of this.tokens.entries()) {
            if (token.type !== 'IDENTIFIER') {
                continue;
            }
            switch (token.text) {
                case 'return':
                case 'co_return':
                    this.#add(index, token, 'RETURN', this.#statementEnd(index + 1));
                    break;
                case 'throw':
                    if (this.#isThrow(index)) {
                        this.#add(index, token, 'THROW', this.#statementEnd(index + 1));
                    }
                    break;
                case 'co_yield':
                    this.#add(index, token, 'YIELD', this.#statementEnd(index + 1));
                    break;
                case 'co_await':
                    this.#add(index, token, 'AWAIT', this.#operandEnd(index + 1));
                    break;
                case 'goto':
                    this.#add(index, token, 'GOTO', this.#statementEnd(index + 1));
                    break;
                case 'continue':
                    if (this.text(index + 1) === ';') {
                        this.#add(index, token, 'CONTINUE', index + 1);
                    }
                    break;
                default:
                    if (this.#isReturnMacroCall(index, token)) {
                        this.#add(index, token, 'PROPAGATE', this.pairOf(index + 1) + 1);
                    }
            }
        }
    }

    /** Excludes the specifications in `void f() throw(X);` and variables called `throw` in C. */
    #isThrow(index: number): boolean {
        return (
            !this.#surroundings.exceptionSpecifications.has(index) &&
            !(this.text(index + 1) === '(' && this.text(index + 2) === ')') &&
            !MEMBER_ACCESS.has(this.text(index - 1)) &&
            !ASSIGNMENT_OR_END.has(this.text(index + 1))
        );
    }

    #isReturnMacroCall(index: number, { text, start }: Token): boolean {
        return (
            this.text(index + 1) === '(' &&
            this.pairOf(index + 1) !== NONE &&
            isReturnMacro(text) &&
            this.#surroundings.contextAt(start).scope === 'FUNCTION'
        );
    }

    /** Index of the `;`, closing bracket, or `:` of a conditional expression ending the expression at `from`. */
    #statementEnd(from: number): number {
        let index = from;
        let conditionals = 0;
        while (index < this.tokens.length) {
            const symbol = this.text(index);
            if (EXPRESSION_ENDS.has(symbol) || (STATEMENT_KEYWORDS.has(symbol) && this.isIdentifier(index))) {
                return index;
            }
            if (symbol === '?') {
                conditionals++;
            } else if (symbol === ':' && conditionals-- === 0) {
                return index;
            }
            index = this.skip(index);
        }
        return index;
    }

    /** Index after the operand of a unary operator: prefix operators, then a primary expression with its suffixes. */
    #operandEnd(from: number): number {
        let index = from;
        while (PREFIX_OPERATORS.has(this.text(index))) {
            index++;
        }
        while (index < this.tokens.length) {
            const next = this.#operandPartEnd(index, index === from);
            if (next === NONE) {
                return index;
            }
            index = next;
        }
        return index;
    }

    /** Index after the part of an operand at `index`, or `NONE` if the operand ends in front of it. */
    #operandPartEnd(index: number, isFirst: boolean): number {
        const symbol = this.text(index);
        const angle = symbol === '<' ? this.closeAngle(index) : NONE;
        if (angle !== NONE && TEMPLATE_CALL_FOLLOWERS.has(this.text(angle + 1))) {
            return angle + 1;
        }
        const isInitializer = symbol === '{' && (this.isName(index - 1) || this.text(index - 1) === '>');
        if (symbol === '(' || symbol === '[' || isInitializer) {
            return this.skip(index);
        }
        if (symbol === '.' || symbol === '->' || symbol === '::') {
            return index + 1;
        }
        const followsOperator = this.tokens[index - 1]?.type === 'PUNCTUATOR' && !CLOSERS.has(this.text(index - 1));
        return this.tokens[index]?.type !== 'PUNCTUATOR' && (isFirst || followsOperator) ? index + 1 : NONE;
    }

    #add(index: number, { line, start }: Token, kind: ExitPointKind, end: number): void {
        const source = joinTokens(this.tokens.slice(index, Math.max(end, index + 1)), LABEL_SOURCE_LENGTH);
        this.#exits.push({ line, offset: start, kind, label: exitLabel(source) });
    }
}

/** Whether a macro called `name` returns from the surrounding function, judging by the words of its name. */
function isReturnMacro(name: string): boolean {
    if (!isMacroName(name)) {
        return false;
    }
    const words = name.split('_');
    const position = words.indexOf('RETURN');
    if (position < 0) {
        return words[0]?.startsWith('BAIL') === true;
    }
    // `NO_RETURN(...)` is an attribute and Qt's `Q_RETURN_ARG(...)` an argument
    return words[position - 1] !== 'NO' && words[position + 1] !== 'ARG';
}
