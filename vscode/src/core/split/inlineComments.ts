import { isMarker } from '../blocks/parser.ts';
import { type ScannedLine, scanLine, scanLines } from '../lang/commentScanner.ts';
import { type CommentSyntax, extractCommentBody } from '../lang/commentSyntax.ts';
import { escapeCommentText } from '../lang/descriptionComments.ts';
import { isToolDirective } from '../lang/toolDirectives.ts';
import type { SourceText } from '../source.ts';
import { isBlank, trim, trimEnd, trimStart } from '../text.ts';

/** A line comment that can be shown in the comment pane. All columns are 0-based UTF-16 columns of its line. */
export interface InlineComment {
    readonly line: number;
    /** Where hiding the comment starts: includes the white space before a trailing comment, so that no gap remains. */
    readonly hiddenStartColumn: number;
    /** Column of the comment delimiter, e.g. `//`. */
    readonly startColumn: number;
    /** End of the line. */
    readonly endColumn: number;
    /** Comment text without delimiters. */
    readonly text: string;
    /** Whether nothing but white space precedes the comment. */
    readonly isStandalone: boolean;
}

/** Replacement of a part of one line, computed by `computeCommentEdit`. */
export interface CommentEdit {
    readonly startColumn: number;
    readonly endColumn: number;
    readonly replacement: string;
}

/**
 * Syntax in effect at an offset of the text, for files embedding several comment syntaxes: there a delimiter only starts
 * a comment where its syntax applies. It is only asked about candidates. See `LanguageSupport.commentSyntaxAt`.
 */
export type SyntaxAtOffset = (offset: number) => CommentSyntax;

/** Options of `extractInlineComments`. */
export interface ExtractionOptions {
    /** Whether comments on a line of their own are included in addition to trailing ones. */
    readonly includeStandalone?: boolean;
    /** Accepts the primary syntax and its alternates everywhere when omitted. */
    readonly syntaxAt?: SyntaxAtOffset;
}

/** PEP 263 source encoding declaration, only meaningful on the first two lines. */
const PYTHON_ENCODING = /coding[:=][ \t]*[-_.a-zA-Z0-9]+/;

/** Characters that end a line, and hence a comment, in some language. JavaScript and TypeScript have the last two. */
const LINE_BREAKS = /[\r\n\u0085\u2028\u2029]/g;

/** Characters around JSX text: the end of a tag or `{expression}`, and the start of one. */
const MARKUP_ENDS = '>}';
const MARKUP_STARTS = '<{';

/**
 * Finds the line comments of `source` for the comment pane, in line order.
 *
 * Doc comments (`///`, `//!`), block markers (`@step`, `region`, ...), tool directives (`noqa`, `eslint-disable`, ...),
 * and Python's shebang and encoding lines are left out: hiding those would mislead the reader.
 */
export function extractInlineComments(source: SourceText, syntax: CommentSyntax, options: ExtractionOptions = {}): InlineComment[] {
    const { includeStandalone = false, syntaxAt } = options;
    return scan(source, syntax, syntaxAt).flatMap((scanned, line) => {
        const comment = toInlineComment(source.line(line), scanned, line);
        return comment !== undefined && (includeStandalone || !comment.isStandalone) ? [comment] : [];
    });
}

/**
 * Extracts the comment of a single line, whether trailing or standalone. The line is judged on its own: the caller must
 * know that it does not begin inside of a multi-line literal.
 */
export function inlineCommentOfLine(lineText: string, line: number, syntax: CommentSyntax): InlineComment | undefined {
    return toInlineComment(lineText, scanLine(lineText, syntax), line);
}

/**
 * Whether a trailing comment can be appended to `line` without changing the program: not inside of a multi-line string or
 * comment, not after a line-continuation backslash, and not in the middle of JSX text, where it would remove the space
 * between the words before and after the line break.
 */
export function canAppendComment(source: SourceText, line: number, syntax: CommentSyntax, syntaxAt?: SyntaxAtOffset): boolean {
    if (line < 0 || line >= source.lines.length) {
        return false;
    }
    const code = trimEnd(source.line(line));
    if (scan(source, syntax, syntaxAt)[line]?.end !== 'CODE' || code.endsWith('\\')) {
        return false;
    }
    const isBetweenTags = syntaxAt !== undefined && syntaxAt(source.offsetAt(line, code.length)).lineSuffix !== '';
    return !(isBetweenTags && splitsMarkupText(source.lines, line));
}

