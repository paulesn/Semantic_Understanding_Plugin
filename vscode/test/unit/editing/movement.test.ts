import assert from 'node:assert/strict';
import { test } from 'node:test';
import { planDrop, planDropAtEnd, planStep, positionAfterMove } from '../../../src/editor/editing/movement.ts';
import { trimIndent } from '../textSupport.ts';
import { applyEdits, type Example, example, textAfter } from './editingSupport.ts';

function up(source: Example, summary: string): string | undefined {
    return textAfter(source, planStep(source, source.node(summary), 'up'));
}

function down(source: Example, summary: string): string | undefined {
    return textAfter(source, planStep(source, source.node(summary), 'down'));
}

function drop(source: Example, summary: string, target: string): string | undefined {
    return textAfter(source, planDrop(source, source.node(summary), source.node(target)));
}

function dropAtEnd(source: Example, summary: string): string | undefined {
    return textAfter(source, planDropAtEnd(source, source.node(summary)));
}

const RUST = `
    fn run() {
        let a = 1;
        // @step: First
        first();
        // @end

        // @step: Second
        if a > 0 {
            // @step: Inner
            inner();
            // @end
        }
        // @end
        let b = Builder::new()
            .name("x")
            .build();

        // @step: Third
        third();
        // @end
    }
`;

test('movement: swaps neighbouring blocks together with their separating blank line', () => {
    const source = example('rust', RUST, [[1, 21, 'run']]);
    const swapped = trimIndent(`
        fn run() {
            let a = 1;
            // @step: Second
            if a > 0 {
                // @step: Inner
                inner();
                // @end
            }
            // @end

            // @step: First
            first();
            // @end
            let b = Builder::new()
                .name("x")
                .build();

            // @step: Third
            third();
            // @end
        }
    `);
    assert.equal(down(source, 'First'), swapped);
    assert.equal(up(source, 'Second'), swapped);
});

test('movement: moves past the adjacent statement if there is no other block', () => {
    const source = example('rust', RUST, [[1, 21, 'run']]);
    assert.match(up(source, 'First') ?? '', /^fn run\(\) \{\n {4}\/\/ @step: First\n {4}first\(\);\n {4}\/\/ @end\n {4}let a = 1;\n\n {4}\/\/ @step: Second/);

    const chained = example('rust', RUST.replace(/ {8}\/\/ @step: Third[^]*?@end\n/, ''), []);
    assert.match(down(chained, 'Second') ?? '', /build\(\);\n {4}\/\/ @step: Second[^]*@end\n\n\}$/);
});

test('movement: blocks stay in their scope', () => {
    const source = example('rust', RUST, [[1, 21, 'run']]);
    assert.equal(up(source, 'Inner'), 'FIRST');
    assert.equal(down(source, 'Inner'), 'LAST');
    assert.equal(down(source, 'Third'), 'LAST');
    assert.equal(up(source, 'run'), 'FIRST');
});

test('movement: blocks in nested scopes that are no blocks themselves are not siblings', () => {
    const source = example('rust', `
        fn run() {
            {
                // @step: Nested
                nested();
                // @end
            }
            // @step: Last
            last();
            // @end
        }
    `);
    assert.equal(up(source, 'Last'), trimIndent(`
        fn run() {
            // @step: Last
            last();
            // @end
            {
                // @step: Nested
                nested();
                // @end
            }
        }
    `));
    assert.equal(down(source, 'Nested'), 'LAST');
});

