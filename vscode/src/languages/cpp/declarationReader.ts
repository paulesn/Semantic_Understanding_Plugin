import { removePrefix } from '../../core/text.ts';
import { isNameToken, MEMBER_ACCESS, NONE, STATEMENT_KEYWORDS, TokenReader } from './tokenReader.ts';
import { joinTokens, type TokenRange } from './tokens.ts';

/** Number of statements at the start of a block among which RAII guards are looked for. */
const GUARD_STATEMENTS = 3;
const GUARD_TYPE = /(?:Guard|Lock|Locker|Scope|_guard|_lock|_scope)$|^Scoped[A-Z]|^scope_(?:exit|fail|success)$|^gil_scoped_/;
const TEST_MACRO = /TEST|BENCHMARK/;

/** Keywords after which an expression, never a declared name, follows. */
export const EXPRESSION_KEYWORDS: ReadonlySet<string> = new Set([
    ...['return', 'co_return', 'co_yield', 'co_await', 'throw', 'new', 'delete', 'case', 'else', 'do', 'goto', 'sizeof'],
]);
export const TYPE_PUNCTUATORS: ReadonlySet<string> = new Set(['::', '*', '&', '&&', '<', '>', '(', ',', '...']);
const REFERENCE_QUALIFIERS: ReadonlySet<string> = new Set(['const', 'volatile', '&', '&&']);

/** Name and parameter list of a potential function. */
export interface Declarator {
    /** Start of the qualified name. */
    readonly nameStart: number;
    /** Start of the unqualified part of the name. */
    readonly unqualifiedStart: number;
    readonly name: string;
    readonly qualifiers: readonly string[];
    /** Opening parenthesis of the parameter list. */
    readonly open: number;
    readonly close: number;
}

/** `operator` with its symbol, type, or literal suffix. */
export interface OperatorName {
    readonly start: number;
    readonly name: string;
}

/** A variable of an RAII type. */
export interface Guard {
    /** The guard as a call, such as `lock_guard(mutex_)`. */
    readonly call: string;
    /** Source of the full declaration. */
    readonly declaration: string;
}

/** Look-ahead that tells what a declaration declares, before anything is reported. */
export class DeclarationReader extends TokenReader {
    /**
     * The potential function whose parameter list opens at `open`, judging by the tokens in front of it.
     *
     * @param angles Opening bracket of each template argument list so far, by its closing one.
     */
    protected declarator(
        first: number,
        open: number,
        angles: ReadonlyMap<number, number>,
        operator: OperatorName | undefined,
    ): Declarator | undefined {
        let start: number;
        let name: string;
        if (operator !== undefined) {
            ({ start, name } = operator);
        } else {
            // `area [[nodiscard]] ()`: attributes may also follow the name
            let nameEnd = open;
            while (this.text(nameEnd - 1) === ']' && this.pairOf(nameEnd - 1) > first && this.isAttribute(this.pairOf(nameEnd - 1))) {
                nameEnd = this.pairOf(nameEnd - 1);
            }
            start = this.nameBefore(nameEnd, angles);
            if (start < first) {
                return undefined;
            }
            name = this.text(start);
            if (start > first && this.text(start - 1) === '~') {
                name = `~${name}`;
                start--;
            }
        }
        const unqualifiedStart = start;
        const qualifiers: string[] = [];
        while (start - 1 > first && this.text(start - 1) === '::') {
            const qualifier = this.nameBefore(start - 1, angles);
            if (qualifier < first) {
                break;
            }
            qualifiers.unshift(this.text(qualifier));
            start = qualifier;
        }
        if (start > first && MEMBER_ACCESS.has(this.text(start - 1))) {
            return undefined;
        }
        return { nameStart: start, unqualifiedStart, name, qualifiers, open, close: this.pairOf(open) };
    }

