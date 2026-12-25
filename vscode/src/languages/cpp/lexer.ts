import { collapseWhitespace, isIdentifierPart, trim } from '../../core/text.ts';
import type { Directive, SourceComment, Token, TokenStream, TokenType } from './tokens.ts';

/** `>>` is left out on purpose: two `>` tokens close nested template argument lists. */
const PUNCTUATORS = [
    ...['...', '<=>', '<<=', '->*'],
    ...['::', '->', '++', '--', '<<', '<=', '>=', '==', '!=', '&&', '||'],
    ...['+=', '-=', '*=', '/=', '%=', '&=', '|=', '^=', '##'],
];
const SINGLE_PUNCTUATORS = '(){}[];,~?';
const RAW_STRING_PREFIXES: ReadonlySet<string> = new Set(['R', 'LR', 'uR', 'UR', 'u8R']);
const LITERAL_PREFIXES: ReadonlySet<string> = new Set(['L', 'u', 'U', 'u8']);
const MAX_RAW_DELIMITER_LENGTH = 16;
const NONE = -1;

/**
 * Splits C and C++ source into tokens, comments, and preprocessor directives.
 *
 * Handles raw strings (`R"x(...)x"`), literal prefixes and suffixes, digit separators (`1'000`), and line continuations.
 * Never fails: unterminated literals end at the end of their line, and unknown characters become single-character
 * punctuators.
 */
export function tokenize(text: string): TokenStream {
    return new Scanner(text, { start: 0, end: text.length, line: 0 }, true).run();
}

/** Tokenizes the inside of `directive`, e.g. to find the identifiers used by a macro. */
export function tokenizeDirective(text: string, directive: Directive): readonly Token[] {
    return new Scanner(text, directive, false).run().tokens;
}

function isDigit(char: string): boolean {
    return (char >= '0' && char <= '9') || (char > '\x7f' && /^\p{Nd}$/u.test(char));
}

function isIdentifierStart(char: string): boolean {
    return isIdentifierPart(char) && !isDigit(char);
}

function isSpace(char: string): boolean {
    return char !== '' && (char <= ' ' || char === '\u00a0' || char === '\ufeff');
}

class Scanner {
    readonly #text: string;
    readonly #end: number;
    readonly #readsDirectives: boolean;
    readonly #tokens: Token[] = [];
    readonly #comments: SourceComment[] = [];
    readonly #directives: Directive[] = [];
    #position: number;
    #line: number;
    #isAtLineStart = true;

    constructor(text: string, range: { readonly start: number; readonly end: number; readonly line: number }, readsDirectives: boolean) {
        this.#text = text;
        this.#position = range.start;
        this.#end = range.end;
        this.#line = range.line;
        this.#readsDirectives = readsDirectives;
    }

    run(): TokenStream {
        while (this.#position < this.#end) {
            const char = this.#text.charAt(this.#position);
            if (char === '\n') {
                this.#line++;
                this.#position++;
                this.#isAtLineStart = true;
            } else if (isSpace(char)) {
                this.#position++;
            } else if (this.#spliceLength(this.#position) > 0) {
                this.#skipSplice();
            } else if (char === '/' && this.#charAt(this.#position + 1) === '/') {
                this.#lineComment();
            } else if (char === '/' && this.#charAt(this.#position + 1) === '*') {
                this.#blockComment();
            } else if (char === '#' && this.#isAtLineStart && this.#readsDirectives) {
                this.#directive();
            } else {
                this.#isAtLineStart = false;
                this.#token(char);
            }
        }
        return { tokens: this.#tokens, comments: this.#comments, directives: this.#directives };
    }

    /** The character at `index`, or an empty string behind the end. */
    #charAt(index: number): string {
        return index < this.#end ? this.#text.charAt(index) : '';
    }

