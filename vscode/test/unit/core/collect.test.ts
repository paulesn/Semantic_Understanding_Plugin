import assert from 'node:assert/strict';
import { test } from 'node:test';
import { commonIndentation, planCollect, planCollectWithResponse, selectedLines } from '../../../src/core/edit/collect.ts';
import { C_STYLE, HASH_STYLE, JSX_STYLE } from '../../../src/core/lang/commentSyntax.ts';

const LINES = ['fn main() {', '    let a = 1;', '', '        let b = a + 1;', '    println!("{}", b);', '}'];

test('collect: wraps lines in empty markers with the caret at the summary', () => {
    assert.deepEqual(planCollect(LINES, { start: 1, end: 4 }, C_STYLE), {
        opening: '    // @step: \n',
        closing: '\n    // @end',
        caret: { line: 1, column: '    // @step: '.length },
    });
    assert.deepEqual(planCollect(['    a()'], { start: 0, end: 0 }, HASH_STYLE), {
        opening: '    # @step: \n',
        closing: '\n    # @end',
        caret: { line: 0, column: '    # @step: '.length },
    });
    assert.deepEqual(planCollect(['  <A />'], { start: 0, end: 0 }, JSX_STYLE), {
        opening: '  {/* @step:  */}\n',
        closing: '\n  {/* @end */}',
        caret: { line: 0, column: '  {/* @step: '.length },
    });
});

test('collect: turns a response into a summary and details', () => {
    const raw = '```rust\n// Validate incoming headers\n- Ensures version header is present.\n- Rejects expired tokens.\n```';
    assert.deepEqual(planCollectWithResponse(LINES, { start: 1, end: 4 }, C_STYLE, raw), {
        opening:
            '    // @step: Validate incoming headers\n' +
            '    // Ensures version header is present.\n' +
            '    // Rejects expired tokens.\n',
        closing: '\n    // @end',
        caret: { line: 1, column: '    // @step: Validate incoming headers'.length },
    });
});

test('collect: turns responses into JSX and hash comments', () => {
    const jsx = planCollectWithResponse(['  <A />'], { start: 0, end: 0 }, JSX_STYLE, 'Navigation header\n- Renders links.');
    assert.equal(jsx?.opening, '  {/* @step: Navigation header */}\n  {/* Renders links. */}\n');
    assert.deepEqual(jsx.caret, { line: 0, column: '  {/* @step: Navigation header'.length });
    const hash = planCollectWithResponse(['a()'], { start: 0, end: 0 }, HASH_STYLE, '@step: Open stream');
    assert.equal(hash?.opening, '# @step: Open stream\n');
    assert.equal(planCollectWithResponse(['a()'], { start: 0, end: 0 }, HASH_STYLE, '```\n```'), undefined);
});

test('collect: uses the smallest indentation of the selected lines', () => {
    assert.equal(commonIndentation(LINES, { start: 1, end: 4 }, C_STYLE), '    ');
    assert.equal(commonIndentation(LINES, { start: 3, end: 3 }, C_STYLE), '        ');
    assert.equal(commonIndentation(['  ', ''], { start: 0, end: 1 }, C_STYLE), '  ');
});

test('collect: string contents do not lower the indentation of the markers', () => {
    assert.equal(commonIndentation(["    sql = '''", 'SELECT 1', "'''", '    run(sql)'], { start: 0, end: 3 }, HASH_STYLE), '    ');
});

test('collect: selects whole lines', () => {
    const lines = (startLine: number, startCharacter: number, endLine: number, endCharacter: number) =>
        selectedLines({ start: { line: startLine, character: startCharacter }, end: { line: endLine, character: endCharacter } });
    assert.deepEqual(lines(1, 4, 3, 2), { start: 1, end: 3 });
    assert.deepEqual(lines(1, 4, 3, 0), { start: 1, end: 2 });
    assert.deepEqual(lines(1, 0, 1, 5), { start: 1, end: 1 });
    assert.equal(lines(1, 4, 1, 4), undefined);
});