    /** Index of the name that ends in front of `end`, ignoring its template arguments, or `NONE`. */
    protected nameBefore(end: number, angles: ReadonlyMap<number, number>): number {
        const name = (angles.get(end - 1) ?? end) - 1;
        return this.isName(name) ? name : NONE;
    }

    /** Handles `void (*signal(int number))(int)`: the name and parameters are inside of the parentheses at `open`. */
    protected functionReturningPointer(open: number): Declarator | undefined {
        const close = this.pairOf(open);
        if (this.text(open + 1) !== '*' || this.text(close + 1) !== '(') {
            return undefined;
        }
        let name = open + 2;
        while (name < close && !this.isName(name)) {
            name++;
        }
        if (this.text(name + 1) !== '(' || this.pairOf(name + 1) === NONE) {
            return undefined;
        }
        return {
            nameStart: name,
            unqualifiedStart: name,
            name: this.text(name),
            qualifiers: [],
            open: name + 1,
            close: this.pairOf(name + 1),
        };
    }

    /**
     * Whether a type precedes the name of `declarator`, or it is an out-of-class constructor. Inside of functions this
     * tells a definition, seen after a missing `}`, from calls and macros.
     */
    protected hasReturnType(first: number, declarator: Declarator): boolean {
        if (declarator.nameStart === first) {
            return declarator.qualifiers.at(-1) === removePrefix(declarator.name, '~');
        }
        let index = first;
        while (index < declarator.nameStart) {
            if (EXPRESSION_KEYWORDS.has(this.text(index))) {
                return false;
            }
            if (!this.isIdentifier(index) && !TYPE_PUNCTUATORS.has(this.text(index))) {
                return false;
            }
            index = this.skipType(index);
        }
        return true;
    }

    /** Index after the operator symbol, type, or literal suffix that follows the `operator` keyword at `index`. */
    protected operatorEnd(index: number, to: number): number {
        let end = index + 1;
        if (this.text(end) === '(' && this.text(end + 1) === ')') {
            return end + 2;
        }
        while (end < to && this.text(end) !== '(' && this.text(end) !== ';' && this.text(end) !== '{') {
            const isTemplate = this.text(end) === '<' && this.isIdentifier(end - 1) && end > index + 1;
            const angle = isTemplate ? this.closeAngle(end) : NONE;
            end = angle === NONE ? end + 1 : angle + 1;
        }
        return end;
    }

    /** Index of the body following the member initializer list that starts at `from`, or `NONE`. */
    protected constructorBody(from: number, to: number): number {
        let index = from;
        while (index < to) {
            const name = index;
            while (index < to && this.text(index) !== '(' && this.text(index) !== '{') {
                if (this.text(index) === ';') {
                    return NONE;
                }
                index = this.skipType(index);
            }
            if (index >= to || this.pairOf(index) === NONE) {
                return NONE;
            }
            // Conditional compilation can leave a comma in front of the body
            if (index === name) {
                return this.text(index) === '{' ? index : NONE;
            }
            index = this.pairOf(index) + 1;
            if (this.text(index) === '...') {
                index++;
            }
            if (this.text(index) === '{') {
                return index;
            }
            if (this.text(index) === ',') {
                index++;
            }
        }
        return NONE;
    }

    /** Index after the constraint of a `requires` clause, e.g. `(A<T> || B<T>) && requires(T x) { x.y(); }`. */
    protected constraint(from: number): number {
        let index = from;
        for (;;) {
            while (this.text(index) === '!') {
                index++;
            }
            if (this.text(index) === '(') {
                index = this.skip(index);
            } else if (this.text(index) === 'requires') {
                index++;
                if (this.text(index) === '(') {
                    index = this.skip(index);
                }
                if (this.text(index) === '{') {
                    index = this.skip(index);
                }
            } else {
                index = this.qualifiedId(index);
            }
            if (this.text(index) !== '&&' && this.text(index) !== '||') {
                return index;
            }
            index++;
        }
    }

