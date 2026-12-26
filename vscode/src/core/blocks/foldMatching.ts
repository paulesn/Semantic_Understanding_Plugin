import { scanLines } from '../lang/commentScanner.ts';
import { type CommentSyntax, extractCommentBody } from '../lang/commentSyntax.ts';
import { isBlank, trim, trimEnd, trimStart } from '../text.ts';
import { containsLine, type LineRange, type SemanticBlock } from './models.ts';
import { isMarker } from './parser.ts';

/** Start of an annotation, decorator, or attribute. Java's `@interface` declares one instead. */
const ANNOTATION = /@(?!interface\b)[\w.:]+|#\[/y;
/** The end of a line behind the parameters on which the braces of a type are opened, as in TypeScript. */
const OPENED_TYPE = /\).*[:<|&,]\s*\{\s*$/;
/** A comment in JSX, whose braces are not those of a block. */
const JSX_COMMENT = /^\s*\{\/\*.*\*\/\}\s*$/;

/**
 * Tells the body fold of a block apart from folds of code that merely ends on the same line.
 *
 * Without closing braces, a Python function ends together with whatever its last statement is:
 * ```
 * def defaults():
 *     return {        # folding this dict must not collapse the whole function
 *         "a": 1,
 *     }
 * ```
 * The same happens in brace languages when several closing brackets share a line.
 */
export class BlockBodyIndex {
    readonly #lines: readonly string[];
    readonly #syntax: CommentSyntax;
    readonly #code: readonly string[];
    readonly #isIndentationBased: boolean;
    /** For each line, the earlier lines holding the brackets that are closed on it, outermost first. */
    readonly #openLinesByCloseLine: ReadonlyMap<number, readonly number[]>;

    constructor(lines: readonly string[], syntax: CommentSyntax) {
        this.#lines = lines;
        this.#syntax = syntax;
        this.#code = scanLines(lines, syntax).map(({ code }, line) => (JSX_COMMENT.test(lines[line] ?? '') ? '' : code));
        this.#isIndentationBased = syntax.indentationBased;
        this.#openLinesByCloseLine = matchBrackets(this.#code);
    }

    /**
     * Returns the last line of the header of `block`, i.e. the line its body opens on, or `undefined` if it cannot be
     * determined. An editor fold collapsing the block's body starts on or before this line.
     */
    bodyOpenLine(block: LineRangeOfBlock): number | undefined {
        if (block.startLine < 0 || block.endLine >= this.#code.length) {
            return undefined;
        }
        const colonLine = this.#isIndentationBased ? this.#suiteColonLine(block) : undefined;
        if (colonLine !== undefined) {
            return colonLine;
        }
        const lastOpened = this.#openLinesByCloseLine.get(block.endLine)?.find((line) => line >= block.startLine);
        // The body of `catch (...) {` in front of `} finally {` is closed on the line after the block. What is closed on its
        // last line then is only the last statement in there.
        const header = this.headerLines(block);
        if (lastOpened !== undefined && header.includes(lastOpened)) {
            return lastOpened;
        }
        return this.#openLinesByCloseLine.get(block.endLine + 1)?.find((line) => header.includes(line)) ?? lastOpened;
    }

    /**
     * Returns the lines of the header of `block` next to which an arrow stands for the whole block: the marker of a
     * comment-delimited one, otherwise its first code after comments and annotations, and the one its first body opens on if
     * the header is wrapped, such as `) {`. Unlike `bodyOpenLine`, that is the body of the `if` rather than of its `else`.
     * What is between them, such as parameters, does not count.
     */
    headerLines(block: LineRangeOfBlock): readonly number[] {
        const { startLine, endLine } = block;
        if (startLine < 0 || endLine >= this.#code.length) {
            return [];
        }
        if (isMarker(extractCommentBody(this.#syntax, trim(this.#lines[startLine] ?? '')) ?? '')) {
            return [startLine];
        }
        const first = this.#firstCodeLine(startLine, endLine);
        if (first === undefined) {
            return [];
        }
        const last = this.#isIndentationBased ? this.#suiteColonLine(block) : this.#wrappedBraceLine(first, endLine);
        return last === undefined || last === first ? [first] : [first, last];
    }

    /** The line with the brace that opens the body of a header starting on `firstLine`, unless it is that line itself. */
    #wrappedBraceLine(firstLine: number, endLine: number): number | undefined {
        let line = firstLine;
        for (;;) {
            if (this.#firstOpenBracket(line) === undefined) {
                // The header may go on, up to a brace that has a line of its own
                if (/[;,}]\s*$/.test(this.#code[line] ?? '') || ++line > endLine) {
                    return undefined;
                }
                if (trimStart(this.#code[line] ?? '').startsWith('{') && this.#firstOpenBracket(line) !== undefined) {
                    return line;
                }
                continue;
            }
            // Behind a condition, parameters, or arguments
            const next = this.#lineClosing(line, endLine);
            if (next === undefined || this.#opensBody(next)) {
                return next;
            }
            line = next;
        }
    }

    /** Whether `line` ends within a body, as opposed to a type in braces such as `): Promise<{`. */
    #opensBody(line: number): boolean {
        return this.#firstOpenBracket(line) === '{' && !OPENED_TYPE.test(this.#code[line] ?? '');
    }

    /** The first bracket on `line` that is not closed there. */
    #firstOpenBracket(line: number): string | undefined {
        const open: string[] = [];
        for (const [bracket] of (this.#code[line] ?? '').matchAll(/[([{)\]}]/g)) {
            if ('([{'.includes(bracket)) {
                open.push(bracket);
            } else {
                open.pop();
            }
        }
        return open[0];
    }

    /** The line up to `endLine` that closes the first bracket left open on `line`, unless that opens a body. */
    #lineClosing(line: number, endLine: number): number | undefined {
        if (this.#opensBody(line)) {
            return undefined;
        }
        let depth = 0;
        for (let index = line; index <= endLine; index++) {
            for (const [bracket] of (this.#code[index] ?? '').matchAll(/[([{)\]}]/g)) {
                if ('([{'.includes(bracket)) {
                    depth++;
                } else if (depth > 0 && --depth === 0 && index > line) {
                    return index;
                }
            }
        }
        return undefined;
    }

    #firstCodeLine(startLine: number, endLine: number): number | undefined {
        let line = startLine;
        let column = 0;
        while (line <= endLine) {
            const code = this.#code[line] ?? '';
            column += code.length - column - trimStart(code.slice(column)).length;
            if (column >= code.length) {
                line++;
                column = 0;
                continue;
            }
            ANNOTATION.lastIndex = column;
            const annotation = ANNOTATION.exec(code)?.[0];
            if (annotation === undefined) {
                return line;
            }
            // Arguments may follow, which may wrap
            let depth = annotation.endsWith('[') ? 1 : 0;
            column += annotation.length;
            while (depth > 0 || this.#code[line]?.[column] === '(') {
                const char = this.#code[line]?.[column++];
                if (char === undefined) {
                    if (++line > endLine) {
                        return undefined;
                    }
                    column = 0;
                } else if ('([{'.includes(char)) {
                    depth++;
                } else if (')]}'.includes(char)) {
                    depth--;
                }
            }
        }
        return undefined;
    }

    /** The line ending with the colon that introduces an indented suite. */
    #suiteColonLine(block: LineRangeOfBlock): number | undefined {
        let depth = 0;
        // Decorators may wrap
        const firstLine = this.#firstCodeLine(block.startLine, block.endLine) ?? block.endLine + 1;
        for (let line = firstLine; line <= block.endLine; line++) {
            const code = trimEnd(this.#code[line] ?? '');
            depth += (code.match(/[([{]/g)?.length ?? 0) - (code.match(/[)\]}]/g)?.length ?? 0);
            if (depth !== 0) {
                continue;
            }
            if (code.endsWith(':')) {
                return line;
            }
            // The first statement ended without introducing a suite, e.g. a multi-line comprehension
            if (!isBlank(code)) {
                return undefined;
            }
        }
        return undefined;
    }
}

type LineRangeOfBlock = Pick<SemanticBlock, 'startLine' | 'endLine'>;

function matchBrackets(code: readonly string[]): Map<number, number[]> {
    const openLinesByCloseLine = new Map<number, number[]>();
    const open: number[] = [];
    for (const [line, text] of code.entries()) {
        for (const [bracket] of text.matchAll(/[([{)\]}]/g)) {
            if ('([{'.includes(bracket)) {
                open.push(line);
                continue;
            }
            const openLine = open.pop();
            if (openLine !== undefined && openLine < line) {
                openLinesByCloseLine.set(line, [openLine, ...(openLinesByCloseLine.get(line) ?? [])]);
            }
        }
    }
    return openLinesByCloseLine;
}

/**
 * Finds the block collapsed by an editor fold: the one covering exactly the same lines, or else the innermost one that
 * ends with the fold and whose body the fold can stand for.
 *
 * @param bodyOpenLine Last header line of a block if known, see `BlockBodyIndex`. Folds starting below it belong to code
 *   inside of the block that happens to end together with it.
 */
export function matchBlockForFold(
    blocks: readonly SemanticBlock[],
    fold: LineRange,
    bodyOpenLine: (block: SemanticBlock) => number | undefined = () => undefined,
): SemanticBlock | undefined {
    const exact = blocks.find((block) => block.startLine === fold.start && block.endLine === fold.end);
    if (exact !== undefined) {
        return exact;
    }
    return blocks
        .filter((block) => block.endLine === fold.end)
        .filter((block) => containsLine({ start: block.startLine, end: bodyOpenLine(block) ?? block.endLine }, fold.start))
        .sort((a, b) => b.startLine - a.startLine)[0];
}

/**
 * Finds the narrowest block that has the arrow of an editor `fold` next to one of its `headerLines`, in case
 * `matchBlockForFold` finds none. Such folds may end anywhere in the block: language servers fold the branches of `if ... else` and `try ... catch` one
 * by one, and the comments of a step without its code.
 */
export function matchBlockForArrow(
    blocks: readonly SemanticBlock[],
    fold: LineRange,
    headerLines: (block: SemanticBlock) => readonly number[],
): SemanticBlock | undefined {
    return blocks
        .filter(({ startLine, endLine }) => startLine <= fold.start && fold.end <= endLine)
        .filter((block) => headerLines(block).includes(fold.start))
        .sort((a, b) => a.endLine - a.startLine - (b.endLine - b.startLine))[0];
}
