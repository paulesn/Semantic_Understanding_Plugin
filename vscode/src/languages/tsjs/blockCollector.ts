import { compareBlocks, type SemanticBlock, type SemanticBlockKind } from '../../core/blocks/models.ts';
import { isMarker } from '../../core/blocks/parser.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { type BodyComment, type ExtractedComments, extractLeadingComments, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { bodyIndent, createBlock, describeFromInside } from '../../core/lang/blockFactory.ts';
import type { OffsetRange } from '../../core/lang/languageSupport.ts';
import { isToolDirective } from '../../core/lang/toolDirectives.ts';
import type { SourceText } from '../../core/source.ts';
import { removePrefix, trim, trimStart } from '../../core/text.ts';
import type { SyntaxTree } from '../nodes.ts';
import { findJsDoc, hasProse, jsDocFacts } from './jsDocReader.ts';
import { isInJsxChildren } from './jsxContext.ts';
import type { Extent } from './syntax.ts';

/** What a construct contributes to its block, before position and comments are attached. */
export interface TsJsBlock {
    readonly kind: SemanticBlockKind;
    /** Summary shown while the block has no description of its own. */
    readonly label: string;
    /** Declaration text of a two-line card; missing for expressions and statements. */
    readonly header?: string;
    readonly symbolName?: string;
    readonly annotations?: readonly ExtractedAnnotation[];
    readonly details?: readonly string[];
    /**
     * Offset of the bracket opening the body. A block that cannot be described from above is described on the line after
     * it.
     */
    readonly bodyStart?: number | undefined;
}

const CLOSING_BRACKET = /^[})\]]/;
const JSX_COMMENT = /^[ \t-\r]*\{\/\*+[ \t-\r]*(.*?)[ \t-\r]*\*\/\}[ \t-\r]*$/;
const FALL_THROUGH = /\bfall(?:s|ing)?[ \t-\r-]?thr(?:ough|u)\b/i;

/**
 * Accumulates the blocks of one file, deciding which lines each covers and which comment describes it.
 *
 * Constructs must be added in pre-order (enclosing ones first): the outermost construct wins when several cover the same
 * lines, and owns the comment above when several start on the same line.
 */
export class BlockCollector {
    readonly #source: SourceText;
    readonly #tree: SyntaxTree;
    readonly #blocks: SemanticBlock[] = [];
    readonly #coveredSpans = new Set<string>();
    readonly #ownedStartLines = new Set<number>();

    constructor(source: SourceText, tree: SyntaxTree) {
        this.#source = source;
        this.#tree = tree;
    }

