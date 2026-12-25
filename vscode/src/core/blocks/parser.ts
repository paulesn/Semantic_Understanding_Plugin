import { scanLines } from '../lang/commentScanner.ts';
import { type CommentSyntax, extractCommentBody } from '../lang/commentSyntax.ts';
import { isToolDirective } from '../lang/toolDirectives.ts';
import type { SourceText } from '../source.ts';
import { isBlank, trim } from '../text.ts';
import { kindFromTag, newBlock, type SemanticBlock, type SemanticBlockKind } from './models.ts';

const STEP = /^[ \t-\r]*@step(?:\(([^)]+)\))?[ \t-\r]*:[ \t-\r]*(.*)$/;
const STEP_END = /^[ \t-\r]*@end\b.*$/;
const STEP_DESCRIPTION = /^[ \t-\r]*@desc[ \t-\r]*:[ \t-\r]*(.*)$/;
const REGION = /^[ \t-\r]*#?region(?:[ \t-\r]+(.*))?$/;
const REGION_END = /^[ \t-\r]*#?endregion\b.*$/;
const MARKERS = [STEP, STEP_DESCRIPTION, STEP_END, REGION, REGION_END];

/**
 * Whether `commentBody` (delimiters stripped) structures a comment-delimited block (`@step`, `@desc`, `@end`, `region`,
 * `endregion`) and thus never describes the code next to it.
 */
export function isMarker(commentBody: string): boolean {
    return MARKERS.some((marker) => marker.test(commentBody));
}

/**
 * Whether the comment lines directly below a comment with `commentBody` continue the description of a comment-delimited
 * block (`@step`, `@desc`) and thus do not describe the code following them.
 */
export function opensDescription(commentBody: string): boolean {
    return commentBody.startsWith('@step') || commentBody.startsWith('@desc');
}

interface OpenBlock {
    readonly startLine: number;
    readonly summary: string;
    readonly kind: SemanticBlockKind;
    readonly depth: number;
    readonly isRegion: boolean;
    readonly descriptionLines: string[];
    collectingDescription: boolean;
}

/**
 * Finds the blocks delimited by `@step: ...` / `@end` and, unless `includeRegions` is off, `region ...` / `endregion`
 * comments, ordered by start line. Unclosed openers and unmatched closers are ignored, and so are markers inside of
 * multi-line strings and block comments.
 */
export function parseVirtualBlocks(source: SourceText, syntax: CommentSyntax, includeRegions = true): SemanticBlock[] {
    const scanned = scanLines(source.lines, syntax);
    const stack: OpenBlock[] = [];
    const completed: SemanticBlock[] = [];

    const open = (block: Pick<OpenBlock, 'startLine' | 'summary' | 'kind' | 'isRegion'>): void => {
        stopCollecting();
        stack.push({ ...block, depth: stack.length, descriptionLines: [], collectingDescription: !block.isRegion });
    };
    const close = (isRegion: boolean, endLine: number): void => {
        // Openers nested in the closed block have lost their end marker
        const index = stack.findLastIndex((candidate) => candidate.isRegion === isRegion);
        const [opener] = index < 0 ? [] : stack.splice(index);
        if (opener !== undefined) {
            const { startLine, summary, kind, depth, descriptionLines } = opener;
            completed.push(newBlock({ startLine, endLine, summary, description: trim(descriptionLines.join('\n')), kind, depth }));
        }
    };
    const stopCollecting = (): void => {
        const top = stack.at(-1);
        if (top !== undefined) {
            top.collectingDescription = false;
        }
    };

    for (const [line, rawLine] of source.lines.entries()) {
        const trimmed = trim(rawLine);
        const body = scanned[line]?.start === 'CODE' ? extractCommentBody(syntax, trimmed) : undefined;
        if (body === undefined) {
            stopCollecting();
            continue;
        }

        const step = STEP.exec(body);
        if (step !== null) {
            const [, tag = '', summary = ''] = step;
            const kind = kindFromTag(isBlank(tag) ? undefined : tag);
            open({ startLine: line, summary: trim(summary) || 'Semantic Step', kind, isRegion: false });
            continue;
        }
        if (STEP_END.test(body)) {
            close(false, line);
            continue;
        }
        const region = includeRegions ? REGION.exec(body) : null;
        if (region !== null) {
            open({ startLine: line, summary: trim(region[1] ?? '') || 'Region', kind: 'REGION', isRegion: true });
            continue;
        }
        if (includeRegions && REGION_END.test(body)) {
            close(true, line);
            continue;
        }

        const top = stack.at(-1);
        if (top?.collectingDescription !== true) {
            continue;
        }
        const description = STEP_DESCRIPTION.exec(body)?.[1] ?? (isProse(trimmed, body) ? body : undefined);
        if (description === undefined) {
            top.collectingDescription = false;
        } else if (!isBlank(description)) {
            top.descriptionLines.push(trim(description));
        }
    }
    return completed.sort((a, b) => a.startLine - b.startLine);
}

/**
 * Whether a comment line can continue the open step's description. `///` and `//!` document the following declaration
 * (or the enclosing module), markers and tool directives describe nothing.
 */
function isProse(trimmedLine: string, commentBody: string): boolean {
    return !trimmedLine.startsWith('///') && !trimmedLine.startsWith('//!') && !isMarker(commentBody) && !isToolDirective(commentBody);
}
