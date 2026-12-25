import assert from 'node:assert/strict';
import { test } from 'node:test';
import { type WrapObservation, WrapColumnFinder, type WrapSettings, columnsOf, estimateWrapColumn, wrapColumnsOf } from '../../src/split/wordWrap.ts';

const SETTINGS: WrapSettings = {
    tabSize: 4,
    wrappingIndent: 'same',
    wordBreak: 'normal',
    breakBefore: '([{+',
    breakAfter: ' \t})]?|/&.,;',
};

/** The rows of `text` when wrapped at `column`. */
function rows(text: string, column: number, settings: Partial<WrapSettings> = {}): string[] {
    const starts = [0, ...wrapColumnsOf(text, column, { ...SETTINGS, ...settings })];
    return starts.map((start, index) => text.slice(start, starts[index + 1]));
}

test('splitWordWrap: breaks lines between words', () => {
    assert.deepEqual(rows('short', 10), ['short']);
    assert.deepEqual(rows('exactly 10', 10), ['exactly 10']);
    assert.deepEqual(rows('one two three four', 10), ['one two ', 'three four']);
    assert.deepEqual(rows('call(first, second)', 12), ['call(first, ', 'second)']);
    assert.deepEqual(rows('abcdefghijklmnop', 6), ['abcdef', 'ghijkl', 'mnop'], 'words longer than a row');
});

test('splitWordWrap: indents continued rows', () => {
    const line = '    return first + second + third;';
    assert.deepEqual(rows(line, 20), ['    return first + ', 'second + third;']);
    assert.deepEqual(rows(line, 20, { wrappingIndent: 'deepIndent' }), ['    return first + ', 'second ', '+ third;']);
    assert.deepEqual(rows('\t\tabcdefgh ijkl', 12, { tabSize: 4 }), ['\t\tabcd', 'efgh', ' ', 'ijkl']);
    assert.deepEqual(rows(`${' '.repeat(12)}abc def`, 10, { wrappingIndent: 'same' }), [`${' '.repeat(10)}`, '  abc def'], 'no space for an indent');
});

test('splitWordWrap: considers wide characters', () => {
    assert.equal(columnsOf('a漢字🙂'), 7);
    assert.deepEqual(rows('漢字漢字漢字', 6), ['漢字漢', '字漢字']);
    assert.deepEqual(rows('🙂🙂🙂🙂', 5), ['🙂🙂', '🙂🙂']);
});

test('splitWordWrap: matches VS Code', () => {
    // Taken from VS Code 1.151 with "editor.wordWrapColumn": 40 and "editor.wrappingIndent": "indent"
    const settings = { wrappingIndent: 'indent' } as const;
    const count = (line: string): number => rows(line, 40, settings).length;
    assert.equal(count('const APPROVAL_LIMIT = 500_00; // cents'), 1);
    assert.equal(count('export async function load(connection: Connection, id: number): Promise<Order> {'), 3);
    assert.equal(count('    const url = `https://orders.example.com/${id}`; // not a comment: the scheme of the URL'), 3);
    assert.equal(count('    for (let attempt = 0; attempt < RETRIES; attempt++) {'), 2);
    assert.equal(count('        const response = await connection.get(url, TIMEOUT_MS);'), 3);
    assert.equal(count('            return response.json(); // validated by the gateway'), 2);
});

test('splitWordWrap: estimates the column from the size of the editor', () => {
    const widths = {
        groupWidth: 732,
        characterWidth: 8.43,
        lineHeight: 19,
        lineCount: 152,
        hasGlyphMargin: true,
        hasLineNumbers: true,
        hasFoldingControls: true,
        hasMinimap: false,
        minimapMaxColumn: 120,
        scrollBarWidth: 14,
    };
    assert.equal(estimateWrapColumn(widths), 74);
    assert.equal(estimateWrapColumn({ ...widths, lineCount: 1_000_000 }), 72);
    assert.ok(estimateWrapColumn({ ...widths, hasMinimap: true }) < 74);
    assert.equal(estimateWrapColumn({ ...widths, groupWidth: 50 }), 1);
});

/** Observes `count` rows starting at `firstRow` in an editor wrapping `lines` at `column`. */
function observe(lines: readonly string[], column: number, firstRow: number, count: number): WrapObservation {
    const all = lines.flatMap((text, line) => {
        const starts = [0, ...wrapColumnsOf(text, column, SETTINGS)];
        return starts.map((character, index) => ({ line, character, end: starts[index + 1] ?? text.length }));
    });
    const visible = all.slice(firstRow, firstRow + count);
    const [first, last] = [visible[0], visible.at(-1)];
    assert.ok(first && last);
    return {
        spans: [{ start: first, end: { line: last.line, character: last.end } }],
        rows: count,
        lineText: (line) => lines[line] ?? '',
    };
}

const PROSE = Array.from({ length: 40 }, (_, index) => 'some words of different length '.repeat((index % 7) + 1).trim());

test('splitWordWrap: finds the column from what is visible', () => {
    for (const column of [37, 64, 90]) {
        const finder = new WrapColumnFinder();
        for (const firstRow of [0, 13, 21]) {
            assert.ok(finder.observe(observe(PROSE, column, firstRow, 25), SETTINGS));
        }
        const found = finder.find(column + 15);
        assert.ok(found !== undefined);
        PROSE.forEach((line) => assert.equal(rows(line, found).length, rows(line, column).length, `${found} must be as good as ${column}`));
    }
});

test('splitWordWrap: starts anew when observations contradict each other', () => {
    const finder = new WrapColumnFinder();
    finder.observe(observe(PROSE, 40, 5, 25), SETTINGS);
    finder.observe(observe(PROSE, 100, 5, 25), SETTINGS);
    const wide = finder.find(undefined);
    assert.ok(wide !== undefined && wide > 80);
    finder.observe(observe(PROSE, 1000, 5, 25), SETTINGS);
    assert.equal(finder.find(undefined), undefined, 'lines are not wrapped any more');
});

test('splitWordWrap: ignores observations nothing can explain', () => {
    const finder = new WrapColumnFinder();
    const { spans, lineText } = observe(PROSE, 60, 0, 25);
    assert.ok(!finder.observe({ spans, lineText, rows: 1 }, SETTINGS), 'something else fills the editor');
    assert.equal(finder.find(80), 80);
    assert.equal(finder.find(undefined), undefined);
});
