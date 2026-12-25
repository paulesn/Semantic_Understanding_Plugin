import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { LineRange } from '../../../src/core/blocks/models.ts';
import { type BlockMovePlan, inferTargetIndentation, planMove } from '../../../src/core/edit/reorder.ts';
import { C_STYLE, HASH_STYLE, JS_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { linesOf, trimIndent } from '../textSupport.ts';

const TWO_FUNCTIONS = `
    /// First function
    fn alpha() {
        1
    }

    /// Second function
    fn beta() {
        2
    }
`;
const SWAPPED_FUNCTIONS = `
    /// Second function
    fn beta() {
        2
    }

    /// First function
    fn alpha() {
        1
    }
`;

function range(start: number, end: number): LineRange {
    return { start, end };
}

function plan(source: string, moved: LineRange, insertLine: number, syntax = C_STYLE, scopeLine?: number): BlockMovePlan | undefined {
    return planMove(linesOf(source), moved, { insertLine, ...(scopeLine !== undefined && { scopeLine }) }, syntax);
}

function apply(source: string, move: BlockMovePlan): string {
    return applyTo(linesOf(source), move);
}

function applyTo(lines: readonly string[], { removed, insertLine, inserted }: BlockMovePlan): string {
    const isKept = (_: string, line: number): boolean => line < removed.start || line > removed.end;
    const above = lines.slice(0, insertLine).filter(isKept);
    return [...above, ...inserted, ...lines.slice(insertLine).filter((text, index) => isKept(text, insertLine + index))].join('\n');
}

function move(source: string, moved: LineRange, insertLine: number, syntax = C_STYLE, scopeLine?: number): string {
    const result = plan(source, moved, insertLine, syntax, scopeLine);
    assert.ok(result, 'the move must be possible');
    return apply(source, result);
}

/** Indentation given to a block coming from elsewhere, or from `moved`. */
function indentAt(source: string, insertLine: number, syntax = C_STYLE, moved?: LineRange): string | undefined {
    const lines = source.split('\n');
    return inferTargetIndentation(lines, insertLine, moved ?? range(lines.length, lines.length), syntax);
}

test('reorder: moves a block down, preserving the separating blank line', () => {
    const result = plan(TWO_FUNCTIONS, range(0, 3), 9);
    assert.ok(result);
    assert.equal(apply(TWO_FUNCTIONS, result), trimIndent(SWAPPED_FUNCTIONS));
    assert.deepEqual(result.moved, range(5, 8));
    assert.deepEqual(result.removed, range(0, 4), 'four lines of code and the blank line');
});

test('reorder: moves a block up, preserving comments and the blank line', () => {
    const result = plan(TWO_FUNCTIONS, range(5, 8), 0);
    assert.ok(result);
    assert.equal(apply(TWO_FUNCTIONS, result), trimIndent(SWAPPED_FUNCTIONS));
    assert.deepEqual(result.moved, range(0, 3));
});

test('reorder: blank lines stay between blocks, wherever in the gap a block is dropped', () => {
    const members = (names: string): string => `class A {\n${[...names].map((name) => `    void ${name}() {\n    }\n`).join('\n')}}`;
    const [first, last] = [range(1, 2), range(7, 8)];
    const expected = [
        ['b() is above the gap', first, 6, 'bac'],
        ['c() is below the gap', first, 7, 'bac'],
        ['c() is above the gap', first, 9, 'bca'],
        ['a() is above the gap', last, 3, 'acb'],
        ['b() is below the gap', last, 4, 'acb'],
        ['a() is below the gap', last, 1, 'cab'],
    ] as const;
    for (const [place, moved, insertLine, names] of expected) {
        assert.equal(move(members('abc'), moved, insertLine, C_STYLE, 1), members(names), place);
        assert.equal(move(members('abc'), moved, insertLine), members(names), place);
    }
});

test('reorder: all blank lines between Python functions go along, but not the end of the file', () => {
    for (const end of ['', '\n']) {
        const functions = (names: string): string => [...names].map((name) => `def ${name}():\n    pass`).join('\n\n\n') + end;
        const swap = (moved: LineRange, insertLine: number): string => {
            const lines = functions('abc').split('\n');
            const result = planMove(lines, moved, { insertLine }, HASH_STYLE);
            assert.ok(result);
            return applyTo(lines, result);
        };
        assert.equal(swap(range(8, 9), 0), functions('cab'));
        assert.equal(swap(range(8, 9), 4), functions('acb'));
        assert.equal(swap(range(0, 1), 10), functions('bca'));
        assert.equal(swap(range(0, 1), 11), functions('bca'), 'below the last line break');
    }
});

test('reorder: a block adopts the blank lines of its new surroundings', () => {
    const source = `
        class A:
            def a(self):
                pass

            def b(self):
                pass


        def c():
            pass


        def d():
            pass
    `;
    const expected = `
        class A:
            def b(self):
                pass


        def c():
            pass


        def a(self):
            pass


        def d():
            pass
    `;
    assert.equal(move(source, range(1, 2), 10, HASH_STYLE, 8), trimIndent(expected));
    assert.equal(move('a {\n    b\n}\n\nc {\n}\n\nd {\n}', range(1, 1), 6, C_STYLE, 4), 'a {\n}\n\nc {\n}\n\nb\n\nd {\n}', 'the only content of a scope');
});

test('reorder: moving a block into or next to itself is no move', () => {
    for (const insertLine of [0, 1, 2, 3]) {
        assert.equal(plan('fn a() {\n    1\n}\nfn b() {\n    2\n}', range(0, 2), insertLine), undefined);
    }
    assert.equal(plan('a', range(0, 1), 0), undefined, 'out of bounds');
});

test('reorder: re-indents a block to match the scope at its destination', () => {
    const source = `
        fn run() {
            // @step: prepare
            let x = 1;
            // @end
            if ready {
                do_work();
            }
        }
    `;
    const expected = `
        fn run() {
            if ready {
                // @step: prepare
                let x = 1;
                // @end
                do_work();
            }
        }
    `;
    assert.equal(move(source, range(1, 3), 5), trimIndent(expected));
});

test('reorder: a top-level Python function stays top-level below an indented body', () => {
    const source = `
        def a():
            return 1

        def b():
            return 2

        def c():
            return 3
    `;
    const expected = ['def b():', '    return 2', 'def a():', '    return 1', 'def c():', '    return 3'];
    // Both right below the body of b() and right above c()
    for (const insertLine of [5, 6]) {
        const lines = move(source, range(0, 1), insertLine, HASH_STYLE).split('\n');
        assert.deepEqual(lines.filter((line) => line !== ''), expected);
    }
});

test('reorder: a Python step stays in its function when dropped at the end of the body', () => {
    const source = `
        def a():
            # @step: one
            x = 1
            # @end
            y = 2

        def b():
            pass
    `;
    const expected = `
        def a():
            y = 2
            # @step: one
            x = 1
            # @end

        def b():
            pass
    `;
    assert.equal(move(source, range(1, 3), 5, HASH_STYLE), trimIndent(expected));
});

test('reorder: a Python block enters a scope opened by a colon', () => {
    const source = `
        def a():
          # @step: one
          x = 1
          # @end
          for i in y:  # loop

            pass
          for j in z:
            pass
    `;
    const expected = `
        def a():
          for i in y:  # loop
            # @step: one
            x = 1
            # @end

            pass
          for j in z:
            pass
    `;
    assert.equal(move(source, range(1, 3), 5, HASH_STYLE), trimIndent(expected));
});

test('reorder: a Python block dropped above an else clause belongs to the branch above', () => {
    const source = trimIndent(`
        def a():
            step()
            more()
            if ok:
                run()
            else:
                stop()
    `);
    assert.equal(indentAt(source, 5, HASH_STYLE, range(1, 2)), '        ');
    // Next to a collapsed `if` card there is no valid place between the branches
    assert.equal(plan(source, range(1, 2), 5, HASH_STYLE, 3), undefined);
});

test('reorder: Python indentation at the end of the file', () => {
    const source = trimIndent(`
        class A:
            def one(self):
                return 1

            def two(self):
                return 2
    `);
    assert.equal(indentAt(source, 6, HASH_STYLE, range(1, 2)), '    ');
    assert.equal(indentAt('import os\n\ndef a():\n    pass', 4, HASH_STYLE, range(0, 0)), '');
});

test('reorder: blocks dropped next to a card become its sibling', () => {
    const source = `
        class A:
            def one(self):
                return 1

        def top():
            return 2
    `;
    const result = plan(source, range(1, 2), 6, HASH_STYLE, 4);
    assert.ok(result);
    assert.equal(apply(source, result).split('\n')[result.moved.start], 'def one(self):');
});

test('reorder: infers the indentation step from the file', () => {
    const source = trimIndent(`
        function a() {
          if (x) {
          }
          // @step: one
          b();
          // @end
        }
    `);
    assert.equal(indentAt(source, 2, JS_STYLE, range(3, 5)), '    ');
    assert.equal(indentAt('fn a() {\n\tlet x = 1;\n\tif x {\n\t}\n}', 3, C_STYLE, range(1, 1)), '\t\t');
    assert.equal(indentAt('a();\nif (x) {\n}', 2, C_STYLE, range(0, 0)), '    ');
});

test('reorder: closing lines do not define the indentation', () => {
    assert.equal(indentAt('run() {\n    foo\n        .bar()\n        .baz();\n}', 4), '    ');
    assert.equal(indentAt('foo(\n  a,\n)', 2, JS_STYLE), '  ');
    assert.equal(indentAt('function a()\n  b()\nend', 2), '  ');
    assert.equal(indentAt('return (\n  <main>\n  </main>\n);', 2, JS_STYLE), '    ');
    assert.equal(indentAt('switch (x) {\n    case 1:\n        a();\n    case 2:\n        b();\n}', 3), '        ');
    assert.equal(indentAt('class A {\npublic:\n    int x;\nprivate:\n    int y;\n};', 3), '    ');
    assert.equal(indentAt('void a() {\n    b();\n#ifdef X\n    c();\n#endif\n}', 2), '    ');
});

test('reorder: the contents of multi-line strings keep their white space', () => {
    const source = "def a():\n    sql = '''\nSELECT 1\n  FROM t\n'''\n    run(sql)\n\nif x:\n    pass";
    const result = plan(source, range(1, 5), 7, HASH_STYLE, 7);
    assert.ok(result);
    const lines = apply(source, result).split('\n').slice(result.moved.start, result.moved.end + 1);
    assert.deepEqual(lines, ["sql = '''", 'SELECT 1', '  FROM t', "'''", 'run(sql)']);
});

test('reorder: docstrings move along with their function', () => {
    const source = `
        class A:
            pass

        def one():
            '''Summary.

            Details.
            '''
            return 1
    `;
    const expected = `
        class A:
            def one():
                '''Summary.

                Details.
                '''
                return 1

            pass
    `;
    assert.equal(move(source, range(3, 8), 1, HASH_STYLE), trimIndent(expected));
});

test('reorder: comments indented less than the code of a block do not count for its indentation', () => {
    const source = `
        class A:
            def one(self):
        #        old()
                return 1

        def two():
            return 2
    `;
    const expected = `
        class A:
        def two():
            return 2

        def one(self):
        #        old()
            return 1
    `;
    assert.equal(move(source, range(1, 3), 7, HASH_STYLE, 5), trimIndent(expected));
    const nested = move('fn a() {\n    if b {\n//    old();\n        c();\n    }\n    if d {\n        e();\n    }\n}', range(1, 4), 6, C_STYLE, 6);
    assert.equal(nested, 'fn a() {\n    if d {\n        if b {\n//    old();\n            c();\n        }\n        e();\n    }\n}');
});

test('reorder: a block keeps its indentation if the caller knows that it stays in its scope', () => {
    const source = "try:\n    a()\n    if b:\n\t# note\n        c()\n    d()\nexcept E:\n    e()";
    const lines = source.split('\n');
    const result = planMove(lines, range(2, 4), { insertLine: 6, keepsIndentation: true }, HASH_STYLE);
    assert.ok(result);
    assert.equal(apply(source, result), "try:\n    a()\n    d()\n    if b:\n\t# note\n        c()\nexcept E:\n    e()");
});

test('reorder: refuses to split multi-line literals', () => {
    assert.equal(plan("a()\nb()\nx = '''\ntext\n'''", range(0, 0), 3, HASH_STYLE), undefined);
    assert.equal(plan('a();\nb();\n/*\n text\n*/', range(0, 0), 3), undefined);
});

test('reorder: wrapped Python statements are indented like their first line', () => {
    assert.equal(indentAt('def a(b,\n      c):\n    d()\n', 2, HASH_STYLE), '    ');
    assert.equal(indentAt('if a and \\\n        b:\n\n    c()\n', 2, HASH_STYLE), '    ');
    // The moved line is indented as deeply as the wrapped arguments, but belongs next to the call
    assert.equal(indentAt('call(\n    1,\n    2)\n\nif a:\n    b()', 3, HASH_STYLE, range(5, 5)), '');
});

test('reorder: Python comments do not define the indentation', () => {
    assert.equal(indentAt('def a():\n    b()\n        #c()\n    d()\ndef e():\n        f()', 2, HASH_STYLE, range(5, 5)), '    ');
});

test('reorder: a Python comment on the level of a scope belongs to it', () => {
    const source = 'def a():\n    b()\n\n# About c\n\n# More\ndef c():\n    d()';
    assert.equal(indentAt(source, 4, HASH_STYLE, range(7, 7)), '');
    assert.equal(indentAt('class A:\n    def b():\n        c()\n\n    # The end\nd()', 3, HASH_STYLE, range(5, 5)), '    ');
});

test('reorder: only branches go next to the branches of a Python match', () => {
    assert.equal(indentAt('match a:\n    case b:\n        c()\n\nif d:\n    e()', 3, HASH_STYLE, range(5, 5)), '');
    assert.equal(indentAt('match a:\n    case b:\n        c()\n\nmatch d:\n    case e:\n        f()', 3, HASH_STYLE, range(5, 6)), '    ');
});
