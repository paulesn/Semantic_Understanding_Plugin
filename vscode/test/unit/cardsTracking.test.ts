import assert from 'node:assert/strict';
import { test } from 'node:test';
import { type LineRange, newBlock, type SemanticBlock } from '../../src/core/blocks/models.ts';
import { BlockEntries } from '../../src/editor/cards/blockEntries.ts';
import { BusyBlocks } from '../../src/editor/cards/busyBlocks.ts';
import { affectsLines, findReturned, findSuccessors, type LineChange, moveLines, shiftEnd, shiftRange } from '../../src/editor/cards/trackedLines.ts';

function change(start: [line: number, character: number], end: [line: number, character: number], text: string): LineChange {
    const position = ([line, character]: [number, number]): { line: number; character: number } => ({ line, character });
    return { range: { start: position(start), end: position(end) }, text };
}

const LINES: LineRange = { start: 10, end: 20 };

function shifted(...changes: LineChange[]): [number, number] {
    const { start, end } = shiftRange(LINES, changes);
    return [start, end];
}

test('cards: lines follow edits around them', () => {
    assert.deepEqual(shifted(change([3, 0], [3, 0], 'a\nb\n')), [12, 22]);
    assert.deepEqual(shifted(change([3, 0], [5, 0], '')), [8, 18]);
    assert.deepEqual(shifted(change([10, 0], [10, 0], '// new\r\n')), [11, 21], 'a comment added above');
    assert.deepEqual(shifted(change([9, 5], [10, 0], '')), [9, 19], 'joined with the line above');
    assert.deepEqual(shifted(change([21, 0], [22, 0], 'x\ny\nz\n')), [10, 20]);
    assert.deepEqual(shifted(change([20, 4], [20, 4], '\nnext')), [10, 20], 'a line added below');
    assert.deepEqual(shifted(change([20, 4], [21, 0], '')), [10, 20]);
});

test('cards: lines follow edits inside of them', () => {
    assert.deepEqual(shifted(change([10, 4], [10, 4], 'a')), [10, 20]);
    assert.deepEqual(shifted(change([12, 0], [12, 0], 'a\nb\n')), [10, 22]);
    assert.deepEqual(shifted(change([12, 0], [15, 3], '')), [10, 17]);
    assert.deepEqual(shifted(change([18, 0], [20, 1], 'a')), [10, 18]);
    assert.deepEqual(shifted(change([5, 0], [30, 0], 'a\nb\nc\n')), [5, 8], 'replaced as a whole');
    assert.deepEqual(shifted(change([5, 0], [30, 0], '')), [5, 5]);
    assert.equal(shiftEnd(11, change([11, 30], [11, 30], '\n')), 11);
    // Changes are given from the last to the first one
    assert.deepEqual(shifted(change([15, 0], [15, 0], '\n'), change([2, 0], [2, 0], '\n\n')), [12, 23]);
});

test('cards: only some edits affect a block', () => {
    const affects = (...parameters: Parameters<typeof change>): boolean => affectsLines(change(...parameters), LINES);
    assert.equal(affects([3, 0], [5, 0], 'a'), false);
    assert.equal(affects([10, 0], [10, 0], '// new\n'), false);
    assert.equal(affects([20, 3], [20, 3], '\nnext'), false);
    assert.equal(affects([21, 0], [22, 0], ''), false);
    assert.equal(affects([10, 1], [10, 1], 'a'), true);
    assert.equal(affects([9, 0], [11, 0], ''), true);
    assert.equal(affects([20, 0], [21, 0], ''), true);
});

function block(summary: string, startLine: number, endLine: number, more: Partial<SemanticBlock> = {}): SemanticBlock {
    return newBlock({ startLine, endLine, kind: 'STEP', summary, ...more });
}

function successorsOf(tracked: readonly (readonly [SemanticBlock, LineRange])[], blocks: readonly SemanticBlock[]): (number | undefined)[] {
    const found = findSuccessors(tracked.map(([known, lines]) => ({ block: known, lines })), blocks);
    return found.map((successor) => (successor === undefined ? undefined : blocks.indexOf(successor)));
}