test('movement: attributes and comments stay with the statement below them', () => {
    const source = example('rust', `
        #![allow(dead_code)]
        //! Module

        // Limits the size
        #[cfg(
            unix
        )]
        const MAX: usize = 1;

        /// Runs
        fn run() {
        }
    `, [[10, 12, 'Runs']]);
    assert.match(up(source, 'Runs') ?? '', /Module\n\n\/\/\/ Runs\nfn run\(\) \{\n\}\n\n\/\/ Limits the size\n#\[cfg\(/);
    const first = example('rust', '//! Module\n\n/// Runs\nfn run() {\n}\n\n#[inline]\nfn one() {}\nfn two() {}', [[3, 5, 'Runs']]);
    assert.equal(up(first, 'Runs'), 'FIRST');
    assert.equal(down(first, 'Runs'), '//! Module\n\n#[inline]\nfn one() {}\n\n/// Runs\nfn run() {\n}\nfn two() {}');
});

test('movement: annotations above the first line of a block move along', () => {
    const source = example('rust', 'fn a() {\n    first();\n    // Explains the attribute\n    #[allow(unused)]\n    let b = match c {\n    };\n    last();\n}', [[5, 6, 'match']]);
    assert.equal(up(source, 'match'), 'fn a() {\n    // Explains the attribute\n    #[allow(unused)]\n    let b = match c {\n    };\n    first();\n    last();\n}');
    assert.match(down(source, 'match') ?? '', /last\(\);\n {4}\/\/ Explains the attribute\n {4}#\[allow\(unused\)\]\n {4}let b/);
    const script = example('tsjs', 'first();\n// eslint-disable-next-line no-eval\neval(() => {\n});', [[3, 4, 'eval']]);
    assert.equal(up(script, 'eval'), '// eslint-disable-next-line no-eval\neval(() => {\n});\nfirst();');
});

test('movement: comments directly above a block move along, even if they are not its description', () => {
    const java = example('java', 'a();\n/* Explains\n   the condition */\nif (b) {\n}\nc();', [[4, 5, 'if']]);
    assert.equal(up(java, 'if'), '/* Explains\n   the condition */\nif (b) {\n}\na();\nc();');
    const python = example('python', 'def a():\n    pass\n\n\n# Used by c\n@cache\ndef b():\n    """Doc."""\n', [[1, 2, 'a'], [6, 8, 'b']]);
    assert.equal(up(python, 'b'), '# Used by c\n@cache\ndef b():\n    """Doc."""\n\n\ndef a():\n    pass');
    for (const directive of ['/* eslint-disable-next-line no-constant-condition */', '/* istanbul ignore next */', '// language=HTML']) {
        const suppressed = example('tsjs', `a();\n${directive}\nwhile (true) {\n}`, [[3, 4, 'while']]);
        assert.equal(up(suppressed, 'while'), `${directive}\nwhile (true) {\n}\na();`);
    }
    const framed = example('python', 'a()\n# ------\n# Doc\n# ------\nif b:\n    c()', [[3, 6, 'if']]);
    assert.equal(up(framed, 'if'), '# ------\n# Doc\n# ------\nif b:\n    c()\na()');
});

test('movement: comments about something else stay where they are', () => {
    const license = example('tsjs', '/* Copyright (c) 2024 Somebody */\nif (a) {\n}\nb();', [[2, 3, 'if']]);
    assert.equal(down(license, 'if'), '/* Copyright (c) 2024 Somebody */\nb();\nif (a) {\n}');
    const directive = example('tsjs', '/* eslint-disable no-eval */\nif (a) {\n}\nb();', [[2, 3, 'if']]);
    assert.equal(down(directive, 'if'), '/* eslint-disable no-eval */\nb();\nif (a) {\n}');
    const branches = example('java', 'switch (a) {\ncase 1:\n    b();\n/* falls through */\ncase 2:\n    c();\n    break;\ncase 3:\n    d();\n}', [[1, 10, 'switch'], [2, 3, '1'], [5, 7, '2'], [8, 9, '3']]);
    assert.match(drop(branches, '2', '3') ?? '', /b\(\);\n\/\* falls through \*\/\ncase 3:/);
});

test('movement: comments belong to the code below them, however they are indented', () => {
    const java = example('java', 'a();\n\n    /* Explains b */\nb();\nif (c) {\n}', [[5, 6, 'if']]);
    assert.equal(up(java, 'if'), 'a();\n\nif (c) {\n}\n    /* Explains b */\nb();');
    const kotlin = example('kotlin', `
        class A {
            var b: Int
                get() = c.b
                set(value) {
                    c.b = value
                }
            /** Resets b. */
            fun reset() {
            }
        }
    `, [[1, 10, 'A'], [4, 6, 'set'], [7, 9, 'reset']]);
    assert.equal(down(kotlin, 'set'), 'LAST');
});

test('movement: nothing gets between annotations or documentation and their declaration', () => {
    const source = example('java', `
        class A {
            /** Runs. */
            @Override
            @Transactional(timeout = 1)
            public void run() {
            }

            /** @param a ignored */
            void save(int a) {
            }
        }
    `, [[1, 11, 'A'], [3, 6, 'run'], [9, 10, 'save']]);
    const swapped = trimIndent(`
        class A {
            /** @param a ignored */
            void save(int a) {
            }

            /** Runs. */
            @Override
            @Transactional(timeout = 1)
            public void run() {
            }
        }
    `);
    assert.equal(up(source, 'save'), swapped);
    assert.equal(drop(source, 'save', 'run'), swapped);
    assert.equal(drop(source, 'run', 'save'), swapped);

    const python = example('python', 'class A:\n    @cache["b"].get\n    def run(self):\n        pass\n\n    def save(self):\n        pass', [[1, 7, 'A'], [6, 7, 'save']]);
    assert.equal(up(python, 'save'), 'class A:\n    def save(self):\n        pass\n\n    @cache["b"].get\n    def run(self):\n        pass');
    const cpp = example('cpp', 'void a() {\n}\n//! Runs\n__attribute__((noinline))\nstatic int\nrun() {\n}', [[1, 2, 'a'], [5, 7, 'run']]);
    assert.equal(drop(cpp, 'a', 'run'), '//! Runs\n__attribute__((noinline))\nstatic int\nrun() {\n}\nvoid a() {\n}');
    assert.equal(drop(cpp, 'run', 'a'), '//! Runs\n__attribute__((noinline))\nstatic int\nrun() {\n}\nvoid a() {\n}');
});

test('movement: a blank line does not separate an annotation from its declaration', () => {
    const source = example('kotlin', 'fun a() {\n}\n@Test\n// Checks it\n\nprivate\nfun b() {\n}\nfun c() {\n}', [[9, 10, 'c']]);
    assert.equal(up(source, 'c'), 'fun a() {\n}\nfun c() {\n}\n@Test\n// Checks it\n\nprivate\nfun b() {\n}');
});

test('movement: labels stay in front of their loop', () => {
    const source = example('java', 'outer:\nfor (;;) {\n    break outer;\n}\nif (a) {\n}', [[2, 4, 'for'], [5, 6, 'if']]);
    const swapped = 'if (a) {\n}\nouter:\nfor (;;) {\n    break outer;\n}';
    assert.equal(up(source, 'if'), swapped);
    assert.equal(drop(source, 'if', 'for'), swapped);
    assert.equal(drop(source, 'for', 'if'), swapped);
});

test('movement: labels stay in front of their loop in Kotlin, too', () => {
    const source = example('kotlin', 'fun a() {\n    if (b) {\n    }\n    outer@\n    for (c in d) {\n    }\n    e()\n}', [[1, 8, 'a'], [2, 3, 'if'], [5, 6, 'for']]);
    const expected = 'fun a() {\n    outer@\n    for (c in d) {\n    }\n    if (b) {\n    }\n    e()\n}';
    assert.equal(up(source, 'for'), expected);
    assert.equal(drop(source, 'for', 'if'), expected);
    assert.equal(down(source, 'if'), expected);
});

test('movement: untidy indentation does not make members or statements inseparable', () => {
    const members = example('java', `
        class A {
            void a() {
            }

           void b() {
           }

             void c() {
             }
        }
    `, [[1, 10, 'A'], [2, 3, 'a'], [5, 6, 'b'], [8, 9, 'c']]);
    assert.match(drop(members, 'b', 'a') ?? '', /^class A \{\n {4}void b\(\) \{\n {4}\}\n\n {4}void a/);
    assert.match(up(members, 'b') ?? '', /^class A \{\n {3}void b\(\) \{\n {3}\}\n\n {4}void a/);
    assert.match(down(members, 'a') ?? '', /^class A \{\n {3}void b\(\) \{\n {3}\}\n\n {4}void a/);

    const annotated = example('java', 'class A {\n    void a() {\n    }\n\n    @Override\n  public void b() {\n  }\n}', [[1, 8, 'A'], [2, 3, 'a']]);
    assert.match(dropAtEnd(annotated, 'a') ?? '', /@Override\n {2}public void b\(\) \{\n {2}\}\n\n {4}void a/);

    const kotlin = example('kotlin', 'class A {\n  fun a() {\n  }\n\n    fun b() = c\n\n  fun d() {\n  }\n}', [[1, 9, 'A'], [2, 3, 'a'], [7, 8, 'd']]);
    assert.equal(drop(kotlin, 'd', 'a'), 'class A {\n  fun d() {\n  }\n\n  fun a() {\n  }\n\n    fun b() = c\n}');

    const commented = example('java', 'void a() {\n    b();\n//    c();\n    if (d) {\n    }\n    e();\n}', [[1, 7, 'a'], [3, 5, 'if']]);
    assert.equal(down(commented, 'if'), 'void a() {\n    b();\n    e();\n//    c();\n    if (d) {\n    }\n}');
});

test('movement: the beginning of a declaration is not separated from the rest', () => {
    const source = example('cpp', 'void a() {\n}\nstatic int __attribute__((pure))\nb(void);\nint c;', [[1, 2, 'a']]);
    assert.equal(down(source, 'a'), 'static int __attribute__((pure))\nb(void);\nvoid a() {\n}\nint c;');
});

test('movement: a comment in front of a declaration does not make it a part of something', () => {
    const source = example('java', 'class A {\n    /* package-private */ static void b() {\n    }\n\n    void c() {\n    }\n}', [[1, 7, 'A'], [2, 3, 'b'], [5, 6, 'c']]);
    assert.equal(drop(source, 'b', 'c'), 'class A {\n    void c() {\n    }\n\n    /* package-private */ static void b() {\n    }\n}');
});

test('movement: tabs reach to the next multiple of eight columns', () => {
    const source = example('cpp', 'void a()\n{\n  if (b)\n    {\n      c ();\n\td ();\n    }\n  if (e)\n    {\n      if (f)\n\t{\n\t  g ();\n\t}\n      h ();\n    }\n}', [[1, 16, 'a'], [3, 7, 'b'], [8, 15, 'e'], [10, 13, 'f']]);
    assert.match(down(source, 'f') ?? '', /\n {6}h \(\);\n {6}if \(f\)\n\t\{\n\t {2}g \(\);\n\t\}\n {4}\}\n\}$/);
    assert.equal(up(source, 'f'), 'FIRST');
});

test('movement: signatures of an overloaded function stay with it', () => {
    const source = example('tsjs', 'function a(b: string): void;\nfunction a(\n    b: number,\n): void;\nfunction a(b: unknown) {\n}\nfunction c() {\n}', [[5, 6, 'a'], [7, 8, 'c']]);
    const swapped = 'function c() {\n}\nfunction a(b: string): void;\nfunction a(\n    b: number,\n): void;\nfunction a(b: unknown) {\n}';
    assert.equal(up(source, 'c'), swapped);
    assert.equal(down(source, 'a'), swapped);
    const calls = example('tsjs', 'a(1);\na(2);\nif (b) {\n}', [[3, 4, 'if']]);
    assert.equal(up(calls, 'if'), 'a(1);\nif (b) {\n}\na(2);');
});

test('movement: constants of an enum stay in front of its methods', () => {
    const structural = [[1, 13, 'Op'], [2, 4, 'PLUS'], [5, 7, 'MINUS'], [10, 11, 'apply']] as const;
    const source = example('java', 'enum Op {\n    PLUS {\n        int a;\n    },\n    MINUS {\n        int a;\n    };\n\n    int size;\n    void apply() {\n    }\n\n}', structural);
    const [root] = source.outline;
    assert.ok(root);
    const parent = { ...root, block: { ...root.block, header: 'enum Op' } };
    const step = (summary: string, direction: 'up' | 'down') => textAfter(source, planStep(source, { ...source.node(summary), parent }, direction));
    assert.equal(step('MINUS', 'down'), 'LAST');
    assert.match(step('MINUS', 'up') ?? '', /MINUS \{[^}]*\},\n {4}PLUS \{[^}]*\};\n\n {4}int size;/);
    assert.match(step('apply', 'up') ?? '', /\};\n\n {4}void apply\(\) \{\n {4}\}\n {4}int size;/);
});

