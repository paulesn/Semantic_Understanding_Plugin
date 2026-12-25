import type { CommentTemplate, LineRange, SemanticBlock } from '../blocks/models.ts';
import { isMarker, opensDescription } from '../blocks/parser.ts';
import { scanLines } from '../lang/commentScanner.ts';
import { type CommentSyntax, extractCommentBody } from '../lang/commentSyntax.ts';
import { type EmptyComment, emptyDescriptionComment, formatDescriptionComment } from '../lang/descriptionComments.ts';
import { docToPlainText } from '../lang/docMarkup.ts';
import { isDirectiveForCodeBelow, isToolDirective } from '../lang/toolDirectives.ts';
import { hasLetterOrDigit, indentationOf, removeSuffix, trim, trimEnd, trimStart } from '../text.ts';

/** 0-based position of the cursor; the column counts UTF-16 code units. */
export interface CaretPosition {
    readonly line: number;
    readonly column: number;
}

/** A new description goes before `line`, indented by `indent`. */
export interface InsertionPoint {
    readonly line: number;
    readonly indent: string;
}

/** A block to be described, in the current text of its file. */
export interface DescriptionTarget {
    readonly block: SemanticBlock;
    /** Lines currently covered by the block, which may have moved since it was extracted. */
    readonly live: LineRange;
    /** Current lines of the file. */
    readonly lines: readonly string[];
    readonly syntax: CommentSyntax;
}

/** How to add a description to the source text. */
export interface DescriptionInsertion {
    /** Line at whose start `text` is inserted. */
    readonly line: number;
    /** Complete lines, each ending with `\n`. */
    readonly text: string;
    /** Where the summary is typed or ends after the insertion. */
    readonly caret: CaretPosition;
    /** Lines covered by the block after the insertion, including its description. */
    readonly blockLines: LineRange;
}

/** Doc comments and docstrings are told apart from a `@step` description by their delimiters; line comments are not. */
const LINE_TEMPLATES: ReadonlySet<CommentTemplate> = new Set(['LINE_COMMENT', 'HASH_COMMENT', 'JSX_COMMENT']);

const COMMENT_CLOSERS = ['*/}', '*/', '"""', "'''"];

/**
 * Returns where a new description of `block` is inserted: above the block unless it is documented from the inside.
 *
 * Blocks remember the lines they were extracted from. When code above them changes, all of these are off by the distance
 * between the block's `startLine` and `liveStartLine`, the line of `lines` it starts on now.
 */
export function insertionPoint(block: SemanticBlock, liveStartLine: number, lines: readonly string[]): InsertionPoint {
    const line = clampLine((block.insertionLine ?? block.annotationTargetLine) + liveStartLine - block.startLine, lines);
    return { line, indent: block.insertionIndent ?? indentationOf(lines[line] ?? '') };
}

/**
 * Returns the text separating a description written with `template` before `line` from the comments directly above it: a
 * line break if they already say something about other code, such as a `@step` description or a "fall through" remark,
 * because consecutive comment lines are read as one.
 */
export function separatorBefore(line: number, template: CommentTemplate, lines: readonly string[], syntax: CommentSyntax): '' | '\n' {
    if (!LINE_TEMPLATES.has(template)) {
        return '';
    }
    for (let above = line - 1; above >= 0; above--) {
        const comment = extractCommentBody(syntax, trim(lines[above] ?? ''));
        if (comment === undefined) {
            return '';
        }
        const text = trim(comment);
        if (!isToolDirective(text) && hasLetterOrDigit(text)) {
            const closesOther = isMarker(text) && !opensDescription(text);
            return closesOther ? '' : '\n';
        }
    }
    return '';
}

/**
 * Returns `point`, where a description written with `template` is to be inserted, or the place above the directives
 * directly above it, as they would apply to the description otherwise.
 */
export function aboveDirectives(
    point: InsertionPoint,
    template: CommentTemplate,
    lines: readonly string[],
    syntax: CommentSyntax,
): InsertionPoint {
    const scanned = scanLines(lines, syntax);
    const isDirective = (line: number): boolean => {
        const text = lines[line] ?? '';
        return (
            isDirectiveForCodeBelow(text) &&
            scanned[line]?.start === 'CODE' &&
            trimStart(text).startsWith('{') === (template === 'JSX_COMMENT') &&
            // In Python, comments with another indentation do not belong to the code below them
            (template !== 'HASH_COMMENT' || indentationOf(text) === point.indent)
        );
    };
    let { line } = point;
    while (line > 0 && isDirective(line - 1)) {
        line--;
    }
    return { ...point, line };
}

