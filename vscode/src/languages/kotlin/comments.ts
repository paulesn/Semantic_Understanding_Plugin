import { type ExtractedComments, extractLeadingComments, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { JVM_STYLE } from '../../core/lang/commentSyntax.ts';

/** Reads the comment directly above `line`. */
export function commentsAbove(lines: readonly string[], line: number): ExtractedComments {
    return extractLeadingComments(lines, line, line, JVM_STYLE);
}

/** Reads the prose of the KDoc comment with source `text` starting on `startLine`. */
export function kdocProse(text: string, startLine: number): ExtractedComments {
    const source = text.split('\n');
    const { lines } = extractLeadingComments(source, 0, source.length - 1, JVM_STYLE);
    return lines.length === 0 ? NO_COMMENTS : { lines, firstCommentLine: startLine };
}