test('cards: blocks are found again after edits', () => {
    const a = block('Load', 0, 5);
    const b = block('Store', 7, 9);
    const at = (start: number, end: number): LineRange => ({ start, end });
    assert.deepEqual(successorsOf([[a, at(2, 7)], [b, at(9, 11)]], [block('Load', 2, 7), block('Store', 9, 11)]), [0, 1]);
    assert.deepEqual(successorsOf([[a, at(0, 5)], [b, at(7, 9)]], [block('Load all', 0, 5), block('Store', 7, 9)]), [0, 1], 'another description');
    assert.deepEqual(successorsOf([[a, at(0, 9)], [b, at(0, 9)]], [block('Store', 0, 2), block('Load', 4, 9)]), [1, 0], 'swapped');
    assert.deepEqual(successorsOf([[a, at(0, 0)], [b, at(1, 3)]], [block('Store', 1, 3)]), [undefined, 0], 'deleted');
    const method = block('get()', 3, 8, { kind: 'FUNCTION', symbolName: 'get' });
    const documented = block('Reads the value.', 3, 9, { kind: 'FUNCTION', symbolName: 'get' });
    assert.deepEqual(successorsOf([[method, at(4, 9)]], [documented]), [0], 'described by a new comment above');
    assert.deepEqual(successorsOf([[documented, at(3, 9)]], [{ ...method, startLine: 4, endLine: 9 }]), [0], 'a deleted comment');
});

test('cards: similar blocks are not mistaken for each other', () => {
    const loops = [2, 10, 20].map((line) => block('for x in y', line, line + 3, { kind: 'LOOP' }));
    const tracked = loops.map((loop) => [loop, { start: loop.startLine + 1, end: loop.endLine + 1 }] as const);
    const moved = loops.map((loop) => moveLines(loop, 1));
    assert.deepEqual(successorsOf(tracked, moved), [0, 1, 2]);
    // The first one was deleted
    const remaining = tracked.map(([loop], index) => [loop, index === 0 ? { start: 2, end: 2 } : { start: loop.startLine - 4, end: loop.endLine - 4 }] as const);
    assert.deepEqual(successorsOf(remaining, [block('for x in y', 6, 9, { kind: 'LOOP' }), block('for x in y', 16, 19, { kind: 'LOOP' })]), [undefined, 0, 1]);
    // A copy was inserted before it
    assert.deepEqual(successorsOf([[loops[0] ?? block('', 0, 1), { start: 7, end: 10 }]], [block('for x in y', 2, 5, { kind: 'LOOP' }), block('for x in y', 7, 10, { kind: 'LOOP' })]), [1]);
});

test('cards: only unchanged blocks count as having returned', () => {
    const lost = { block: block('Load', 0, 5), lines: { start: 3, end: 3 }, code: 'load();' };
    const same = block('Load', 8, 9);
    const lines = Array.from({ length: 10 }, (_, line): string => (line === 8 ? '  load();' : ''));
    assert.deepEqual(findReturned([lost], [block('Other', 3, 3), same], lines), [same]);
    assert.deepEqual(findReturned([lost], [block('Other', 3, 3)], lines), [undefined]);
    assert.deepEqual(findReturned([lost], [same], lines.with(9, 'more();')), [undefined], 'other code');
});

test('cards: moving a block moves all of its lines', () => {
    const original = block('a', 3, 9, { annotationTargetLine: 4, docLines: { start: 5, end: 6 }, insertionLine: 5 });
    const moved = moveLines(original, 10);
    assert.deepEqual([moved.startLine, moved.endLine, moved.annotationTargetLine, moved.docLines, moved.insertionLine], [13, 19, 14, { start: 15, end: 16 }, 15]);
    assert.equal(moveLines(original, 0), original);
    assert.ok(!('docLines' in moveLines(block('b', 0, 1), 1)));
});

const TEXT = ['fn a() {', '  1', '}', 'fn b() {', '  2', '}'];
const A = block('a', 0, 2);
const B = block('b', 3, 5);

function collapsedEntries(): BlockEntries {
    const entries = new BlockEntries();
    entries.onAnalyzed({ blocks: [A, B], lines: TEXT, hasErrors: false });
    entries.all.forEach((entry) => {
        entry.isCollapsed = true;
        entry.fold = entry.startLine;
    });
    return entries;
}

