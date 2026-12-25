import { collapseWhitespace } from '../../core/text.ts';

/** Lexical category of a token. Keywords are identifiers; the parser tells them apart by their text. */
export type TokenType = 'IDENTIFIER' | 'NUMBER' | 'STRING' | 'CHAR' | 'PUNCTUATOR';

/** A piece of C++ code outside of comments and preprocessor directives. */
export interface Token {
    readonly type: TokenType;
    /** Source text, including quotes and prefixes of literals. */
    readonly text: string;
    readonly start: number;
    /** Offset after the last character. */
    readonly end: number;
    /** 0-based line of `start`. */
    readonly line: number;
    /** 0-based line of the last character; differs from `line` for multi-line literals only. */
    readonly endLine: number;
}

/** Half-open range of token indices. */
export interface TokenRange {
    readonly start: number;
    readonly end: number;
}

/** A line or block comment. */
export interface SourceComment {
    readonly text: string;
    readonly start: number;
    readonly line: number;
    readonly endLine: number;
    /** Whether nothing but white space shares the comment's first and last line. */
    readonly ownsLines: boolean;
}

/** A preprocessor directive with its continuation lines. */
export interface Directive {
    /** Directive name without the `#`, e.g. `ifdef`. */
    readonly name: string;
    /** Rest of the directive without comments, white space collapsed. */
    readonly argument: string;
    readonly start: number;
    readonly end: number;
    readonly line: number;
    readonly endLine: number;
    /** Number of code tokens located before the directive. */
    readonly tokenIndex: number;
}

/** Lexical structure of one file: code, comments, and preprocessor directives, each in source order. */
export interface TokenStream {
    readonly tokens: readonly Token[];
    readonly comments: readonly SourceComment[];
    readonly directives: readonly Directive[];
}

/** Words that cannot name a function, type, or variable. */
export const CPP_KEYWORDS: ReadonlySet<string> = new Set([
    ...['alignas', 'alignof', 'asm', '__asm', '__asm__', 'auto', 'bool', 'break', 'case', 'catch', 'char', 'char8_t'],
    ...['char16_t', 'char32_t', 'class', 'co_await', 'co_return', 'co_yield', 'concept', 'const', 'const_cast'],
    ...['consteval', 'constexpr', 'constinit', 'continue', 'decltype', 'default', 'delete', 'do', 'double'],
    ...['dynamic_cast', 'else', 'enum', 'explicit', 'export', 'extern', 'false', 'float', 'for', 'friend', 'goto', 'if'],
    ...['inline', 'int', 'long', 'mutable', 'namespace', 'new', 'noexcept', 'nullptr', 'operator', 'private'],
    ...['protected', 'public', 'register', 'reinterpret_cast', 'requires', 'return', 'short', 'signed', 'sizeof'],
    ...['static', 'static_assert', 'static_cast', 'struct', 'switch', 'template', 'this', 'thread_local', 'throw'],
    ...['true', 'try', 'typedef', 'typeid', 'typename', 'typeof', '__typeof__', 'union', 'unsigned', 'using', 'virtual'],
    ...['void', 'volatile', 'wchar_t', 'while', '__attribute__', '__declspec', '_Alignas', '_Atomic'],
]);

const HUGGING_OPENERS: ReadonlySet<string> = new Set(['(', '[', '::']);
const HUGGING_CLOSERS: ReadonlySet<string> = new Set([')', ']', ',']);

/**
 * Joins `tokens` into a single line of source without comments: gaps become one space, except for line breaks right
 * inside of brackets, after `::`, and before commas, so that wrapped declarations read as if written on one line.
 *
 * Stops once `maxLength` characters are reached, which keeps labels of long statements cheap.
 */
export function joinTokens(tokens: readonly Token[], maxLength = Number.POSITIVE_INFINITY): string {
    let result = '';
    let openAngles = 0;
    let previous: Token | undefined;
    for (const token of tokens) {
        if (previous !== undefined && token.start > previous.end) {
            const isWrapped = token.line > previous.endLine;
            const hugsNeighbour =
                HUGGING_OPENERS.has(previous.text) ||
                HUGGING_CLOSERS.has(token.text) ||
                (openAngles > 0 && (previous.text === '<' || token.text === '>'));
            if (!isWrapped || !hugsNeighbour) {
                result += ' ';
            }
        }
        if (token.text === '<' && (previous === undefined || previous.text === 'template' || previous.end === token.start)) {
            openAngles++;
        } else if (token.text === '>' && openAngles > 0) {
            openAngles--;
        }
        result += token.endLine > token.line ? collapseWhitespace(token.text) : token.text;
        if (result.length >= maxLength) {
            break;
        }
        previous = token;
    }
    return result;
}
