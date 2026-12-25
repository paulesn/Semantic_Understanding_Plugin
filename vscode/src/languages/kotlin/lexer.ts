import type { OffsetRange } from '../../core/lang/languageSupport.ts';

/** `label` covers the name and the `@` in `outer@`, `return@forEach`, and `this@Activity`. */
export type TokenType = 'identifier' | 'label' | 'string' | 'other';

/** Token of Kotlin code. Strings with templates consist of several tokens. */
export interface Token extends OffsetRange {
    readonly type: TokenType;
    readonly text: string;
    /** Whether a line break lies between this token and the one before. */
    readonly startsLine: boolean;
    /** Index of the matching bracket. */
    partner: number | undefined;
}

/** Tokens and comments of a Kotlin file. */
export interface LexedKotlin {
    /** The source, followed by the closing braces it lacks. */
    readonly text: string;
    readonly tokens: readonly Token[];
    readonly comments: readonly OffsetRange[];
    /** Prefixes of multi-dollar strings, i.e. the `$$` of `$$"costs $5"`, with the literal they belong to. */
    readonly dollarStrings: readonly { readonly prefix: OffsetRange; readonly content: OffsetRange }[];
}

const CLOSING: Readonly<Record<string, string>> = { '(': ')', '[': ']', '{': '}' };

