import type { LineRange } from '../../core/blocks/models.ts';
import { isMarker, opensDescription } from '../../core/blocks/parser.ts';
import { isToolDirective } from '../../core/lang/toolDirectives.ts';
import { hasLetterOrDigit, removePrefix, removeSuffix, trim } from '../../core/text.ts';
import { type DoxygenText, interpretDoxygen } from './doxygen.ts';
import type { SourceComment } from './tokens.ts';

/** Description taken from the comment on `lines`. */
export interface CppDoc extends DoxygenText {
    readonly lines: LineRange;
}

type Style = 'DOC_LINE' | 'PLAIN_LINE' | 'BLOCK';

/** Comments that belong together, with their text line by line. */
interface Group {
    readonly firstLine: number;
    /** Where the text begins, below any rulers and tool directives. */
    readonly firstTextLine: number;
    readonly content: readonly string[];
}

const EXPORT_MACRO = /^[ \t-\r]*_*[A-Z][A-Z0-9_]+[ \t-\r]*$/;
const LEGAL_NOTICE = /\bSPDX-License-Identifier|\bCopyright[ \t-\r]+(?:\(c\)|©|\d{4})/i;
const TRAILING_DOC = /^(?:\/\/\/|\/\/!|\/\*\*|\/\*!)</;
const LINE_BREAK = /\r\n|\n|\r/;

/** Finds the comments describing code. */
export class DocComments {
    readonly #sourceLines: readonly string[];
    /** Comments with their lines to themselves, by last line. Others belong to the code they share a line with. */
    readonly #commentByEndLine: ReadonlyMap<number, SourceComment>;
    /** Trailing member documentation (`int size(); ///< Number of items`), by first line. */
    readonly #trailingDocs: ReadonlyMap<number, SourceComment>;

    /**
     * @param comments All comments of the file.
     * @param sourceLines The file's lines, used to look past export macros on a line of their own.
     */
    constructor(comments: readonly SourceComment[], sourceLines: readonly string[]) {
        this.#sourceLines = sourceLines;
        this.#commentByEndLine = new Map(comments.filter((it) => it.ownsLines).map((it) => [it.endLine, it]));
        this.#trailingDocs = new Map(comments.filter((it) => isTrailingDoc(it)).map((it) => [it.line, it]));
    }

