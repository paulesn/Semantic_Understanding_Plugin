import { type ExtractedComments, extractLeadingComments, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { docToPlainLines } from '../../core/lang/docMarkup.ts';
import { removePrefix, trim, trimStart } from '../../core/text.ts';

const MARKDOWN_PREFIX = '///';
const INHERITED_DOC = '{@inheritDoc}';
const FALL_THROUGH = /\bfall(s|ing)?[ \t-\r-]?thr(ough|u)\b/i;

/**
 * Reads the prose of a Javadoc comment (classic or `///` Markdown) with source `text` starting on `startLine`. Block tags
 * and a bare `{@inheritDoc}` are not a description.
 */
export function javadoc(text: string, startLine: number): ExtractedComments {
    const lines = text.split('\n').map(trim);
    const content = isMarkdown(lines[0] ?? '') ? markdownProse(lines) : extractLeadingComments(lines, 0, lines.length - 1).lines;
    return withoutInheritedDoc({ lines: content, firstCommentLine: startLine });
}

/**
 * Reads the comment directly above `line`: contiguous `//` (or `///`) lines, or a doc comment, which may be separated from
 * `line` by annotations. A bare `{@inheritDoc}` is not a description here either.
 */
export function commentsAbove(lines: readonly string[], line: number): ExtractedComments {
    let firstLine = line;
    while (firstLine > 0 && isMarkdown(lines[firstLine - 1] ?? '')) {
        firstLine--;
    }
    if (firstLine < line) {
        return javadoc(lines.slice(firstLine, line).join('\n'), firstLine);
    }
    // Limited to one line so that comments of members behind a leading `@Annotation class A {` are not read
    return withoutInheritedDoc(extractLeadingComments(lines, line, line));
}

/** Whether `comments` end with the conventional "fall through" remark, which belongs to the previous `case`. */
export function isFallThroughRemark(comments: ExtractedComments): boolean {
    return FALL_THROUGH.test(comments.lines.at(-1) ?? '');
}

function withoutInheritedDoc(comments: ExtractedComments): ExtractedComments {
    const prose = comments.lines.filter((line) => line !== INHERITED_DOC);
    return prose.length === 0 ? NO_COMMENTS : { ...comments, lines: prose };
}

/** Whether `line` holds a Markdown doc comment, as opposed to a `//////////` separator. */
function isMarkdown(line: string): boolean {
    const trimmed = trimStart(line);
    return trimmed.startsWith(MARKDOWN_PREFIX) && !trimmed.startsWith(`${MARKDOWN_PREFIX}/`);
}

function markdownProse(lines: readonly string[]): string[] {
    const content = lines.map((line) => trim(removePrefix(line, MARKDOWN_PREFIX)));
    const firstTag = content.findIndex((line) => line.startsWith('@'));
    return docToPlainLines(firstTag < 0 ? content : content.slice(0, firstTag));
}