    /** The collected blocks ordered by start line, enclosing blocks first. */
    result(): SemanticBlock[] {
        const endLineByStart = new Map<number, number>();
        for (const { annotationTargetLine, endLine } of this.#blocks) {
            endLineByStart.set(annotationTargetLine, Math.max(endLineByStart.get(annotationTargetLine) ?? 0, endLine));
        }
        const covered = new Set<string>();
        const result = this.#blocks
            .map((block) => {
                // `} catch (e) {` ends one block and starts the next. Cards replace whole lines, so only one of them can have
                // it: the block it opens.
                const isShared = (endLineByStart.get(block.endLine) ?? 0) > block.endLine;
                return isShared ? { ...block, endLine: block.endLine - 1 } : block;
            })
            .filter(({ annotationTargetLine, endLine }) => {
                const key = `${annotationTargetLine}-${endLine}`;
                const isNew = endLine > annotationTargetLine && !covered.has(key);
                covered.add(key);
                return isNew;
            })
            .sort(compareBlocks);
        return describeFromInside(result, this.#source.lines, (firstLine) => this.#commentsInside(firstLine));
    }

    /** Whether `range` covers at least `minLines` lines. */
    spansLines({ start, end }: OffsetRange, minLines: number): boolean {
        return this.#lastLineOf({ start, end }) - this.#source.lineAt(start) + 1 >= minLines;
    }

    /**
     * Adds a block for the lines of `extent`, unless an enclosing construct already covers exactly these lines.
     *
     * It is described by the comment above it. When that place belongs to other code (`} catch (e) {`, or a callback inside
     * of an already described call), the first comment in its body is used instead, see `describeFromInside`.
     */
    add(extent: Extent, { label, bodyStart, details = [], ...properties }: TsJsBlock): void {
        const { lines } = this.#source;
        const startLine = this.#source.lineAt(extent.start);
        const keywordLine = this.#source.lineAt(extent.keywordStart);
        const endLine = this.#lastLineOf(extent);
        // A decorated one-liner is not worth folding: the code itself must span several lines
        if (endLine <= keywordLine || this.#coveredSpans.has(`${keywordLine}-${endLine}`)) {
            return;
        }
        this.#coveredSpans.add(`${keywordLine}-${endLine}`).add(`${startLine}-${endLine}`);

        const ownsLineAbove = this.#ownLineAbove(startLine);
        const lineInBody = bodyStart === undefined ? undefined : this.#source.lineAt(bodyStart) + 1;
        const firstBodyLine = !ownsLineAbove && lineInBody !== undefined && lineInBody <= endLine ? lineInBody : undefined;
        const isJsxChild = this.#startsInJsxChildren(startLine);
        const jsDocLines = properties.header === undefined ? undefined : findJsDoc(lines, startLine, keywordLine);
        const jsDoc = jsDocLines && lines.slice(jsDocLines.start, jsDocLines.end + 1);

        let comments = NO_COMMENTS;
        let template: SemanticBlock['commentTemplate'] = 'LINE_COMMENT';
        if (firstBodyLine === undefined && isJsxChild) {
            comments = ownsLineAbove ? this.#jsxCommentsAbove(startLine) : NO_COMMENTS;
            template = 'JSX_COMMENT';
        } else if (firstBodyLine === undefined) {
            comments = ownsLineAbove ? commentsAbove(lines, startLine, keywordLine) : NO_COMMENTS;
            // A second JSDoc would detach an existing one that only holds tags such as `@param`
            const isJsDocFree = jsDoc === undefined || hasProse(jsDoc);
            template = properties.header !== undefined && isJsDocFree ? 'BLOCK_DOC_LINE' : 'LINE_COMMENT';
        }
        const block = createBlock(lines, {
            ...properties,
            startLine,
            endLine,
            fallbackSummary: label,
            template,
            details: [...(jsDoc === undefined ? [] : jsDocFacts(jsDoc)), ...details],
            comments: () => comments,
        });
        if (block !== undefined) {
            this.#blocks.push({
                ...block,
                ...(firstBodyLine !== undefined && {
                    insertionLine: firstBodyLine,
                    insertionIndent: bodyIndent(lines, startLine, firstBodyLine, endLine),
                }),
            });
        }
    }

    #lastLineOf({ start, end }: OffsetRange): number {
        return this.#source.lineAt(Math.max(end - 1, start));
    }

    /**
     * Reserves the comment above `startLine` for the block starting there. Fails when an enclosing block starts on the same
     * line, or when the line first closes other code, whose last line that comment would be.
     */
    #ownLineAbove(startLine: number): boolean {
        const isFree = !this.#ownedStartLines.has(startLine);
        this.#ownedStartLines.add(startLine);
        return isFree && !CLOSING_BRACKET.test(trimStart(this.#source.line(startLine)));
    }

    /** Contiguous single-line `{/* ... *\/}` comments above `startLine`, read like `//` comments. */
    #jsxCommentsAbove(startLine: number): ExtractedComments {
        const comments: string[] = [];
        for (let line = startLine - 1; line >= 0; line--) {
            const body = JSX_COMMENT.exec(this.#source.line(line))?.[1];
            if (body === undefined) {
                break;
            }
            comments.unshift(`// ${body}`);
        }
        return proseOf(comments, startLine - comments.length);
    }

    /** Contiguous `//` lines starting on `firstLine`. */
    #commentsInside(firstLine: number): BodyComment | undefined {
        const lineAfter = this.#lineAfterComments(firstLine);
        const { lines: prose, firstCommentLine } = proseOf(this.#source.lines.slice(firstLine, lineAfter), firstLine);
        return firstCommentLine === undefined ? undefined : { prose, lines: { start: firstCommentLine, end: lineAfter - 1 } };
    }

    /** The first line from `firstLine` on without a `//` comment, or with one opening a `@step` or region. */
    #lineAfterComments(firstLine: number): number {
        let line = firstLine;
        while (line < this.#source.lines.length && isPlainComment(trim(this.#source.line(line)))) {
            line++;
        }
        return line;
    }

    #startsInJsxChildren(line: number): boolean {
        const text = this.#source.line(line);
        return isInJsxChildren(this.#tree, this.#source.offsetAt(line, text.length - trimStart(text).length));
    }
}

function commentsAbove(lines: readonly string[], startLine: number, keywordLine: number): ExtractedComments {
    const comments = extractLeadingComments(lines, startLine, keywordLine);
    // The conventional "falls through" remark above a `case` belongs to the previous one
    return FALL_THROUGH.test(comments.lines.at(-1) ?? '') ? NO_COMMENTS : comments;
}

/** Reads consecutive `//` `comments`, the first of which is on `firstLine`. */
function proseOf(comments: readonly string[], firstLine: number): ExtractedComments {
    const { lines, firstCommentLine } = extractLeadingComments([...comments, ''], comments.length, comments.length);
    return firstCommentLine === undefined ? NO_COMMENTS : { lines, firstCommentLine: firstLine + firstCommentLine };
}

function isPlainComment(trimmedLine: string): boolean {
    const body = trim(removePrefix(trimmedLine, '//'));
    return trimmedLine.startsWith('//') && !isMarker(body) && (!body.startsWith('@') || isToolDirective(body));
}
