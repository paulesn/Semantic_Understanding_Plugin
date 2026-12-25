import { compareBlocks, type SemanticBlock } from '../../core/blocks/models.ts';
import type { ExtractedAnnotation } from '../../core/lang/annotationBadges.ts';
import { bodyIndent, createBlock, describeFromInside } from '../../core/lang/blockFactory.ts';
import { indentationOf, substringBefore, trim, trimStart } from '../../core/text.ts';
import { type CppDoc, DocComments } from './docComments.ts';
import type { HeaderDocs } from './headerDocs.ts';
import type { CppConstruct, CppStructure } from './structure.ts';

/** Start of a line that closes a block, or continues a conditional, before anything else on it. */
const CONTINUATION = /^(?:[})\]]|#[ \t-\r]*el)/;
const FALL_THROUGH = /\bfall(?:s|ing)?[ \t-\r-]?thr(?:ough|u)\b/i;

/** A construct and the last line it does not share with a following construct. */
interface Span {
    readonly construct: CppConstruct;
    readonly endLine: number;
}

/**
 * Turns the constructs of a file into its described multi-line blocks, ordered by start line, enclosing ones first.
 *
 * @param lines The file's lines.
 * @param headerDocs Source of descriptions for undocumented function definitions, if any.
 */
export function extractCppBlocks(structure: CppStructure, lines: readonly string[], headerDocs?: HeaderDocs): SemanticBlock[] {
    const docs = new DocComments(structure.stream.comments, lines);
    const spans = spansOf(structure.constructs);
    const sharedLines = new Set(spans.filter((it) => it.endLine < it.construct.endLine).map((it) => it.construct.endLine));
    const describedLines = new Set<number>();
    const blocks: SemanticBlock[] = [];
    for (const span of spans) {
        // A comment describes the outermost construct starting below it. In front of `} catch (...) {` or `#else` it would
        // be the last line of the preceding block.
        const { startLine } = span.construct;
        const isContinuation = sharedLines.has(startLine) || CONTINUATION.test(trimStart(lines[startLine] ?? ''));
        const ownsCommentAbove = !describedLines.has(startLine) && !isContinuation;
        describedLines.add(startLine);
        const block = createCppBlock(span, lines, docs, ownsCommentAbove, headerDocs);
        if (block !== undefined) {
            blocks.push(block);
        }
    }
    return describeFromInside(blocks.sort(compareBlocks), lines, (firstLine, endLine) => docs.inside(firstLine, endLine));
}

/** Constructs covering at least two lines, without duplicates; the outermost one wins. */
function spansOf(constructs: readonly CppConstruct[]): Span[] {
    const multiLine = constructs.filter((it) => it.endLine > it.startLine);
    const endLineByStart = new Map<number, number>();
    for (const { startLine, endLine } of multiLine) {
        endLineByStart.set(startLine, Math.max(endLineByStart.get(startLine) ?? 0, endLine));
    }
    const covered = new Set<string>();
    return multiLine
        .map((construct) => {
            // `} catch (...) {` and `}, [&] {` close one block and open the next. Only whole lines can be folded, so such a
            // line belongs to the block it opens.
            const isShared = (endLineByStart.get(construct.endLine) ?? 0) > construct.endLine;
            return { construct, endLine: isShared ? construct.endLine - 1 : construct.endLine };
        })
        .filter(({ construct, endLine }) => {
            const key = `${construct.startLine}-${endLine}`;
            const isNew = endLine > construct.startLine && !covered.has(key);
            covered.add(key);
            return isNew;
        });
}

function createCppBlock(
    { construct, endLine }: Span,
    lines: readonly string[],
    docs: DocComments,
    ownsCommentAbove: boolean,
    headerDocs: HeaderDocs | undefined,
): SemanticBlock | undefined {
    const { startLine, bodyLine, explicitName } = construct;
    const above = ownsCommentAbove ? docs.above(startLine) : undefined;
    const doc = above === undefined || isFallThrough(construct, above) ? undefined : above;
    const prose = explicitName === undefined ? (doc?.prose ?? []) : [explicitName];
    const firstCommentLine = explicitName === undefined ? above?.lines.start : undefined;

    const block = createBlock(lines, {
        startLine,
        endLine,
        kind: construct.kind,
        fallbackSummary: construct.label,
        template: construct.isDeclaration === true ? 'DOC_COMMENT' : 'LINE_COMMENT',
        ...(construct.header !== undefined && { header: construct.header }),
        ...(construct.symbolName !== undefined && { symbolName: construct.symbolName }),
        annotations: (construct.attributes ?? []).map(badgeOf),
        details: [...(construct.details ?? []), ...(doc?.details ?? [])],
        comments: () => ({ lines: prose, ...(firstCommentLine !== undefined && { firstCommentLine }) }),
    });
    if (block === undefined) {
        return undefined;
    }
    if (!ownsCommentAbove && bodyLine !== undefined && bodyLine < endLine) {
        const firstBodyLine = bodyLine + 1;
        return {
            ...block,
            insertionLine: firstBodyLine,
            insertionIndent: bodyIndent(lines, startLine, firstBodyLine, endLine),
        };
    }
    if (block.hasExplicitDescription) {
        return block;
    }
    // Below `/// @param size ...`, a description would be read as part of the last command
    const undescribed = above === undefined || doc !== above ? block : describedAbove(block, above, lines);
    return withHeaderDoc(undescribed, construct, headerDocs);
}

function describedAbove(block: SemanticBlock, { lines: { start } }: CppDoc, lines: readonly string[]): SemanticBlock {
    return { ...block, insertionLine: start, insertionIndent: indentationOf(lines[start] ?? '') };
}

function isFallThrough(construct: CppConstruct, doc: CppDoc): boolean {
    return construct.isCaseGroup === true && FALL_THROUGH.test(doc.prose.at(-1) ?? '');
}

function badgeOf(attribute: string): ExtractedAnnotation {
    return { compact: `[[${trim(substringBefore(attribute, '('))}]]`, full: `[[${attribute}]]` };
}

function withHeaderDoc(block: SemanticBlock, construct: CppConstruct, headerDocs: HeaderDocs | undefined): SemanticBlock {
    const found = construct.function && headerDocs?.find(construct.function);
    if (found === undefined) {
        return block;
    }
    const [summary = block.summary, ...description] = found.doc.prose;
    return {
        ...block,
        summary,
        description: description.join('\n'),
        externalDescriptionSource: found.fileName,
        details: [...new Set([...block.details, ...found.doc.details])],
    };
}
