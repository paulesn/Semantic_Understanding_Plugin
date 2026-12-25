import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { isIdentifierPart } from '../text.ts';

/** What a position in source text belongs to. */
export type LexicalRole = 'CODE' | 'COMMENT' | 'STRING';

interface Span {
    readonly start: number;
    readonly end: number;
    readonly role: LexicalRole;
}

/**
 * Classifies every offset of a source text as code, comment, or string literal, using nothing but a `CommentSyntax`.
 * Expressions interpolated into strings are code.
 */
export class LexicalMap {
    readonly #spans: readonly Span[];

    constructor(text: string, syntax: CommentSyntax) {
        const scanner = new Scanner(text, syntax);
        scanner.scanCode(0, false);
        this.#spans = scanner.spans;
    }

    /** Role of the character at `offset`. */
    roleAt(offset: number): LexicalRole {
        let low = 0;
        let high = this.#spans.length;
        while (low < high) {
            const middle = (low + high) >> 1;
            if ((this.#spans[middle]?.end ?? 0) <= offset) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        const span = this.#spans[low];
        return span !== undefined && span.start <= offset ? span.role : 'CODE';
    }
}

const RUST_RAW_PREFIXES = ['', 'b', 'c'];
const CPP_RAW_PREFIXES = ['', 'L', 'u', 'U', 'u8'];

class Scanner {
    /** Comments and strings in source order. */
    readonly spans: Span[] = [];
    readonly #text: string;
    readonly #lineCommentPrefixes: readonly string[];
    readonly #hasBlockComments: boolean;
    readonly #hasNestedComments: boolean;
    readonly #singleQuotedStrings: boolean;
    readonly #multiLineDelimiters: readonly string[];
    /**
     * Rust and C++ have no dedicated multi-line delimiter: their `"..."` literals may span lines, they have raw string
     * prefixes, and they do not interpolate `${...}`.
     */
    readonly #isSystemsSyntax: boolean;

    constructor(text: string, syntax: CommentSyntax) {
        this.#text = text;
        this.#lineCommentPrefixes = [syntax, ...syntax.alternates]
            .filter((candidate) => candidate.lineSuffix === '')
            .map((candidate) => candidate.linePrefix);
        this.#hasBlockComments = syntax.linePrefix === '//';
        this.#hasNestedComments = syntax.nestedBlockComments;
        this.#singleQuotedStrings = syntax.singleQuotedStrings;
        this.#multiLineDelimiters = [...syntax.multiLineStringDelimiters].sort((a, b) => b.length - a.length);
        this.#isSystemsSyntax = this.#hasBlockComments && this.#multiLineDelimiters.length === 0;
    }

    /**
     * Scans code from `start` to the end of the text or, when `insideInterpolation`, to the `}` closing a `${...}` inside
     * of a string. Returns the offset where scanning stopped.
     */
    scanCode(start: number, insideInterpolation: boolean): number {
        const text = this.#text;
        let braceDepth = 0;
        let i = start;
        while (i < text.length) {
            const literalEnd = this.#scanComment(i) ?? this.#scanString(i);
            if (literalEnd !== undefined) {
                i = literalEnd;
                continue;
            }
            if (text[i] === '{') {
                braceDepth++;
            } else if (text[i] === '}') {
                if (insideInterpolation && braceDepth === 0) {
                    return i;
                }
                braceDepth--;
            }
            i++;
        }
        return i;
    }

    #scanComment(start: number): number | undefined {
        if (this.#lineCommentPrefixes.some((prefix) => this.#text.startsWith(prefix, start))) {
            return this.#add(start, this.#lineEnd(start), 'COMMENT');
        }
        if (this.#hasBlockComments && this.#text.startsWith('/*', start)) {
            return this.#add(start, this.#blockCommentEnd(start), 'COMMENT');
        }
        return undefined;
    }

    #blockCommentEnd(start: number): number {
        let openComments = 1;
        let i = start + 2;
        while (i < this.#text.length && openComments > 0) {
            if (this.#text.startsWith('*/', i)) {
                openComments--;
                i += 2;
            } else if (this.#hasNestedComments && this.#text.startsWith('/*', i)) {
                openComments++;
                i += 2;
            } else {
                i++;
            }
        }
        return i;
    }

    #scanString(start: number): number | undefined {
        const delimiter = this.#multiLineDelimiters.find((candidate) => this.#text.startsWith(candidate, start));
        if (delimiter !== undefined) {
            return this.#scanDelimited(start, delimiter, true);
        }
        switch (this.#text[start]) {
            case '"':
                return this.#scanDelimited(start, '"', this.#isSystemsSyntax);
            case "'":
                return this.#singleQuotedStrings ? this.#scanDelimited(start, "'", false) : this.#scanCharLiteral(start);
            case 'r':
            case 'R':
                return this.#isSystemsSyntax ? this.#scanRawString(start) : undefined;
            default:
                return undefined;
        }
    }

