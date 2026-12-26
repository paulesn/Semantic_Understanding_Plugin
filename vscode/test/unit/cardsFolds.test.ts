import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { LineRange } from '../../src/core/blocks/models.ts';
import { type Foldable, findObstacles, mergeFolds, planFolds } from '../../src/editor/cards/foldPlan.ts';
import { indentationFolds } from '../../src/editor/cards/indentationFolds.ts';
import { VisibleLines } from '../../src/editor/cards/visibleLines.ts';

interface NamedBlock extends Foldable {
    readonly name: string;
}

function block(name: string, startLine: number, endLine: number, rows = 0, guards: readonly number[] = []): NamedBlock {
    return { name, startLine, endLine, isCollapsed: rows > 0, wantedRows: Math.max(rows, 1), guards };
}

/** `name start-end` of each fold, with a star for those of cards. */
function foldsOf(blocks: readonly NamedBlock[]): string[] {
    return planFolds(blocks).folds.map(({ entry, start, end, role }) => `${entry.name}${{ card: '*', guard: '!', expanded: '' }[role]} ${start}-${end}`);
}

test('cards: expanded blocks are folded on their first line, cards on their last row', () => {
    assert.deepEqual(foldsOf([block('a', 0, 9), block('b', 2, 6), block('c', 12, 20)]), ['a 0-9', 'b 2-6', 'c 12-20']);
    assert.deepEqual(foldsOf([block('a', 0, 9, 2), block('c', 12, 20, 1)]), ['a* 1-9', 'c* 12-20']);
});

test('cards: at least one line has to be hidden', () => {
    assert.deepEqual(foldsOf([block('a', 0, 1, 2)]), ['a* 0-1']);
    assert.deepEqual(foldsOf([block('a', 0, 2, 4)]), ['a* 1-2']);
    assert.deepEqual(foldsOf([block('a', 5, 5, 2), block('b', 7, 7)]), []);
});

test('cards: blocks inside of a card keep their folds unless they need the same lines', () => {
    const blocks = [block('outer', 0, 20, 2), block('first', 1, 5, 1), block('second', 7, 12, 2), block('open', 14, 18)];
    assert.deepEqual(foldsOf(blocks), ['outer* 1-20', 'second* 8-12', 'open 14-18']);
    const { cards } = planFolds(blocks);
    const state = [...cards].map(([{ name }, { isOutermost, isFoldable }]) => [name, isOutermost, isFoldable]);
    assert.deepEqual(state, [
        ['outer', true, true],
        ['first', false, false],
        ['second', false, true],
    ]);
    assert.deepEqual(foldsOf([block('outer', 0, 20), ...blocks.slice(1)]), ['outer 0-20', 'first* 1-5', 'second* 8-12', 'open 14-18']);
});

test('cards: blocks starting on the same line', () => {
    assert.deepEqual(foldsOf([block('outer', 3, 10), block('inner', 3, 8)]), ['outer 3-10']);
    assert.deepEqual(foldsOf([block('outer', 3, 10), block('inner', 3, 8, 2)]), ['outer 3-10', 'inner* 4-8']);
    assert.deepEqual(foldsOf([block('outer', 3, 10), block('inner', 3, 8, 1)]), ['inner* 3-8']);
    assert.deepEqual(foldsOf([block('outer', 3, 10, 1), block('inner', 3, 8, 2)]), ['outer* 3-10', 'inner* 4-8']);
});

test('cards: a line shared by two blocks belongs to the second one', () => {
    assert.deepEqual(foldsOf([block('if', 0, 4, 1), block('else', 4, 8, 1)]), ['if* 0-3', 'else* 4-8']);
    assert.deepEqual(foldsOf([block('if', 0, 1, 1), block('else', 1, 8)]), ['else 1-8']);
});

test('cards: guards cover folds of other extensions', () => {
    assert.deepEqual(foldsOf([block('a', 0, 9, 3, [0, 1])]), ['a! 0-9', 'a! 1-9', 'a* 2-9']);
    assert.deepEqual(foldsOf([block('outer', 0, 9, 2), block('inner', 1, 8, 2, [1])]), ['outer* 1-9', 'inner* 2-8']);
});

