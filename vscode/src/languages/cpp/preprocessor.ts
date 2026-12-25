import { substringBefore } from '../../core/text.ts';
import type { Directive, Token, TokenRange, TokenStream } from './tokens.ts';

/** One section of a conditional: an `#if`, `#elif`, or `#else` and the code tokens up to the next section. */
export interface Branch {
    /** Directive opening the section. */
    readonly directive: Directive;
    /** Indices of the section's tokens in the file's token list. */
    readonly tokens: TokenRange;
}

/** An `#if ... #endif` with at least one branch; `end` is missing while the closing directive has not been written. */
export interface Conditional {
    readonly opening: Directive;
    readonly branches: readonly Branch[];
    readonly end?: Directive | undefined;
}

/** Code tokens as seen by the statement parser. */
export interface TokenSelection {
    /** Tokens forming one consistent program. */
    readonly main: readonly Token[];
    /**
     * Remaining non-empty fragments in source order: branches that would repeat a construct already opened or closed by an
     * earlier branch of the same conditional.
     */
    readonly alternatives: readonly (readonly Token[])[];
}

const OPENING: ReadonlySet<string> = new Set(['if', 'ifdef', 'ifndef']);
const CONTINUING: ReadonlySet<string> = new Set(['elif', 'elifdef', 'elifndef', 'else']);
const NOT_DEFINED = /^![ \t-\r]*defined[ \t-\r]*\(?[ \t-\r]*(\w+)[ \t-\r]*\)?$/;

/** Returns the preprocessor conditionals of `stream`; enclosing ones precede the ones nested in them. */
export function findConditionals(stream: TokenStream): Conditional[] {
    interface Open {
        readonly position: number;
        readonly opening: Directive;
        readonly sections: Directive[];
    }
    const found: { readonly position: number; readonly conditional: Conditional }[] = [];
    const stack: Open[] = [];

    const close = ({ position, opening, sections }: Open, end?: Directive): void => {
        const branches = sections.map((directive, index) => {
            const next = sections[index + 1] ?? end;
            return { directive, tokens: { start: directive.tokenIndex, end: next?.tokenIndex ?? stream.tokens.length } };
        });
        found.push({ position, conditional: { opening, branches, end } });
    };

    for (const [position, directive] of stream.directives.entries()) {
        if (OPENING.has(directive.name)) {
            stack.push({ position, opening: directive, sections: [directive] });
        } else if (CONTINUING.has(directive.name)) {
            stack.at(-1)?.sections.push(directive);
        } else if (directive.name === 'endif') {
            const open = stack.pop();
            if (open !== undefined) {
                close(open, directive);
            }
        }
    }
    for (const open of stack.reverse()) {
        close(open);
    }
    return found.sort((a, b) => a.position - b.position).map(({ conditional }) => conditional);
}

/**
 * Selects the tokens to parse. Branches consisting of whole statements all take part. When several branches of a
 * conditional are mere fragments, such as two alternative `if (...) {` lines sharing one closing brace, only the first
 * one does, because keeping all of them would unbalance the rest of the file.
 */
export function selectTokens(tokens: readonly Token[], conditionals: readonly Conditional[]): TokenSelection {
    const selector = new TokenSelector(tokens);
    // Inner conditionals first, so that outer branches are judged by what is left of them
    for (const { branches } of conditionals.toReversed()) {
        const fragments = branches.filter((branch) => !selector.isSelfContained(branch.tokens));
        const kept = fragments.find((branch) => !isDisabled(branch.directive));
        for (const fragment of fragments) {
            if (fragment !== kept) {
                selector.drop(fragment.tokens);
            }
        }
    }
    dropExclusiveOpenings(selector, conditionals);
    return selector.result();
}

/** Keeps track of the tokens taken out of the main program. */
class TokenSelector {
    readonly #tokens: readonly Token[];
    readonly #isDropped: Uint8Array;
    readonly #alternatives: Token[][] = [];

    constructor(tokens: readonly Token[]) {
        this.#tokens = tokens;
        this.#isDropped = new Uint8Array(tokens.length);
    }

