import type { FreshnessStatus } from '../freshness/models.ts';
import { isBlank, trim } from '../text.ts';

/** Semantic categories used for color-coding, mapped to the short label shown on a card's kind pill. */
export const KIND_LABELS = {
    STEP: 'STEP',
    VALIDATION: 'VALIDATION',
    IO: 'IO',
    ERROR: 'ERROR',
    TRANSFORM: 'TRANSFORM',
    REGION: 'REGION',
    FUNCTION: 'FN',
    IMPL: 'IMPL',
    TYPE: 'TYPE',
    CONTROL_FLOW: 'FLOW',
    LOOP: 'LOOP',
    CLOSURE: 'CLOSURE',
    ASYNC: 'ASYNC',
    RESOURCE: 'RESOURCE',
    PREPROCESSOR: 'PREPROC',
    DSL: 'DSL',
} as const;

export type SemanticBlockKind = keyof typeof KIND_LABELS;

/** Resolves an `@step(tag)` category, defaulting to `STEP` for missing or unknown tags. */
export function kindFromTag(tag: string | undefined): SemanticBlockKind {
    const normalized = tag === undefined ? undefined : trim(tag).toUpperCase();
    return normalized !== undefined && Object.hasOwn(KIND_LABELS, normalized) ? (normalized as SemanticBlockKind) : 'STEP';
}

/** Comment form used when inserting a new description, mapped to the prefix of each inserted line. */
export const TEMPLATE_PREFIXES = {
    DOC_COMMENT: '/// ',
    LINE_COMMENT: '// ',
    HASH_COMMENT: '# ',
    BLOCK_DOC_LINE: ' * ',
    DOCSTRING: '"""',
    JSX_COMMENT: '{/* ',
} as const;

export type CommentTemplate = keyof typeof TEMPLATE_PREFIXES;

/** Inclusive 0-based line range. */
export interface LineRange {
    readonly start: number;
    readonly end: number;
}

/** A foldable semantic block. All line numbers are 0-based and inclusive. */
export interface SemanticBlock {
    readonly startLine: number;
    readonly endLine: number;
    /** One-line summary shown on the collapsed card. */
    readonly summary: string;
    /** Remaining description lines, shown on hover. */
    readonly description: string;
    readonly kind: SemanticBlockKind;
    readonly depth: number;
    /** Whether the summary comes from a comment/doc in this file, rather than being derived from the code. */
    readonly hasExplicitDescription: boolean;
    /** Line above which a new leading comment is inserted. */
    readonly annotationTargetLine: number;
    readonly commentTemplate: CommentTemplate;
    /** Compact badge labels, index-aligned with `rawAnnotations`. */
    readonly badges: readonly string[];
    /** Full source text of each annotation/attribute/decorator. */
    readonly rawAnnotations: readonly string[];
    /** Declaration signature shown on line 1 of two-line structural cards. */
    readonly header?: string;
    /** Identifier highlighted within `header`. */
    readonly symbolName?: string;
    readonly freshness: FreshnessStatus;
    /** Lines of a description living inside the block (Python docstrings). */
    readonly docLines?: LineRange;
    /** Line before which a new description goes when it does not belong directly above the block. */
    readonly insertionLine?: number;
    /** Leading whitespace for a description inserted at `insertionLine`. */
    readonly insertionIndent?: string;
    /**
     * What follows a description inserted at `insertionLine`: a line break if it would otherwise be read together with a
     * comment on that line, or as the description of a block starting there.
     */
    readonly insertionSuffix?: string;
    /**
     * Whether a comment can describe the block. It cannot if the block begins behind other code and its body, if any, has no
     * line of its own for it, because the comment would describe that code instead, or nothing at all.
     */
    readonly isDescribable: boolean;
    /** File an inherited description was resolved from, e.g. the header documenting a C++ definition. */
    readonly externalDescriptionSource?: string;
    /** Extra one-line facts listed in the hover. */
    readonly details: readonly string[];
}

/** Creates a block from `fields`, filling in the defaults of the JetBrains `SemanticBlock` constructor. */
export function newBlock(
    fields: Pick<SemanticBlock, 'startLine' | 'endLine' | 'summary' | 'kind'> & Partial<SemanticBlock>,
): SemanticBlock {
    return {
        description: '',
        depth: 0,
        hasExplicitDescription: true,
        annotationTargetLine: fields.startLine,
        commentTemplate: 'LINE_COMMENT',
        badges: [],
        rawAnnotations: [],
        freshness: 'UNKNOWN',
        isDescribable: true,
        details: [],
        ...fields,
    };
}

/** Orders blocks by start line, enclosing blocks first. */
export function compareBlocks(a: SemanticBlock, b: SemanticBlock): number {
    return a.startLine - b.startLine || b.endLine - a.endLine;
}

/** Whether `line` lies within `range`. */
export function containsLine(range: LineRange, line: number): boolean {
    return range.start <= line && line <= range.end;
}

const TWO_LINE_KINDS: ReadonlySet<SemanticBlockKind> = new Set(['FUNCTION', 'IMPL', 'TYPE']);

/** Number of source lines the block spans. */
export function lineCountOf(block: SemanticBlock): number {
    return Math.max(block.endLine - block.startLine + 1, 1);
}

/** Whether the block renders as a two-line card: declaration header above the semantic summary. */
export function isTwoLineCard(block: SemanticBlock): boolean {
    return block.header !== undefined && !isBlank(block.header) && TWO_LINE_KINDS.has(block.kind);
}
