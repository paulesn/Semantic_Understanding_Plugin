import { trim, trimEnd } from '../text.ts';

/** Measures the width of text in the unit used for the maximum width, e.g. pixels. */
export type MeasureText = (text: string) => number;

/** What `wrapCommentLines` lays out. */
export interface CommentText {
    readonly summary: string;
    /** Further lines of the description; only used if there is room for more than one line. */
    readonly description: string;
    /** Whether the summary was written by a person, as opposed to a label derived from the code. */
    readonly isDescribed: boolean;
}

const ELLIPSIS = '…';
const MIN_WIDTH = 20;

/**
 * Wraps the summary and description of a block into at most `maxLines` lines of at most `maxWidth`, ending the last one
 * with `…` if there is more.
 */
export function wrapCommentLines(
    { summary, description, isDescribed }: CommentText,
    maxLines: number,
    maxWidth: number,
    measure: MeasureText,
): string[] {
    const width = Math.max(maxWidth, MIN_WIDTH);
    if (maxLines <= 1 || !isDescribed) {
        return [clipToWidth(summary, width, measure)];
    }
    const paragraphs = [summary, ...description.split('\n')].map(trim).filter((paragraph) => paragraph !== '');
    const wrapped: string[] = [];
    for (const [index, paragraph] of paragraphs.entries()) {
        const isLastParagraph = index === paragraphs.length - 1;
        const words = paragraph.split(/[ \t-\r]+/);
        while (words.length > 0) {
            const fitting = countFittingWords(words, width, measure);
            const isLastLine = wrapped.length === maxLines - 1;
            if (isLastLine && (fitting < words.length || !isLastParagraph)) {
                const isParagraphCut = fitting < words.length;
                const text = isParagraphCut ? words.slice(0, fitting + 1).join(' ') : `${words.join(' ')} ${ELLIPSIS}`;
                return [...wrapped, endWithEllipsis(clipToWidth(text, width, measure), width, measure)];
            }
            // A single word may be wider than the line
            wrapped.push(clipToWidth(words.splice(0, Math.max(fitting, 1)).join(' '), width, measure));
        }
    }
    return wrapped.length === 0 ? [''] : wrapped;
}

function countFittingWords(words: readonly string[], width: number, measure: MeasureText): number {
    let count = 0;
    while (count < words.length && measure(words.slice(0, count + 1).join(' ')) <= width) {
        count++;
    }
    return count;
}

function endWithEllipsis(text: string, width: number, measure: MeasureText): string {
    return text.endsWith(ELLIPSIS) ? text : clipToWidth(`${text}${ELLIPSIS}`, width, measure);
}

/** Shortens `text` to `maxWidth`, replacing what does not fit by `…`. */
export function clipToWidth(text: string, maxWidth: number, measure: MeasureText): string {
    if (measure(text) <= maxWidth) {
        return text;
    }
    const available = maxWidth - measure(ELLIPSIS);
    if (available <= 0) {
        return ELLIPSIS;
    }
    let end = text.length;
    while (end > 0 && measure(text.slice(0, end)) > available) {
        end--;
    }
    return trimEnd(text.slice(0, end)) + ELLIPSIS;
}

/** Number of columns by which `line` is indented, expanding tabs by `tabSize`. */
export function computeIndentColumns(line: string, tabSize = 4): number {
    let columns = 0;
    for (const char of line) {
        if (char === ' ') {
            columns++;
        } else if (char === '\t') {
            columns += Math.max(tabSize, 1);
        } else {
            break;
        }
    }
    return columns;
}

/** A declaration header split around the symbol to highlight. */
export interface SplitHeader {
    readonly prefix: string;
    /** Empty if the header does not contain the symbol; `prefix` is the whole header then. */
    readonly symbol: string;
    readonly suffix: string;
}

/** Splits `header` around the first occurrence of `symbolName` as a whole word. */
export function splitHeaderAroundSymbol(header: string, symbolName: string | undefined): SplitHeader {
    const symbol = trim(symbolName ?? '');
    const isWordPart = (char: string): boolean => /^\w$/.test(char);
    if (symbol !== '') {
        for (let start = header.indexOf(symbol); start >= 0; start = header.indexOf(symbol, start + 1)) {
            const end = start + symbol.length;
            if (!isWordPart(header.charAt(start - 1)) && !isWordPart(header.charAt(end))) {
                return { prefix: header.slice(0, start), symbol, suffix: header.slice(end) };
            }
        }
    }
    return { prefix: header, symbol: '', suffix: '' };
}
