import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { mergeBlocks } from '../../../src/core/blocks/merger.ts';
import { parseVirtualBlocks } from '../../../src/core/blocks/parser.ts';
import type { LanguageSupport } from '../../../src/core/lang/languageSupport.ts';
import { applyToLines, type BlockMove, type MovableSource, type MoveObstacle, planDrop } from '../../../src/editor/editing/movement.ts';
import { buildOutline, walkOutline } from '../../../src/editor/editing/outline.ts';
import { LANGUAGES } from '../../../src/languages/registry.ts';
import { extractionContext, PARITY_ROOT, parseSource, readFixtures } from '../paritySupport.ts';
import { layoutsOf } from './layouts.ts';

/** For the lines of each block, what happens when it is dropped on every other one. */
type RecordedMoves = Readonly<Record<string, string>>;

/** The golden files contain the results of these gaps: none, and a comment. */
const GAPS = 2;

/** `NESTED` never occurs in the JetBrains plugin, where a dragged card hides the blocks inside of it. */
const LETTERS: Readonly<Record<MoveObstacle, string>> = {
    FIRST: 'F',
    LAST: 'L',
    RESULT: 'R',
    INSEPARABLE: 'I',
    NO_GAP: 'G',
    UNSUITABLE: 'U',
    ONLY: 'O',
    NESTED: 'N',
};

// `MovedBlocks` in the JetBrains plugin describes the format and writes the files
for (const language of LANGUAGES) {
    test(`${language.id}: blocks can be dropped where the JetBrains plugin allows it, with the same result`, async () => {
        const golden = JSON.parse(readFileSync(join(PARITY_ROOT, 'moves', `${language.id}.json`), 'utf8')) as Record<string, RecordedMoves>;
        const samples = [...readFixtures(language.id).map(({ fileName, text }) => ({ name: fileName, fileName, text })), ...layoutsOf(language.id, GAPS)];
        assert.deepEqual(
            samples.map(({ name }) => name),
            Object.keys(golden),
        );
        for (const { name, fileName, text } of samples) {
            assert.deepEqual(movesIn(await sourceOf(language, fileName, text)), golden[name], name);
        }
    });
}

async function sourceOf(language: LanguageSupport, fileName: string, text: string): Promise<MovableSource> {
    const source = await parseSource(language, fileName, text);
    const extracted = language.extractBlocks(source, extractionContext(language, fileName));
    source.tree?.delete();
    return { lines: source.lines, language, outline: buildOutline(mergeBlocks(parseVirtualBlocks(source, language.commentSyntax), extracted)) };
}

function movesIn(source: MovableSource): RecordedMoves {
    const nodes = [...walkOutline(source.outline)];
    return Object.fromEntries(
        nodes.map((node) => {
            const moves = nodes.map((target) => (target === node ? 'itself' : planDrop(source, node, target)));
            const results = moves.flatMap((move) => (typeof move === 'object' ? [applyToLines(source.lines, move).join('\n')] : []));
            const checksum = results.length === 0 ? '' : ` ${createHash('sha256').update(results.join('\n\n')).digest('hex').slice(0, 8)}`;
            return [`${node.block.startLine + 1}-${node.block.endLine + 1}`, moves.map(letterOf).join('') + checksum];
        }),
    );
}

function letterOf(move: BlockMove | MoveObstacle | 'itself' | undefined): string {
    if (move === 'itself') {
        return '-';
    }
    return move === undefined ? '=' : typeof move === 'object' ? '*' : LETTERS[move];
}
