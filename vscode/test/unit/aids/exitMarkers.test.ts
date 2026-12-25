import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';
import { newBlock } from '../../../src/core/blocks/models.ts';
import { exitIconPath, groupExitPoints } from '../../../src/core/exits/grouping.ts';
import { EXIT_KIND_ORDER, type ExitPoint, type ExitPointKind } from '../../../src/core/exits/models.ts';
import { EXIT_COLORS, exitKeyword, markersBesideCards } from '../../../src/editor/exits/markers.ts';
import { LANGUAGES } from '../../../src/languages/registry.ts';
import { parseSource, readFixtures } from '../paritySupport.ts';

const EXTENSION_ROOT = join(import.meta.dirname, '..', '..', '..');

function keywordOf(text: string, kind: ExitPointKind, offset = 0): string {
    const { start, end } = exitKeyword(text, { line: 0, offset, kind, label: '' });
    return text.slice(start, end);
}

test('exitMarkers: finds the keyword or operator', () => {
    assert.equal(keywordOf('return value;', 'RETURN'), 'return');
    assert.equal(keywordOf('co_await next()', 'AWAIT'), 'co_await');
    assert.equal(keywordOf('f(read()?)?', 'PROPAGATE', 8), '?');
    assert.equal(keywordOf('x.await.size()', 'AWAIT', 2), 'await');
    assert.equal(keywordOf('yield', 'YIELD'), 'yield');
});

test("exitMarkers: includes Kotlin's elvis operator, but only on the same line", () => {
    assert.equal(keywordOf('?: return@forEach', 'RETURN'), '?: return');
    assert.equal(keywordOf('?: throw Missing()', 'THROW'), '?: throw');
    assert.equal(keywordOf('?:\n    return null', 'RETURN'), '?:');
});

test('exitMarkers: includes the full name of functions that do not return', () => {
    assert.equal(keywordOf('sys.exit(1)', 'THROW'), 'sys.exit');
    assert.equal(keywordOf('anyhow::bail!("no")', 'THROW'), 'anyhow::bail!');
    assert.equal(keywordOf('panic!()', 'THROW'), 'panic!');
    assert.equal(keywordOf('throw error', 'THROW'), 'throw');
});

test('exitMarkers: every exit of the shared fixtures has a keyword on its own line', async () => {
    for (const language of LANGUAGES) {
        for (const { fileName, text } of readFixtures(language.id)) {
            const source = await parseSource(language, fileName, text);
            for (const exit of language.findExitPoints(source)) {
                const { start, end } = exitKeyword(source.text, exit);
                assert.match(source.text.slice(start, end), /^(\?:? ?)?([\p{L}_][\p{L}\p{N}_.:]*!?)?$/u, `${fileName}:${exit.line + 1}`);
                assert.equal(source.lineAt(end), exit.line, `${fileName}:${exit.line + 1}`);
            }
        }
    }
});

test('exitMarkers: hides markers behind cards', () => {
    const exits = [3, 4, 9, 10].map((line): ExitPoint => ({ line, offset: line * 10, kind: 'RETURN', label: 'return' }));
    const card = newBlock({ startLine: 4, endLine: 9, summary: 'card', kind: 'FUNCTION' });
    const linesBeside = (...cards: Parameters<typeof markersBesideCards>[1]): number[] =>
        markersBesideCards(groupExitPoints(exits, true), cards).map(({ line }) => line);
    assert.deepEqual(linesBeside(card), [3, 10]);
    assert.deepEqual(linesBeside(), [3, 4, 9, 10]);
});

test('exitMarkers: icons and overview ruler have the same colors', () => {
    for (const kind of EXIT_KIND_ORDER) {
        for (const theme of ['light', 'dark'] as const) {
            const colors = readFileSync(join(EXTENSION_ROOT, exitIconPath(kind, theme)), 'utf8').match(/#[0-9A-F]{6}/g) ?? [];
            assert.deepEqual([...new Set(colors)], [EXIT_COLORS[kind][theme]], `${kind} ${theme}`);
        }
    }
});