test('cards: collapsed blocks that disappear are remembered', () => {
    const entries = collapsedEntries();
    entries.onEdited([change([3, 0], [6, 0], '')]);
    entries.onAnalyzed({ blocks: [{ ...A }], lines: TEXT.slice(0, 3), hasErrors: false });
    assert.deepEqual([entries.blocks.length, entries.collapsed.size, entries.lost.length], [1, 1, 1]);
    entries.onEdited([change([3, 0], [3, 0], TEXT.slice(3).join('\n'))]);
    const returned = { ...B };
    entries.onAnalyzed({ blocks: [{ ...A }, returned], lines: TEXT, hasErrors: false });
    assert.ok(entries.collapsed.has(returned));
    assert.equal(entries.lost.length, 0);
});

/** Entries for loops of three lines with the same label, whose last lines are given. */
function loopEntries(bodies: readonly string[]): { readonly entries: BlockEntries; readonly analyze: (lines: readonly string[]) => void } {
    const entries = new BlockEntries();
    const analyze = (lines: readonly string[]): void => {
        const starts = lines.flatMap((line, index) => (line.trim() === 'for x in y {' ? [index] : []));
        entries.onAnalyzed({ blocks: starts.map((line) => block('for x in y', line, line + 2, { kind: 'LOOP' })), lines, hasErrors: false });
    };
    analyze(bodies.flatMap(loop));
    return { entries, analyze };
}

const loop = (body: string): string[] => ['for x in y {', `  ${body}`, '}'];

test('cards: deleting a card spares others with the same label', () => {
    for (const deleted of [0, 1, 2]) {
        for (const added of ['go();', 'stop();']) {
            const { entries, analyze } = loopEntries(['go();', 'go();', 'go();']);
            entries.all.forEach((entry, index) => (entry.isCollapsed = index === deleted));
            entries.onEdited([change([3 * deleted, 0], [3 * deleted + 3, 0], '')]);
            const remaining = ['go();', 'go();'].flatMap(loop);
            analyze(remaining);
            assert.equal(entries.collapsed.size, 0);
            entries.onEdited([change([0, 0], [0, 0], `${loop(added).join('\n')}\n`)]);
            analyze([...loop(added), ...remaining]);
            assert.equal(entries.collapsed.size, 0, `deleted ${deleted}, added ${added}`);
        }
    }
});

test('cards: the fold of a card that will not return is still removed', () => {
    const { entries, analyze } = loopEntries(['go();', 'go();']);
    const [first] = entries.all;
    assert.ok(first);
    first.isCollapsed = true;
    first.fold = 0;
    entries.onEdited([change([0, 0], [0, 3], 'while')]);
    analyze(['while x in y {', ...loop('go();').slice(1), ...loop('go();')]);
    assert.deepEqual(entries.lost, [first]);
    first.fold = undefined;
    analyze([...loop('go();'), ...loop('go();')]);
    assert.deepEqual([entries.lost.length, entries.collapsed.size], [0, 0]);
});

test('cards: a card returns only for the same code', () => {
    for (const [added, isCollapsed] of [['go();', true], ['      go();', true], ['stop();', false]] as const) {
        const { entries, analyze } = loopEntries(['go();', 'other();']);
        entries.all.forEach((entry, index) => (entry.isCollapsed = index === 0));
        entries.onEdited([change([0, 0], [3, 0], '')]);
        analyze(loop('other();'));
        entries.onEdited([change([3, 0], [3, 0], loop(added).join('\n'))]);
        analyze([...loop('other();'), ...loop(added)]);
        assert.deepEqual(entries.all.map((entry) => entry.isCollapsed), [false, isCollapsed], added);
    }
});

test('cards: untouched blocks survive syntax errors elsewhere', () => {
    const entries = collapsedEntries();
    const typed = 'fn new() { "';
    entries.onEdited([change([0, 0], [0, 0], `${typed}\n`)]);
    const broken = [typed, ...TEXT];
    entries.onAnalyzed({ blocks: [], lines: broken, hasErrors: true });
    assert.deepEqual(entries.all.map(({ startLine, endLine, block: { startLine: start } }) => [startLine, endLine, start]), [[1, 3, 1], [4, 6, 4]]);
    // The second one is changed as well
    entries.onEdited([change([5, 0], [5, 0], 'x')]);
    entries.onAnalyzed({ blocks: [], lines: broken.with(5, 'x  2'), hasErrors: true });
    assert.deepEqual(entries.blocks.map(({ summary }) => summary), ['a']);
    assert.equal(entries.lost.length, 1);
    entries.onAnalyzed({ blocks: [moveLines(A, 1), moveLines(B, 1)], lines: broken, hasErrors: false });
    assert.equal(entries.collapsed.size, 2);
    // Without an error, the blocks are gone for a reason
    entries.onAnalyzed({ blocks: [], lines: broken, hasErrors: false });
    assert.equal(entries.blocks.length, 0);
});

