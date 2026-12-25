import type { LineRange } from '../blocks/models.ts';
import { isMarker, opensDescription } from '../blocks/parser.ts';
import { hasLetterOrDigit, trim } from '../text.ts';
import { isAnnotationsOnly } from './annotationBadges.ts';
import { blockCommentAt } from './commentScanner.ts';
import { C_STYLE, type CommentSyntax } from './commentSyntax.ts';
import { docToPlainLines } from './docMarkup.ts';
import { isDirectiveForCodeBelow, isToolDirective } from './toolDirectives.ts';

/** Prose of the comments describing a block, and the 0-based line on which they start. */
export interface ExtractedComments {
    readonly lines: readonly string[];
    readonly firstCommentLine?: number;
}

/** Result of a search that found no description. */
export const NO_COMMENTS: ExtractedComments = { lines: [] };

const RULER = /^([-=*_#+])\1{2,}$/;

/** What opens and closes a doc comment. The number of asterisks varies, above all in banners. */
const OPENING = /^\/\*[*!]*/;
const CLOSING = /(?:(?<=^|[ \t-\r])\*+)?\*\/[ \t-\r]*$/;

/** What the other lines start with, as opposed to `**strong**` text. */
const LEADER = /^(?:\*+(?=[ \t-\r]|$)|\*(?!\*))/;

/** Openers of line comments, longest first; `///<` is Doxygen's trailing form. */
const LINE_COMMENT_PREFIXES = ['///<', '///', '//!', '//'];

/**
 * Extracts the prose of the comments leading a construct that spans `elementStartLine`..`endLine`, for languages with
 * `//` and block doc comments (JavaDoc, KDoc, JSDoc, Doxygen) and `@Annotation`s. In this order:
 *
 * 1. A doc comment starting inside of the given lines, before any code. Only annotations may precede it.
 * 2. A doc comment directly above, skipping lines that hold nothing but annotations or directives for the code below.
 * 3. Contiguous line comments directly above.
 *
 * Inline markup of doc comments is replaced by plain text. `syntax` tells whether they can be nested.
 */
export function extractLeadingComments(
    lines: readonly string[],
    elementStartLine: number,
    endLine: number,
    syntax: CommentSyntax = C_STYLE,
): ExtractedComments {
    if (elementStartLine < 0 || elementStartLine >= lines.length) {
        return NO_COMMENTS;
    }
    const lineAt = (line: number): string => trim(lines[line] ?? '');

    const lastLine = Math.min(endLine, lines.length - 1);
    const isSkipped = (text: string): boolean => !opensDocBlock(text) && (text === '' || isAnnotationsOnly(text));
    let forward = elementStartLine;
    while (forward <= lastLine && isSkipped(lineAt(forward))) {
        forward++;
    }
    if (forward <= lastLine && opensDocBlock(lineAt(forward))) {
        const inside = readDocBlock(lines, forward, lastLine, syntax);
        if (inside.lines.length > 0) {
            return inside;
        }
    }

    let above = elementStartLine - 1;
    while (above >= 0 && (isAnnotationsOnly(lineAt(above)) || isDirectiveForCodeBelow(lineAt(above)))) {
        above--;
    }
    if (above >= 0 && lineAt(above).endsWith('*/')) {
        const docStart = findDocCommentStart(lines, above, syntax);
        const doc = docStart === undefined ? NO_COMMENTS : readDocBlock(lines, docStart, above, syntax);
        if (doc.lines.length > 0) {
            return doc;
        }
    }
    return extractLineCommentsAbove(lines, elementStartLine);
}

/**
 * Collects the contiguous `//` (or `///`) comments immediately above `elementStartLine`.
 *
 * Decorative separators and tool directives are skipped. Comments directly below a `@step` marker are that step's
 * description, so they are not claimed a second time for the element.
 */
function extractLineCommentsAbove(lines: readonly string[], elementStartLine: number): ExtractedComments {
    const prose: string[] = [];
    let firstCommentLine: number | undefined;
    let line = elementStartLine - 1;
    while (line >= 0 && isDirectiveForCodeBelow(lines[line] ?? '')) {
        line--;
    }
    for (; line >= 0; line--) {
        const trimmed = trim(lines[line] ?? '');
        const prefix = LINE_COMMENT_PREFIXES.find((candidate) => trimmed.startsWith(candidate));
        if (prefix === undefined) {
            break;
        }
        const body = trim(trimmed.slice(prefix.length));
        if (isToolDirective(body)) {
            continue;
        }
        if (opensDescription(body)) {
            return NO_COMMENTS;
        }
        if (body.startsWith('@') || isMarker(body)) {
            break;
        }
        if (hasLetterOrDigit(body)) {
            prose.push(body);
            firstCommentLine = line;
        }
    }
    return firstCommentLine === undefined ? NO_COMMENTS : { lines: prose.reverse(), firstCommentLine };
}

/** The comment at the beginning of a body. */
export interface BodyComment {
    readonly prose: readonly string[];
    /** 0-based lines of the comment. */
    readonly lines: LineRange;
    /** Facts mentioned besides the prose, listed in the hover popup. */
    readonly details?: readonly string[];
}

/**
 * Reads the prose in the contiguous `//` lines starting exactly on `firstLine` and ending before `endLine`, e.g. those at
 * the top of a body. They end at a marker. There is one line in the result for each one from the first to the last line of
 * prose; decorative separators and tool directives between them are blank.
 */
export function extractCommentsInside(lines: readonly string[], firstLine: number, endLine: number): BodyComment | undefined {
    const comments: string[] = [];
    for (const line of lines.slice(firstLine, endLine).map(trim)) {
        const body = trim(line.replace(/^\/+/, ''));
        const isDirective = isToolDirective(body);
        if (!line.startsWith('//') || (!isDirective && (body.startsWith('@') || isMarker(body)))) {
            break;
        }
        comments.push(hasLetterOrDigit(body) && !isDirective ? body : '');
    }
    const first = comments.findIndex((comment) => comment !== '');
    const last = comments.findLastIndex((comment) => comment !== '');
    return first < 0 ? undefined : { prose: comments.slice(first, last + 1), lines: { start: firstLine + first, end: firstLine + last } };
}

/** Whether a trimmed line starts a JavaDoc-style doc comment, or one in Doxygen's Qt style (`/*!`). */
function opensDocBlock(trimmedLine: string): boolean {
    return (trimmedLine.startsWith('/**') && !trimmedLine.startsWith('/**/')) || trimmedLine.startsWith('/*!');
}

/**
 * Returns the first line of the doc comment ending on `endLine`, or `undefined` if that is a plain comment or one behind
 * code (`int a; /* note *\/`).
 */
export function findDocCommentStart(lines: readonly string[], endLine: number, syntax: CommentSyntax = C_STYLE): number | undefined {
    let openComments = 0;
    for (let line = endLine; line >= 0; line--) {
        const trimmed = trim(lines[line] ?? '');
        if (syntax.nestedBlockComments) {
            openComments += trimmed.split('*/').length - trimmed.split('/*').length;
            if (openComments <= 0) {
                return opensDocBlock(trimmed) ? line : undefined;
            }
        } else if (line < endLine && trimmed.includes('*/')) {
            // The end of an earlier comment. A `/*` on the way there may as well be text of the comment.
            return undefined;
        } else if (opensDocBlock(trimmed)) {
            return line;
        }
    }
    return undefined;
}

/** Reads the prose of the doc comment starting on `startLine`, up to its first block tag (`@param`, `@return`, ...). */
function readDocBlock(lines: readonly string[], startLine: number, maxLine: number, syntax: CommentSyntax): ExtractedComments {
    const content = contentOfDocComment(lines.slice(startLine, maxLine + 1), syntax);
    const firstTag = content.findIndex((line) => line.startsWith('@'));
    const prose = docToPlainLines(content.slice(0, firstTag < 0 ? undefined : firstTag).filter((line) => line !== ''));
    return prose.length === 0 ? NO_COMMENTS : { lines: prose, firstCommentLine: startLine };
}

/**
 * Returns the text of the doc comment starting on the first of the `lines`, line by line and without delimiters. Decorative
 * lines are blank.
 */
export function contentOfDocComment(lines: readonly string[], syntax: CommentSyntax = C_STYLE): string[] {
    const source = blockCommentAt(lines, 0, syntax);
    return source.map((line, index) => {
        const code = index === source.length - 1 ? line.replace(CLOSING, '') : line;
        const text = trim(index === 0 ? code.replace(OPENING, '') : trim(code).replace(LEADER, ''));
        return isDecorative(text) ? '' : text;
    });
}

/** Whether a trimmed `line` of prose is a ruler. Others without letters are Markdown, such as code fences and tables. */
export function isDecorative(line: string): boolean {
    return RULER.test(line);
}
