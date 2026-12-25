import assert from 'node:assert/strict';
import { test } from 'node:test';
import { BlockBodyIndex, matchBlockForFold } from '../../../src/core/blocks/foldMatching.ts';
import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { linesOf } from '../textSupport.ts';

function block(startLine: number, endLine: number, fields: Partial<SemanticBlock> = {}): SemanticBlock {
    return newBlock({ startLine, endLine, summary: `block ${startLine}`, kind: 'FUNCTION', ...fields });
}

function bodyOpenLine(source: string, endLine: number, syntax: CommentSyntax): number | undefined {
    return new BlockBodyIndex(linesOf(source), syntax).bodyOpenLine(block(0, endLine));
}

test('foldMatching: matches exact lines', () => {
    const target = block(5, 15);
    assert.equal(matchBlockForFold([target], { start: 5, end: 15 }), target);
    assert.equal(matchBlockForFold([block(2, 10)], { start: 2, end: 9 }), undefined);
});

test('foldMatching: matches a brace below the first line of a multi-line header', () => {
    const target = block(2, 12);
    assert.equal(matchBlockForFold([target], { start: 5, end: 12 }), target);
});

test('foldMatching: prefers the innermost block', () => {
    const inner = block(10, 20);
    assert.equal(matchBlockForFold([block(1, 20), inner], { start: 11, end: 20 }), inner);
});

test('foldMatching: finds the colon of wrapped and decorated Python headers', () => {
    const source = `
        @cached
        # note: really
        def load(
            path: str,  # where:
            mode: str = ":",
        ) -> dict[str, int]:  # returns
            return {
                "a": 1,
            }
    `;
    assert.equal(bodyOpenLine(source, 8, HASH_STYLE), 5);
});

test('foldMatching: finds the brackets of a Python comprehension', () => {
    assert.equal(bodyOpenLine('names = [\n    user.name\n    for user in users if user.active\n]', 3, HASH_STYLE), 0);
});

test('foldMatching: finds the brace closed on the last line', () => {
    assert.equal(bodyOpenLine('function Card({\n  title, // {\n  body,\n}) {\n  return "}";\n}', 5, JS_STYLE), 3);
    assert.equal(bodyOpenLine('run(() => {\n  return wrap({\n    a: 1,\n  })})', 3, JS_STYLE), 0);
});

test('foldMatching: the body is unknown without a bracket spanning lines', () => {
    assert.equal(bodyOpenLine('a()\n  .b()\n  .c();', 2, C_STYLE), undefined);
    assert.equal(bodyOpenLine('a', 5, C_STYLE), undefined);
});

test('foldMatching: folding the last statement of a Python function does not match the function', () => {
    const lines = ['def defaults():', '    x = 1', '    return {', '        "a": x,', '    }'];
    const index = new BlockBodyIndex(lines, HASH_STYLE);
    const target = block(0, 4);
    const match = (start: number) => matchBlockForFold([target], { start, end: 4 }, (candidate) => index.bodyOpenLine(candidate));
    assert.equal(match(0), target);
    assert.equal(match(2), undefined);
});

test('foldMatching: indentation based folds match the innermost statement they start in', () => {
    const lines = ['@decorated', 'def outer():', '    for x in y:', '        if x:', '            run(x)'];
    const index = new BlockBodyIndex(lines, HASH_STYLE);
    const blocks = [block(0, 4), block(2, 4), block(3, 4)];
    const matches = [1, 2, 3].map((start) => matchBlockForFold(blocks, { start, end: 4 }, (candidate) => index.bodyOpenLine(candidate)));
    assert.deepEqual(matches, blocks);
});