    /** Length of the backslash-newline sequence at `index`, or 0. */
    #spliceLength(index: number): number {
        if (this.#charAt(index) !== '\\') {
            return 0;
        }
        if (this.#charAt(index + 1) === '\n') {
            return 2;
        }
        return this.#charAt(index + 1) === '\r' && this.#charAt(index + 2) === '\n' ? 3 : 0;
    }

    #skipSplice(): void {
        this.#position += this.#spliceLength(this.#position);
        this.#line++;
    }

    #countLines(from: number, to: number): void {
        for (let index = from; index < to; index++) {
            if (this.#text.charAt(index) === '\n') {
                this.#line++;
            }
        }
    }

    #lineComment(): void {
        const start = this.#position;
        const startLine = this.#line;
        while (this.#position < this.#end && this.#text.charAt(this.#position) !== '\n') {
            if (this.#spliceLength(this.#position) > 0) {
                this.#skipSplice();
            } else {
                this.#position++;
            }
        }
        const isCarriageReturn = this.#text.charAt(this.#position - 1) === '\r';
        this.#addComment(start, startLine, isCarriageReturn ? this.#position - 1 : this.#position);
    }

    #blockComment(): void {
        const start = this.#position;
        const startLine = this.#line;
        const close = this.#text.indexOf('*/', start + 2);
        const end = close < 0 || close + 2 > this.#end ? this.#end : close + 2;
        this.#countLines(start, end);
        this.#position = end;
        this.#addComment(start, startLine, end);
    }

    #addComment(start: number, startLine: number, end: number): void {
        this.#comments.push({
            text: this.#text.slice(start, end),
            start,
            line: startLine,
            endLine: this.#line,
            ownsLines: this.#isBlankBefore(start) && this.#isBlankAfter(end),
        });
    }

    #isBlankBefore(offset: number): boolean {
        let index = offset - 1;
        while (index >= 0 && this.#text.charAt(index) !== '\n') {
            if (!isSpace(this.#text.charAt(index--))) {
                return false;
            }
        }
        return true;
    }

    #isBlankAfter(offset: number): boolean {
        let index = offset;
        while (index < this.#text.length && this.#text.charAt(index) !== '\n') {
            if (!isSpace(this.#text.charAt(index++))) {
                return false;
            }
        }
        return true;
    }

    #directive(): void {
        const start = this.#position++;
        const startLine = this.#line;
        let content = '';
        let end = this.#position;
        while (this.#position < this.#end && this.#text.charAt(this.#position) !== '\n') {
            const char = this.#text.charAt(this.#position);
            if (char === '/' && this.#charAt(this.#position + 1) === '/') {
                this.#lineComment();
            } else if (char === '/' && this.#charAt(this.#position + 1) === '*') {
                this.#blockComment();
                content += ' ';
            } else if (this.#spliceLength(this.#position) > 0) {
                this.#skipSplice();
                content += ' ';
            } else {
                const literalEnd = char === '"' || char === "'" ? this.#closingQuote(this.#position) : NONE;
                const chunkEnd = literalEnd === NONE ? this.#position + 1 : literalEnd;
                content += this.#text.slice(this.#position, chunkEnd);
                this.#countLines(this.#position, chunkEnd);
                this.#position = chunkEnd;
                if (!isSpace(char)) {
                    end = chunkEnd;
                }
            }
        }
        const words = trim(content);
        let nameEnd = 0;
        while (nameEnd < words.length && isIdentifierPart(words.charAt(nameEnd))) {
            nameEnd++;
        }
        this.#directives.push({
            name: words.slice(0, nameEnd),
            argument: collapseWhitespace(trim(words.slice(nameEnd))),
            start,
            end,
            line: startLine,
            endLine: this.#line,
            tokenIndex: this.#tokens.length,
        });
    }

    #token(first: string): void {
        const start = this.#position;
        if (isIdentifierStart(first)) {
            this.#identifier();
        } else if (isDigit(first) || (first === '.' && isDigit(this.#charAt(start + 1)))) {
            this.#number();
        } else if (first === '"') {
            this.#literal(start, 'STRING');
        } else if (first === "'" && this.#closingQuote(start) !== NONE) {
            this.#literal(start, 'CHAR');
        } else if (SINGLE_PUNCTUATORS.includes(first)) {
            this.#add('PUNCTUATOR', first, start);
        } else {
            const symbol = PUNCTUATORS.find((it) => this.#text.startsWith(it, start) && start + it.length <= this.#end);
            this.#add('PUNCTUATOR', symbol ?? first, start);
        }
    }

    #identifier(): void {
        const start = this.#position;
        const end = this.#identifierEnd(start + 1);
        const word = this.#text.slice(start, end);
        const quote = this.#charAt(end);
        if (quote === '"' && RAW_STRING_PREFIXES.has(word) && this.#rawString(start, end)) {
            return;
        }
        if (quote === '"' && (LITERAL_PREFIXES.has(word) || RAW_STRING_PREFIXES.has(word))) {
            this.#position = end;
            this.#literal(start, 'STRING');
        } else if (quote === "'" && LITERAL_PREFIXES.has(word) && this.#closingQuote(end) !== NONE) {
            this.#position = end;
            this.#literal(start, 'CHAR');
        } else {
            this.#add('IDENTIFIER', word, start);
        }
    }

    /** Offset after the identifier characters at `from`. */
    #identifierEnd(from: number): number {
        let index = from;
        while (index < this.#end && isIdentifierPart(this.#text.charAt(index))) {
            index++;
        }
        return index;
    }

    #number(): void {
        const start = this.#position;
        const isHexadecimal = /^0x/i.test(this.#text.slice(start, start + 2));
        let index = start + 1;
        while (index < this.#end) {
            const char = this.#text.charAt(index);
            const previous = this.#text.charAt(index - 1);
            // `0xE+1` is an addition: only hexadecimal floats take a sign, after `p`
            const isExponent = 'pP'.includes(previous) || (!isHexadecimal && 'eE'.includes(previous));
            const isExponentSign = (char === '+' || char === '-') && isExponent;
            const isSeparator = char === "'" && isIdentifierPart(this.#charAt(index + 1));
            if (!isIdentifierPart(char) && char !== '.' && !isExponentSign && !isSeparator) {
                break;
            }
            index++;
        }
        this.#add('NUMBER', this.#text.slice(start, index), start);
    }

    /** Offset after the quote closing the literal opened at `open` on the same logical line, or `NONE`. */
    #closingQuote(open: number): number {
        const quote = this.#text.charAt(open);
        let index = open + 1;
        while (index < this.#end) {
            const char = this.#text.charAt(index);
            if (char === '\\') {
                index += Math.max(2, this.#spliceLength(index));
            } else if (char === '\n') {
                return NONE;
            } else if (char === quote) {
                return index + 1;
            } else {
                index++;
            }
        }
        return NONE;
    }

    /** Reads the quoted literal at the current position, whose prefix begins at `start`, and any user-defined suffix. */
    #literal(start: number, type: TokenType): void {
        const open = this.#position;
        const close = this.#closingQuote(open);
        let end: number;
        if (close === NONE) {
            const lineBreak = this.#text.indexOf('\n', open);
            end = lineBreak < 0 ? this.#end : Math.min(lineBreak, this.#end);
        } else {
            end = this.#identifierEnd(close);
        }
        this.#addMultiLine(type, start, end);
    }

    /** Reads the raw string whose opening quote is at `quote`. Returns `false` if it is malformed or unterminated. */
    #rawString(start: number, quote: number): boolean {
        let open = quote + 1;
        while (open < this.#end && this.#text.charAt(open) !== '(') {
            if (' )\\"\t\r\n'.includes(this.#text.charAt(open)) || open - quote > MAX_RAW_DELIMITER_LENGTH) {
                return false;
            }
            open++;
        }
        const terminator = `)${this.#text.slice(quote + 1, Math.min(open, this.#end))}"`;
        const close = this.#text.indexOf(terminator, open);
        if (close < 0 || close + terminator.length > this.#end) {
            return false;
        }
        this.#addMultiLine('STRING', start, this.#identifierEnd(close + terminator.length));
        return true;
    }

    #addMultiLine(type: TokenType, start: number, end: number): void {
        const line = this.#line;
        this.#countLines(start, end);
        this.#tokens.push({ type, text: this.#text.slice(start, end), start, end, line, endLine: this.#line });
        this.#position = end;
    }

    #add(type: TokenType, text: string, start: number): void {
        const end = start + text.length;
        this.#tokens.push({ type, text, start, end, line: this.#line, endLine: this.#line });
        this.#position = end;
    }
}