test('cards: several editors showing the same document', () => {
    const [outer, inner] = [block('a', 0, 9), block('b', 2, 6)];
    const collapsed = planFolds([outer, block('b', 2, 6, 2)]);
    const expanded = planFolds([outer, inner]);
    const merged = mergeFolds([expanded, collapsed]).map(({ start, end, role }) => `${role} ${start}-${end}`);
    assert.deepEqual(merged, ['expanded 0-9', 'expanded 2-6', 'card 3-6']);
    const conflicting = mergeFolds([planFolds([block('a', 0, 9, 2)]), planFolds([block('b', 1, 6, 1)])]);
    assert.deepEqual(conflicting.map(({ start, end }) => [start, end]), [[1, 9]], 'the first editor wins');
});

test('cards: obstacles for folds are found', () => {
    const card = { start: 1, end: 20 };
    const find = (...offered: [number, number][]): (LineRange | undefined)[] =>
        findObstacles(offered.map(([start, end]) => ({ start, end })), [card]).map(({ blockedBy }) => blockedBy);
    assert.deepEqual(find([0, 30], [1, 20], [3, 6]), []);
    assert.deepEqual(find([0, 30]), [undefined]);
    assert.deepEqual(find([1, 5]), [{ start: 1, end: 5 }], 'another range on the same line');
    assert.deepEqual(find([1, 5], [1, 20]), [{ start: 1, end: 5 }], 'only the first range on a line counts');
    assert.deepEqual(find([0, 2], [1, 20]), [{ start: 0, end: 2 }], 'an overlapping range before it');
    assert.deepEqual(find([0, 2], [1, 2], [1, 20]), [{ start: 0, end: 2 }], 'even if another one on the same line is accepted');
    assert.deepEqual(find([0, 15], [1, 20], [1, 3]), [{ start: 0, end: 15 }]);
    assert.deepEqual(find([0, 20], [0, 2], [1, 20]), [], 'a guard makes VS Code ignore the overlapping range');
    assert.deepEqual(find([0, 0], [1, 20]), []);
});

test('cards: folds are recognized by missing lines', () => {
    const visible = new VisibleLines([
        { start: 5, end: 8 },
        { start: 15, end: 20 },
        { start: 21, end: 30 },
    ]);
    assert.deepEqual(visible.folds, [{ start: 8, end: 14 }]);
    assert.deepEqual(visible.extent, { start: 5, end: 30 });
    assert.equal(visible.count, 20);
    assert.ok(visible.includes(8) && !visible.includes(9) && visible.includes(15));
    assert.equal(visible.foldLineOf(7, 14), 8);
    assert.equal(visible.foldLineOf(7, 16), 'unfolded', 'only a part is folded');
    assert.equal(visible.foldLineOf(7, 12), undefined, 'hidden together with the lines after it');
    assert.equal(visible.foldLineOf(6, 7), 'unfolded');
    assert.equal(visible.foldLineOf(2, 14), undefined, 'the start is not in view');
    assert.equal(visible.foldLineOf(29, 40), undefined, 'the end is not in view');
    assert.equal(new VisibleLines([{ start: 0, end: 3 }], 9).foldLineOf(2, 9), 3);
    assert.deepEqual(new VisibleLines([]).folds, []);
    assert.equal(new VisibleLines([]).extent, undefined);
});

test('cards: other code can be folded by its indentation', () => {
    const code = ['use a;', 'let x = [', '    1,', '    2,', '];', '', 'fn f() {', '    if x {', '        y();', '', '        z();', '    }', '}', ''];
    const folds = (lines: readonly string[], isOffside = false): string[] => indentationFolds(lines, 4, isOffside).map(({ start, end }) => `${start}-${end}`);
    assert.deepEqual(folds(code), ['1-3', '6-11', '7-10']);
    const python = ['def f():', '    a = 1', '    if a:', '        b()', '', '', 'c()'];
    assert.deepEqual(folds(python, true), ['0-3', '2-3']);
    assert.deepEqual(folds(python), ['0-5', '2-5']);
    assert.deepEqual(folds(['a', '\tb', '    c', '\t\td', 'e']), ['0-3', '2-3']);
    assert.deepEqual(folds([]), []);
    assert.deepEqual(folds(['', '  ', '']), []);
});