    /** Text of each parameter without its name and default value; empty for `(void)`. */
    protected parameterTypes(declarator: Declarator): string[] {
        const types = this.splitByComma(declarator.open + 1, declarator.close).map((parameter) => {
            let end = parameter.start;
            while (end < parameter.end && this.text(end) !== '=') {
                end = this.skip(end);
            }
            end = Math.min(end, parameter.end);
            while (end > parameter.start && this.text(end - 1) === ']') {
                end = Math.max(this.pairOf(end - 1), parameter.start);
            }
            const hasName = end - parameter.start > 1 && this.isName(end - 1) && this.text(end - 2) !== '::';
            return this.source(parameter.start, hasName ? end - 1 : end);
        });
        return types.length === 1 && types[0] === 'void' ? [] : types;
    }

    /** What `TEST(Suite, Name) { ... }` and similar macros define. */
    protected macroSymbol(declarator: Declarator): string {
        const names = this.splitByComma(declarator.open + 1, declarator.close).map(({ start, end }) =>
            end === start + 1 && this.isName(start) ? this.text(start) : undefined,
        );
        return (TEST_MACRO.test(declarator.name) ? names[1] : undefined) ?? names[0] ?? declarator.name;
    }

    /** Names in a qualified name without template arguments: `[Outer, Inner]` for `Outer<T>::Inner`. */
    protected components(range: TokenRange): string[] {
        const names: string[] = [];
        let index = range.start;
        while (index < range.end) {
            if (this.isName(index)) {
                names.push(this.text(index));
            }
            index = this.skipType(index);
        }
        return names.length === 0 ? [''] : names;
    }

    /** `std::exception` for `catch (const std::exception& e)`. */
    protected caughtType(open: number): string | undefined {
        const close = this.pairOf(open);
        if (close === NONE) {
            return undefined;
        }
        const type = this.tokens.slice(open + 1, close).filter((token) => !REFERENCE_QUALIFIERS.has(token.text));
        if (type.length > 1 && isNameToken(type.at(-1)) && type.at(-2)?.text !== '::') {
            type.pop();
        }
        return joinTokens(type) || undefined;
    }

    /** RAII guards declared by the first `GUARD_STATEMENTS` statements of a block. */
    protected guards(from: number, to: number): Guard[] {
        const found: Guard[] = [];
        let start = from;
        for (let count = 0; count < GUARD_STATEMENTS; count++) {
            let end = start;
            while (end < to && this.text(end) !== ';') {
                if (STATEMENT_KEYWORDS.has(this.text(end))) {
                    return found;
                }
                end = this.skip(end);
            }
            if (end >= to) {
                return found;
            }
            const call = this.#guard(start, end);
            if (call !== undefined) {
                found.push({ call, declaration: this.source(start, end) });
            }
            start = end + 1;
        }
        return found;
    }

    #guard(start: number, end: number): string | undefined {
        let index = this.skipAttributes(start);
        while (this.text(index) === 'const' || this.text(index) === 'static') {
            index++;
        }
        if (this.text(index) === 'auto') {
            index++;
            while (this.text(index) === '&' || this.text(index) === '&&') {
                index++;
            }
            if (!this.isName(index) || this.text(index + 1) !== '=') {
                return undefined;
            }
            index += 2;
        }
        const isInitializer = this.text(index - 1) === '=';

        let type = '';
        while (this.isName(index) && index < end) {
            type = this.text(index++);
            if (this.text(index) === '<') {
                index = this.skipType(index);
            }
            if (this.text(index) !== '::') {
                break;
            }
            index++;
        }
        if (!GUARD_TYPE.test(type)) {
            return undefined;
        }
        if (!isInitializer) {
            // Without a variable name this is a call, e.g. `takeLock(mutex)`
            if (!this.isName(index)) {
                return undefined;
            }
            index++;
        }
        const close = this.text(index) === '(' || this.text(index) === '{' ? this.pairOf(index) : NONE;
        return close >= index + 2 && close <= end ? `${type}(${this.source(index + 1, close)})` : type;
    }
}
