import type { Node } from 'web-tree-sitter';
import { compareBlocks, type SemanticBlock } from '../../core/blocks/models.ts';
import { type ExtractedAnnotation, rustAttribute } from '../../core/lang/annotationBadges.ts';
import { bodyIndent, createBlock, describeFromInside } from '../../core/lang/blockFactory.ts';
import { NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { RUST_STYLE } from '../../core/lang/commentSyntax.ts';
import type { ParsedSource } from '../../core/source.ts';
import { collapseWhitespace, trimStart } from '../../core/text.ts';
import { fieldOf, visitNodes } from '../nodes.ts';
import { commentsInside, rustDeclarationHeader, rustLeadingComments } from './comments.ts';
import { BLOCK_TYPES, isItem, patternStartOf, RustBlockDescriber, type RustBlockSpec } from './describer.ts';
import { withMacroArguments } from './macros.ts';

/**
 * Extracts foldable semantic blocks from Rust code: items (`fn`, `struct`, `union`, `enum`, `trait`, `impl`, `mod`, `type`,
 * `extern` blocks, `macro_rules!`), control flow (`match` and its arms, `if`, `let ... else`, `unsafe`), loops, closures,
 * `async` blocks, and iterator pipelines. They are ordered by start line with enclosing blocks first.
 *
 * `RustBlockDescriber` decides what is a block; this module finds the comments, attributes, and lines belonging to it.
 */
export function extractRustBlocks(source: ParsedSource): SemanticBlock[] {
    return withMacroArguments(source, (root) => {
        const describer = new RustBlockDescriber(source);
        const collector = new BlockCollector(source);
        visitNodes(root, BLOCK_TYPES, (node, parentType) => {
            const spec = describer.describe(node, parentType);
            if (spec !== undefined) {
                collector.add(node, spec);
            }
        });
        const { lines } = source;
        return describeFromInside(collector.blocks.sort(compareBlocks), lines, (first, end) => commentsInside(lines, first, end));
    });
}

/** Docs and attributes in front of a construct. */
interface Prefix {
    /** Offset of the first of them, or of the code if there are none. */
    readonly start: number;
    readonly hasDocs: boolean;
    readonly attributes: readonly ExtractedAnnotation[];
}

/** Places described nodes in the document. Must be fed parents first so that enclosing blocks come first. */
class BlockCollector {
    readonly blocks: SemanticBlock[] = [];
    readonly #source: ParsedSource;
    readonly #seenSpans = new Set<string>();
    readonly #claimedLines = new Set<number>();

    constructor(source: ParsedSource) {
        this.#source = source;
    }

    add(node: Node, spec: RustBlockSpec): void {
        const { lines } = this.#source;
        const codeStart = node.type === 'match_arm' ? patternStartOf(node, this.#source) : node.startIndex;
        const codeLine = this.#source.lineAt(codeStart);
        const endLine = this.#source.lineAt(node.endIndex - 1);
        const codeLines = endLine - codeLine + 1;
        // Most candidates are short expressions, for which nothing else needs to be known
        if (codeLines < spec.minCodeLines && !isItem(node)) {
            return;
        }
        const prefix = this.#prefixOf(node, codeStart);
        // A documented one-line item still has a description worth showing and checking for staleness
        if (codeLines < spec.minCodeLines && !prefix.hasDocs) {
            return;
        }
        const span = `${codeLine}:${endLine}`;
        if (this.#seenSpans.has(span)) {
            return;
        }
        this.#seenSpans.add(span);

        // A comment describes the outermost block starting below it, not every block opened on that line. In front of
        // `}, |x| {` it would be the last line of the preceding block.
        const ownsCommentAbove = !this.#claimedLines.has(codeLine) && !/^[})\]]/.test(trimStart(this.#source.line(codeLine)));
        this.#claimedLines.add(codeLine);
        const lineBelowOpening = spec.bodyOpening === undefined ? undefined : this.#source.lineAt(spec.bodyOpening) + 1;
        const firstBodyLine = !ownsCommentAbove && lineBelowOpening !== undefined && lineBelowOpening <= endLine ? lineBelowOpening : undefined;
        const block = createBlock(lines, {
            startLine: this.#source.lineAt(prefix.start),
            endLine,
            kind: spec.kind,
            fallbackSummary: spec.label,
            template: spec.template,
            ...(spec.bodyStart !== undefined && { header: this.#headerOf(codeStart, spec.bodyStart) ?? spec.label }),
            ...(spec.symbolName !== undefined && { symbolName: spec.symbolName }),
            annotations: prefix.attributes,
            syntax: RUST_STYLE,
            comments: ownsCommentAbove ? rustLeadingComments : () => NO_COMMENTS,
        });
        if (block === undefined) {
            return;
        }
        if (firstBodyLine === undefined) {
            this.blocks.push(block);
            return;
        }
        this.blocks.push({
            ...block,
            insertionLine: firstBodyLine,
            insertionIndent: bodyIndent(lines, codeLine, firstBodyLine, endLine),
        });
    }

    #headerOf(codeStart: number, bodyStart: number): string | undefined {
        const signature = this.#source.text.slice(codeStart, bodyStart).split('\n');
        return rustDeclarationHeader(signature, 0, signature.length - 1);
    }

    /**
     * Docs and attributes precede items and statements as siblings, but are children of match arms. Those on a statement
     * (`#[allow(..)] unsafe { .. }`) belong to the statement, not to its expression.
     */
    #prefixOf(node: Node, codeStart: number): Prefix {
        const attributes: Node[] = [];
        let start = codeStart;
        let hasDocs = false;
        const parent = node.parent;
        const owner = parent?.type === 'expression_statement' ? parent : node;
        if (node.type === 'match_arm') {
            attributes.push(...node.children.filter((child) => child.type === 'attribute_item'));
            start = attributes[0]?.startIndex ?? codeStart;
        } else if (isItem(node) || owner !== node || parent?.type === 'block') {
            for (let sibling = owner.previousSibling; sibling !== null; sibling = sibling.previousSibling) {
                if (sibling.type === 'attribute_item') {
                    attributes.unshift(sibling);
                    start = sibling.startIndex;
                } else if (sibling.type !== 'line_comment' && sibling.type !== 'block_comment') {
                    break;
                } else if (isItem(node) && fieldOf(sibling, 'outer') !== undefined) {
                    hasDocs = true;
                    start = sibling.startIndex;
                }
            }
        }
        return { start, hasDocs, attributes: this.#annotationsOf(attributes) };
    }

    #annotationsOf(attributes: readonly Node[]): ExtractedAnnotation[] {
        const annotations = new Map<string, ExtractedAnnotation>();
        for (const { startIndex, endIndex } of attributes) {
            const annotation = rustAttribute(collapseWhitespace(this.#source.text.slice(startIndex, endIndex)));
            if (annotation !== undefined && !annotations.has(annotation.full)) {
                annotations.set(annotation.full, annotation);
            }
        }
        return [...annotations.values()];
    }
}
