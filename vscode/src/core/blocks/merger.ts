import { trim } from '../text.ts';
import { compareBlocks, type SemanticBlock } from './models.ts';

/**
 * Merges comment-delimited blocks with structural ones. Where both cover exactly the same lines, the comment-delimited
 * block wins because its author said what the lines are about.
 */
export function mergeBlocks(virtualBlocks: readonly SemanticBlock[], structuralBlocks: readonly SemanticBlock[]): SemanticBlock[] {
    const occupied = new Set(virtualBlocks.map((block) => `${block.startLine}-${block.endLine}`));
    const remaining = structuralBlocks.filter((block) => !occupied.has(`${block.startLine}-${block.endLine}`));
    return [...virtualBlocks, ...remaining].sort(compareBlocks);
}

/** Splits raw comment lines into a one-line summary and an optional multi-line description. */
export function splitSummaryAndDescription(commentLines: readonly string[]): { readonly summary: string; readonly description: string } {
    const [summary = '', ...details] = commentLines.map(trim).filter((line) => line !== '');
    return { summary, description: details.join('\n') };
}
