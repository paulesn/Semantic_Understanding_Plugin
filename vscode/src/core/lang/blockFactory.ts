import { splitSummaryAndDescription } from '../blocks/merger.ts';
import { type CommentTemplate, type LineRange, newBlock, type SemanticBlock, type SemanticBlockKind } from '../blocks/models.ts';
import { collapseWhitespace, isBlank, isWhitespace, startOf, trim, trimEnd, trimStart } from '../text.ts';
import type { ExtractedAnnotation } from './annotationBadges.ts';
import { type BodyComment, type ExtractedComments, extractCommentsInside, extractLeadingComments } from './blockDocComments.ts';
import { blockCommentAt } from './commentScanner.ts';
import { C_STYLE, type CommentSyntax } from './commentSyntax.ts';
import { isDirectiveForCodeBelow } from './toolDirectives.ts';

/** Finds the comments that describe a block spanning `startLine`..`endLine` of `lines`. */
export type CommentExtractor = (lines: readonly string[], startLine: number, endLine: number) => ExtractedComments;

/** Finds the comment starting on `firstLine` in a block ending on `endLine`. */
export type BodyCommentReader = (firstLine: number, endLine: number) => BodyComment | undefined;

const CLOSING_BRACKET = /^[ \t-\r]*[})\]]/;
const COMMENT_START = /^[ \t-\r]*\/[/*]/;

/** What may stand between a comment and the code it describes: attributes in Rust and export macros in C++. */
const ATTRIBUTE = /^[ \t-\r]*(?:#\[.*|_*[A-Z][A-Z0-9_]+[ \t-\r]*)$/;

/** What a language knows about a construct; `createBlock` attaches comments, annotations, and defaults. */
export interface BlockSpec {
    readonly startLine: number;
    readonly endLine: number;
    readonly kind: SemanticBlockKind;
    /** Label derived from the code, shown until the block is described. */
    readonly fallbackSummary: string;
    readonly template: CommentTemplate;
    /** Line 1 of a two-line structural card; omitted for single-line cards. */
    readonly header?: string;
    readonly symbolName?: string;
    /** Annotations, attributes, or decorators shown as badges. */
    readonly annotations?: readonly ExtractedAnnotation[];
    /** Extra facts listed in the hover popup. */
    readonly details?: readonly string[];
    /** Defaults to `extractLeadingComments`. */
    readonly comments?: CommentExtractor;
    /** Tells whether block comments can be nested. Defaults to `C_STYLE`. */
    readonly syntax?: CommentSyntax;
}

/** Collapses white space in `source` and clips it to `maxLength` characters for a card label. */
export function compactLabel(source: string | undefined, maxLength: number, fallback = '...'): string {
    return trimEnd(startOf(trim(collapseWhitespace(source ?? '')), maxLength)) || fallback;
}

/**
 * Returns the white space in front of a comment inserted on `firstBodyLine` of a block spanning `startLine`..`endLine`:
 * that of its first statement, or one step more than the block's own if it has none.
 */
export function bodyIndent(lines: readonly string[], startLine: number, firstBodyLine: number, endLine: number): string {
    const bodyLine = lines.slice(firstBodyLine, endLine).find((line) => !isBlank(line));
    if (bodyLine !== undefined) {
        return leadingWhitespace(bodyLine);
    }
    const indent = leadingWhitespace(lines[startLine] ?? '');
    return indent + (indent.includes('\t') ? '\t' : '    ');
}

/**
 * Describes those of the `blocks` that cannot be described from above, because their first line ends other code, by the
 * comment on their `insertionLine`. This requires all blocks of the file, enclosing ones first: a comment only describes one,
 * and that is the block starting directly below it, if there is one. If several blocks share the place for their comment, it
 * describes the outermost one, and the others are not describable.
 */
export function describeFromInside(
    blocks: readonly SemanticBlock[],
    lines: readonly string[],
    read: BodyCommentReader = (firstLine, endLine) => extractCommentsInside(lines, firstLine, endLine + 1),
): SemanticBlock[] {
    const startLines = new Set(blocks.map((block) => block.startLine));
    const codeLines = new Set(blocks.map((block) => block.annotationTargetLine));
    const takenCodeLines = new Set<number>();
    const takenBodies = new Set<number>();
    return blocks.map((block) => {
        const { annotationTargetLine: codeLine, insertionLine: firstLine } = block;
        if (firstLine === undefined || firstLine <= codeLine) {
            const isDescribable = claim(takenCodeLines, codeLine) && !CLOSING_BRACKET.test(lines[codeLine] ?? '');
            return isDescribable ? block : { ...block, isDescribable };
        }
        if (!claim(takenBodies, firstLine)) {
            return { ...block, isDescribable: false };
        }
        const comment = read(firstLine, block.endLine);
        if (comment !== undefined && !startsWithin(comment.lines, startLines)) {
            return {
                ...block,
                ...splitSummaryAndDescription(comment.prose),
                hasExplicitDescription: true,
                docLines: comment.lines,
                details: [...block.details, ...(comment.details ?? [])],
            };
        }
        let describedLine = firstLine;
        while (!codeLines.has(describedLine) && isLookedPast(lines[describedLine] ?? '')) {
            describedLine++;
        }
        const isJoined = COMMENT_START.test(lines[firstLine] ?? '') || codeLines.has(describedLine);
        return isJoined ? { ...block, insertionSuffix: '\n' } : block;
    });
}

/** Whether a comment above `line` can describe the code below it. */
function isLookedPast(line: string): boolean {
    return ATTRIBUTE.test(line) || isDirectiveForCodeBelow(line);
}

/** Adds `line` to the `taken` ones and returns whether it was not one of them yet. */
function claim(taken: Set<number>, line: number): boolean {
    const isFree = !taken.has(line);
    taken.add(line);
    return isFree;
}

function startsWithin({ start, end }: LineRange, startLines: ReadonlySet<number>): boolean {
    for (let line = start; line <= end; line++) {
        if (startLines.has(line)) {
            return true;
        }
    }
    return false;
}

/**
 * Builds the block described by `spec`, or returns `undefined` when it covers a single line.
 *
 * Leading comments extend the block upwards and become its summary and description. Those found below the first line,
 * i.e. behind attributes or decorators, are recorded as `docLines`.
 */
export function createBlock(lines: readonly string[], spec: BlockSpec): SemanticBlock | undefined {
    const { startLine, endLine, header, symbolName, annotations = [], details = [], comments = extractLeadingComments, syntax = C_STYLE } = spec;
    if (endLine <= startLine) {
        return undefined;
    }
    const extracted = comments(lines, startLine, endLine);
    const { summary, description } = splitSummaryAndDescription(extracted.lines);
    const hasExplicitDescription = summary !== '';
    const firstCommentLine = hasExplicitDescription ? extracted.firstCommentLine : undefined;
    const isBelowStart = firstCommentLine !== undefined && firstCommentLine > startLine;

    return newBlock({
        startLine: Math.min(startLine, firstCommentLine ?? startLine),
        endLine,
        summary: hasExplicitDescription ? summary : spec.fallbackSummary,
        description,
        kind: spec.kind,
        hasExplicitDescription,
        annotationTargetLine: startLine,
        commentTemplate: spec.template,
        badges: annotations.map((annotation) => annotation.compact),
        rawAnnotations: annotations.map((annotation) => annotation.full),
        ...(header !== undefined && { header }),
        ...(symbolName !== undefined && { symbolName }),
        ...(isBelowStart && { docLines: { start: firstCommentLine, end: lastCommentLine(lines, firstCommentLine, syntax) } }),
        details,
    });
}

/** Last line of the block comment or the run of line comments starting on `firstLine`. */
function lastCommentLine(lines: readonly string[], firstLine: number, syntax: CommentSyntax): number {
    if (trimStart(lines[firstLine] ?? '').startsWith('/*')) {
        return firstLine + blockCommentAt(lines, firstLine, syntax).length - 1;
    }
    const isLineComment = (line: number): boolean => trimStart(lines[line] ?? '').startsWith('//');
    let last = firstLine;
    while (isLineComment(last) && isLineComment(last + 1)) {
        last++;
    }
    return last;
}

function leadingWhitespace(line: string): string {
    let end = 0;
    while (isWhitespace(line.charAt(end))) {
        end++;
    }
    return line.slice(0, end);
}
