import type { LineRange } from '../blocks/models.ts';
import { scanLines } from '../lang/commentScanner.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { formatDescriptionComment } from '../lang/descriptionComments.ts';
import { cleanResponse } from '../llm/promptBuilder.ts';
import { indentationOf, isBlank, removeSuffix } from '../text.ts';
import type { CaretPosition } from './insertion.ts';

/** How to wrap selected lines in `@step` / `@end` markers. */
export interface CollectPlan {
    /** Complete lines inserted at the start of the first selected line, each ending with `\n`. */
    readonly opening: string;
    /** Text inserted at the end of the last selected line, starting with `\n`. */
    readonly closing: string;
    /** End of the summary once both are inserted. */
    readonly caret: CaretPosition;
}

/** Start and end of a selection, structurally compatible with VS Code's `Range`. */
export interface SelectedRange {
    readonly start: { readonly line: number; readonly character: number };
    readonly end: { readonly line: number; readonly character: number };
}

/**
 * Returns the lines touched by a selection, or `undefined` if nothing is selected. A line is not included if the
 * selection merely ends in front of its first character.
 */
export function selectedLines({ start, end }: SelectedRange): LineRange | undefined {
    if (start.line === end.line) {
        return start.character === end.character ? undefined : { start: start.line, end: end.line };
    }
    return { start: start.line, end: end.character === 0 ? end.line - 1 : end.line };
}

/**
 * Plans how to turn the `selected` lines into a semantic block whose summary the user types.
 *
 * @param syntax Comment syntax in effect at the first character of the first selected line.
 */
export function planCollect(lines: readonly string[], selected: LineRange, syntax: CommentSyntax): CollectPlan {
    const indent = commonIndentation(lines, selected, syntax);
    const beforeCaret = `${indent}${syntax.linePrefix} @step: `;
    return {
        opening: `${beforeCaret}${closingDelimiter(syntax)}\n`,
        closing: closingMarker(indent, syntax),
        caret: { line: selected.start, column: beforeCaret.length },
    };
}

/**
 * Plans how to turn the `selected` lines into a semantic block described by a raw model response, or returns
 * `undefined` if the response contains no usable text.
 *
 * @param syntax Comment syntax in effect at the first character of the first selected line.
 */
export function planCollectWithResponse(
    lines: readonly string[],
    selected: LineRange,
    syntax: CommentSyntax,
    rawResponse: string,
): CollectPlan | undefined {
    const [summary, ...details] = cleanResponse(rawResponse, syntax);
    if (summary === undefined) {
        return undefined;
    }
    const indent = commonIndentation(lines, selected, syntax);
    const opening = formatDescriptionComment([`@step: ${summary}`, ...details], indent, 'LINE_COMMENT', syntax);
    const stepLine = opening.slice(0, opening.indexOf('\n'));
    return {
        opening,
        closing: closingMarker(indent, syntax),
        caret: { line: selected.start, column: removeSuffix(stepLine, closingDelimiter(syntax)).length },
    };
}

/** Smallest indentation of the non-blank lines in `range`, ignoring the contents of multi-line strings. */
export function commonIndentation(lines: readonly string[], range: LineRange, syntax: CommentSyntax): string {
    const selected = lines.slice(range.start, range.end + 1);
    const scanned = scanLines(selected, syntax);
    const [first = indentationOf(selected[0] ?? ''), ...others] = selected
        .filter((line, index) => scanned[index]?.start !== 'STRING' && !isBlank(line))
        .map(indentationOf);
    return others.reduce((shortest, indent) => (indent.length < shortest.length ? indent : shortest), first);
}

function closingMarker(indent: string, syntax: CommentSyntax): string {
    return `\n${indent}${syntax.linePrefix} @end${closingDelimiter(syntax)}`;
}

function closingDelimiter(syntax: CommentSyntax): string {
    return syntax.lineSuffix === '' ? '' : ` ${syntax.lineSuffix}`;
}