    #scanDelimited(start: number, delimiter: string, spansLines: boolean): number {
        const text = this.#text;
        let segmentStart = start;
        let i = start + delimiter.length;
        while (i < text.length) {
            if (text[i] === '\\') {
                i += 2;
            } else if (text.startsWith(delimiter, i)) {
                return this.#add(segmentStart, i + delimiter.length, 'STRING');
            } else if (text[i] === '\n' && !spansLines) {
                // An unterminated literal must not swallow the rest of the file while it is being typed
                break;
            } else if (this.#startsInterpolation(i, spansLines)) {
                this.#add(segmentStart, i + 2, 'STRING');
                i = this.scanCode(i + 2, true);
                segmentStart = i;
            } else {
                i++;
            }
        }
        return this.#add(segmentStart, Math.min(i, text.length), 'STRING');
    }

    #startsInterpolation(offset: number, spansLines: boolean): boolean {
        if (this.#isSystemsSyntax || !this.#text.startsWith('${', offset)) {
            return false;
        }
        const close = this.#text.indexOf('}', offset);
        return close >= 0 && (spansLines || close < this.#lineEnd(offset));
    }

    /** Skips `'x'` and `'\n'` but neither Rust lifetimes (`'a`) nor C++ digit separators (`1'000`). */
    #scanCharLiteral(start: number): number | undefined {
        const text = this.#text;
        const isEscape = text[start + 1] === '\\';
        const close = isEscape ? text.indexOf("'", start + 3) : start + 2;
        return close >= 0 && text[close] === "'" && close <= this.#lineEnd(start) ? this.#add(start, close + 1, 'STRING') : undefined;
    }

    /** Scans Rust `r#"..."#` (optionally `br`/`cr`) and C++ `R"tag(...)tag"` (optionally encoding-prefixed). */
    #scanRawString(start: number): number | undefined {
        const text = this.#text;
        let wordStart = start;
        while (wordStart > 0 && isIdentifierPart(text.charAt(wordStart - 1))) {
            wordStart--;
        }
        const prefix = text.slice(wordStart, start);
        if (text[start] === 'r') {
            let quote = start + 1;
            while (text[quote] === '#') {
                quote++;
            }
            const terminator = `"${'#'.repeat(quote - start - 1)}`;
            return RUST_RAW_PREFIXES.includes(prefix) && text[quote] === '"'
                ? this.#add(start, this.#endOf(terminator, quote + 1), 'STRING')
                : undefined;
        }
        const quote = start + 1;
        const paren = text.indexOf('(', quote);
        if (!CPP_RAW_PREFIXES.includes(prefix) || text[quote] !== '"' || paren < 0 || paren > this.#lineEnd(start)) {
            return undefined;
        }
        return this.#add(start, this.#endOf(`)${text.slice(quote + 1, paren)}"`, quote + 1), 'STRING');
    }

    #add(start: number, end: number, role: LexicalRole): number {
        if (end > start) {
            this.spans.push({ start, end, role });
        }
        return end;
    }

    #lineEnd(offset: number): number {
        const end = this.#text.indexOf('\n', offset);
        return end < 0 ? this.#text.length : end;
    }

    /** Offset behind the next `terminator` at or after `from`, or the end of the text. */
    #endOf(terminator: string, from: number): number {
        const index = this.#text.indexOf(terminator, from);
        return index < 0 ? this.#text.length : index + terminator.length;
    }
}
