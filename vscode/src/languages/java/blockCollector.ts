import { compareBlocks, type LineRange, type SemanticBlock } from '../../core/blocks/models.ts';
import { type ExtractedComments, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { type BlockSpec, bodyIndent, createBlock, describeFromInside } from '../../core/lang/blockFactory.ts';
import type { SourceText } from '../../core/source.ts';
import { trimStart } from '../../core/text.ts';

/** Reads the comment directly above the 0-based `line`. */
export type CommentReader = (lines: readonly string[], line: number) => ExtractedComments;

/**
 * Accumulates the blocks of a file in a language with `{}` bodies, deciding which comment describes each of them.
 *
 * Blocks must be added in pre-order: the outermost construct starting on a line owns the comment above that line.
 */
export class BlockCollector {
    readonly #source: SourceText;
    readonly #commentsAbove: CommentReader;
    readonly #blocks: SemanticBlock[] = [];
    /** Lines on which a block already starts. */
    readonly #startLines = new Set<number>();

    constructor(source: SourceText, commentsAbove: CommentReader) {
        this.#source = source;
        this.#commentsAbove = commentsAbove;
    }

    /** Lines of the code from `start` up to `end`, which must not include comments. */
    linesOf(start: number, end: number): LineRange {
        return { start: this.#source.lineAt(start), end: this.#source.lineAt(Math.max(end - 1, start)) };
    }

    /**
     * Reserves the comment above `startLine` for the block starting there. Finds nothing if an enclosing block starts on
     * the same line, or if the line first closes other code, whose last line that comment would be.
     */
    takeCommentAbove(startLine: number): ExtractedComments | undefined {
        if (this.#startLines.has(startLine)) {
            return undefined;
        }
        this.#startLines.add(startLine);
        const { lines } = this.#source;
        return /^[})\]]/.test(trimStart(lines[startLine] ?? '')) ? undefined : this.#commentsAbove(lines, startLine);
    }

    /** Adds the block described by `spec` and `comments` unless it covers a single line. */
    add(spec: BlockSpec, comments: ExtractedComments): void {
        const block = createBlock(this.#source.lines, { ...spec, comments: () => comments });
        if (block !== undefined) {
            this.#blocks.push(block);
        }
    }

    /**
     * Adds a block for code that is no declaration. Its description is the comment above it or, when that place belongs to
     * other code (`} catch (...) {`, a lambda inside of an already described call), the first comment in its body, see
     * `describeFromInside`.
     *
     * @param bodyOpening Offset of the token behind which the body begins.
     */
    addCode(spec: Omit<BlockSpec, 'template'>, bodyOpening?: number): void {
        const { startLine, endLine } = spec;
        if (endLine <= startLine) {
            return;
        }
        const block = { ...spec, template: 'LINE_COMMENT' } as const;
        const above = this.takeCommentAbove(startLine);
        const firstBodyLine = bodyOpening === undefined ? undefined : this.#source.lineAt(bodyOpening) + 1;
        if (above !== undefined || firstBodyLine === undefined || firstBodyLine > endLine) {
            this.add(block, above ?? NO_COMMENTS);
            return;
        }
        const { lines } = this.#source;
        const created = createBlock(lines, { ...block, comments: () => NO_COMMENTS });
        if (created !== undefined) {
            this.#blocks.push({
                ...created,
                insertionLine: firstBodyLine,
                insertionIndent: bodyIndent(lines, startLine, firstBodyLine, endLine),
            });
        }
    }

    /** The collected blocks in document order, enclosing blocks first, without duplicates and shared boundary lines. */
    result(): SemanticBlock[] {
        const endLines = new Map<number, number>();
        for (const { annotationTargetLine, endLine } of this.#blocks) {
            endLines.set(annotationTargetLine, Math.max(endLines.get(annotationTargetLine) ?? 0, endLine));
        }
        const spans = new Set<string>();
        const result: SemanticBlock[] = [];
        for (const block of this.#blocks) {
            // `} catch (...) {` and `}, () -> {` close one block and open the next. Cards replace whole lines, so only one
            // of them can have it: the block it opens.
            const isShared = (endLines.get(block.endLine) ?? 0) > block.endLine;
            const endLine = isShared ? block.endLine - 1 : block.endLine;
            const span = `${block.annotationTargetLine}-${endLine}`;
            if (endLine > block.annotationTargetLine && !spans.has(span)) {
                spans.add(span);
                result.push(isShared ? { ...block, endLine } : block);
            }
        }
        return describeFromInside(result.sort(compareBlocks), this.#source.lines);
    }
}