/** Entries for a document that is opened while a comment that was never closed hides its second block. Both were collapsed before. */
function reopenedEntries(): { readonly entries: BlockEntries; readonly broken: readonly string[]; readonly repaired: readonly string[] } {
    const { collapsedKeys } = collapsedEntries();
    const entries = new BlockEntries();
    const broken = [...TEXT.slice(0, 3), '/* TODO', ...TEXT.slice(3)];
    entries.onAnalyzed({ blocks: [A], lines: broken, hasErrors: true });
    entries.restore(new Set(collapsedKeys));
    assert.deepEqual(entries.all.map(({ isCollapsed }) => isCollapsed), [true]);
    assert.deepEqual(entries.collapsedKeys, collapsedKeys, 'the hidden block is still remembered');
    return { entries, broken, repaired: broken.with(3, '/* TODO */') };
}

test('cards: blocks hidden by a syntax error when the file is opened are collapsed later', () => {
    const returned = moveLines(B, 1);
    const names = (entries: BlockEntries): string[] => [...entries.collapsed].map(({ summary }) => summary);
    const { entries, broken, repaired } = reopenedEntries();
    entries.onAnalyzed({ blocks: [A], lines: broken.with(3, '/* TODO:'), hasErrors: true });
    entries.onAnalyzed({ blocks: [A, returned], lines: repaired, hasErrors: false });
    assert.deepEqual(names(entries), ['a', 'b']);
    assert.equal(entries.collapsedKeys.length, 2);

    for (const [cursor, isCollapsed] of [
        [{ line: 3, character: 5 }, true],
        [{ line: 4, character: 0 }, true],
        [{ line: 4, character: 3 }, false],
        [{ line: 5, character: 0 }, false],
        [{ line: 6, character: 1 }, false],
        [{ line: 7, character: 0 }, true],
    ] as const) {
        const opened = reopenedEntries().entries;
        opened.onAnalyzed({ blocks: [A, returned], lines: repaired, hasErrors: false }, [cursor]);
        assert.equal(opened.collapsed.has(returned), isCollapsed, `with the cursor at ${cursor.line}:${cursor.character}`);
        assert.equal(opened.collapsedKeys.length, isCollapsed ? 2 : 1);
    }
});

test('cards: what the user does with a file that has a syntax error counts more than its former state', () => {
    const returned = moveLines(B, 1);
    const edited = reopenedEntries();
    const changed = edited.broken.with(5, '  3');
    edited.entries.onAnalyzed({ blocks: [A], lines: changed, hasErrors: true });
    edited.entries.onAnalyzed({ blocks: [A, returned], lines: changed.with(3, '/* TODO */'), hasErrors: false });
    assert.equal(edited.entries.collapsed.has(returned), false, 'an edited block');

    const completed = reopenedEntries();
    completed.entries.onAnalyzed({ blocks: [A, returned], lines: completed.repaired.with(5, '  3'), hasErrors: false });
    assert.equal(completed.entries.collapsed.has(returned), true, 'a block that was not complete before');

    const decided = reopenedEntries();
    decided.entries.forgetLost();
    decided.entries.onAnalyzed({ blocks: [A, returned], lines: decided.repaired, hasErrors: false });
    assert.equal(decided.entries.collapsed.has(returned), false, 'after a decision about all blocks');
});

test('cards: blocks are not waited for once the file can be parsed without them', () => {
    const { entries, repaired } = reopenedEntries();
    const remaining = repaired.slice(0, 3);
    entries.onAnalyzed({ blocks: [A], lines: remaining, hasErrors: false });
    assert.equal(entries.collapsedKeys.length, 1);
    const added = { ...B };
    entries.onAnalyzed({ blocks: [A, added], lines: TEXT, hasErrors: false });
    assert.equal(entries.collapsed.has(added), false);
});

