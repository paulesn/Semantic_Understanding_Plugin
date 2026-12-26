import assert from 'node:assert/strict';
import { test } from 'node:test';
import { BlockBodyIndex, matchBlockForArrow, matchBlockForFold } from '../../../src/core/blocks/foldMatching.ts';
import { newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE, RUST_STYLE } from '../../../src/core/lang/commentSyntax.ts';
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

function headerLines(source: string, startLine: number, endLine: number, syntax: CommentSyntax = C_STYLE): string {
    return new BlockBodyIndex(linesOf(source), syntax).headerLines(block(startLine, endLine)).join();
}

test('foldMatching: the header ends where the first body begins', () => {
    const branches = [
        '// Oversized frames never reach the parser',
        'if (isLarge(',
        '    frame,',
        ') && !isTrusted()) {',
        '    reject();',
        '} else {',
        '    parse();',
        '}',
    ].join('\n');
    assert.equal(headerLines(branches, 0, 7), '1,3');
    assert.equal(bodyOpenLine(branches, 7, C_STYLE), 5);
    assert.equal(headerLines('a();\nrun(() -> {\n}, () -> {\n});', 1, 1), '1', 'the closing brace belongs to another statement');
});

test('foldMatching: the brace of a header may have its own line', () => {
    assert.equal(headerLines('if (a)\n{\n    b();\n}\nelse\n{\n    c();\n}', 0, 7), '0,1');
    assert.equal(headerLines('if size > LIMIT\n    && !is_trusted()\n{\n    b();\n} else {\n}', 0, 5), '0,2');
    assert.equal(headerLines('if (a)\n    b(() -> {\n    });\nelse\n    c();', 0, 4), '0', 'not that of a statement inside');
    assert.equal(headerLines('let a = if b\n    && matches!(\n        c,\n    )\n{\n    d\n} else {\n    e\n};', 0, 8, RUST_STYLE), '0,4');
    assert.equal(headerLines('rows\n    .stream()\n    .toList()', 0, 2), '0');
});

test('foldMatching: what is inside of a call or between parameters is not part of the header', () => {
    assert.equal(headerLines("describe('a', () => {\n  // One\n  const b = {\n    c,\n  };\n});", 0, 5, JS_STYLE), '0');
    assert.equal(headerLines("describe(\n  'a',\n  () => {\n    b();\n  },\n);", 0, 5, JS_STYLE), '0');
    assert.equal(headerLines('const A = () => (\n  <p>\n    b\n  </p>\n);', 0, 4, JS_STYLE), '0');
    assert.equal(headerLines('a.then((b) => {\n  c();\n}).catch((d) => {\n  e();\n});', 0, 4, JS_STYLE), '0');
    assert.equal(headerLines('data class A(\n    /** B. */\n    val b: Int,\n    val c: List<Int> = listOf(\n)) {\n}', 0, 5), '0,4');
    assert.equal(headerLines('if (a.some((b) => {\n  return b;\n})) {\n  c();\n} else {\n}', 0, 5, JS_STYLE), '0,2');
});

test('foldMatching: a type in braces is not the body', () => {
    assert.equal(headerLines('function wide(\n  a: string,\n): Promise<{\n  b: string;\n}> {\n  return b(a);\n}', 0, 6, JS_STYLE), '0,4');
    assert.equal(headerLines('function Card({\n  a,\n}: Props): {\n  b: string;\n} {\n  return a;\n}', 0, 6, JS_STYLE), '0,4');
    assert.equal(headerLines('const f = (a: string): Record<string, {\n  b: string;\n}> => {\n  return a;\n};', 0, 4, JS_STYLE), '0,2');
    assert.equal(headerLines('case f(a): {\n  b();\n  break;\n}', 0, 3, JS_STYLE), '0');
});

test('foldMatching: the last statement of a clause does not stand for the clause', () => {
    const clauses = 'try {\n    a();\n} catch (B b) {\n    throw new C(\n        b\n    );\n} finally {\n    d();\n}';
    const index = new BlockBodyIndex(linesOf(clauses), C_STYLE);
    assert.equal(index.bodyOpenLine(block(2, 5)), 2, 'its brace is closed on the line of the next clause');
    assert.equal(index.bodyOpenLine(block(0, 8)), 6);
    assert.equal(bodyOpenLine('@app.get(\n    "/orders",\n)\ndef orders():\n    return {\n        "a": 1,\n    }', 6, HASH_STYLE), 3);
});

test('foldMatching: annotations and comments are not part of the header', () => {
    const annotated = [
        '/** Lists all orders. */',
        '@Override',
        '@GetMapping(',
        '    path = "/orders)",',
        ') // Public',
        '@Cached void list() {',
        '}',
    ].join('\n');
    assert.equal(headerLines(annotated, 0, 6), '5');
    assert.equal(headerLines('#[cfg(\n    unix)] fn a() {\n}', 0, 2, RUST_STYLE), '1');
    assert.equal(headerLines('@interface Marker {\n    int value();\n}', 0, 2), '0');
    assert.equal(headerLines("# Loads it\n@app.route('/')\ndef load(\n    path):\n    pass", 0, 4, HASH_STYLE), '2,3');
    assert.equal(headerLines('{/* Shown to guests */}\n{user === null && (\n  <Login />\n)}', 0, 3, JS_STYLE), '1');
    assert.equal(headerLines('// Nothing\n@Override', 0, 1), '');
    assert.equal(headerLines('@Override(', 0, 0), '');
    assert.equal(headerLines('a', 0, 5), '');
});

test('foldMatching: the header of a step is its marker', () => {
    assert.equal(headerLines('// @step(io): Load\n// Reads it\nload();\n// @end', 0, 3), '0');
    assert.equal(headerLines('# region Load\nload()\n# endregion', 0, 2, HASH_STYLE), '0');
});

test('foldMatching: an arrow in the header stands for the narrowest block around its fold', () => {
    const blocks = [block(0, 20), block(2, 10), block(2, 5)];
    const [outer, statement, closure] = blocks;
    const match = (start: number, end: number) => matchBlockForArrow(blocks, { start, end }, ({ startLine }) => [startLine]);
    assert.equal(match(2, 4), closure);
    assert.equal(match(2, 6), statement);
    assert.equal(match(0, 1), outer);
    assert.equal(match(3, 4), undefined, 'not in the header');
    assert.equal(match(2, 12), undefined, 'other code around the blocks');
    assert.equal(matchBlockForArrow(blocks, { start: 0, end: 1 }, () => []), undefined);
});
