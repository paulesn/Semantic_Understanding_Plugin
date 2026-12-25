import { isBlank, isIdentifierPart, isWhitespace, trimEnd, trimStart } from '../text.ts';
import { type CommentSyntax, JSX_STYLE } from './commentSyntax.ts';

/**
 * What the boundary between two source lines is nested in: ordinary code (including the code inside of a template
 * literal's `${...}`), a string literal spanning several lines, or a block comment spanning several lines.
 */
export type LineContext = 'CODE' | 'STRING' | 'BLOCK_COMMENT';

/** Lexical facts about one source line. */
export interface ScannedLine {
    /** Context the line begins in; anything but `CODE` means its leading text is not code. */
    readonly start: LineContext;
    /** Context the line ends in, i.e. where the next line begins. */
    readonly end: LineContext;
    /** 0-based column of the line comment running to the end of the line. */
    readonly commentColumn?: number;
    /** Delimiters of that comment: the primary syntax or one of its alternates. */
    readonly commentSyntax?: CommentSyntax;
    /** The line with string literals and comments blanked out by spaces, keeping every column. */
    readonly code: string;
    /**
     * What each column belongs to, as one `ColumnKind` per UTF-16 code unit. Other than in `code`, code interpolated into a
     * literal counts as code, including the `${` and `}` around it.
     */
    readonly kinds: string;
}

/** Characters used in `ScannedLine.kinds`. */
export const ColumnKind = { CODE: 'c', LITERAL: 's', COMMENT: '/' } as const;

/** Syntax in effect at a line and column, for languages embedding several (`CommentSyntax.alternates`). */
export type SyntaxAt = (line: number, column: number) => CommentSyntax;

/** Unterminated literals tolerated per file before giving up on resynchronizing. */
const MAX_RECOVERIES = 8;

/**
 * Lightweight lexer locating line comments without being fooled by string literals, block comments, regular
 * expressions, lifetimes, or digit separators. It needs no grammar: everything it knows comes from a `CommentSyntax`.
 *
 * `lines` are consecutive lines of one file; multi-line literals carry over from line to line. A literal that is never
 * closed (typically while typing) does not swallow the rest of the file: scanning restarts as plain code on the line
 * after the one that opened it.
 *
 * @param syntaxAt Only consulted where a comment seems to start: `//` is text between JSX tags, and an empty comment in
 *   braces is an empty object outside of them. When omitted, every delimiter is accepted everywhere.
 */
export function scanLines(lines: readonly string[], syntax: CommentSyntax, syntaxAt?: SyntaxAt): ScannedLine[] {
    const result: ScannedLine[] = [];
    for (let recoveries = 0; ; recoveries++) {
        const lexer = new LineLexer(syntax, syntaxAt);
        for (const line of lines.slice(result.length)) {
            result.push(lexer.scan(line, result.length));
        }
        const openLine = lexer.openLine;
        if (openLine === undefined || recoveries === MAX_RECOVERIES) {
            return result;
        }
        result.length = openLine + 1;
        const opener = result.pop();
        if (opener !== undefined) {
            result.push({ ...opener, end: 'CODE' });
        }
    }
}

/** Scans a single line in isolation, without any state from preceding lines. */
export function scanLine(line: string, syntax: CommentSyntax): ScannedLine {
    return new LineLexer(syntax).scan(line, 0);
}

/**
 * Returns the source of the block comment starting with the first character of `firstLine` that is not white space, line by
 * line and without the code around it. A comment that is never closed extends to the last of the `lines`.
 */
export function blockCommentAt(lines: readonly string[], firstLine: number, syntax: CommentSyntax): string[] {
    const lexer = new LineLexer(syntax);
    const comment: string[] = [];
    for (let line = firstLine; line < lines.length; line++) {
        const text = lines[line] ?? '';
        const { end: context, kinds } = lexer.scan(text, line);
        const start = line === firstLine ? text.length - trimStart(text).length : 0;
        let end = start;
        while (kinds[end] === ColumnKind.COMMENT) {
            end++;
        }
        comment.push(text.slice(start, end));
        if (end < text.length || context !== 'BLOCK_COMMENT') {
            break;
        }
    }
    return comment;
}