test('movement: the result of a Rust function stays last', () => {
    const source = example('rust', 'fn a() -> u32 {\n    // @step: Log\n    log();\n    // @end\n    42\n}');
    assert.equal(down(source, 'Log'), 'RESULT');
    const result = (code: string): string | undefined => down(example('rust', `fn a() -> A {\n    // @step: Log\n    log();\n    // @end\n    ${code}\n}`), 'Log');
    assert.equal(result('A {\n        b,\n    }'), 'RESULT');
    assert.equal(result('match b {\n        _ => 1,\n    }'), 'RESULT');

    const assigned = example('rust', 'fn a() {\n    let b = unsafe {\n        if c {\n        }\n        match d {\n            _ => 1,\n        }\n    };\n}', [[1, 9, 'a'], [2, 8, 'unsafe'], [3, 4, 'if'], [5, 7, 'match']]);
    assert.equal(drop(assigned, 'match', 'if'), 'RESULT');
    assert.equal(drop(assigned, 'if', 'match'), 'RESULT');

    // Nothing is returned here, so any statement may be the last one
    const unit = example('rust', 'fn a(f: impl Fn() -> u8) {\n    // @step: Log\n    log();\n    // @end\n    unsafe {\n        b();\n    }\n}');
    assert.match(down(unit, 'Log') ?? '', /b\(\);\n {4}\}\n {4}\/\/ @step: Log/);
});

test('movement: functions and types behind the last statement are not the result of a Rust function', () => {
    const source = example('rust', 'fn a() -> u8 {\n    return b();\n\n    fn b() -> u8 {\n    }\n\n    pub(super) unsafe extern "C" fn c() {\n    }\n}', [[1, 9, 'a'], [4, 5, 'b'], [7, 8, 'c']]);
    assert.match(drop(source, 'b', 'c') ?? '', /fn c\(\) \{\n {4}\}\n\n {4}fn b\(\) -> u8 \{\n {4}\}\n\}$/);
    assert.equal(up(source, 'c'), drop(source, 'b', 'c'));
});

