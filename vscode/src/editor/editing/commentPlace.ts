import type { LineRange, SemanticBlock } from '../../core/blocks/models.ts';
import { insertionPoint } from '../../core/edit/insertion.ts';
import { CodeLines, type LanguageTraits } from './codeLines.ts';

/** The code comments are inserted into. */
export interface CommentableSource {
    /** Lines without line breaks. */
    readonly lines: readonly string[];
    readonly language: LanguageTraits;
}

/**
 * Tells the user why no description can be written for `block`, which begins on `startLine` now, or returns `undefined` if
 * it can: it would describe other code, become part of a string, or break a statement or macro.
 */
export function descriptionObstacle({ lines, language }: CommentableSource, block: SemanticBlock, startLine: number): string | undefined {
    if (!block.isDescribable) {
        return 'No description can be added here because the block shares its first line with other code.';
    }
    const { line } = insertionPoint(block, startLine, lines);
    const code = new CodeLines(lines, language);
    if (!code.isCodeAt(line, 'start')) {
        return 'No description can be added here because the block begins inside of a string or comment.';
    }
    return code.isSpliced(line) ? 'No description can be added here because a backslash joins the block with the line above it.' : undefined;
}

/** Tells the user why markers cannot be put around the lines `selected`, or returns `undefined` if they can. */
export function markerObstacle({ lines, language }: CommentableSource, { start, end }: LineRange): string | undefined {
    const code = new CodeLines(lines, language);
    if (!code.isCodeAt(start, 'start') || !code.isCodeAt(end, 'end')) {
        return 'The selection begins or ends inside of a string or comment.';
    }
    return code.isSpliced(start) || code.isSpliced(end + 1)
        ? 'The selection begins or ends between lines that are joined by a backslash.'
        : undefined;
}