interface BlockComment {
    readonly type: 'comment';
    readonly openLine: number;
    /** Number of comments to be closed: this one and those nested in it. */
    depth: number;
}

interface Literal {
    readonly type: 'literal';
    readonly openLine: number;
    readonly terminator: string;
    readonly escapes: boolean;
    readonly spansLines: boolean;
    /** Whether `${` switches back to code inside this literal. */
    readonly interpolation: boolean;
}

interface Interpolation {
    readonly type: 'interpolation';
    readonly openLine: number;
    readonly allowsComments: boolean;
    braceDepth: number;
}

type Frame = BlockComment | Literal | Interpolation;

const TRIPLE_QUOTE = '"""';

/** The longest escape is `'\u{10FFFF}'`. */
const MAX_CHAR_ESCAPE_LENGTH = 12;

/** Limit for the delimiter of a C++ raw string. */
const MAX_RAW_DELIMITER_LENGTH = 16;

const RUST_RAW_PREFIXES: ReadonlySet<string> = new Set(['r', 'br', 'cr']);
const CPP_RAW_PREFIXES: ReadonlySet<string> = new Set(['R', 'LR', 'uR', 'UR', 'u8R']);
const URL_SCHEMES = ['http:', 'https:', 'ws:', 'wss:', 'ftp:', 'file:'];

const IMPORT_KEYWORDS: ReadonlySet<string> = new Set(['from', 'import']);

/** Tokens after which a `/` starts a regular expression instead of dividing. */
const REGEX_PRECEDING_TOKENS: ReadonlySet<string> = new Set([
    ...['(', ',', '=', ':', '[', '!', '&', '|', '?', '{', '}', ';', '=>'],
    ...['return', 'typeof', 'case', 'in', 'of', 'do', 'else', 'void', 'delete', 'throw', 'await', 'yield'],
]);

function kindIn(frame: Frame | undefined): string {
    switch (frame?.type) {
        case 'comment':
            return ColumnKind.COMMENT;
        case 'literal':
            return ColumnKind.LITERAL;
        default:
            return ColumnKind.CODE;
    }
}

/** Stack-based lexer remembering which literals are still open at the end of each line. */
class LineLexer {
    readonly #syntax: CommentSyntax;
    readonly #commentSyntaxes: readonly CommentSyntax[];
    readonly #syntaxAt: SyntaxAt | undefined;
    readonly #isCStyle: boolean;
    readonly #isJavaScript: boolean;
    readonly #isJvm: boolean;
    readonly #isKotlin: boolean;
    /** Rust and C++: raw strings, and plain `"..."` literals that may contain line breaks. */
    readonly #isNative: boolean;
    readonly #frames: Frame[] = [];
    /** Last token before the current position, or `undefined` at the start of a line. */
    #previousToken: string | undefined;
    #consumedLiteral = false;
    /** Column up to which the last unsuccessful search for the end of a regular expression went. */
    #regexSearchEnd = 0;

    constructor(syntax: CommentSyntax, syntaxAt?: SyntaxAt) {
        this.#syntax = syntax;
        this.#commentSyntaxes = [syntax, ...syntax.alternates];
        // Languages with a single syntax have nothing to tell apart
        this.#syntaxAt = syntax.alternates.length > 0 ? syntaxAt : undefined;
        this.#isCStyle = syntax.linePrefix === '//' || syntax.linePrefix === JSX_STYLE.linePrefix;
        this.#isJavaScript = this.#isCStyle && syntax.singleQuotedStrings;
        this.#isJvm = this.#isCStyle && syntax.multiLineStringDelimiters.includes(TRIPLE_QUOTE);
        this.#isKotlin = this.#isJvm && !syntax.unicodeEscapes;
        this.#isNative = this.#isCStyle && !this.#isJavaScript && !this.#isJvm;
    }

    /** Line that opened the outermost construct still open, or `undefined` when the lexer is back in plain code. */
    get openLine(): number | undefined {
        return this.#frames[0]?.openLine;
    }

