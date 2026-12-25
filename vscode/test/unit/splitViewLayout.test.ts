import assert from 'node:assert/strict';
import { test } from 'node:test';
import {
    type GroupLayout,
    type LineMetrics,
    type VisibleSpan,
    effectiveLensHeight,
    effectiveLineHeight,
    hasCreptUp,
    layOutLines,
    widthOfGroup,
    withGroupWidth,
} from '../../src/split/viewLayout.ts';

const PLAIN: LineMetrics = { lineHeight: 20, paddingTop: 0, spaceAbove: () => 0, wrapColumns: () => [] };

/** Spans of whole lines, given as pairs of the first and last line. */
function spans(...ranges: readonly (readonly [number, number])[]): VisibleSpan[] {
    return ranges.map(([start, end]) => ({ start: { line: start, character: 0 }, end: { line: end, character: 99 } }));
}

const tops = (...layout: Parameters<typeof layOutLines>): [number, number][] => layOutLines(...layout).lines.map(({ line, top }) => [line, top]);

test('splitViewLayout: places lines below each other, leaving out folded ones', () => {
    assert.deepEqual(tops([], PLAIN), []);
    assert.deepEqual(tops(spans([0, 2]), PLAIN), [[0, 0], [1, 20], [2, 40]]);
    assert.deepEqual(tops(spans([7, 8], [20, 20], [30, 31]), PLAIN), [[7, 0], [8, 20], [20, 40], [30, 60], [31, 80]]);
});

test('splitViewLayout: considers the space above lines', () => {
    const metrics = { ...PLAIN, paddingTop: 5, spaceAbove: (line: number) => (line % 2 === 0 ? 16 : 0) };
    assert.deepEqual(tops(spans([0, 2]), metrics), [[0, 21], [1, 41], [2, 77]]);
    // What is above the first line has been scrolled out of view unless it is the first one of the file
    assert.deepEqual(tops(spans([4, 6]), metrics), [[4, 0], [5, 20], [6, 56]]);
});

test('splitViewLayout: considers wrapped lines', () => {
    const metrics = { ...PLAIN, wrapColumns: (line: number) => (line === 3 ? [30, 60] : []) };
    assert.deepEqual(layOutLines(spans([3, 4]), metrics).lines, [
        { line: 3, top: 0, height: 60 },
        { line: 4, top: 60, height: 20 },
    ]);
    const cutOff = [{ start: { line: 3, character: 60 }, end: { line: 5, character: 9 } }];
    const { lines, rowsAbove } = layOutLines(cutOff, metrics);
    assert.equal(rowsAbove, 2);
    assert.deepEqual(lines.map(({ top }) => top), [-40, 20, 40]);
    // Where the line is wrapped is not known yet, but it certainly is
    assert.equal(layOutLines(cutOff, PLAIN).rowsAbove, 1);
});

test('splitViewLayout: uses a known position as long as it is plausible', () => {
    const anchor = { line: 12, top: 47 };
    const anchored = layOutLines(spans([10, 13]), PLAIN, anchor);
    assert.ok(anchored.isAnchored);
    assert.deepEqual(anchored.lines.map(({ top }) => top), [7, 27, 47, 67]);
    for (const [first, last] of [[11, 14], [9, 13], [13, 20]] as const) {
        const { lines, isAnchored } = layOutLines(spans([first, last]), PLAIN, anchor);
        assert.ok(!isAnchored, `line ${first} cannot be the first visible one`);
        assert.equal(lines[0]?.top, 0);
    }
});

test('splitViewLayout: notices when the editor was scrolled up by less than a line', () => {
    const lines = (...ranges: readonly (readonly [number, number])[]) => layOutLines(spans(...ranges), PLAIN).lines;
    assert.ok(hasCreptUp(lines([5, 9]), lines([5, 8])));
    assert.ok(!hasCreptUp(lines([5, 9]), lines([5, 9])));
    assert.ok(!hasCreptUp(lines([5, 9]), lines([4, 8])));
    assert.ok(!hasCreptUp(lines([5, 9]), lines([5, 6], [9, 10])), 'a region was folded');
    assert.ok(!hasCreptUp(lines([5, 5]), []));
});

test('splitViewLayout: computes heights like VS Code', () => {
    const height = (fontSize: number, lineHeight: number, isMac = false): number => effectiveLineHeight({ fontSize, lineHeight }, isMac);
    assert.equal(height(14, 0), 19);
    assert.equal(height(12, 0, true), 18);
    assert.equal(height(14, 1.6), 22);
    assert.equal(height(14, 24), 24);
    assert.equal(height(6, 1), 8, 'the minimum');
    assert.equal(effectiveLensHeight(14, 19, 0), 16);
    assert.equal(effectiveLensHeight(14, 28, 10), 20);
});

test('splitViewLayout: gives the pane its width at the expense of the editor before it', () => {
    const row: GroupLayout = { orientation: 0, groups: [{ size: 500 }, { size: 500 }, { size: 200 }] };
    assert.deepEqual(withGroupWidth(row, 1, 320), { orientation: 0, groups: [{ size: 680 }, { size: 320 }, { size: 200 }] });
    assert.deepEqual(withGroupWidth(row, 1, 900)?.groups.map(({ size }) => size), [500, 500, 200], 'at most half of the space');
    assert.equal(withGroupWidth(row, 0, 320), undefined);
    assert.equal(withGroupWidth({ orientation: 1, groups: [{ size: 300 }, { size: 300 }] }, 1, 200), undefined, 'groups below each other');

    // Two rows, the second one split into columns
    const grid: GroupLayout = { orientation: 1, groups: [{ size: 400 }, { size: 300, groups: [{ size: 600 }, { size: 600 }] }] };
    assert.deepEqual(withGroupWidth(grid, 2, 250)?.groups, [{ size: 400 }, { size: 300, groups: [{ size: 950 }, { size: 250 }] }]);
    assert.equal(widthOfGroup(grid, 1), 600);
    assert.equal(widthOfGroup(grid, 0), undefined, 'only its height is known');
    assert.equal(widthOfGroup(row, 2), 200);
    assert.equal(widthOfGroup(row, 3), undefined);

    // Two columns, the first one split into rows
    const columns: GroupLayout = { orientation: 0, groups: [{ size: 700, groups: [{ size: 200 }, { size: 200 }] }, { size: 500 }] };
    assert.equal(widthOfGroup(columns, 1), 700);
    assert.deepEqual(withGroupWidth(columns, 2, 300)?.groups.map(({ size }) => size), [900, 300]);
});
