import type { SemanticBlockKind } from '../blocks/models.ts';
import { indentationOf } from '../text.ts';

/** Source code around a block to be described by a language model. */
export interface BlockContext {
    readonly blockCode: string;
    readonly beforeContext: string;
    readonly afterContext: string;
    readonly blockKind: SemanticBlockKind;
    /** Leading white space of the block's first line. */
    readonly indent: string;
    /** Name of the language in the prompt, e.g. `Rust`. */
    readonly languageName: string;
    /** Markdown tag of the code fences in the prompt. */
    readonly fenceTag: string;
}

/** Which code to extract; lines are 0-based and inclusive. */
export interface ContextRequest {
    readonly startLine: number;
    readonly endLine: number;
    readonly kind: SemanticBlockKind;
    readonly linesBefore?: number;
    readonly linesAfter?: number;
    readonly languageName?: string;
    readonly fenceTag?: string;
}

/** Extracts the code of a block and the lines around it, clamped to the file. */
export function extractBlockContext(lines: readonly string[], request: ContextRequest): BlockContext {
    const { kind, linesBefore = 25, linesAfter = 10, languageName = 'source', fenceTag = '' } = request;
    const lastLine = Math.max(lines.length - 1, 0);
    const start = Math.min(Math.max(request.startLine, 0), lastLine);
    const end = Math.min(Math.max(request.endLine, start), lastLine);
    const join = (from: number, to: number): string => lines.slice(from, to).join('\n');
    return {
        blockCode: join(start, end + 1),
        beforeContext: join(Math.max(start - Math.max(linesBefore, 0), 0), start),
        afterContext: join(end + 1, end + 1 + Math.max(linesAfter, 0)),
        blockKind: kind,
        indent: indentationOf(lines[start] ?? ''),
        languageName,
        fenceTag,
    };
}
