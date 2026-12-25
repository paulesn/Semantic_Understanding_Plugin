import assert from 'node:assert/strict';
import { test } from 'node:test';
import { newBlock } from '../../../src/core/blocks/models.ts';
import { buildOutline, innermostNodeAt, isWithin, nodeCovering, type OutlineNode, walkOutline } from '../../../src/editor/editing/outline.ts';

function outlineOf(...ranges: readonly (readonly [number, number, string])[]): readonly OutlineNode[] {
    return buildOutline(ranges.map(([startLine, endLine, summary]) => newBlock({ startLine, endLine, summary, kind: 'STEP' })));
}

/** Compact notation of a tree, e.g. `a(b c(d))`. */
function format(nodes: readonly OutlineNode[]): string {
    return nodes.map(({ block, children }) => block.summary + (children.length === 0 ? '' : `(${format(children)})`)).join(' ');
}

test('outline: nests blocks by containment', () => {
    const outline = outlineOf([0, 20, 'type'], [1, 5, 'first'], [2, 3, 'inner'], [6, 9, 'second'], [21, 25, 'next']);
    assert.equal(format(outline), 'type(first(inner) second) next');
    assert.equal(outline[0]?.children[0]?.children[0]?.parent, outline[0]?.children[0]);
    assert.deepEqual([...walkOutline(outline)].map(({ block }) => block.summary), ['type', 'first', 'inner', 'second', 'next']);
});

test('outline: blocks sharing their first or last line are nested, overlapping ones are not', () => {
    assert.equal(format(outlineOf([0, 9, 'outer'], [0, 4, 'start'], [5, 9, 'end'])), 'outer(start end)');
    assert.equal(format(outlineOf([0, 9, 'function'], [2, 6, 'step'], [5, 8, 'loop'], [6, 7, 'body'])), 'function(step loop(body))');
});

test('outline: finds the innermost block at a line', () => {
    const outline = outlineOf([0, 20, 'type'], [1, 5, 'first'], [2, 3, 'inner']);
    const at = (line: number): string | undefined => innermostNodeAt(outline, line)?.block.summary;
    assert.deepEqual([0, 1, 2, 3, 4, 20, 21].map(at), ['type', 'first', 'inner', 'inner', 'first', 'type', undefined]);
    assert.equal(innermostNodeAt(outline, 2, ({ summary }) => summary !== 'inner')?.block.summary, 'first');
    assert.equal(nodeCovering(outline, { start: 1, end: 5 })?.block.summary, 'first');
    assert.equal(nodeCovering(outline, { start: 1, end: 6 }), undefined);
});

test('outline: knows ancestors', () => {
    const [root] = outlineOf([0, 20, 'type'], [1, 5, 'first'], [2, 3, 'inner'], [6, 7, 'second']);
    assert.ok(root);
    const [first, second] = root.children;
    const inner = first?.children[0];
    assert.ok(first && second && inner);
    assert.equal(isWithin(inner, root), true);
    assert.equal(isWithin(first, first), true);
    assert.equal(isWithin(first, inner), false);
    assert.equal(isWithin(inner, second), false);
});

test('outline: ids are unique and do not depend on line numbers', () => {
    const ids = (outline: readonly OutlineNode[]): string[] => [...walkOutline(outline)].map(({ id }) => id);
    const before = ids(outlineOf([0, 20, 'a'], [1, 5, 'x'], [6, 9, 'x'], [21, 22, 'x']));
    assert.equal(new Set(before).size, 4);
    assert.deepEqual(ids(outlineOf([3, 30, 'a'], [5, 9, 'x'], [16, 19, 'x'], [31, 32, 'x'])), before);
});
