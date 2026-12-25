import { ColumnKind, scanLines } from '../../lang/commentScanner.ts';
import type { CommentSyntax } from '../../lang/commentSyntax.ts';
import { isBlank, isIdentifierPart, isWhitespace } from '../../text.ts';

/** `CodeToken.code` of string literals. */
export const LITERAL = '"';

/** A word, a symbol, or a string literal. The parts of a literal around interpolated code are separate tokens. */
export interface CodeToken {
    /** The word or symbol, or `LITERAL`. */
    readonly code: string;
    readonly isWord: boolean;
    /** Source text of a string literal, which may span lines. */
    literal: string;
    /** Width of the indentation in front of the first token of a line, unless the line continues the previous one. */
    readonly indentation: number | undefined;
    /** Whether white space or a comment precedes the token. */
    readonly isSpaced: boolean;
    /** Whether there is a comment between the previous token and this one. */
    readonly isBehindComment: boolean;
    /** Position of the line the token starts on. */
    readonly line: number;
    /** Position of the line the token ends on, which only differs for string literals. */
    lastLine: number;
    /** Innermost brackets around the token. For a bracket, these are the ones around the pair it belongs to. */
    parent: BracketPair | undefined;
    /** The pair a bracket belongs to. */
    pair: BracketPair | undefined;
}

/** Positions of matching brackets, and what there is between them apart from nested brackets. */
export interface BracketPair {
    readonly open: number;
    readonly bracket: string;
    /** `undefined` if the brackets are not closed. */
    close: number | undefined;
    /** Whether there is a comma other than a trailing one. */
    isList: boolean;
    hasSemicolon: boolean;
}

/** Symbols that differ from the same characters separated by spaces (`a - -b`), or that the normalization looks for. */
const COMPOUND_SYMBOLS: ReadonlySet<string> = new Set(['++', '--', '&&', '!=', '!!', '->', '=>']);

const OPENING_BRACKETS: ReadonlySet<string> = new Set(['(', '[', '{']);
const CLOSING_BRACKETS: ReadonlySet<string> = new Set([')', ']', '}']);

/** Splits `lines` into tokens, leaving out comments and the backslashes that continue a line. */
export function tokenize(lines: readonly string[], syntax: CommentSyntax): CodeToken[] {
    const tokens: CodeToken[] = [];
    let isContinued = false;
    let isBehindComment = false;
    // The braces of a JSX comment may as well be those of an empty function, so they count as code
    for (const [index, { start, kinds }] of scanLines(lines, syntax, () => syntax).entries()) {
        const line = lines[index] ?? '';
        let indentation = isContinued ? undefined : widthOfIndentation(line);
        let isSpaced = true;
        let column = 0;
        const last = tokens.at(-1);
        if (start === 'STRING' && last !== undefined) {
            while (kinds[column] === ColumnKind.LITERAL) {
                column++;
            }
            const text = `\n${line.slice(0, column)}`;
            if (last.code === LITERAL) {
                last.literal += text;
                last.lastLine = index;
            } else {
                // Behind interpolated code, the rest of the literal is a token of its own
                tokens.push(newToken(index, { code: LITERAL, literal: text }));
            }
            indentation = undefined;
            isSpaced = false;
        }
        isContinued = line.endsWith('\\') && kinds.endsWith(ColumnKind.CODE);
        const end = isContinued ? line.length - 1 : line.length;
        while (column < end) {
            const kind = kinds[column];
            const text = line.slice(column, endOfToken(line, kinds, column));
            column += text.length;
            if (kind === ColumnKind.COMMENT || (kind === ColumnKind.CODE && isBlank(text))) {
                isSpaced = true;
                isBehindComment ||= kind === ColumnKind.COMMENT;
                continue;
            }
            const content = kind === ColumnKind.LITERAL ? { code: LITERAL, literal: text } : { code: text, isWord: isWordPart(text.charAt(0)) };
            tokens.push(newToken(index, { ...content, indentation, isSpaced, isBehindComment }));
            indentation = undefined;
            isSpaced = false;
            isBehindComment = false;
        }
    }
    matchBrackets(tokens);
    return tokens;
}

function newToken(line: number, token: Pick<CodeToken, 'code'> & Partial<CodeToken>): CodeToken {
    const defaults = { isWord: false, literal: '', indentation: undefined, isSpaced: false, isBehindComment: false };
    return { ...defaults, line, lastLine: line, parent: undefined, pair: undefined, ...token };
}

/** Whether `char` belongs to a word. Characters beyond 16 bits, such as emoji in JSX, must not be torn apart. */
function isWordPart(char: string): boolean {
    return isIdentifierPart(char) || /[\ud800-\udfff]/.test(char);
}

/** End of the word, symbol, white space, comment, or string literal that `line` has at `start`. */
function endOfToken(line: string, kinds: string, start: number): number {
    const kind = kinds[start];
    const isSameKind = (column: number): boolean => column < line.length && kinds[column] === kind;
    let end = start + 1;
    if (kind !== ColumnKind.CODE) {
        while (isSameKind(end)) {
            end++;
        }
        return end;
    }
    const first = line.charAt(start);
    const belongs = isWordPart(first) ? isWordPart : isWhitespace(first) ? isWhitespace : undefined;
    if (belongs === undefined) {
        return isSameKind(end) && COMPOUND_SYMBOLS.has(line.slice(start, end + 1)) ? end + 1 : end;
    }
    while (isSameKind(end) && belongs(line.charAt(end))) {
        end++;
    }
    return end;
}

/** Tabs advance to the next multiple of eight columns, like in Python. */
function widthOfIndentation(line: string): number {
    let width = 0;
    for (const char of line) {
        if (char !== ' ' && char !== '\t') {
            break;
        }
        width += char === ' ' ? 1 : 8 - (width % 8);
    }
    return width;
}

function matchBrackets(tokens: readonly CodeToken[]): void {
    const open: BracketPair[] = [];
    for (const [index, token] of tokens.entries()) {
        const { code } = token;
        if (CLOSING_BRACKETS.has(code)) {
            token.pair = open.pop();
            if (token.pair !== undefined) {
                token.pair.close = index;
            }
        }
        const parent = open.at(-1);
        token.parent = parent;
        if (OPENING_BRACKETS.has(code)) {
            token.pair = { open: index, bracket: code, close: undefined, isList: false, hasSemicolon: false };
            open.push(token.pair);
        } else if (parent !== undefined) {
            parent.hasSemicolon ||= code === ';';
            parent.isList ||= code === ',' && !CLOSING_BRACKETS.has(tokens[index + 1]?.code ?? '');
        }
    }
}