test('cards: a block that was edited while a syntax error hid it stays expanded', () => {
    const entries = collapsedEntries();
    entries.onAnalyzed({ blocks: [A], lines: TEXT.with(4, '"  2'), hasErrors: true });
    const edited = { ...B };
    const changed = TEXT.with(4, '  3');
    entries.onAnalyzed({ blocks: [A, edited], lines: changed, hasErrors: false });
    assert.equal(entries.collapsed.has(edited), false);
    entries.onAnalyzed({ blocks: [A, { ...B }], lines: [...changed, '"'], hasErrors: true });
    assert.equal(entries.collapsedKeys.length, 1, 'another error does not bring back its former state');
    entries.onAnalyzed({ blocks: [A], lines: changed.with(4, '"  3'), hasErrors: true });
    assert.equal(entries.collapsedKeys.length, 1, 'nor does one that hides it again');
});

test('cards: blocks are waited for while nothing is left of a file but a comment', () => {
    const entries = new BlockEntries();
    entries.onAnalyzed({ blocks: [], lines: ['/*', ...TEXT], hasErrors: true });
    entries.restore(new Set(collapsedEntries().collapsedKeys));
    entries.onAnalyzed({ blocks: [], lines: ['/*', ...TEXT, '*/'], hasErrors: false });
    entries.onAnalyzed({ blocks: [A, B], lines: TEXT, hasErrors: false });
    assert.equal(entries.collapsed.size, 2);
});

test('cards: collapsed blocks changed by a syntax error are remembered until it is gone', () => {
    const entries = collapsedEntries();
    const before = entries.collapsedKeys;
    entries.onEdited([change([4, 0], [4, 0], '"')]);
    entries.onAnalyzed({ blocks: [A], lines: TEXT.with(4, '"  2'), hasErrors: true });
    assert.deepEqual([entries.collapsed.size, entries.lost.length], [1, 1]);
    assert.deepEqual(entries.collapsedKeys, before);
    entries.onAnalyzed({ blocks: [A], lines: TEXT.slice(0, 3), hasErrors: false });
    assert.equal(entries.collapsedKeys.length, 1);
});

test('cards: folds are uncertain after edits of their lines', () => {
    const entries = collapsedEntries();
    entries.onEdited([change([0, 0], [0, 0], '// new\n')]);
    assert.deepEqual(entries.all.map(({ fold, isUncertain }) => [fold, isUncertain]), [[1, false], [4, false]]);
    assert.deepEqual(entries.disarranged, []);
    entries.onEdited([change([1, 0], [7, 0], [...TEXT.slice(3), ...TEXT.slice(0, 3), ''].join('\n'))]);
    assert.deepEqual(entries.all.map(({ isUncertain }) => isUncertain), [true, true]);
    assert.deepEqual(entries.disarranged, [{ start: 1, end: 7 }]);
    entries.onAnalyzed({ blocks: [moveLines(B, -2), moveLines(A, 4)], lines: ['// new', ...TEXT.slice(3), ...TEXT.slice(0, 3)], hasErrors: false });
    assert.deepEqual(entries.all.map(({ block: { summary }, isCollapsed }) => [summary, isCollapsed]), [['b', true], ['a', true]]);
    entries.onFoldsArranged([]);
    assert.deepEqual(entries.disarranged, []);
});

test('cards: folds that VS Code has kept inside of a card are looked for when it is expanded', () => {
    const entries = collapsedEntries();
    const [first, second] = entries.all;
    assert.ok(first && second);
    entries.onEdited([change([1, 2], [1, 3], '3')]);
    entries.onFoldsArranged([]);
    assert.deepEqual(entries.disarranged, []);
    first.expand();
    second.expand();
    assert.deepEqual(entries.disarranged, [{ start: 0, end: 2 }]);
    entries.onFoldsArranged([second]);
    assert.equal(entries.disarranged.length, 1);
    entries.onFoldsArranged([first]);
    assert.deepEqual(entries.disarranged, []);
});

test('cards: folds of a block that ends elsewhere are in the way', () => {
    const entries = collapsedEntries();
    entries.onAnalyzed({ blocks: [A, { ...B, endLine: 4 }], lines: TEXT, hasErrors: true });
    assert.deepEqual(entries.scattered, { start: 3, end: 5 });
    assert.deepEqual(entries.all.map(({ isUncertain }) => isUncertain), [false, true], 'the user has not unfolded it');
    entries.onFoldsArranged([]);
    entries.onAnalyzed({ blocks: [A, B], lines: TEXT, hasErrors: false });
    assert.deepEqual(entries.scattered, { start: 3, end: 5 });

    entries.onBlocked(entries.all);
    assert.deepEqual(entries.scattered, { start: 0, end: 5 }, 'nor does VS Code fold these blocks');
});

