import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mergeBlocks } from '../../../src/core/blocks/merger.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { applyToLines, type BlockMove, type MovableSource, planDrop, planDropAtEnd, planStep } from '../../../src/editor/editing/movement.ts';
import { buildOutline, type OutlineNode, walkOutline } from '../../../src/editor/editing/outline.ts';
import { LANGUAGES } from '../../../src/languages/registry.ts';
import { parseSource } from '../paritySupport.ts';
import { type Layout, layoutsOf } from './layouts.ts';
import { shapeOf, type SyntaxShape } from './syntaxShape.ts';

// Moves every block of many layouts in every possible way. Whatever is not refused has to leave the program intact: the
// syntax tree may only differ in the order of siblings, so that no line is lost and each clause keeps its statement.
for (const language of LANGUAGES) {
    test(`${language.id}: moves keep statements together, whatever they look like`, async () => {
        const broken: string[] = [];
        let moves = 0;
        for (const layout of layoutsOf(language.id)) {
            const source = await outlineOf(language, layout);
            for (const [line, direction] of [[layout.above, 'down'], [layout.below, 'up']] as const) {
                const node = [...walkOutline(source.outline)].find(({ block }) => block.startLine === line);
                assert.ok(node, layout.name);
                assert.equal(typeof planStep(source, node, direction), 'object', `${layout.name}: ${node.block.summary} ${direction}`);
            }
            const originals = new Map<string, SyntaxShape>();
            for (const { name, move, staysInScope } of movesIn(source)) {
                const block = `${move.source.start}-${move.source.end}`;
                const original = originals.get(block) ?? (await shapeOf(language, layout.fileName, layout.text, move.source));
                originals.set(block, original);
                const lines = applyToLines(source.lines, move);
                const result = await shapeOf(language, layout.fileName, lines.join('\n'), move.moved);
                const problem = contentOf(lines) === contentOf(source.lines) ? problemWith(original, result, staysInScope) : 'code was lost';
                moves++;
                if (problem !== undefined) {
                    broken.push(`${layout.name}: ${name}: ${problem}\n${lines.join('\n')}`);
                }
            }
        }
        assert.equal(broken.length, 0, broken.slice(0, 3).join('\n\n'));
        assert.ok(moves > 500, `only ${moves} moves`);
    });
}

async function outlineOf(language: LanguageSupport, { name, fileName, text }: Layout): Promise<MovableSource> {
    const source = await parseSource(language, fileName, text);
    const { errors } = await shapeOf(language, fileName, text, { start: 0, end: 0 });
    assert.equal(errors, 0, `the layout itself is wrong: ${name}\n${text}`);
    const extracted = language.extractBlocks(source, { fileName, readRelative: () => undefined });
    source.tree?.delete();
    return { lines: source.lines, language, outline: buildOutline(mergeBlocks(parseVirtualBlocks(source, language.commentSyntax), extracted)) };
}

interface NamedMove {
    readonly name: string;
    readonly move: BlockMove;
    readonly staysInScope: boolean;
}

function* movesIn(source: MovableSource): Generator<NamedMove> {
    const nodes = [...walkOutline(source.outline)];
    const nameOf = ({ block }: OutlineNode): string => `"${block.summary}" (line ${block.startLine + 1})`;
    for (const node of nodes) {
        const planned = [
            { name: `${nameOf(node)} up`, move: planStep(source, node, 'up'), staysInScope: true },
            { name: `${nameOf(node)} down`, move: planStep(source, node, 'down'), staysInScope: true },
            { name: `${nameOf(node)} to the end`, move: planDropAtEnd(source, node), staysInScope: true },
            ...nodes.map((target) => ({ name: `${nameOf(node)} to ${nameOf(target)}`, move: planDrop(source, node, target), staysInScope: false })),
        ];
        for (const { name, move, staysInScope } of planned) {
            if (typeof move === 'object') {
                yield { name, move, staysInScope };
            }
        }
    }
}

/** The code regardless of the order of its lines, their indentation, and separators. */
function contentOf(lines: readonly string[]): string {
    return lines
        .map((line) => line.replace(/[\s,;]/g, ''))
        .filter((line) => line !== '')
        .sort()
        .join('\n');
}

function problemWith(original: SyntaxShape, result: SyntaxShape, staysInScope: boolean): string | undefined {
    if (result.errors > 0) {
        return 'the code does not parse any more';
    }
    if (result.block !== original.block) {
        return 'the block has changed';
    }
    const isSame = result.rest === original.rest && (!staysInScope || result.whole === original.whole);
    return isSame ? undefined : 'the code around the block has changed';
}
