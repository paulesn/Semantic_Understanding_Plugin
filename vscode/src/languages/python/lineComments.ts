import { isMarker, opensDescription } from '../../core/blocks/parser.ts';
import { type ExtractedComments, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { isToolDirective } from '../../core/lang/toolDirectives.ts';
import { hasLetterOrDigit, indentationOf, isBlank, removePrefix, trim } from '../../core/text.ts';

const ENCODING = /coding[:=][ \t]*[-_.a-zA-Z0-9]+/;

/**
 * The comment-only lines of one file. Assigns them to the statements they describe or trail, relying on indentation alone.
 *
 * Lines have to be registered with `add` because a line starting with `#` may as well be part of a string.
 */
export class PythonLineComments {
    readonly #lines: readonly string[];
    readonly #columns = new Map<number, number>();

    constructor(lines: readonly string[]) {
        this.#lines = lines;
    }

    /** Registers the comment starting at `column` of `line`. Comments following code are ignored. */
    add(line: number, column: number): void {
        if (isBlank(this.#lineAt(line).slice(0, column))) {
            this.#columns.set(line, column);
        }
    }

    /**
     * Returns the comment describing the statement on `statementLine`: the contiguous comment lines directly above it with
     * the same indentation (a deeper comment belongs to the suite above).
     *
     * Tool directives, separators, and the shebang and encoding lines are skipped. The search ends at a block marker, and
     * comments directly below a `@step` marker already describe that step.
     */
    describing(statementLine: number): ExtractedComments {
        const column = indentationOf(this.#lineAt(statementLine)).length;
        const prose: string[] = [];
        let firstProseLine: number | undefined;
        for (let line = statementLine - 1; this.#columns.get(line) === column; line--) {
            const comment = trim(this.#lineAt(line));
            const body = trim(removePrefix(comment, '#'));
            if (isMarker(body)) {
                if (opensDescription(body)) {
                    return NO_COMMENTS;
                }
                break;
            }
            if (hasLetterOrDigit(body) && !isToolDirective(body) && !isFileHeader(comment, line)) {
                prose.push(trim(removePrefix(comment.replace(/^#+/, ''), ':')));
                firstProseLine = line;
            }
        }
        return firstProseLine === undefined ? NO_COMMENTS : { lines: prose.reverse(), firstCommentLine: firstProseLine };
    }

    /**
     * Returns the last line of a suite whose code ends on `codeEndLine`, including the comments that follow it and are
     * indented deeper than the `headerIndentation` of the statement owning the suite.
     */
    endOfSuite(codeEndLine: number, headerIndentation: number): number {
        let end = codeEndLine;
        for (let line = codeEndLine + 1; line < this.#lines.length; line++) {
            if (isBlank(this.#lineAt(line))) {
                continue;
            }
            const column = this.#columns.get(line);
            if (column === undefined || column <= headerIndentation) {
                break;
            }
            end = line;
        }
        return end;
    }

    #lineAt(line: number): string {
        return this.#lines[line] ?? '';
    }
}

/** The shebang and PEP 263 encoding declaration. */
function isFileHeader(comment: string, line: number): boolean {
    return (line === 0 && comment.startsWith('#!')) || (line <= 1 && ENCODING.test(comment));
}