/** Plans the insertion of an empty description that the user fills in. */
export function planEmptyDescription(target: DescriptionTarget): DescriptionInsertion {
    const { line, indent } = placeFor(target);
    return planInsertion(target, line, emptyDescriptionComment(indent, target.block.commentTemplate, target.syntax));
}

/**
 * Plans the insertion of a description consisting of the plain text lines `description` (summary first), or returns
 * `undefined` if there are none.
 */
export function planDescription(target: DescriptionTarget, description: readonly string[]): DescriptionInsertion | undefined {
    if (description.length === 0) {
        return undefined;
    }
    const { block, syntax } = target;
    const { line, indent } = placeFor(target);
    const text = formatDescriptionComment(description, indent, block.commentTemplate, syntax);
    // The summary may have been escaped, so its end is found from the end of its line
    const summaryStart = emptyDescriptionComment(indent, block.commentTemplate, syntax).caretOffset;
    const lineStart = text.lastIndexOf('\n', summaryStart) + 1;
    const summaryLine = text.slice(lineStart, text.indexOf('\n', lineStart));
    return planInsertion(target, line, { text, caretOffset: lineStart + endOfText(summaryLine) });
}

function placeFor({ block, live, lines, syntax }: DescriptionTarget): InsertionPoint {
    return aboveDirectives(insertionPoint(block, live.start, lines), block.commentTemplate, lines, syntax);
}

function planInsertion({ block, live, lines, syntax }: DescriptionTarget, line: number, comment: EmptyComment): DescriptionInsertion {
    const separator = separatorBefore(line, block.commentTemplate, lines, syntax);
    const beforeCaret = comment.text.slice(0, comment.caretOffset);
    const text = separator + comment.text + (block.insertionSuffix ?? '');
    return {
        line,
        text,
        caret: {
            line: line + separator.length + countLineBreaks(beforeCaret),
            column: beforeCaret.length - (beforeCaret.lastIndexOf('\n') + 1),
        },
        // Inserted above, the comment is where the block starts from now on, after a separating blank line if any. The
        // block's last line moves down either way
        blockLines: {
            start: Math.min(live.start, line) + separator.length,
            end: live.end + countLineBreaks(text),
        },
    };
}

/**
 * Returns the end of the existing summary of `block`, before any closing comment delimiter or docstring quotes, given
 * that the block now starts on `liveStartLine` of `lines`.
 */
export function summaryCaret(block: SemanticBlock, liveStartLine: number, lines: readonly string[]): CaretPosition {
    const { summary } = block;
    const shift = liveStartLine - block.startLine;
    const { start, end } = block.docLines ?? { start: block.startLine, end: block.endLine };
    const searched = [...lines.entries()].slice(Math.max(start + shift, 0), Math.max(end + shift + 1, 0));

    const literal = searched.find(([, text]) => summary !== '' && text.includes(summary));
    if (literal !== undefined) {
        const [line, text] = literal;
        return { line, column: text.indexOf(summary) + summary.length };
    }
    const markedUp = searched.find(([, text]) => summary !== '' && docToPlainText(text).includes(summary));
    // Without a match, the summary was changed or is a placeholder for an empty one
    const line = (markedUp ?? searched[0])?.[0] ?? clampLine(liveStartLine, lines);
    return { line, column: endOfText(lines[line] ?? '') };
}

/** Column behind the last character of `line` that is not part of a closing delimiter. */
function endOfText(line: string): number {
    const text = trimEnd(line);
    const closer = COMMENT_CLOSERS.find((candidate) => text.endsWith(candidate) && trim(text) !== candidate) ?? '';
    return trimEnd(removeSuffix(text, closer)).length;
}

function clampLine(line: number, lines: readonly string[]): number {
    return Math.min(Math.max(line, 0), Math.max(lines.length - 1, 0));
}

function countLineBreaks(text: string): number {
    return text.split('\n').length - 1;
}
