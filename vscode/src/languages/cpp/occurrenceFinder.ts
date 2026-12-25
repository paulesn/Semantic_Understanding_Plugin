import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import { tokenizeDirective } from './lexer.ts';
import type { CppStructure } from './structure.ts';
import { isNameToken, NONE } from './tokenReader.ts';
import type { Token, TokenRange } from './tokens.ts';

const QUALIFYING_OPERATORS: ReadonlySet<string> = new Set(['.', '->', '::']);

/**
 * Finds the occurrences of the name at `offset` for "Fade Unrelated Code" without resolving it: within the enclosing
 * function for parameters, local variables, and labels, and in the whole file for everything else. Returns an empty list
 * if there is no name.
 */
export function findOccurrences(text: string, structure: CppStructure, offset: number): OffsetRange[] {
    const { tokens, directives } = structure.stream;
    const directive = directives.find(({ start, end }) => start <= offset && offset <= end);
    const selected = nameAt(directive === undefined ? tokens : tokenizeDirective(text, directive), offset);
    if (selected === undefined) {
        return [];
    }
    const isSameName = (token: Token): boolean => token.text === selected.text;

    if (directive === undefined && !isQualified(tokens, indexAt(tokens, selected.start))) {
        const enclosing = structure.constructs.findLast(
            ({ kind, startOffset, endOffset }) => kind === 'FUNCTION' && startOffset <= selected.start && selected.start < endOffset,
        );
        if (enclosing !== undefined && enclosing.symbolName !== selected.text) {
            const range = { start: indexAt(tokens, enclosing.startOffset), end: indexAt(tokens, enclosing.endOffset - 1) + 1 };
            if (localNames(tokens, range).has(selected.text)) {
                return tokens
                    .slice(range.start, range.end)
                    .filter((token, index) => isSameName(token) && !isQualified(tokens, range.start + index))
                    .map(rangeOf);
            }
        }
    }
    const macroTokens = directives.flatMap((it) => tokenizeDirective(text, it));
    return [...tokens, ...macroTokens]
        .filter(isSameName)
        .map(rangeOf)
        .sort((a, b) => a.start - b.start);
}

/** The name that contains `offset` or, for a caret behind a word, ends at it. */
function nameAt(tokens: readonly Token[], offset: number): Token | undefined {
    const index = indexAt(tokens, offset);
    const identifier = [tokens[index], tokens[index - 1]].find(
        (token) => token?.type === 'IDENTIFIER' && token.start <= offset && offset <= token.end,
    );
    return isNameToken(identifier) ? identifier : undefined;
}

/** Index of the last token starting at or before `offset`, or `NONE`. */
function indexAt(tokens: readonly Token[], offset: number): number {
    let low = 0;
    let high = tokens.length;
    while (low < high) {
        const middle = (low + high) >> 1;
        if ((tokens[middle]?.start ?? 0) <= offset) {
            low = middle + 1;
        } else {
            high = middle;
        }
    }
    return low - 1;
}

function rangeOf({ start, end }: Token): OffsetRange {
    return { start, end };
}

/** Whether the name at `index` is looked up in an object, class, or namespace: `config.size`, `Config::size`. */
function isQualified(tokens: readonly Token[], index: number): boolean {
    return QUALIFYING_OPERATORS.has(tokens[index - 1]?.text ?? '');
}

/**
 * Collects the names declared inside of the function spanning the token indices `range`: parameters (also of lambdas and
 * `catch`), variables, structured bindings, initialized lambda captures, local types, and labels.
 */
function localNames(tokens: readonly Token[], range: TokenRange): ReadonlySet<string> {
    return new LocalNameCollector(tokens.slice(range.start, range.end)).collect();
}

const STATEMENTS_WITH_DECLARATION: ReadonlySet<string> = new Set(['for', 'if', 'while', 'switch']);
const DECLARATOR_FOLLOWERS: ReadonlySet<string> = new Set(['=', ';', ',', ')', '{', '(', '[', ':']);
const DECLARATOR_TERMINATORS: ReadonlySet<string> = new Set([',', ';', ')', ']', '}']);
const POINTER_OPERATORS: ReadonlySet<string> = new Set(['*', '&', '&&', 'const', 'volatile', '...']);
const DECLARATION_SPECIFIERS: ReadonlySet<string> = new Set([
    ...['const', 'constexpr', 'constinit', 'static', 'volatile', 'register', 'thread_local', 'extern', 'typename'],
    ...['struct', 'class', 'union', 'enum'],
]);
const BUILT_IN_TYPES: ReadonlySet<string> = new Set([
    ...['auto', 'bool', 'char', 'char8_t', 'char16_t', 'char32_t', 'double', 'float', 'int', 'long', 'short', 'signed'],
    ...['unsigned', 'void', 'wchar_t'],
]);

class LocalNameCollector {
    readonly #tokens: readonly Token[];
    readonly #names = new Set<string>();

    /** @param tokens Tokens of a function definition. */
    constructor(tokens: readonly Token[]) {
        this.#tokens = tokens;
    }