    /**
     * Returns the description ending directly above `line`: Doxygen (`///`, `//!`, and block comments) or ordinary comments.
     * A comment that says nothing about the code, such as `// NOLINTNEXTLINE`, is looked past.
     */
    above(line: number): CppDoc | undefined {
        let last = line - 1;
        while (last >= 0 && EXPORT_MACRO.test(this.#sourceLines[last] ?? '')) {
            last--;
        }
        const skippedDetails: string[] = [];
        let firstTextLine = line;
        for (;;) {
            const comment = this.#commentByEndLine.get(last);
            const group = comment && this.#groupEndingWith(comment);
            if (group === undefined) {
                return docWithoutProse(skippedDetails, { start: firstTextLine, end: line - 1 });
            }
            const { prose, details } = interpretDoxygen(group.content);
            if (prose.length > 0) {
                return { prose, details: [...details, ...skippedDetails], lines: { start: group.firstTextLine, end: line - 1 } };
            }
            skippedDetails.unshift(...details);
            if (group.content.some((text) => text !== '')) {
                firstTextLine = group.firstTextLine;
            }
            last = group.firstLine - 1;
        }
    }

    /** Returns the `//` comment starting exactly on `firstLine` in a body that ends on `endLine`. */
    inside(firstLine: number, endLine: number): CppDoc | undefined {
        const content: string[] = [];
        let line = firstLine;
        for (; line <= endLine; line++) {
            const comment = this.#commentByEndLine.get(line);
            if (comment?.line !== line || styleOf(comment) !== 'PLAIN_LINE') {
                break;
            }
            const body = trim(removePrefix(comment.text, '//'));
            if (isMarker(body)) {
                break;
            }
            content.push(body);
        }
        const { prose, details } = interpretDoxygen(content.filter(isMeaningful));
        return prose.length === 0 ? undefined : { prose, details, lines: { start: firstLine, end: line - 1 } };
    }

    /** Returns the documentation written behind the declaration covering `lines`. */
    trailing({ start, end }: LineRange): CppDoc | undefined {
        for (let line = start; line <= end; line++) {
            const comment = this.#trailingDocs.get(line);
            if (comment !== undefined) {
                const { prose, details } = interpretDoxygen(contentOf(comment).map((it) => trim(removePrefix(it, '<'))));
                return prose.length === 0 ? undefined : { prose, details, lines: { start: comment.line, end: comment.endLine } };
            }
        }
        return undefined;
    }

    /** Collects the comments that belong together with `last`; `undefined` if they do not describe the code below. */
    #groupEndingWith(last: SourceComment): Group | undefined {
        const style = styleOf(last);
        if (isTrailingDoc(last)) {
            return undefined;
        }
        if (style === 'BLOCK') {
            return groupOf(last.line, last.line, contentOf(last));
        }

        const content: string[][] = [];
        let firstLine = last.line;
        let firstTextLine = last.line;
        let comment: SourceComment | undefined = last;
        while (comment !== undefined && styleOf(comment) === style && !isTrailingDoc(comment)) {
            const lines = contentOf(comment);
            const [firstText = ''] = lines;
            if (style === 'PLAIN_LINE' && isMarker(firstText)) {
                // The lines below an opening marker already describe that step
                if (opensDescription(firstText)) {
                    return undefined;
                }
                break;
            }
            content.push(lines);
            firstLine = comment.line;
            if (lines.some((text) => text !== '' && isMeaningful(text))) {
                firstTextLine = firstLine;
            }
            comment = this.#commentByEndLine.get(firstLine - 1);
        }
        return groupOf(firstLine, firstTextLine, content.reverse().flat());
    }
}

function groupOf(firstLine: number, firstTextLine: number, content: readonly string[]): Group | undefined {
    if (content.length === 0 || content.some((line) => LEGAL_NOTICE.test(line))) {
        return undefined;
    }
    return { firstLine, firstTextLine, content: content.filter(isMeaningful) };
}

function docWithoutProse(details: readonly string[], lines: LineRange): CppDoc | undefined {
    if (lines.start > lines.end) {
        return undefined;
    }
    // `/// @return The number of items` alone still tells what the function is for
    const index = details.findIndex((detail) => detail.startsWith('Returns '));
    return index < 0
        ? { prose: [], details, lines }
        : { prose: details.slice(index, index + 1), details: details.toSpliced(index, 1), lines };
}

function styleOf({ text }: SourceComment): Style {
    if (text.startsWith('/*')) {
        return 'BLOCK';
    }
    return text.startsWith('//!') || (text.startsWith('///') && !text.startsWith('////')) ? 'DOC_LINE' : 'PLAIN_LINE';
}

function isTrailingDoc({ text }: SourceComment): boolean {
    return TRAILING_DOC.test(text);
}

/** Comment text without delimiters, line by line. */
function contentOf(comment: SourceComment): string[] {
    const { text } = comment;
    switch (styleOf(comment)) {
        case 'DOC_LINE':
            return text.split(LINE_BREAK).map((line) => trim(removePrefix(removePrefix(line, '///'), '//!')));
        case 'PLAIN_LINE':
            return text.split(LINE_BREAK).map((line) => trim(removePrefix(line, '//')));
        case 'BLOCK':
            return removeSuffix(text, '*/')
                .split(LINE_BREAK)
                .map((line, index) => trim(index === 0 ? line.replace(/^\/\*[*!]*/, '') : trim(line).replace(/^\*+/, '')));
    }
}

/** Keeps blank lines, which separate paragraphs, but no rulers and tool directives. */
function isMeaningful(line: string): boolean {
    return line === '' || (hasLetterOrDigit(line) && !isToolDirective(line));
}
