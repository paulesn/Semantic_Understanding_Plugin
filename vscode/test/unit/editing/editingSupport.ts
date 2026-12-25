import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { mergeBlocks } from '../../../src/core/blocks/merger.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { SourceText } from '../../../src/core/source.ts';
import { applyToLines, type BlockMove, editsFor, type MoveObstacle, type MovableSource } from '../../../src/editor/editing/movement.ts';
import { buildOutline, type OutlineNode, walkOutline } from '../../../src/editor/editing/outline.ts';
import { LANGUAGES } from '../../../src/languages/registry.ts';
import { linesOf } from '../textSupport.ts';

/** A small file with the blocks found by markers and those listed by the test. */
export interface Example extends MovableSource {
    readonly language: LanguageSupport;
    /** The node whose block has the given summary. */
    node(summary: string): OutlineNode;
}

/**
 * Creates a file from `text`. Structural blocks are given by their first line, last line (both 1-based), and summary so
 * that the tests do not depend on what a language regards as a block.
 */
export function example(languageId: string, text: string, structural: readonly (readonly [number, number, string])[] = []): Example {
    const language = LANGUAGES.find(({ id }) => id === languageId);
    if (language === undefined) {
        throw new Error(`There is no language "${languageId}".`);
    }
    const lines = linesOf(text);
    const blocks: SemanticBlock[] = structural.map(([start, end, summary]) =>
        newBlock({ startLine: start - 1, endLine: end - 1, summary, kind: 'FUNCTION' }),
    );
    const outline = buildOutline(mergeBlocks(parseVirtualBlocks(new SourceText(lines.join('\n')), language.commentSyntax), blocks));
    return {
        lines,
        language,
        outline,
        node: (summary) => {
            const found = [...walkOutline(outline)].find(({ block }) => block.summary === summary);
            if (found === undefined) {
                throw new Error(`There is no block "${summary}".`);
            }
            return found;
        },
    };
}

/** The text of the file after `move`, or the reason why it is not possible. */
export function textAfter({ lines }: Pick<MovableSource, 'lines'>, move: BlockMove | MoveObstacle | undefined): string | undefined {
    return typeof move === 'object' ? applyToLines(lines, move).join('\n') : move;
}

/** Carries out the edits for `move` on text with the given line break, like an editor does. */
export function applyEdits({ lines }: Pick<MovableSource, 'lines'>, move: BlockMove, lineBreak = '\n'): string {
    const starts = lines.reduce<number[]>((offsets, line) => [...offsets, (offsets.at(-1) ?? 0) + line.length + lineBreak.length], [0]);
    const offsetOf = ({ line, column }: { readonly line: number; readonly column: number }): number => (starts[line] ?? 0) + column;
    return editsFor(lines, move)
        .map(({ start, end, text }) => ({ start: offsetOf(start), end: offsetOf(end), text: text.replaceAll('\n', lineBreak) }))
        .sort((a, b) => b.start - a.start || b.end - a.end)
        .reduce((text, edit) => text.slice(0, edit.start) + edit.text + text.slice(edit.end), lines.join(lineBreak));
}
