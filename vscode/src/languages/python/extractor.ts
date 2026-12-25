import { type CommentTemplate, compareBlocks, type SemanticBlock } from '../../core/blocks/models.ts';
import { type ExtractedComments, NO_COMMENTS } from '../../core/lang/blockDocComments.ts';
import { createBlock } from '../../core/lang/blockFactory.ts';
import type { ParsedSource } from '../../core/source.ts';
import { indentationOf, isBlank } from '../../core/text.ts';
import { visitNodes } from '../nodes.ts';
import { BLOCK_TYPES, PythonBlockDescriber, type PythonBlockSpec, type PythonDeclaration } from './describer.ts';
import { parseDocstring } from './docstring.ts';
import { PythonLineComments } from './lineComments.ts';

const VISITED_TYPES: ReadonlySet<string> = new Set([...BLOCK_TYPES, 'comment']);

/**
 * Extracts foldable semantic blocks from Python code: functions and classes, `if` chains, `match` and its cases, loops,
 * `try` and its clauses, `with`, comprehensions, lambdas, method chains, and large literals. They are ordered by start line
 * with enclosing blocks first.
 *
 * `PythonBlockDescriber` decides what is a block; this module finds the lines, comments, and docstrings belonging to it.
 */
export function extractPythonBlocks(source: ParsedSource): SemanticBlock[] {
    const describer = new PythonBlockDescriber(source);
    const comments = new PythonLineComments(source.lines);
    const specs: PythonBlockSpec[] = [];
    visitNodes(source.root, VISITED_TYPES, (node) => {
        if (node.type === 'comment') {
            comments.add(source.lineAt(node.startIndex), source.columnAt(node.startIndex));
            return;
        }
        const spec = describer.describe(node);
        if (spec !== undefined) {
            specs.push(spec);
        }
    });
    const builder = new BlockBuilder(source, comments);
    const blocks = specs.map((spec) => builder.build(spec)).filter((block) => block !== undefined);
    return withoutCoincidingSpans(withoutSharedLines(blocks)).sort(compareBlocks);
}

/**
 * `) and all(` ends one expression and starts the next. Only one of them can fold the line, so it belongs to the block it
 * starts.
 */
function withoutSharedLines(blocks: readonly SemanticBlock[]): SemanticBlock[] {
    const endLineByStart = new Map<number, number>();
    for (const { annotationTargetLine, endLine } of blocks) {
        endLineByStart.set(annotationTargetLine, Math.max(endLineByStart.get(annotationTargetLine) ?? endLine, endLine));
    }
    return blocks
        .map((block) => ((endLineByStart.get(block.endLine) ?? 0) > block.endLine ? { ...block, endLine: block.endLine - 1 } : block))
        .filter((block) => block.endLine > block.annotationTargetLine);
}

/** Of constructs covering the same lines, the outermost one tells most. It comes first. */
function withoutCoincidingSpans(blocks: readonly SemanticBlock[]): SemanticBlock[] {
    const spans = new Set<string>();
    return blocks.filter(({ annotationTargetLine, endLine }) => {
        const span = `${annotationTargetLine}:${endLine}`;
        return !spans.has(span) && spans.add(span);
    });
}

/** Places described constructs in the document. Must be fed parents first so that enclosing blocks come first. */
class BlockBuilder {
    readonly #source: ParsedSource;
    readonly #comments: PythonLineComments;
    readonly #claimedLines = new Set<number>();

    constructor(source: ParsedSource, comments: PythonLineComments) {
        this.#source = source;
        this.#comments = comments;
    }

    build(spec: PythonBlockSpec): SemanticBlock | undefined {
        const { declaration, range } = spec;
        const startLine = this.#source.lineAt(range.start);
        // Decorators alone do not make a one-line function worth folding
        const codeLine = declaration === undefined ? startLine : this.#source.lineAt(declaration.keywordOffset);
        const codeEndLine = this.#source.lineAt(range.end - 1);
        if (codeEndLine <= codeLine) {
            return undefined;
        }
        const headerIndentation = indentationOf(this.#source.line(codeLine)).length;
        const endLine = spec.ownsSuite ? this.#comments.endOfSuite(codeEndLine, headerIndentation) : codeEndLine;

        // A comment describes the outermost block starting below it, not every block opened on that line
        const ownsCommentAbove = !this.#claimedLines.has(startLine);
        this.#claimedLines.add(startLine);
        const above = ownsCommentAbove ? this.#comments.describing(startLine) : NO_COMMENTS;
        const block =
            declaration === undefined
                ? this.#create(spec, startLine, endLine, 'HASH_COMMENT', above)
                : this.#createDeclaration(spec, declaration, startLine, endLine, above);
        return block && { ...block, isDescribable: ownsCommentAbove || block.insertionLine !== undefined };
    }

    #create(
        spec: PythonBlockSpec,
        startLine: number,
        endLine: number,
        template: CommentTemplate,
        comments: ExtractedComments,
        details = spec.details,
    ): SemanticBlock | undefined {
        const { declaration } = spec;
        return createBlock(this.#source.lines, {
            startLine,
            endLine,
            kind: spec.kind,
            fallbackSummary: spec.label,
            template,
            details,
            ...(declaration !== undefined && {
                header: declaration.header,
                symbolName: declaration.name,
                annotations: declaration.decorators,
            }),
            comments: () => comments,
        });
    }

    #createDeclaration(
        spec: PythonBlockSpec,
        declaration: PythonDeclaration,
        startLine: number,
        endLine: number,
        above: ExtractedComments,
    ): SemanticBlock | undefined {
        const literal = declaration.docstring;
        const docstring = literal && parseDocstring(this.#source.text.slice(literal.startIndex, literal.endIndex));
        const prose = docstring?.prose ?? [];
        // A second docstring would disable an existing one that only lists parameters
        const insertion = literal === undefined || prose.length > 0 ? this.#docstringInsertion(declaration) : undefined;
        const template = insertion === undefined ? 'HASH_COMMENT' : 'DOCSTRING';
        const comments = prose.length > 0 ? { lines: prose } : above;
        const block = this.#create(spec, startLine, endLine, template, comments, docstring?.facts ?? []);
        return (
            block && {
                ...block,
                ...(literal !== undefined &&
                    prose.length > 0 && {
                        docLines: { start: this.#source.lineAt(literal.startIndex), end: this.#source.lineAt(literal.endIndex - 1) },
                    }),
                ...insertion,
            }
        );
    }

    /**
     * Returns where a docstring is inserted, or `undefined` if the body has no line of its own. Comments above the first
     * statement describe that statement, so the docstring goes before them.
     */
    #docstringInsertion({ colon, firstStatement }: PythonDeclaration): Required<Pick<SemanticBlock, 'insertionLine' | 'insertionIndent'>> | undefined {
        if (colon === undefined || firstStatement === undefined) {
            return undefined;
        }
        const statementLine = this.#source.lineAt(firstStatement.startIndex);
        for (let line = this.#source.lineAt(colon.startIndex) + 1; line <= statementLine; line++) {
            if (!isBlank(this.#source.line(line))) {
                return { insertionLine: line, insertionIndent: indentationOf(this.#source.line(statementLine)) };
            }
        }
        return undefined;
    }
}