    collect(): ReadonlySet<string> {
        let isInBody = false;
        for (const [index, { text }] of this.#tokens.entries()) {
            const previous = this.#text(index - 1);
            switch (text) {
                case '{':
                    isInBody = true;
                    this.#statement(index + 1);
                    break;
                case ';':
                case '}':
                    this.#statement(index + 1);
                    break;
                case '(':
                    if (STATEMENTS_WITH_DECLARATION.has(previous)) {
                        this.#statement(index + 1);
                    } else if (!isInBody || previous === 'catch' || previous === ']') {
                        this.#parameters(index + 1);
                    }
                    break;
                case '[':
                    this.#captures(index + 1);
                    break;
                case 'goto':
                    this.#add(index + 1);
                    break;
                case 'class':
                case 'struct':
                case 'union':
                case 'enum':
                    if (this.#text(index + 2) === '{' || this.#text(index + 2) === ':') {
                        this.#add(index + 1);
                    }
                    break;
                case 'using':
                    if (this.#text(index + 2) === '=') {
                        this.#add(index + 1);
                    }
                    break;
            }
        }
        return this.#names;
    }

    #text(index: number): string {
        return this.#tokens[index]?.text ?? '';
    }

    #isInside(index: number): boolean {
        return index >= 0 && index < this.#tokens.length;
    }

    #isName(index: number): boolean {
        return isNameToken(this.#tokens[index]);
    }

    #add(index: number): void {
        if (this.#isName(index)) {
            this.#names.add(this.#text(index));
        }
    }

    /** Handles `int width = 0, height = 0;`, `auto [key, value] = entry;`, and `label:` at `start`. */
    #statement(start: number): void {
        if (this.#text(start + 1) === ':') {
            this.#add(start);
        }
        let declarator = this.#declaredName(start);
        while (this.#isInside(declarator)) {
            let end = this.#skip(declarator);
            if (this.#text(declarator) === '[') {
                for (let index = declarator; index < end; index++) {
                    this.#add(index);
                }
            } else {
                this.#add(declarator);
            }
            while (this.#isInside(end) && !DECLARATOR_TERMINATORS.has(this.#text(end))) {
                end = this.#skip(end);
            }
            if (this.#text(end) !== ',') {
                return;
            }
            declarator = end + 1;
            while (POINTER_OPERATORS.has(this.#text(declarator))) {
                declarator++;
            }
            if (!this.#isName(declarator)) {
                return;
            }
        }
    }

    #parameters(start: number): void {
        let index = start;
        while (this.#isInside(index) && this.#text(index) !== ')') {
            this.#add(this.#declaredName(index));
            while (this.#isInside(index) && this.#text(index) !== ',' && this.#text(index) !== ')') {
                index = this.#text(index) === '<' ? this.#closeAngle(index) + 1 : this.#skip(index);
            }
            if (this.#text(index) === ',') {
                index++;
            }
        }
    }

    /** Handles `[count = 0, &cache = cache_]`. */
    #captures(start: number): void {
        let index = start;
        while (this.#isInside(index) && this.#text(index) !== ']') {
            if (this.#text(index) === '&') {
                index++;
            }
            if (this.#text(index + 1) === '=') {
                this.#add(index);
            }
            while (this.#isInside(index) && this.#text(index) !== ',' && this.#text(index) !== ']') {
                index = this.#skip(index);
            }
            if (this.#text(index) === ',') {
                index++;
            }
        }
    }

    /**
     * Index of the name declared by the type and declarator at `start`, of the `[` of a structured binding, or `NONE` if
     * the tokens are no declaration.
     */
    #declaredName(start: number): number {
        let index = start;
        while (this.#text(index) === '[' && this.#text(index + 1) === '[') {
            index = this.#skip(index);
        }
        while (DECLARATION_SPECIFIERS.has(this.#text(index))) {
            index++;
        }
        const type = index;
        while (BUILT_IN_TYPES.has(this.#text(index))) {
            index++;
        }
        const isAuto = index > type && this.#text(index - 1) === 'auto';
        if (index === type) {
            index = this.#namedTypeEnd(type);
            if (index === type) {
                return NONE;
            }
        }
        while (POINTER_OPERATORS.has(this.#text(index))) {
            index++;
        }
        if (this.#text(index) === '[' && isAuto) {
            return index;
        }
        if (this.#text(index) === '(' && this.#text(index + 1) === '*' && this.#isName(index + 2)) {
            return index + 2;
        }
        return this.#isName(index) && DECLARATOR_FOLLOWERS.has(this.#text(index + 1)) ? index : NONE;
    }

    /** Index after the possibly qualified and constrained (`C auto`) type name at `start`. */
    #namedTypeEnd(start: number): number {
        let index = this.#text(start) === '::' ? start + 1 : start;
        while (this.#isName(index)) {
            index++;
            if (this.#text(index) === '<') {
                index = this.#closeAngle(index) + 1;
            }
            if (this.#text(index) !== '::') {
                break;
            }
            index++;
        }
        return index > start && this.#text(index) === 'auto' ? index + 1 : index;
    }

    /** Index of the `>` for the `<` at `open`, or `open` itself if it is a comparison. */
    #closeAngle(open: number): number {
        let level = 0;
        let index = open;
        while (this.#isInside(index)) {
            const symbol = this.#text(index);
            if (symbol === '<') {
                level++;
            } else if (symbol === '>' && --level === 0) {
                return index;
            } else if (symbol === ';' || symbol === '{' || symbol === '}' || symbol === ')') {
                return open;
            }
            index = symbol === '(' ? this.#skip(index) : index + 1;
        }
        return open;
    }

    /** Index after the token or bracket group at `index`. */
    #skip(index: number): number {
        let level = 0;
        let position = index;
        do {
            const symbol = this.#text(position++);
            if (symbol === '(' || symbol === '[' || symbol === '{') {
                level++;
            } else if (symbol === ')' || symbol === ']' || symbol === '}') {
                level--;
            }
        } while (level > 0 && this.#isInside(position));
        return position;
    }
}
