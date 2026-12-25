import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mergeBlocks } from '../../../src/core/blocks/merger.ts';
import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import type { ParsedSource } from '../../../src/core/source.ts';
import { applyToLines, type BlockMove, planDrop, planDropAtEnd, planStep } from '../../../src/editor/editing/movement.ts';
import { buildOutline, walkOutline } from '../../../src/editor/editing/outline.ts';
import { LANGUAGES } from '../../../src/languages/registry.ts';
import { type GoldenBlock, parseSource, readFixtures } from '../paritySupport.ts';
import { applyEdits } from './editingSupport.ts';

// Tries every possible step with every block of the golden sources: the code must stay complete and well-formed.
for (const language of LANGUAGES) {
    for (const { fileName, text, golden } of readFixtures(language.id)) {
        test(`${language.id}: ${fileName}: blocks can be moved up and down`, async () => {
            const original = await parseSource(language, fileName, text);
            const { lines } = original;
            const outline = buildOutline(golden.blocks.map(blockOf));
            const broken: string[] = [];
            let moves = 0;
            for (const node of walkOutline(outline)) {
                for (const direction of ['up', 'down'] as const) {
                    const move = planStep({ lines, language, outline }, node, direction);
                    if (typeof move === 'string') {
                        continue;
                    }
                    const place = `${node.block.summary} (line ${node.block.startLine + 1}) ${direction}`;
                    const result = await parseSource(language, fileName, checkedText(lines, move, place));
                    assert.deepEqual(stepsOf(result), stepsOf(original), place);
                    if (countSyntaxErrors(result) > countSyntaxErrors(original)) {
                        broken.push(place);
                    }
                    result.tree?.delete();
                    moves++;
                }
            }
            assert.deepEqual(broken, []);
            assert.ok(moves > 0 || golden.blocks.length < 2);

            function stepsOf(source: ParsedSource): string[] {
                const describe = ({ summary, description }: SemanticBlock): string => `${summary}\n${description}`;
                return parseVirtualBlocks(source, language.commentSyntax).map(describe).sort();
            }
        });
    }

    test(`${language.id}: blocks can be dropped anywhere`, async () => {
        for (const { fileName, text, golden } of readFixtures(language.id)) {
            const { lines } = await parseSource(language, fileName, text);
            const outline = buildOutline(golden.blocks.map(blockOf));
            const nodes = [...walkOutline(outline)];
            for (const node of nodes) {
                for (const target of [undefined, ...nodes]) {
                    const source = { lines, language, outline };
                    const move = target === undefined ? planDropAtEnd(source, node) : planDrop(source, node, target);
                    if (typeof move === 'object') {
                        checkedText(lines, move, `${fileName}: ${node.block.summary} to ${target?.block.summary ?? 'the end'}`);
                    }
                }
            }
        }
    });
}

// Whether a comment at the beginning of a clause describes it depends on what follows
for (const language of LANGUAGES) {
    for (const { fileName, text } of readFixtures(language.id).filter(({ fileName: name }) => name.startsWith('clauses.'))) {
        test(`${language.id}: ${fileName}: moved blocks neither take nor lose descriptions`, async () => {
            const { lines } = await parseSource(language, fileName, text);
            const blocks = await blocksIn(text);
            const outline = buildOutline(blocks);
            const nodes = [...walkOutline(outline)];
            for (const node of nodes) {
                for (const target of nodes) {
                    const move = planDrop({ lines, language, outline }, node, target);
                    if (typeof move === 'object') {
                        const after = await blocksIn(applyToLines(lines, move).join('\n'));
                        assert.deepEqual(descriptionsOf(after), descriptionsOf(blocks), `${node.block.summary} to ${target.block.summary}`);
                    }
                }
            }
        });

        async function blocksIn(code: string): Promise<SemanticBlock[]> {
            const source = await parseSource(language, fileName, code);
            const blocks = mergeBlocks(parseVirtualBlocks(source, language.commentSyntax), language.extractBlocks(source));
            source.tree?.delete();
            return blocks;
        }
    }
}

function descriptionsOf(blocks: readonly SemanticBlock[]): string[] {
    const described = blocks.filter(({ hasExplicitDescription }) => hasExplicitDescription);
    return described.map(({ kind, summary, description }) => `${kind} ${summary}\n${description}`).sort();
}

/** The text after `move`, having checked that no code was lost and that the edits result in the same text. */
function checkedText(lines: readonly string[], move: BlockMove, place: string): string {
    const after = applyToLines(lines, move);
    // Separators may have been exchanged between list items
    const contentOf = (text: readonly string[]): string[] =>
        text
            .map((line) => line.trim().replace(/[,;](?=\s*(?:\/\/.*)?$)/, ''))
            .filter((line) => line !== '')
            .sort();
    assert.deepEqual(contentOf(after), contentOf(lines), place);
    assert.equal(applyEdits({ lines }, move), after.join('\n'), place);
    const { source, moved } = move;
    assert.equal(after[moved.start]?.trim(), lines[source.start]?.trim(), place);
    assert.equal(moved.end - moved.start, source.end - source.start, place);
    assert.ok(countBlankEdges(after) <= countBlankEdges(lines), `${place}: blank lines at the beginning or end of a scope`);
    return after.join('\n');
}

/** Number of blank lines at the beginning or end of a scope or file. */
function countBlankEdges(lines: readonly string[]): number {
    return lines.filter((line, index) => {
        const [above, below] = [lines[index - 1] ?? '{', lines[index + 1] ?? '}'];
        return line.trim() === '' && (/[{([]\s*$/.test(above) || /^\s*[})\]]/.test(below));
    }).length;
}

function blockOf(golden: GoldenBlock): SemanticBlock {
    const { startLine, endLine, summary, header, symbolName, docLines } = golden;
    return newBlock({
        startLine,
        endLine,
        summary,
        kind: golden.kind as SemanticBlock['kind'],
        ...(header !== undefined && { header }),
        ...(symbolName !== undefined && { symbolName }),
        ...(docLines !== undefined && { docLines: { start: docLines[0], end: docLines[1] } }),
    });
}

function countSyntaxErrors(source: ParsedSource): number {
    let errors = 0;
    const pending = source.tree === undefined ? [] : [source.root];
    for (let node = pending.pop(); node !== undefined; node = pending.pop()) {
        errors += node.isError || node.isMissing ? 1 : 0;
        if (node.hasError) {
            pending.push(...node.children.filter((child) => child !== null));
        }
    }
    return errors;
}