/** Everything but strings, comments, and brackets. */
const WORD = /[\p{L}\p{Nl}_][\p{L}\p{Nl}\p{Nd}_]*|`[^`\n]*`/uy;
const NUMBER = /\d[\w]*(?:\.\d\w*)?/y;
const CHARACTER = /'(?:\\[^\n][^'\n]{0,8}|[^'\\\n]{1,2})'/y;
const OPERATOR = /->|\?(?=::)|\?\.|\?:|::|!!|\.\.<?|&&|\|\||[=!]==?|[<>+\-*/%]=|\+\+|--|./suy;
const DOLLARS = /\$+(?=")/y;

/** An open string literal, or the code within its `${...}`. */
interface StringState {
    readonly delimiter: string;
    /** Number of `$` starting a template. */
    readonly dollars: number;
    readonly start: number;
    readonly prefix: OffsetRange | undefined;
}

/**
 * Splits Kotlin source text into tokens. Unterminated literals and unbalanced brackets are tolerated. If braces are missing,
 * the indentation tells which of the others belong together, and those that are still open at the end are closed there.
 */
export function lexKotlin(source: string): LexedKotlin {
    const lexed = lex(source, false);
    return lexed.isBalanced ? lexed : lex(source + lex(source, true).unclosed, true);
}

function lex(text: string, usesIndentation: boolean): LexedKotlin & { readonly unclosed: string; readonly isBalanced: boolean } {
    const tokens: Token[] = [];
    const comments: OffsetRange[] = [];
    const dollarStrings: LexedKotlin['dollarStrings'][number][] = [];
    /** Indexes of the brackets that are still open. */
    const open: number[] = [];
    /** Strings interrupted by a template, by the index of the brace opening it. */
    const templates = new Map<number, StringState>();
    let position = 0;
    let startsLine = true;
    let hasSurplus = false;
    /** What an unterminated comment or raw string at the end of the text lacks. */
    let terminator = '';

    const add = (type: TokenType, end: number): void => {
        tokens.push({ type, text: text.slice(position, end), start: position, end, startsLine, partner: undefined });
        position = end;
        startsLine = false;
    };
    const matchEnd = (pattern: RegExp): number | undefined => {
        pattern.lastIndex = position;
        return pattern.test(text) ? pattern.lastIndex : undefined;
    };
    /** Reads up to the end of the string or its next template. */
    const readString = (state: StringState): void => {
        const { delimiter, dollars } = state;
        const templateStart = `${'$'.repeat(dollars)}{`;
        const isRaw = delimiter.length > 1;
        let end = position;
        while (end < text.length) {
            if (text.startsWith(delimiter, end)) {
                end += delimiter.length;
                // `""""` ends with a quote that is part of the string
                while (isRaw && text[end] === '"') {
                    end++;
                }
                break;
            }
            if (text.startsWith(templateStart, end)) {
                end += dollars;
                add('string', end);
                open.push(tokens.length);
                templates.set(tokens.length, state);
                add('other', end + 1);
                return;
            }
            if (!isRaw && text[end] === '\n') {
                break;
            }
            end += !isRaw && text[end] === '\\' && text[end + 1] !== '\n' ? 2 : 1;
        }
        if (isRaw && end >= text.length && !text.endsWith(delimiter)) {
            terminator = delimiter;
        }
        end = Math.min(end, text.length);
        if (state.prefix !== undefined) {
            dollarStrings.push({ prefix: state.prefix, content: { start: state.start, end } });
        }
        add('string', end);
    };

    /** Column of the first token of the statement that the token at `index` belongs to, as far as brackets tell. */
    const indentOf = (index: number): number => {
        let i = index;
        for (let token = tokens[i]; token !== undefined && i > 0; token = tokens[i]) {
            if (token.partner !== undefined && token.partner < i) {
                i = token.partner;
            } else if (token.startsLine) {
                break;
            } else {
                i--;
            }
        }
        const start = tokens[i]?.start ?? 0;
        return start - (text.lastIndexOf('\n', start - 1) + 1);
    };
    /** Position among the open brackets of the brace that the one at `index` closes, or -1 if it is surplus. */
    const findByIndentation = (index: number): number => {
        const indent = indentOf(index);
        const isBrace = (opener: number): boolean => tokens[opener]?.text === '{';
        const aligned = open.findLastIndex((opener) => isBrace(opener) && indentOf(opener) === indent);
        const last = open.findLastIndex(isBrace);
        return aligned < 0 && indentOf(open[last] ?? 0) > indent ? last : aligned;
    };

    if (text.startsWith('#!')) {
        const lineEnd = text.indexOf('\n');
        position = lineEnd < 0 ? text.length : lineEnd;
        comments.push({ start: 0, end: position });
    }
    while (position < text.length) {
        const char = text.charAt(position);
        if (char === '\n') {
            startsLine = true;
            position++;
        } else if (char === ' ' || char === '\t' || char === '\f' || char === '\v') {
            position++;
        } else if (text.startsWith('//', position) || text.startsWith('/*', position)) {
            const { end, depth } = commentEnd(text, position);
            terminator = '*/'.repeat(depth);
            comments.push({ start: position, end });
            position = end;
        } else if (char === '"' || matchEnd(DOLLARS) !== undefined) {
            const quote = matchEnd(DOLLARS) ?? position;
            const prefix = quote > position ? { start: position, end: quote } : undefined;
            const delimiter = text.startsWith('"""', quote) ? '"""' : '"';
            const literal = { delimiter, dollars: Math.max(quote - position, 1), start: quote, prefix };
            add('string', quote + delimiter.length);
            readString(literal);
        } else if (matchEnd(WORD) !== undefined) {
            const end = matchEnd(WORD) ?? position + 1;
            const isLabel = text[end] === '@';
            add(isLabel ? 'label' : 'identifier', isLabel ? end + 1 : end);
        } else {
            const end = matchEnd(NUMBER) ?? matchEnd(CHARACTER) ?? matchEnd(OPERATOR) ?? position + 1;
            const index = tokens.length;
            add('other', end);
            if (char in CLOSING) {
                open.push(index);
            } else if (char === ')' || char === ']' || char === '}') {
                const isBrace = char === '}';
                const partner =
                    isBrace && usesIndentation && tokens[index]?.startsLine === true
                        ? findByIndentation(index)
                        : open.findLastIndex((candidate) => CLOSING[tokens[candidate]?.text ?? ''] === char);
                hasSurplus ||= partner < 0 && isBrace;
                const [opener] = partner < 0 ? [] : open.splice(partner);
                const opening = opener === undefined ? undefined : tokens[opener];
                const closing = tokens[index];
                if (opener !== undefined && opening !== undefined && closing !== undefined) {
                    opening.partner = index;
                    closing.partner = opener;
                    const interrupted = templates.get(opener);
                    if (interrupted !== undefined) {
                        readString(interrupted);
                    }
                }
            }
        }
    }
    const braces = open.map((index) => (tokens[index]?.text === '{' ? '\n}' : '')).join('');
    const unclosed = braces === '' ? '' : terminator + braces;
    return { text, tokens, comments, dollarStrings, unclosed, isBalanced: unclosed === '' && !hasSurplus };
}

/** End of the comment starting at `start`, and how many block comments, which may be nested, are not closed until there. */
function commentEnd(text: string, start: number): { readonly end: number; readonly depth: number } {
    if (text[start + 1] === '/') {
        const lineEnd = text.indexOf('\n', start);
        return { end: lineEnd < 0 ? text.length : lineEnd, depth: 0 };
    }
    const delimiter = /\/\*|\*\//g;
    delimiter.lastIndex = start;
    let depth = 0;
    for (let match = delimiter.exec(text); match !== null; match = delimiter.exec(text)) {
        depth += match[0] === '/*' ? 1 : -1;
        if (depth === 0) {
            return { end: delimiter.lastIndex, depth };
        }
    }
    return { end: text.length, depth };
}