    /** Moves the remaining tokens in `range` to a fragment of their own. */
    drop(range: TokenRange): void {
        this.#alternatives.push(this.#remaining(range));
        this.#isDropped.fill(1, range.start, range.end);
    }

    /** Number of braces in `range` that are opened but not closed there. */
    openedBraces(range: TokenRange): number {
        let level = 0;
        for (const { text } of this.#remaining(range)) {
            level += text === '{' ? 1 : text === '}' ? -1 : 0;
        }
        return level;
    }

    /** Whether the remaining tokens in `range` are whole statements. */
    isSelfContained(range: TokenRange): boolean {
        let braces = 0;
        let others = 0;
        let last = '';
        for (const { text } of this.#remaining(range)) {
            if (text === '{') {
                braces++;
            } else if (text === '}') {
                braces--;
            } else if (text === '(' || text === '[') {
                others++;
            } else if (text === ')' || text === ']') {
                others--;
            }
            if (braces < 0 || others < 0) {
                return false;
            }
            last = text;
        }
        return braces === 0 && others === 0 && (last === '' || last === ';' || last === '}');
    }

    result(): TokenSelection {
        return {
            main: this.#alternatives.length === 0 ? this.#tokens : this.#remaining({ start: 0, end: this.#tokens.length }),
            alternatives: this.#alternatives.sort((a, b) => (a[0]?.start ?? 0) - (b[0]?.start ?? 0)),
        };
    }

    #remaining(range: TokenRange): Token[] {
        return this.#tokens.slice(range.start, range.end).filter((_token, index) => this.#isDropped[range.start + index] === 0);
    }
}

/**
 * Balances files that spell alternatives as separate conditionals, in which case nothing says that they exclude each
 * other:
 *
 *     #ifdef UNIX
 *         if (error != EAGAIN) {
 *     #endif
 *     #ifdef WINDOWS
 *         if (error != WSAEWOULDBLOCK) {
 *     #endif
 *
 * As long as braces are missing at the end of the file, all but the first of such adjacent openings are dropped.
 */
function dropExclusiveOpenings(selector: TokenSelector, conditionals: readonly Conditional[]): void {
    let missing = selector.openedBraces({ start: 0, end: Number.MAX_SAFE_INTEGER });
    let previousOpening: Conditional | undefined;
    for (const conditional of conditionals) {
        if (missing <= 0) {
            return;
        }
        const [branch, ...others] = conditional.branches;
        if (branch === undefined || others.length > 0) {
            continue;
        }
        const opened = selector.openedBraces(branch.tokens);
        if (opened <= 0) {
            continue;
        }
        if (previousOpening?.end?.tokenIndex === branch.tokens.start && opened <= missing) {
            selector.drop(branch.tokens);
            missing -= opened;
        }
        previousOpening = conditional;
    }
}

/**
 * Returns the one of `conditionals` that is an include guard, i.e. the file starts with `#ifndef X` and `#define X`, and
 * ends with the matching `#endif`.
 */
export function findIncludeGuard(stream: TokenStream, conditionals: readonly Conditional[]): Conditional | undefined {
    const directives = stream.directives.filter((directive) => directive.name !== 'pragma' || directive.argument !== 'once');
    const [conditional] = conditionals;
    const [first, definition] = directives;
    if (conditional?.end === undefined || definition === undefined || directives.length < 3) {
        return undefined;
    }
    const { opening, branches, end } = conditional;
    if (branches.length > 1 || first !== opening || directives.at(-1) !== end) {
        return undefined;
    }
    if (opening.tokenIndex !== 0 || end.tokenIndex !== stream.tokens.length) {
        return undefined;
    }
    const isDefined =
        definition.name === 'define' &&
        definition.tokenIndex === 0 &&
        substringBefore(definition.argument, ' ') === guardName(opening);
    return isDefined ? conditional : undefined;
}

function guardName({ name, argument }: Directive): string | undefined {
    if (name === 'ifndef') {
        return argument;
    }
    return name === 'if' ? NOT_DEFINED.exec(argument)?.[1] : undefined;
}

function isDisabled({ name, argument }: Directive): boolean {
    return name !== 'else' && (argument === '0' || argument === 'false');
}
