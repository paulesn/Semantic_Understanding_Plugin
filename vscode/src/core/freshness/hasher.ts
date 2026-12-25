import { createHash } from 'node:crypto';
import type { LineRange, SemanticBlock } from '../blocks/models.ts';
import { blockCommentAt } from '../lang/commentScanner.ts';
import { type CommentSyntax, extractCommentBody } from '../lang/commentSyntax.ts';
import { collapseWhitespace, trim } from '../text.ts';
import { normalizeCode } from './normalization/normalizeCode.ts';

/** Description and code of a block. A missing range is empty. */
export interface BlockParts {
    readonly comment?: LineRange;
    readonly body?: LineRange;
}

/**
 * Separates the lines of `block` into its description and its code.
 *
 * For blocks documented from the inside (`docLines`) the body spans the whole block and *contains* the description.
 */
export function splitCommentAndBody(block: SemanticBlock, lines: readonly string[], syntax: CommentSyntax): BlockParts {
    if (lines.length === 0) {
        return {};
    }
    const start = Math.min(Math.max(block.startLine, 0), lines.length - 1);
    const end = Math.min(Math.max(block.endLine, start), lines.length - 1);
    if (block.docLines !== undefined) {
        return { comment: block.docLines, body: { start, end } };
    }

    let lastCommentLine = start - 1;
    for (let line = start; line <= end; line++) {
        const trimmed = trim(lines[line] ?? '');
        if (extractCommentBody(syntax, trimmed) !== undefined) {
            lastCommentLine = line;
        } else if (trimmed.startsWith('/*')) {
            // Languages differ in which block comments describe code, but a block only starts with one that does
            line += blockCommentAt(lines.slice(line, end + 1), 0, syntax).length - 1;
            lastCommentLine = line;
        } else if (trimmed !== '' || lastCommentLine < start) {
            break;
        }
    }
    const body = { start: Math.min(lastCommentLine + 1, end), end };
    return lastCommentLine < start ? { body } : { comment: { start, end: lastCommentLine }, body };
}

/** Hash of the code of `block`, ignoring its description wherever it is located. */
export function blockBodyHash(block: SemanticBlock, lines: readonly string[], syntax: CommentSyntax): string {
    // Comments and docstrings do not count anyway, but code next to them on the same line does
    return linesHash(lines, { start: block.startLine, end: block.endLine }, syntax);
}

/**
 * Hash of the code in `range`. Formatting and comments do not matter, so reformatting code or adding a note does not make
 * its description stale, see `normalizeCode`.
 */
export function linesHash(lines: readonly string[], range: LineRange, syntax: CommentSyntax): string {
    return shortHash(normalizeCode(lines.slice(range.start, range.end + 1), syntax));
}

/** Hash of a block's description, ignoring line breaks and spacing. */
export function summaryHash(summary: string, description: string): string {
    return shortHash(trim(collapseWhitespace(`${trim(summary)}\n${trim(description)}`)));
}

/**
 * Computes a line-number-independent key for each of the `blocks` of a file: its path, the symbol or kind of the block, a
 * hash of its description, and a counter telling apart blocks that share all of these. Keys identify blocks in
 * `semantic-hashes.json` and across sessions.
 */
export function identityKeys(relativeFilePath: string, blocks: readonly SemanticBlock[]): string[] {
    const occurrences = new Map<string, number>();
    return blocks.map((block) => {
        const scope = trim(block.symbolName ?? '') || block.kind;
        const base = `${relativeFilePath}::${scope}::${summaryHash(block.summary, block.description)}`;
        const occurrence = occurrences.get(base) ?? 0;
        occurrences.set(base, occurrence + 1);
        return `${base}#${occurrence}`;
    });
}

/** The identity `key` without its counter. Blocks sharing it have the same name and wording. */
export function siblingKeyOf(key: string): string {
    return key.slice(0, key.lastIndexOf('#'));
}

/** Identifies the code hashed to `bodyHash` together with the name and wording in the identity `key`. */
export function codeKeyOf(key: string, bodyHash: string): string {
    return `${siblingKeyOf(key)}@${bodyHash}`;
}

/** Path of the file containing the block with the given identity key. */
export function pathOfKey(key: string): string {
    return key.split('::', 1)[0] ?? key;
}

/** First 12 hexadecimal digits of the SHA-256 hash of `text`. */
export function shortHash(text: string): string {
    // Java encodes unpaired surrogates as "?", Node.js as U+FFFD
    return createHash('sha256').update(text.replace(/\p{Surrogate}/gu, '?'), 'utf8').digest('hex').slice(0, 12);
}