test('movement: the remaining fields of a Rust struct come last', () => {
    const source = example('rust', 'let a = A {\n    b: B {\n        c: 1,\n    },\n    ..d()\n};', [[2, 4, 'b']]);
    assert.equal(down(source, 'b'), 'UNSUITABLE');
});

test('movement: the first statement of a lambda is not a part of its parameters', () => {
    const source = example('kotlin', 'a.forEach { b ->\n    if (b) {\n    }\n    c()\n}', [[1, 5, 'a'], [2, 3, 'if']]);
    assert.equal(down(source, 'if'), 'a.forEach { b ->\n    c()\n    if (b) {\n    }\n}');
    const branch = example('kotlin', 'when (a) {\n    b ->\n        c {\n        }\n    else -> d()\n}', [[3, 4, 'c']]);
    assert.equal(down(branch, 'c'), 'INSEPARABLE');
});

test('movement: scripts without semicolons do not call the statement above', () => {
    const source = example('tsjs', "const a = {\n    b: 1,\n}\n\nfunction c() {\n}\n\n(d.e = f()).g = 2", [[1, 3, 'a'], [5, 6, 'c']]);
    assert.equal(drop(source, 'c', 'a'), 'UNSUITABLE');
    assert.equal(drop(source, 'a', 'c'), 'UNSUITABLE');
    const terminated = { ...source, lines: source.lines.with(2, '};') };
    assert.match(drop(terminated, 'c', 'a') ?? '', /^function c\(\) \{\n\}\n\nconst a/);
});

test('movement: statements with a body do not have to stay last', () => {
    const source = example('java', 'void a() {\n    // @step: Log\n    log();\n    // @end\n    try {\n        b();\n    } finally {\n    }\n}');
    assert.match(down(source, 'Log') ?? '', /finally \{\n {4}\}\n {4}\/\/ @step: Log/);
});

test('movement: parts of a larger statement are not moved', () => {
    const source = example('java', `
        try {
            run();
        } catch (IOException e) {
            log(e);
        } finally {
            close();
        }
    `, [[1, 7, 'try'], [3, 4, 'catch'], [5, 7, 'finally']]);
    assert.equal(up(source, 'catch'), 'INSEPARABLE');
    assert.equal(down(source, 'finally'), 'INSEPARABLE');

    const chain = example('tsjs', 'const a = items\n    .map((x) => {\n        return x;\n    })\n    .filter(Boolean);', [[2, 4, 'closure']]);
    assert.equal(down(chain, 'closure'), 'INSEPARABLE');
});

test('movement: code inside of template literals is not a statement', () => {
    const source = example('tsjs', 'const a = `${f(\nb\n)}`;\nif (c) {\n}', [[4, 5, 'if']]);
    assert.equal(up(source, 'if'), 'if (c) {\n}\nconst a = `${f(\nb\n)}`;');
});

test('movement: clauses stay with their statement', () => {
    const source = example('java', `
        first();
        // @step: Moved
        moved();
        // @end
        try {
            run();
        }
        catch (IOException e) {
            log(e);
        }
        last();
    `);
    assert.match(down(source, 'Moved') ?? '', /log\(e\);\n\}\n\/\/ @step: Moved\nmoved\(\);\n\/\/ @end\nlast\(\);$/);
});