/** Whether the text between two tags or `{expressions}` continues from `line` or above on a line below. */
function splitsMarkupText(lines: readonly string[], line: number): boolean {
    const before = lines.slice(0, line + 1).findLast((candidate) => !isBlank(candidate));
    const after = lines.slice(line + 1).find((candidate) => !isBlank(candidate));
    return (
        before !== undefined &&
        after !== undefined &&
        !MARKUP_ENDS.includes(trimEnd(before).slice(-1)) &&
        !MARKUP_STARTS.includes(trimStart(after).charAt(0))
    );
}

function scan(source: SourceText, syntax: CommentSyntax, syntaxAt: SyntaxAtOffset | undefined): ScannedLine[] {
    return scanLines(source.lines, syntax, syntaxAt && ((line, column) => syntaxAt(source.offsetAt(line, column))));
}

function toInlineComment(lineText: string, scanned: ScannedLine, line: number): InlineComment | undefined {
    const { commentColumn: startColumn, commentSyntax } = scanned;
    if (startColumn === undefined || commentSyntax === undefined) {
        return undefined;
    }
    const comment = trimEnd(lineText.slice(startColumn));
    const isDocComment = commentSyntax.linePrefix === '//' && (comment.startsWith('///') || comment.startsWith('//!'));
    const body = extractCommentBody(commentSyntax, comment);
    if (isDocComment || isPythonHeaderLine(comment, line) || body === undefined) {
        return undefined;
    }
    const text = trim(body);
    if (isMarker(text) || isToolDirective(text)) {
        return undefined;
    }
    const codeBefore = lineText.slice(0, startColumn);
    const isStandalone = isBlank(codeBefore);
    return {
        line,
        hiddenStartColumn: isStandalone ? startColumn : trimEnd(codeBefore, ' \t').length,
        startColumn,
        endColumn: lineText.length,
        text,
        isStandalone,
    };
}

function isPythonHeaderLine(comment: string, line: number): boolean {
    return comment.startsWith('#') && ((line === 0 && comment.startsWith('#!')) || (line <= 1 && PYTHON_ENCODING.test(comment)));
}

/**
 * Computes how to change the comment of a line to `newText`, or returns `undefined` if there is nothing to do.
 *
 * An existing `comment` keeps the delimiters it uses; blank text removes it, for trailing comments together with the
 * white space before it. Without one, a new trailing comment is appended using `syntax`.
 */
export function computeCommentEdit(
    lineText: string,
    comment: InlineComment | undefined,
    newText: string,
    syntax: CommentSyntax,
): CommentEdit | undefined {
    const cleaned = trim(newText.replace(LINE_BREAKS, ' '));
    if (comment !== undefined) {
        const { startColumn, endColumn } = comment;
        if (cleaned === '') {
            return { startColumn: comment.isStandalone ? startColumn : comment.hiddenStartColumn, endColumn, replacement: '' };
        }
        const ownSyntax = [syntax, ...syntax.alternates].find((candidate) => lineText.startsWith(candidate.linePrefix, startColumn));
        return { startColumn, endColumn, replacement: formatInlineComment(cleaned, ownSyntax ?? syntax) };
    }
    if (cleaned === '') {
        return undefined;
    }
    const formatted = formatInlineComment(cleaned, syntax);
    const codeEnd = trimEnd(lineText, ' \t').length;
    if (codeEnd === 0) {
        return { startColumn: lineText.length, endColumn: lineText.length, replacement: formatted };
    }
    // Between tags, spaces in front of `{/* */}` would be rendered
    return { startColumn: codeEnd, endColumn: lineText.length, replacement: syntax.lineSuffix === '' ? `  ${formatted}` : formatted };
}

/** Formats `body` as a comment on a single line. */
export function formatInlineComment(body: string, syntax: CommentSyntax): string {
    const isBlock = syntax.lineSuffix !== '';
    const comment = `${syntax.linePrefix} ${escapeCommentText(body, syntax, isBlock)}`;
    return isBlock ? `${comment} ${syntax.lineSuffix}` : comment;
}
