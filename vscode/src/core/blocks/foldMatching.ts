import { scanLines } from '../lang/commentScanner.ts';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { isBlank, trimEnd, trimStart } from '../text.ts';
import { containsLine, type LineRange, type SemanticBlock } from './models.ts';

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
    readonly #code: readonly string[];
    readonly #isIndentationBased: boolean;
    /** For each line, the earlier lines holding the brackets that are closed on it, outermost first. */
    readonly #openLinesByCloseLine: ReadonlyMap<number, readonly number[]>;

    constructor(lines: readonly string[], syntax: CommentSyntax) {
        this.#code = scanLines(lines, syntax).map((line) => line.code);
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
        return colonLine ?? this.#openLinesByCloseLine.get(block.endLine)?.find((line) => line >= block.startLine);
    }

    /** The line ending with the colon that introduces an indented suite. */
    #suiteColonLine(block: LineRangeOfBlock): number | undefined {
        let depth = 0;
        for (let line = block.startLine; line <= block.endLine; line++) {
            const code = trimEnd(this.#code[line] ?? '');
            depth += (code.match(/[([{]/g)?.length ?? 0) - (code.match(/[)\]}]/g)?.length ?? 0);
            if (depth !== 0) {
                continue;
            }
            if (code.endsWith(':')) {
                return line;
            }
            // The first statement ended without introducing a suite, e.g. a multi-line comprehension
            if (!isBlank(code) && !trimStart(code).startsWith('@')) {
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