    get #context(): LineContext {
        switch (this.#frames.at(-1)?.type) {
            case 'literal':
                return 'STRING';
            case 'comment':
                return 'BLOCK_COMMENT';
            default:
                return 'CODE';
        }
    }

    scan(line: string, lineIndex: number): ScannedLine {
        const start = this.#context;
        let code = '';
        let kinds = '';
        this.#previousToken = undefined;
        this.#regexSearchEnd = 0;

        let i = 0;
        while (i < line.length) {
            const outer = this.#frames.at(-1);
            const depth = this.#frames.length;
            const commentSyntax = this.#lineCommentAt(line, lineIndex, i);
            if (commentSyntax !== undefined) {
                code += ' '.repeat(line.length - i);
                kinds += ColumnKind.COMMENT.repeat(line.length - i);
                this.#closeSingleLineLiterals(line);
                return { start, end: this.#context, commentColumn: i, commentSyntax, code, kinds };
            }
            this.#consumedLiteral = false;
            const next = Math.min(this.#scanToken(line, i, lineIndex), line.length);
            const isCode = depth === 0 && !this.#consumedLiteral && this.#frames.length === 0;
            code += isCode ? line.slice(i, next) : ' '.repeat(next - i);
            // Opening and closing delimiters belong to what they delimit
            const frame = this.#frames.length > depth ? this.#frames.at(-1) : outer;
            kinds += (this.#consumedLiteral ? ColumnKind.LITERAL : kindIn(frame)).repeat(next - i);
            i = next;
        }

        this.#closeSingleLineLiterals(line);
        return { start, end: this.#context, code, kinds };
    }

    #scanToken(line: string, index: number, lineIndex: number): number {
        const frame = this.#frames.at(-1);
        switch (frame?.type) {
            case 'comment':
                return this.#scanBlockComment(line, index, frame);
            case 'literal':
                return this.#scanLiteral(line, index, lineIndex, frame);
            case 'interpolation':
                return this.#scanInterpolation(line, index, lineIndex, frame);
            default:
                return this.#scanCode(line, index, lineIndex);
        }
    }

    /**
     * Ends literals that cannot contain a line break, together with everything nested in them. The code inside of
     * `${...}` may be wrapped even then.
     */
    #closeSingleLineLiterals(line: string): void {
        if (this.#frames.at(-1)?.type === 'interpolation') {
            return;
        }
        const trailingBackslashes = line.length - trimEnd(line, '\\').length;
        if (trailingBackslashes % 2 === 1) {
            return;
        }
        // Only Kotlin has code in such literals, all of which is inside of the first one
        const index = this.#isKotlin ? 0 : this.#frames.length - 1;
        const frame = this.#frames[index];
        if (frame?.type === 'literal' && !frame.spansLines) {
            this.#frames.length = index;
        }
    }

    /** Syntax of the line comment starting at `index`, if any. */
    #lineCommentAt(line: string, lineIndex: number, index: number): CommentSyntax | undefined {
        const frame = this.#frames.at(-1);
        if (frame !== undefined && !(frame.type === 'interpolation' && frame.allowsComments)) {
            return undefined;
        }
        return this.#commentSyntaxes.find(
            (candidate) =>
                this.#opensLineComment(line, index, candidate) &&
                (this.#syntaxAt === undefined || this.#syntaxAt(lineIndex, index).linePrefix === candidate.linePrefix),
        );
    }

    #opensLineComment(line: string, index: number, candidate: CommentSyntax): boolean {
        if (!line.startsWith(candidate.linePrefix, index)) {
            return false;
        }
        if (candidate.lineSuffix === '') {
            return !this.#isUrlScheme(line, index);
        }
        // A delimited comment only counts as a line comment when nothing follows it
        const close = line.indexOf('*/', index + candidate.linePrefix.length);
        if (close < 0 || !line.startsWith(candidate.lineSuffix, close)) {
            return false;
        }
        let end = close + candidate.lineSuffix.length;
        while (isWhitespace(line.charAt(end))) {
            end++;
        }
        return end === line.length;
    }

    /** `https://` outside of a string literal, e.g. in JSX text. */
    #isUrlScheme(line: string, index: number): boolean {
        return (
            this.#syntax.linePrefix === '//' &&
            URL_SCHEMES.some((scheme) => index >= scheme.length && line.startsWith(scheme, index - scheme.length))
        );
    }

    #scanBlockComment(line: string, index: number, comment: BlockComment): number {
        let i = index;
        while (i < line.length) {
            if (line.startsWith('*/', i)) {
                comment.depth--;
                i += 2;
            } else if (this.#syntax.nestedBlockComments && line.startsWith('/*', i)) {
                comment.depth++;
                i += 2;
            } else {
                i++;
            }
            if (comment.depth === 0) {
                this.#frames.pop();
                break;
            }
        }
        return i;
    }

    #scanLiteral(line: string, index: number, lineIndex: number, literal: Literal): number {
        if (literal.escapes && line[index] === '\\') {
            return index + 2;
        }
        if (line.startsWith(literal.terminator, index)) {
            this.#frames.pop();
            this.#previousToken = literal.terminator;
            let end = index + literal.terminator.length;
            if (this.#isJvm && literal.terminator === TRIPLE_QUOTE) {
                // Kotlin: extra quotes belong to the string's content ("""say "hi"""")
                while (line[end] === '"') {
                    end++;
                }
            }
            return end;
        }
        if (literal.interpolation && line.startsWith('${', index)) {
            this.#frames.push({ type: 'interpolation', openLine: lineIndex, allowsComments: literal.spansLines, braceDepth: 0 });
            this.#previousToken = '{';
            return index + 2;
        }
        return index + 1;
    }

    #scanInterpolation(line: string, index: number, lineIndex: number, frame: Interpolation): number {
        if (line[index] === '{') {
            frame.braceDepth++;
        } else if (line[index] === '}' && frame.braceDepth-- === 0) {
            this.#frames.pop();
            return index + 1;
        }
        return this.#scanCode(line, index, lineIndex);
    }

    #scanCode(line: string, index: number, lineIndex: number): number {
        const char = line.charAt(index);
        if (isWhitespace(char)) {
            return index + 1;
        }
        if (isIdentifierPart(char)) {
            return this.#scanWord(line, index, lineIndex);
        }

        const multiLineDelimiter = this.#syntax.multiLineStringDelimiters.find((delimiter) => line.startsWith(delimiter, index));
        if (multiLineDelimiter !== undefined) {
            return this.#openMultiLineLiteral(line, index, lineIndex, multiLineDelimiter);
        }
        if (char === '"' || (char === "'" && this.#syntax.singleQuotedStrings && !this.#isApostrophe(line, index))) {
            this.#openLiteral(lineIndex, char, { spansLines: this.#isNative, interpolation: this.#isKotlin });
            return index + 1;
        }
        if (this.#isCStyle && line.startsWith('/*', index)) {
            this.#frames.push({ type: 'comment', openLine: lineIndex, depth: 1 });
            return index + 2;
        }

        let literalEnd: number | undefined;
        if (char === "'" && !this.#isJavaScript) {
            literalEnd = charLiteralEnd(line, index);
        } else if (this.#isJavaScript && char === '/') {
            literalEnd = this.#regexLiteralEnd(line, index);
        }
        if (literalEnd === undefined) {
            this.#previousToken = char === '>' && line[index - 1] === '=' ? '=>' : char;
            return index + 1;
        }
        this.#consumedLiteral = true;
        this.#previousToken = '"';
        return literalEnd;
    }

    /** `don't` outside of a string literal, i.e. in JSX text. */
    #isApostrophe(line: string, index: number): boolean {
        return (
            this.#isJavaScript &&
            isIdentifierPart(line.charAt(index - 1)) &&
            !REGEX_PRECEDING_TOKENS.has(this.#previousToken ?? '') &&
            !IMPORT_KEYWORDS.has(this.#previousToken ?? '')
        );
    }

    #openLiteral(openLine: number, terminator: string, options: Partial<Literal> = {}): void {
        this.#frames.push({ type: 'literal', openLine, terminator, escapes: true, spansLines: true, interpolation: false, ...options });
    }

    #openMultiLineLiteral(line: string, index: number, lineIndex: number, delimiter: string): number {
        const contentStart = index + delimiter.length;
        this.#openLiteral(lineIndex, delimiter, {
            // Java text blocks always start on a fresh line and support escapes; Kotlin raw strings do not
            escapes: !this.#isJvm || isBlank(line.slice(contentStart)),
            interpolation: delimiter === '`',
        });
        return contentStart;
    }

    #scanWord(line: string, start: number, lineIndex: number): number {
        let end = start;
        while (end < line.length && (isIdentifierPart(line.charAt(end)) || this.#isDigitSeparator(line, start, end))) {
            end++;
        }
        const word = line.slice(start, end);
        this.#previousToken = word;
        return (this.#isNative ? this.#openRawString(line, word, end, lineIndex) : undefined) ?? end;
    }

    /** C++14 digit separators: `1'000'000`. */
    #isDigitSeparator(line: string, wordStart: number, index: number): boolean {
        return (
            this.#isNative &&
            line[index] === "'" &&
            /^\p{Nd}/u.test(line.charAt(wordStart)) &&
            isIdentifierPart(line.charAt(index + 1))
        );
    }

    /** Rust `r"..."` / `br#"..."#` and C++ `R"delimiter(...)delimiter"`; returns the start of the contents. */
    #openRawString(line: string, prefix: string, index: number, lineIndex: number): number | undefined {
        if (RUST_RAW_PREFIXES.has(prefix)) {
            let quote = index;
            while (line[quote] === '#') {
                quote++;
            }
            if (line[quote] !== '"') {
                return undefined;
            }
            this.#openLiteral(lineIndex, `"${'#'.repeat(quote - index)}`, { escapes: false });
            return quote + 1;
        }
        if (CPP_RAW_PREFIXES.has(prefix) && line[index] === '"') {
            const length = line.slice(index + 1, index + 2 + MAX_RAW_DELIMITER_LENGTH).indexOf('(');
            if (length < 0) {
                return undefined;
            }
            this.#openLiteral(lineIndex, `)${line.slice(index + 1, index + 1 + length)}"`, { escapes: false });
            return index + length + 2;
        }
        return undefined;
    }

    /** End of a JavaScript regular expression at `start`, or `undefined` when the slash is a division or tag. */
    #regexLiteralEnd(line: string, start: number): number | undefined {
        const token = this.#previousToken;
        if (token !== undefined && !REGEX_PRECEDING_TOKENS.has(token)) {
            return undefined;
        }
        if (line[start + 1] === '>') {
            return undefined; // JSX "/>"
        }
        let inCharacterClass = false;
        let i = start + 1;
        for (; i < line.length; i++) {
            const char = line[i];
            if (char === '\\') {
                i++;
            } else if (char === '[' || char === ']') {
                if (i < this.#regexSearchEnd) {
                    return undefined; // From here on, the search would go like the one before
                }
                inCharacterClass = char === '[';
            } else if (char === '/' && !inCharacterClass) {
                // "a\n / b // note": the would-be closing slash starts a comment, so this was a division
                if (line[i + 1] === '/' || line[i + 1] === '*') {
                    break;
                }
                return i + 1;
            }
        }
        this.#regexSearchEnd = Math.max(i, this.#regexSearchEnd);
        return undefined;
    }
}

/** End of a character literal at `start`, or `undefined` for lifetimes and loop labels (`'a`, `'outer:`). */
function charLiteralEnd(line: string, start: number): number | undefined {
    if (line[start + 1] === '\\') {
        const close = line.indexOf("'", start + 3);
        return close >= 0 && close <= start + MAX_CHAR_ESCAPE_LENGTH ? close + 1 : undefined;
    }
    const contentLength = /^[\ud800-\udbff]/.test(line.charAt(start + 1)) ? 2 : 1;
    return line[start + 1 + contentLength] === "'" ? start + contentLength + 2 : undefined;
}
