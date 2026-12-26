import type { SemanticBlock } from '../blocks/models.ts';
import { scanLines } from '../lang/commentScanner.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { isBlank, trimEnd, trimStart } from '../text.ts';

/** One version of a file, prepared for being compared with another one. */
export interface TextVersion {
    /** What each line is compared by, `undefined` for those that do not count because they are blank. */
    readonly keys: readonly (string | undefined)[];
    /** The keys of the lines that count. */
    readonly lines: readonly string[];
    /** The number of each of the `lines` in the text. */
    readonly lineNumbers: readonly number[];
    /** All blocks, ordered by start line, then larger blocks first. */
    readonly blocks: readonly SemanticBlock[];
}

/**
 * Prepares the `lines` of a file with its `blocks`.
 *
 * Blank lines and white space around the code do not count, so that code merely wrapped in an `if` is not taken for changed.
 * They do inside of strings, and indentation does where it delimits scopes.
 */
export function textVersion(lines: readonly string[], blocks: readonly SemanticBlock[], syntax: CommentSyntax): TextVersion {
    const keys = scanLines(lines, syntax).map(({ start, end }, index) => {
        const line = lines[index] ?? '';
        if (isBlank(line) && start !== 'STRING' && end !== 'STRING') {
            return undefined;
        }
        const indented = syntax.indentationBased || start === 'STRING' ? line : trimStart(line);
        return end === 'STRING' ? indented : trimEnd(indented);
    });
    return {
        keys,
        lines: keys.filter((key) => key !== undefined),
        lineNumbers: keys.flatMap((key, line) => (key === undefined ? [] : [line])),
        blocks,
    };
}

/** Whether both versions have the same lines in the same order. */
export function hasSameLines({ lines }: TextVersion, { lines: others }: TextVersion): boolean {
    return lines.length === others.length && lines.every((line, index) => line === others[index]);
}

/** All lines of `block` that count, with its comments and annotations. */
export function codeOf({ keys }: TextVersion, { startLine, endLine }: SemanticBlock): string {
    return keys
        .slice(startLine, endLine + 1)
        .filter((key) => key !== undefined)
        .join('\n');
}