test('cards: folds may be anywhere after the end of their lines was replaced', () => {
    const scatteredBy = (...parameters: Parameters<typeof change>): LineRange | undefined => {
        const entries = collapsedEntries();
        entries.onEdited([change(...parameters)]);
        return entries.scattered;
    };
    assert.equal(scatteredBy([0, 0], [0, 0], '// new\n'), undefined, 'lines are inserted above');
    assert.equal(scatteredBy([1, 0], [1, 3], '  11'), undefined, 'the change stays within a line');
    assert.equal(scatteredBy([0, 0], [1, 0], 'fn c() {\n'), undefined, 'the end stays the same');
    assert.equal(scatteredBy([2, 1], [2, 1], '\n\n'), undefined, 'lines are added below');
    assert.deepEqual(scatteredBy([1, 0], [2, 1], '  11\n\n}'), { start: 0, end: 3 });
    assert.deepEqual(scatteredBy([1, 2], [4, 0], '1\n}\nfn b() {\n'), { start: 0, end: 4 }, 'the second block keeps its end');
    assert.deepEqual(scatteredBy([0, 0], [6, 0], TEXT.join('\n')), { start: 0, end: 5 });

    const entries = collapsedEntries();
    entries.onEdited([change([0, 0], [6, 0], TEXT.join('\n'))]);
    entries.onEdited([change([0, 0], [0, 0], '// new\n')]);
    assert.deepEqual(entries.scattered, { start: 1, end: 6 }, 'the lines follow later edits');
    entries.onFoldsArranged([]);
    assert.equal(entries.scattered, undefined);

    const withoutFolds = collapsedEntries();
    withoutFolds.all.forEach((entry) => (entry.fold = undefined));
    withoutFolds.onEdited([change([0, 0], [6, 0], TEXT.join('\n'))]);
    assert.deepEqual(withoutFolds.scattered, { start: 0, end: 5 }, 'VS Code may have restored folds without them being known');

    const expanded = collapsedEntries();
    expanded.all.forEach((entry) => {
        entry.isCollapsed = false;
        entry.fold = undefined;
    });
    expanded.onEdited([change([0, 0], [6, 0], TEXT.join('\n'))]);
    assert.equal(expanded.scattered, undefined, 'there was no fold');
});

test('cards: sweeping lines affects all folds in them', () => {
    const entries = collapsedEntries();
    entries.onSwept({ start: 4, end: 9 });
    assert.deepEqual(entries.all.map(({ fold, isUncertain }) => [fold, isUncertain]), [[0, false], [3, true]]);
});

test('cards: folds of a reopened editor are uncertain', () => {
    for (const isUnchanged of [true, false]) {
        const entries = collapsedEntries();
        entries.all.slice(1).forEach((entry) => (entry.fold = undefined));
        entries.onReopened(isUnchanged);
        assert.deepEqual(entries.all.map(({ fold, isUncertain }) => [fold, isUncertain]), [[isUnchanged ? 0 : undefined, isUnchanged], [undefined, false]]);
        assert.equal(entries.collapsed.size, 2);
    }
});

test('cards: blocks of an earlier analysis are found', () => {
    const entries = collapsedEntries();
    const current = [moveLines(A, 2), moveLines(B, 2)];
    entries.onAnalyzed({ blocks: current, lines: ['', '', ...TEXT], hasErrors: false });
    assert.deepEqual(entries.find([B]).map((entry) => entry.block), [current[1]]);
    assert.deepEqual(entries.find([current[0] ?? A]).map((entry) => entry.block), [current[0]]);
    assert.deepEqual(entries.find([block('c', 50, 60, { kind: 'LOOP' })]), []);
});

test('cards: a block stays busy while the document is edited', () => {
    const busy = new BusyBlocks();
    busy.set(B, true, [A, B]);
    assert.ok(busy.has(B) && !busy.has(A));
    busy.onEdited([change([0, 0], [0, 0], '\n')]);
    const moved = [moveLines(A, 1), moveLines({ ...B, summary: 'Described now' }, 1)];
    busy.onAnalyzed(moved);
    assert.ok(moved[1] && busy.has(moved[1]));
    busy.set(B, false, moved);
    assert.ok(!busy.has(moved[1]));
});