test('movement: comments above a clause belong to it', () => {
    const python = example('python', `
        if item.ready:
            send(item)
        # Not ready yet: try again later
        else:
            queue.append(item)
        for waiting in queue:
            retry(waiting)
    `, [[1, 5, 'if'], [6, 7, 'for']]);
    const swapped = 'for waiting in queue:\n    retry(waiting)\nif item.ready:\n    send(item)\n# Not ready yet: try again later\nelse:\n    queue.append(item)';
    assert.equal(up(python, 'for'), swapped);
    assert.equal(up({ ...python, outline: python.outline.slice(1) }, 'for'), swapped, 'also if the statement is no block');

    const script = example('tsjs', 'if (a) {\n    b();\n}\n/* Otherwise,\n * c */\n\n// d\nelse {\n    e();\n}\nfor (;;) {\n}', [[11, 12, 'for']]);
    assert.match(up(script, 'for') ?? '', /^for \(;;\) \{\n\}\nif \(a\) \{\n {4}b\(\);\n\}\n\/\* Otherwise,\n \* c \*\/\n\n\/\/ d\nelse \{/);
    const loop = example('java', 'do {\n    a();\n}\n// b\nwhile (c);\nfor (;;) {\n}', [[6, 7, 'for']]);
    assert.equal(up(loop, 'for'), 'for (;;) {\n}\ndo {\n    a();\n}\n// b\nwhile (c);');
});

test('movement: a comment in front of a body belongs to the statement', () => {
    const source = example('python', '# @step: A\na()\n# @end\nif b:\n# Not indented\n    c()\nd()');
    assert.equal(down(source, 'A'), 'if b:\n# Not indented\n    c()\n# @step: A\na()\n# @end\nd()');
});

test('movement: strings and trailing comments do not make a line incomplete', () => {
    const python = example('python', "name = 'a'\nfor b in c:\n    d()\ntext = 'b' # =\ne()", [[2, 3, 'for']]);
    assert.equal(up(python, 'for'), "for b in c:\n    d()\nname = 'a'\ntext = 'b' # =\ne()");
    assert.equal(down(python, 'for'), "name = 'a'\ntext = 'b' # =\nfor b in c:\n    d()\ne()");
});

const CALLBACKS = `
    source.subscribe(
        (value) -> {
            store(value);
        },
        (error) -> {
            retry();
        });
    done();
`;

test('movement: a block does not jump into an argument ending together with its call', () => {
    const source = example('java', CALLBACKS, [[2, 4, 'value'], [5, 7, 'error']]);
    assert.equal(down(source, 'value'), 'NO_GAP');
    assert.equal(dropAtEnd(source, 'value'), 'NO_GAP');
    assert.equal(drop(source, 'value', 'error'), 'NO_GAP');
    assert.equal(up(source, 'error'), 'INSEPARABLE');

    const wrapped = example('java', CALLBACKS.replace('});', '}\n    );'), [[2, 4, 'value'], [5, 7, 'error']]);
    assert.match(down(wrapped, 'value') ?? '', /subscribe\(\n {4}\(error\) -> \{\n {8}retry\(\);\n {4}\},\n {4}\(value\) -> \{\n {8}store\(value\);\n {4}\}\n\);/);
});

test('movement: indentation delimits scopes in Python', () => {
    const source = example('python', `
        def load(path):
            """Loads a file."""
            # @step: Open
            file = open(path)
            # @end
            with file:
                # @step: Read
                text = file.read()

                # @end
            for line in text:
                print(line)
            else:
                done()

        def save():
            pass
    `, [[1, 14, 'load'], [6, 10, 'with'], [16, 17, 'save']]);
    assert.equal(up(source, 'Read'), 'FIRST');
    assert.equal(down(source, 'Read'), 'LAST');
    assert.match(down(source, 'with') ?? '', /# @end\n {4}for line in text:\n {8}print\(line\)\n {4}else:\n {8}done\(\)\n {4}with file:\n/);
    assert.match(up(source, 'save') ?? '', /^def save\(\):\n {4}pass\n\ndef load/);
});

test('movement: docstrings and imports stay in front', () => {
    const source = example('python', '"""Module."""\nimport os\n\ndef load():\n    """Loads."""\n    # @step: A\n    a()\n    # @end', [[4, 8, 'load']]);
    const documented = { ...source.node('load').block, docLines: { start: 4, end: 4 } };
    const step = { ...source.node('A'), parent: { ...source.node('load'), block: documented } };
    assert.equal(textAfter(source, planStep(source, step, 'up')), 'FIRST');
    assert.equal(up(source, 'load'), 'FIRST');
    assert.equal(up(example('java', 'import a.B;\n\nclass C {\n}', [[3, 4, 'C']]), 'C'), 'FIRST');
});

test('movement: moves to the end of a try body in Python', () => {
    const source = example('python', 'try:\n    # @step: A\n    a()\n    # @end\n    b()\nexcept E:\n    c()');
    assert.equal(down(source, 'A'), 'try:\n    b()\n    # @step: A\n    a()\n    # @end\nexcept E:\n    c()');
});

test('movement: comments about what follows a suite in Python are not in it', () => {
    const source = example('python', 'if a:\n    # @step: A\n    a()\n    # @end\n#    old()\n    b()\n\n# Otherwise\nelif c:\n    d()');
    const moved = down(source, 'A');
    assert.equal(moved, 'if a:\n#    old()\n    b()\n    # @step: A\n    a()\n    # @end\n\n# Otherwise\nelif c:\n    d()');
    const last = example('python', 'if a:\n    # @step: A\n    a()\n    # @end\n\n# Otherwise\nelif c:\n    d()');
    assert.equal(down(last, 'A'), 'LAST');
});

test('movement: JSX elements are statements of their parent', () => {
    const source = example('tsjs', `
        return (
            <ul>
                <Header
                    title="x"
                >
                    text
                </Header>
                {/* @step: Rows */}
                <Rows />
                {/* @end */}
                <Footer />
            </ul>
        );
    `);
    assert.match(up(source, 'Rows') ?? '', /<ul>\n {8}\{\/\* @step: Rows \*\/\}\n {8}<Rows \/>\n {8}\{\/\* @end \*\/\}\n {8}<Header\n/);
    assert.match(down(source, 'Rows') ?? '', /<\/Header>\n {8}<Footer \/>\n {8}\{\/\* @step: Rows \*\/\}/);
});

test('movement: preprocessor directives', () => {
    const source = example('cpp', `
        #include <vector>

        #ifdef FAST
        static int
        limit(void)
        {
            // @step: Check
            check();
            // @end
        #ifdef DEBUG
            trace();
        #endif
            return 1;
        }
        #endif
    `, [[3, 15, 'FAST'], [4, 14, 'limit'], [10, 12, 'DEBUG']]);
    assert.equal(up(source, 'FAST'), 'FIRST', 'includes have to stay in front');
    assert.equal(up(source, 'limit'), 'FIRST');
    assert.match(down(source, 'Check') ?? '', /\{\n#ifdef DEBUG\n {4}trace\(\);\n#endif\n {4}\/\/ @step: Check\n/);
    assert.match(up(source, 'DEBUG') ?? '', /\{\n#ifdef DEBUG\n {4}trace\(\);\n#endif\n {4}\/\/ @step: Check\n/);
    assert.match(down(source, 'DEBUG') ?? '', /@end\n {4}return 1;\n#ifdef DEBUG\n {4}trace\(\);\n#endif\n\}/);

    const wrapped = example('cpp', 'static int\nfirst(void)\n{\n}\nint second() {\n}', [[5, 6, 'second']]);
    assert.equal(up(wrapped, 'second'), 'int second() {\n}\nstatic int\nfirst(void)\n{\n}');
});

test('movement: separators stay between the items of a list', () => {
    const source = example('tsjs', 'const a = {\n    b: z.object({\n    }), // note, too\n    c: z.object({\n    })\n};', [[2, 3, 'b'], [4, 5, 'c']]);
    const swapped = 'const a = {\n    c: z.object({\n    }),\n    b: z.object({\n    }) // note, too\n};';
    assert.equal(down(source, 'b'), swapped);
    assert.equal(up(source, 'c'), swapped);

    const constants = example('java', 'enum Op {\n    PLUS {\n    },\n    MINUS {\n    };\n}', [[2, 3, 'PLUS'], [4, 5, 'MINUS']]);
    assert.equal(down(constants, 'PLUS'), 'enum Op {\n    MINUS {\n    },\n    PLUS {\n    };\n}');
    const arms = example('rust', 'match a {\n    A => {\n    }\n    B => {\n    }\n}', [[2, 3, 'A'], [4, 5, 'B']]);
    assert.equal(down(arms, 'A'), 'match a {\n    B => {\n    }\n    A => {\n    }\n}');
});

test('movement: steps are not torn apart', () => {
    const text = 'if (a) {\n    // @step: One\n    b();\n}\nc();\n// @end\nd();\nfor (;;) {\n}';
    const source = example('java', text, [[1, 4, 'if'], [8, 9, 'for']]);
    assert.equal(drop(source, 'if', 'for'), 'INSEPARABLE');
    assert.equal(drop(source, 'One', 'for'), 'INSEPARABLE');
});

test('movement: separators are adapted in conditional parts of a list', () => {
    const list = (...items: string[]): string => `enum A {\n${items.join('\n')}\n};`;
    const text = list('    B,', '#ifdef C', '    D,', '#endif', '    E');
    const last = list('    B,', '    E,', '#ifdef C', '    D', '#endif');
    assert.equal(down(example('cpp', text, [[1, 7, 'A'], [3, 5, '#ifdef']]), '#ifdef'), last);
    assert.equal(up(example('cpp', last, [[1, 7, 'A'], [4, 6, '#ifdef']]), '#ifdef'), text);
});

test('movement: branches of a match without a trailing comma', () => {
    const source = example('rust', 'match a {\n    A => {\n    }\n    B => b(),\n    C => c()\n}', [[2, 3, 'A']]);
    assert.equal(dropAtEnd(source, 'A'), 'match a {\n    B => b(),\n    C => c(),\n    A => {\n    }\n}');
});

test('movement: conditional compilation is a unit', () => {
    const source = example('cpp', `
        // @step: A
        a();
        // @end
        #ifdef B
        b();
        #else
        c();
        #endif
        d();
    `);
    assert.equal(down(source, 'A'), '#ifdef B\nb();\n#else\nc();\n#endif\n// @step: A\na();\n// @end\nd();');
    const branches = example('cpp', '#ifdef B\nif (b) {\n}\n#else\nif (c) {\n}\n#endif', [[1, 7, 'group'], [2, 3, 'b'], [4, 6, 'else'], [5, 6, 'c']]);
    assert.equal(down(branches, 'b'), 'LAST');
    assert.equal(up(branches, 'c'), 'FIRST');
    assert.equal(up(branches, 'else'), 'INSEPARABLE');
});

test('movement: macros are not divided', () => {
    const source = example('cpp', '#define A(x) \\\n    b(x); \\\n    { c(x);\nif (d) {\n}', [[4, 5, 'if']]);
    assert.equal(up(source, 'if'), 'if (d) {\n}\n#define A(x) \\\n    b(x); \\\n    { c(x);');
});

test('movement: descriptions do not merge with the comments above them', () => {
    const source = example('java', `
        // @step: Outer
        // More about it
        first();
        // Checks the result
        if (a) {
        }
        // @end
    `, [[4, 6, 'Checks the result']]);
    const separated = '// @step: Outer\n// More about it\n\n// Checks the result\nif (a) {\n}\nfirst();\n// @end';
    assert.equal(up(source, 'Checks the result'), separated);

    const below = example('java', '// @step: Outer\n// @step: A\na();\n// @end\n// Checks the result\nif (a) {\n}\n// @end', [[5, 7, 'Checks the result']]);
    assert.equal(down(below, 'A'), '// @step: Outer\n\n// Checks the result\nif (a) {\n}\n// @step: A\na();\n// @end\n// @end');
});

test('movement: lines indented less than the first one do not change the indentation', () => {
    const source = example('rust', 'fn a() {\n    // @step: A\n//    old();\n    new();\n    // @end\n    b();\n}');
    assert.equal(down(source, 'A'), 'fn a() {\n    b();\n    // @step: A\n//    old();\n    new();\n    // @end\n}');
});

const TYPES = `
    impl A {
        fn one() {
            // @step: Step
            step();
            // @end
        }

        fn two() {
        }

        fn three() {
        }
    }

    fn last() {
        done();
    }
`;
const TYPE_BLOCKS = [[1, 13, 'A'], [2, 6, 'one'], [8, 9, 'two'], [11, 12, 'three'], [15, 17, 'last']] as const;

test('movement: a block dropped on another one goes before it, or after it when dragged downwards', () => {
    const source = example('rust', TYPES, TYPE_BLOCKS);
    assert.match(drop(source, 'three', 'one') ?? '', /^impl A \{\n {4}fn three\(\) \{\n {4}\}\n\n {4}fn one/);
    assert.match(drop(source, 'one', 'three') ?? '', /fn three\(\) \{\n {4}\}\n\n {4}fn one\(\) \{/);
    assert.equal(drop(source, 'two', 'three'), drop(source, 'three', 'two'), 'neighbours are swapped either way');
    assert.equal(drop(source, 'one', 'one'), undefined);
});

test('movement: a block dropped in another scope adopts its indentation', () => {
    const source = example('rust', TYPES, TYPE_BLOCKS);
    assert.match(drop(source, 'last', 'two') ?? '', /\n\n {4}fn last\(\) \{\n {8}done\(\);\n {4}\}\n\n {4}fn two/);
    assert.match(drop(source, 'two', 'last') ?? '', /\n {4}done\(\);\n\}\n\nfn two\(\) \{\n\}$/);
    assert.match(drop(source, 'last', 'Step') ?? '', /fn one\(\) \{\n {8}fn last\(\) \{\n {12}done\(\);\n {8}\}\n/);
});

test('movement: a block cannot be dropped into itself or into a statement', () => {
    const source = example('rust', TYPES, TYPE_BLOCKS);
    assert.equal(drop(source, 'A', 'one'), 'NESTED');
    assert.equal(drop(source, 'A', 'Step'), 'NESTED');
    const clauses = example('java', 'a: {\n}\ntry {\n} catch (E e) {\n}', [[1, 2, 'a'], [3, 5, 'try'], [4, 5, 'catch']]);
    assert.equal(drop(clauses, 'a', 'catch'), 'NO_GAP');
    assert.equal(drop(clauses, 'catch', 'a'), 'INSEPARABLE');
});

test('movement: arguments and parts of a declaration are no places for statements', () => {
    const script = example('tsjs', `
        button.addEventListener(
            'click',
            (event) => {
                handle(event);
            },
        );
        for (const item of items) {
            render(item);
        }
    `, [[3, 5, 'callback'], [7, 9, 'for']]);
    assert.equal(drop(script, 'for', 'callback'), 'UNSUITABLE');
    assert.equal(drop(script, 'callback', 'for'), 'UNSUITABLE');

    const property = example('kotlin', `
        class Settings {
            var limit: Int
                get() = state.limit
                set(value) {
                    state.limit = value
                }

            fun reset() {
                state.limit = 0
            }
        }
    `, [[1, 11, 'Settings'], [4, 6, 'limit'], [8, 10, 'reset']]);
    assert.equal(drop(property, 'reset', 'limit'), 'NO_GAP');
    assert.equal(drop(property, 'limit', 'reset'), 'INSEPARABLE');
    assert.match(up(property, 'reset') ?? '', /^class Settings \{\n {4}fun reset\(\) \{\n {8}state\.limit = 0\n {4}\}\n\n {4}var limit: Int\n {8}get/);

    const body = example('java', 'if (a)\n    for (;;) {\n    }\nb: {\n}', [[2, 3, 'for'], [4, 5, 'b']]);
    assert.equal(drop(body, 'for', 'b'), 'INSEPARABLE');
    assert.equal(drop(body, 'b', 'for'), 'NO_GAP');
});

test('movement: statements and members have scopes of their own', () => {
    const source = example('java', `
        class A {
            void one() {
                if (a) {
                }
            }

            class B {
            }
        }

        class C {
        }
    `, [[1, 9, 'A'], [2, 5, 'one'], [3, 4, 'if'], [7, 8, 'B'], [11, 12, 'C']]);
    assert.equal(drop(source, 'if', 'B'), 'UNSUITABLE');
    assert.equal(drop(source, 'if', 'C'), 'UNSUITABLE');
    assert.equal(drop(source, 'B', 'if'), 'UNSUITABLE');
    assert.equal(drop(source, 'one', 'C'), 'UNSUITABLE');
    assert.match(drop(source, 'B', 'C') ?? '', /\n {4}\}\n\}\n\nclass C \{\n\}\n\nclass B \{\n\}$/);
    assert.match(drop(source, 'C', 'one') ?? '', /^class A \{\n {4}class C \{\n {4}\}\n\n {4}void one/);
});

test('movement: C++ fields stay in their type, and constructors in their class', () => {
    const fields = example('cpp', `
        struct A {
        #ifdef B
            struct C c;
        #endif
            union {
                int d;
            } e;
            struct F {
                int g;
            };
        };

        void h() {
        }
    `, [[1, 11, 'A'], [2, 4, '#ifdef'], [5, 7, 'union'], [8, 10, 'F'], [13, 14, 'h']]);
    assert.equal(drop(fields, '#ifdef', 'h'), 'UNSUITABLE');
    assert.equal(drop(fields, 'union', 'h'), 'UNSUITABLE');
    assert.match(drop(fields, 'F', 'h') ?? '', /void h\(\) \{\n\}\nstruct F \{\n {4}int g;\n\};$/);

    const sections = example('cpp', 'class A {\npublic:\n    A(int a) {\n    }\n\nprivate:\n    void b() {\n    }\n};', [[1, 9, 'A'], [3, 4, 'constructor'], [7, 8, 'b']]);
    assert.match(drop(sections, 'constructor', 'b') ?? '', /void b\(\) \{\n {4}\}\n\n {4}A\(int a\) \{\n {4}\}\n\};$/);
});

test('movement: Python does not allow empty scopes', () => {
    const source = example('python', 'def a():\n    # Nothing else\n    for b in c:\n        d()\n\nif e:\n    f()', [[1, 4, 'a'], [3, 4, 'for'], [6, 7, 'if']]);
    assert.equal(drop(source, 'for', 'if'), 'ONLY');
    const others = example('python', 'def a():\n    for b in c:\n        d()\n    g()\n\nif e:\n    f()', [[1, 4, 'a'], [2, 3, 'for'], [6, 7, 'if']]);
    assert.equal(drop(others, 'for', 'if'), 'def a():\n    g()\n\nif e:\n    f()\nfor b in c:\n    d()');
});

test('movement: a block can leave a step or be dropped on the beginning of a statement', () => {
    const steps = example('python', 'def a():\n    # @step: One\n    b = [\n        c\n        for c in d\n    ]\n    # @end\n    return b', [[1, 8, 'a'], [3, 6, 'b']]);
    assert.equal(drop(steps, 'b', 'One'), 'def a():\n    b = [\n        c\n        for c in d\n    ]\n    # @step: One\n    # @end\n    return b');
    const partial = example('python', 'a = merge([\n    b\n    for b in c\n], [\n    d\n])\nif e:\n    f()', [[1, 3, 'b'], [7, 8, 'if']]);
    assert.match(drop(partial, 'if', 'b') ?? '', /^if e:\n {4}f\(\)\na = merge/);
    assert.equal(drop(partial, 'b', 'if'), 'INSEPARABLE');
});

test('movement: properties and elements can be moved between objects and arrays', () => {
    const source = example('tsjs', `
        const a = {
            b() {
                c();
            },
            d: 1,
        };
        const e = {
            f() {
                g();
            }
        };
        h(
            () => {
                i();
            },
        );
    `, [[2, 4, 'b'], [8, 10, 'f'], [13, 15, 'argument']]);
    assert.equal(drop(source, 'b', 'f'), 'UNSUITABLE', 'there is no comma behind the last property');
    assert.equal(drop(source, 'f', 'b'), 'UNSUITABLE');
    assert.equal(drop(source, 'b', 'argument'), 'UNSUITABLE');
    const separated = { ...source, lines: source.lines.with(9, '    },') };
    assert.match(drop(separated, 'b', 'f') ?? '', /^const a = \{\n {4}d: 1,\n\};\nconst e = \{\n {4}f\(\) \{\n {8}g\(\);\n {4}\},\n {4}b\(\) \{/);
});

test('movement: Python statements returning something stay in functions', () => {
    const source = example('python', 'def a():\n    if b:\n        return c\n    d()\n\ndef e():\n    f()\n    if g:\n        h()\n\nif i:\n    j()', [[1, 4, 'a'], [2, 3, 'b'], [6, 9, 'e'], [8, 9, 'g'], [11, 12, 'i']]);
    assert.equal(drop(source, 'b', 'i'), 'UNSUITABLE');
    assert.match(drop(source, 'b', 'g') ?? '', /h\(\)\n {4}if b:\n {8}return c\n/);
    assert.match(drop(source, 'g', 'i') ?? '', /f\(\)\n\nif i:\n {4}j\(\)\nif g:\n {4}h\(\)$/);
    assert.match(drop(source, 'a', 'i') ?? '', /j\(\)\n\ndef a\(\):\n {4}if b:\n {8}return c\n {4}d\(\)$/, 'the function is moved as well');
});

test('movement: imports and calls of other constructors stay in front', () => {
    const regions = example('java', '//region Imports\nimport a.B;\n//endregion\n\nclass C {\n    C() {\n        super(() -> {\n        });\n        if (d) {\n        }\n    }\n}', [[5, 12, 'C'], [7, 8, 'super'], [9, 10, 'if']]);
    assert.equal(drop(regions, 'Imports', 'C'), 'UNSUITABLE');
    assert.equal(down(regions, 'Imports'), 'LAST');
    assert.equal(up(regions, 'C'), 'FIRST');
    assert.equal(drop(regions, 'C', 'Imports'), 'UNSUITABLE');
    assert.equal(drop(regions, 'super', 'if'), 'UNSUITABLE');
    assert.equal(drop(regions, 'if', 'super'), 'UNSUITABLE');
});

test('movement: imports and calls of other constructors below other code do not have to stay in front', () => {
    const python = example('python', 'import a\n\ndef b():\n    pass\n\ndef c():\n    pass\n\nimport d\n\ndef e():\n    pass', [[3, 4, 'b'], [6, 7, 'c'], [11, 12, 'e']]);
    assert.match(drop(python, 'b', 'c') ?? '', /^import a\n\ndef c\(\):\n {4}pass\n\ndef b\(\):\n {4}pass\n\nimport d/);
    assert.equal(up(python, 'b'), 'FIRST');
    const script = example('tsjs', 'class A extends B {\n  constructor() {\n    if (c) {\n    }\n    if (d) {\n    }\n    super()\n  }\n}', [[1, 9, 'A'], [2, 8, 'constructor'], [3, 4, 'c'], [5, 6, 'd']]);
    assert.match(drop(script, 'c', 'd') ?? '', /if \(d\) \{\n {4}\}\n {4}if \(c\) \{\n {4}\}\n {4}super\(\)/);
});

test('movement: members beginning with a character of an operator are not separated from others', () => {
    const script = example('tsjs', 'class A {\n  a () {\n  }\n\n  * b () {\n  }\n}', [[1, 7, 'A'], [2, 3, 'a'], [5, 6, 'b']]);
    assert.equal(drop(script, 'a', 'b'), 'class A {\n  * b () {\n  }\n\n  a () {\n  }\n}');
    const branches = example('kotlin', 'when {\n    a -> {\n    }\n    b -> {\n    }\n    else /* c */ -> {\n    }\n}', [[1, 8, 'when'], [2, 3, 'a'], [4, 5, 'b']]);
    assert.equal(drop(branches, 'b', 'a'), 'when {\n    b -> {\n    }\n    a -> {\n    }\n    else /* c */ -> {\n    }\n}');
});

test('movement: macros and struct literals are no places for statements', () => {
    const source = example('rust', `
        fn a() {
            if b {
            }
            tokio::select! {
                c = d() => {
                    if e {
                    }
                }
            }
            let f = F {
                g: h(|| {
                }),
            };
            match unsafe { i } {
                j => {
                }
            }
        }
    `, [[1, 18, 'a'], [2, 3, 'b'], [6, 7, 'e'], [11, 12, 'g'], [15, 16, 'j']]);
    for (const target of ['e', 'g', 'j']) {
        assert.equal(drop(source, 'b', target), 'UNSUITABLE', target);
    }
});

test('movement: a block dropped below all others goes to the end of its scope', () => {
    const source = example('rust', TYPES, TYPE_BLOCKS);
    assert.match(dropAtEnd(source, 'one') ?? '', /fn three\(\) \{\n {4}\}\n\n {4}fn one\(\) \{[^}]*\}\n\}\n\nfn last/);
    assert.match(dropAtEnd(source, 'A') ?? '', /^fn last\(\) \{\n {4}done\(\);\n\}\n\nimpl A \{[^]*\n\}$/);
    assert.equal(dropAtEnd(source, 'last'), undefined);
    const trailing = example('rust', 'fn a() {\n}\n\nfn b() {\n}\n\nconst C: u8 = 1;\n\n', [[1, 2, 'a'], [4, 5, 'b']]);
    assert.equal(dropAtEnd(trailing, 'a'), 'fn b() {\n}\n\nconst C: u8 = 1;\n\nfn a() {\n}\n');
});

test('movement: edits do the same as the planned move, whatever the line breaks are', () => {
    const source = example('rust', TYPES, TYPE_BLOCKS);
    for (const [dragged, target] of [['one', 'three'], ['three', 'one'], ['last', 'A'], ['A', 'last'], ['last', 'Step']] as const) {
        const move = planDrop(source, source.node(dragged), source.node(target));
        assert.ok(typeof move === 'object');
        assert.equal(applyEdits(source, move), textAfter(source, move));
        assert.equal(applyEdits(source, move, '\r\n'), textAfter(source, move)?.replaceAll('\n', '\r\n'));
    }
});

test('movement: positions in the block move along', () => {
    const source = example('rust', TYPES, TYPE_BLOCKS);
    const move = planDrop(source, source.node('last'), source.node('two'));
    assert.ok(typeof move === 'object');
    assert.deepEqual(move.moved, { start: 7, end: 9 });
    const follow = (line: number, column: number) => positionAfterMove(source.lines, move, { line, column });
    assert.deepEqual(follow(15, 6), { line: 8, column: 10 }, 'in the block, which is indented by four more columns');
    assert.deepEqual(follow(7, 3), { line: 11, column: 3 }, 'below the new position');
    assert.deepEqual(follow(1, 3), { line: 1, column: 3 }, 'above it');
});
