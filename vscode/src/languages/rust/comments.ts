import { opensDescription } from '../../core/blocks/parser.ts';
import { type BodyComment, type ExtractedComments, extractLeadingComments, isDecorative, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { blockCommentAt } from '../../core/lang/commentScanner.ts';
import { RUST_STYLE } from '../../core/lang/commentSyntax.ts';
import { isDirectiveForCodeBelow, isToolDirective } from '../../core/lang/toolDirectives.ts';
import { inlineCommentOfLine } from '../../core/split/inlineComments.ts';
import { collapseWhitespace, hasLetterOrDigit, removePrefix, substringBefore, trim } from '../../core/text.ts';

const MARKER = /^(?:@.*|region(?:[ \t-\r].*)?|endregion\b.*)$/;

/** Docs above the first code line of a declaration, and that line (`undefined` if there is only trivia). */
interface LeadingTrivia {
    readonly docs: ExtractedComments;
    readonly firstCodeLine: number | undefined;
}

/**
 * Finds the comments describing a block spanning `elementStartLine`..`endLine`:
 *
 * 1. Outer docs (`///` lines and block docs) at the top of the block itself, above or between its `#[...]` attributes.
 * 2. Otherwise the contiguous `///` or `//` lines immediately above the block, skipping `#[...]` lines and directives for
 *    the code below. They end at a `@step`/`@end`/`region`/`endregion` marker; lines directly below a `@step` marker
 *    already describe that step and are not used.
 *
 * Inner docs (`//!`) describe the enclosing module and rulers (`////`) nothing, so neither is a description. Decorative
 * lines and tool directives among the comments are skipped.
 */
export function rustLeadingComments(lines: readonly string[], elementStartLine: number, endLine: number): ExtractedComments {
    if (elementStartLine < 0 || elementStartLine >= lines.length) {
        return NO_COMMENTS;
    }
    const { docs } = scanLeadingTrivia(lines, elementStartLine, Math.min(endLine, lines.length - 1));
    return docs.lines.length > 0 ? docs : commentsAbove(lines, elementStartLine);
}

/**
 * Extracts a single-line declaration header up to the opening `{`, skipping leading docs and `#[...]` attributes and
 * dropping `//` comments between parameters.
 */
export function rustDeclarationHeader(lines: readonly string[], elementStartLine: number, endLine: number): string | undefined {
    if (elementStartLine < 0 || elementStartLine >= lines.length) {
        return undefined;
    }
    const maxLine = Math.min(endLine, lines.length - 1);
    const { firstCodeLine } = scanLeadingTrivia(lines, elementStartLine, maxLine);
    if (firstCodeLine === undefined) {
        return undefined;
    }
    let header = '';
    for (const line of lines.slice(firstCodeLine, maxLine + 1)) {
        const code = line.slice(0, inlineCommentOfLine(line, 0, RUST_STYLE)?.hiddenStartColumn);
        header += `${substringBefore(code, '{')} `;
        if (code.includes('{')) {
            break;
        }
    }
    return trim(collapseWhitespace(header)) || undefined;
}

/**
 * Prose in the contiguous `//` lines starting exactly on `firstLine`, up to a marker. There is one line in the result for
 * each one from the first to the last line of prose.
 */
export function commentsInside(lines: readonly string[], firstLine: number, endLine: number): BodyComment | undefined {
    const comments: string[] = [];
    for (const line of lines.slice(firstLine, endLine)) {
        const trimmed = trim(line);
        const body = trim(removePrefix(trimmed, '//'));
        if (!isPlainComment(trimmed) || isMarker(body)) {
            break;
        }
        comments.push(isProse(body) ? body : '');
    }
    const first = comments.findIndex((comment) => comment !== '');
    const last = comments.findLastIndex((comment) => comment !== '');
    return first < 0 ? undefined : { prose: comments.slice(first, last + 1), lines: { start: firstLine + first, end: firstLine + last } };
}

function scanLeadingTrivia(lines: readonly string[], startLine: number, maxLine: number): LeadingTrivia {
    const docLines: string[] = [];
    let firstDocLine: number | undefined;
    let line = startLine;
    while (line <= maxLine) {
        const trimmed = trim(lines[line] ?? '');
        if (isDocLine(trimmed)) {
            const body = trim(removePrefix(trimmed, '///'));
            if (!isDecorative(body)) {
                firstDocLine ??= line;
                docLines.push(body);
            }
            line++;
        } else if (trimmed.startsWith('/*')) {
            const comment = blockCommentAt(lines, line, RUST_STYLE).slice(0, maxLine + 1 - line);
            if (isDocBlock(trimmed)) {
                firstDocLine ??= line;
                for (const prose of extractLeadingComments(comment, 0, comment.length - 1, RUST_STYLE).lines) {
                    docLines.push(prose);
                }
            }
            line += comment.length;
        } else if (trimmed.startsWith('#[')) {
            const next = lineAfterAttributes(lines, line, maxLine);
            if (next === undefined) {
                break;
            }
            line = next;
        } else if (trimmed === '' || trimmed.startsWith('//')) {
            line++;
        } else {
            break;
        }
    }
    return {
        docs: docLines.length === 0 || firstDocLine === undefined ? NO_COMMENTS : { lines: docLines, firstCommentLine: firstDocLine },
        firstCodeLine: line <= maxLine ? line : undefined,
    };
}

/**
 * Returns the line following the `#[...]` attributes that start on `startLine` and may wrap over several lines, or
 * `undefined` when code follows the last attribute on the same line.
 */
function lineAfterAttributes(lines: readonly string[], startLine: number, maxLine: number): number | undefined {
    let depth = 0;
    let inString = false;
    for (let line = startLine; line <= maxLine; line++) {
        const text = lines[line] ?? '';
        for (let column = 0; column < text.length; column++) {
            const char = text.charAt(column);
            if (inString && char === '\\') {
                column++;
            } else if (char === '"') {
                inString = !inString;
            } else if (!inString && char === '[') {
                depth++;
            } else if (!inString && char === ']' && --depth === 0) {
                const rest = trim(text.slice(column + 1));
                if (rest === '' || rest.startsWith('//')) {
                    return line + 1;
                }
                if (!rest.startsWith('#[')) {
                    return undefined;
                }
            }
        }
    }
    return maxLine + 1;
}

function commentsAbove(lines: readonly string[], elementStartLine: number): ExtractedComments {
    const lineAt = (line: number): string => trim(lines[line] ?? '');
    let line = elementStartLine - 1;
    while (line >= 0 && (lineAt(line).startsWith('#[') || isDirectiveForCodeBelow(lineAt(line)))) {
        line--;
    }
    const isDoc = isDocLine(lineAt(line));
    const belongs = isDoc ? isDocLine : isPlainComment;
    const comments: string[] = [];
    let firstCommentLine: number | undefined;
    for (; line >= 0 && belongs(lineAt(line)); line--) {
        const body = trim(removePrefix(lineAt(line), isDoc ? '///' : '//'));
        if (!isDoc && isMarker(body)) {
            if (opensDescription(body)) {
                return NO_COMMENTS;
            }
            break;
        }
        if (isDoc ? !isDecorative(body) : isProse(body)) {
            comments.push(body);
            firstCommentLine = line;
        }
    }
    return firstCommentLine === undefined ? NO_COMMENTS : { lines: comments.reverse(), firstCommentLine };
}

/** `@step`, `@end`, and region markers, but not directives such as `@formatter:off`. */
function isMarker(body: string): boolean {
    return MARKER.test(body) && !isToolDirective(body);
}

/** Whether the `body` of a `//` comment tells readers something, as opposed to rulers and tool directives. */
function isProse(body: string): boolean {
    return hasLetterOrDigit(body) && !isToolDirective(body);
}

function isDocLine(trimmed: string): boolean {
    return trimmed.startsWith('///') && !trimmed.startsWith('////');
}

function isDocBlock(trimmed: string): boolean {
    return trimmed.startsWith('/**') && !trimmed.startsWith('/***') && !trimmed.startsWith('/**/');
}

function isPlainComment(trimmed: string): boolean {
    return trimmed.startsWith('//') && !trimmed.startsWith('///') && !trimmed.startsWith('//!');
}
