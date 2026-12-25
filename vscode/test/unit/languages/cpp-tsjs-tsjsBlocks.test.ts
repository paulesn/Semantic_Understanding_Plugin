import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { SemanticBlock } from '../../../src/core/blocks/models.ts';
import { tsjs } from '../../../src/languages/tsjs.ts';
import { parseSource } from '../paritySupport.ts';
import { trimIndent } from '../textSupport.ts';

// Block extraction in cases the golden files in testdata/parity/tsjs do not cover

async function blocks(source: string, fileName = 'sample.ts'): Promise<SemanticBlock[]> {
    return tsjs.extractBlocks(await parseSource(tsjs, fileName, trimIndent(source)));
}

/** Compares lines, kind, and summary of all blocks. */
async function assertBlocks(source: string, expected: readonly string[], fileName?: string): Promise<void> {
    const found = await blocks(source, fileName);
    assert.deepEqual(found.map(({ startLine, endLine, kind, summary }) => `${startLine}-${endLine} ${kind} ${summary}`), expected);
}

async function singleBlock(source: string): Promise<SemanticBlock> {
    const [block, ...others] = await blocks(source);
    assert.ok(block);
    assert.deepEqual(others, []);
    return block;
}

// region Functions

test('tsjs: functions are named by what they are assigned to', () =>
    assertBlocks(
        `
        let a = 1, b = () => {
            run();
        };
        module.exports = () => {
            run();
        };
        exports.c = async function named() {
            run();
        };
        const d = (() => {
            run();
        }) as Handler;
        table['e'] = () => {
            run();
        };
        `,
        [
            '0-2 FUNCTION b(...)',
            '3-5 FUNCTION exports(...)',
            '6-8 FUNCTION c(...)',
            '9-11 FUNCTION d(...)',
            "12-14 FUNCTION table['e'](...)",
        ],
    ));

test('tsjs: wrapped functions keep their name', async () => {
    const found = await blocks(`
        const Panel = React.memo(React.forwardRef((props, ref) => {
            return null;
        }));
        export default memo(function Page() {
            return null;
        });
        const search = debounce((query) => {
            load(query);
        }, 300);
        const rows = items.map((item) => {
            return item.id;
        });
    `);
    assert.deepEqual(found.map(({ kind, summary }) => `${kind} ${summary}`), [
        'FUNCTION Panel(...)',
        'FUNCTION function Page(...)',
        'FUNCTION search(...)',
        'CLOSURE (item) => { ... }',
    ]);
    assert.equal(found[0]?.header, 'const Panel = React.memo(React.forwardRef((props, ref)');
});

test('tsjs: anonymous default exports are called default', async () => {
    const block = await singleBlock(`
        /** Renders the page. */
        export default async (request) => {
            await render(request);
        };
    `);
    assert.equal(block.summary, 'Renders the page.');
    assert.equal(block.header, 'export default async (request)');
    assert.equal(block.symbolName, 'default');
    assert.deepEqual([block.startLine, block.endLine], [0, 3]);
});

test('tsjs: expression bodies must span several lines themselves', () =>
    assertBlocks(
        `
        const short = items.map((item) =>
            item.id);
        const long = items.map((item) => ({
            id: item.id,
        }));
        const sum = (a, b) =>
            a + b;
        `,
        ['2-4 CLOSURE (item) => ...', '5-6 FUNCTION sum(...)'],
    ));

test('tsjs: curried functions are one block', async () => {
    const source = `
        const logger = (store) => (next) => (action) => {
            next(action);
        };
        use((store) => (next) => {
            next(store);
        });
    `;
    await assertBlocks(source, ['0-2 FUNCTION logger(...)', '3-5 CLOSURE (store) => (next) => { ... }']);
    assert.equal((await blocks(source))[0]?.header, 'const logger = (store) => (next) => (action)');
});

test('tsjs: signatures without a body are not blocks', () =>
    assertBlocks(
        `
        declare function load(
            id: string,
        ): Promise<User>;
        abstract class A {
            abstract run(
                id: string,
            ): void;
        }
        let create: new (
            id: string,
        ) => User;
        `,
        ['3-7 TYPE class A'],
    ));

test('tsjs: defaults of destructured variables are named, unlike those of parameters', () =>
    assertBlocks(
        `
        const {
            a = () => {
                run();
            },
            b: c = () => {
                run();
            },
            d: { e = function () {
                run();
            } },
        } = options, [f = {
            g: 1,
            h: 2,
            i: 3,
        }] = options;
        function j({
            k = () => {
                run();
            },
        }) {}
        `,
        [
            '1-3 FUNCTION a(...)',
            '4-6 FUNCTION c(...)',
            '7-9 FUNCTION e(...)',
            '10-14 DSL f = {…}',
            '15-19 FUNCTION function j(...)',
            '16-18 CLOSURE () => { ... }',
        ],
    ));

test('tsjs: parameter defaults are anonymous', () =>
    assertBlocks('function f(callback = () => {\n    run();\n}) {}', ['0-2 FUNCTION function f(...)']));

test('tsjs: methods may be called like keywords or be computed', () =>
    assertBlocks(
        `
        class A {
            delete() {
                run();
            }
            get() {
                run();
            }
            static async *[Symbol.asyncIterator]() {
                run();
            }
            [name] = () => {
                run();
            };
        }
        `,
        [
            '0-13 TYPE class A',
            '1-3 FUNCTION delete(...)',
            '4-6 FUNCTION get(...)',
            '7-9 FUNCTION [Symbol.asyncIterator](...)',
            '10-12 CLOSURE () => { ... }',
        ],
    ));

// endregion

// region Descriptions

test('tsjs: JSDoc with only tags is not replaced', async () => {
    const block = await singleBlock('/** @returns {number} */\nfunction f() {\n    return 1;\n}');
    assert.equal(block.hasExplicitDescription, false);
    assert.equal(block.startLine, 1);
    assert.equal(block.commentTemplate, 'LINE_COMMENT');
    assert.deepEqual(block.details, ['Returns number']);

    const described = await singleBlock('/** @returns {number} */\n// Counts.\nfunction f() {\n    return 1;\n}');
    assert.equal(described.summary, 'Counts.');
    assert.deepEqual(described.details, ['Returns number']);
});

test('tsjs: distant and foreign comments are ignored', async () => {
    const found = await blocks(`
        /** File overview. */

        function a() {
        }
        /* plain */
        function b() {
        }
        // eslint-disable-next-line complexity
        function c() {
        }
    `);
    assert.deepEqual(found.map((block) => block.summary), ['function a(...)', 'function b(...)', 'function c(...)']);
});

test('tsjs: JSDoc between decorators describes the method', async () => {
    const block = (
        await blocks(`
            class A {
                @Get('/users')
                /** Lists users. */
                list() {
                }
            }
        `)
    ).at(-1);
    assert.equal(block?.summary, 'Lists users.');
    assert.deepEqual([block.startLine, block.endLine], [1, 4]);
    assert.equal(block.header, 'list()');
    assert.deepEqual(block.badges, ['@Get']);
});

test('tsjs: decorated one-liners are not blocks', () =>
    assertBlocks(
        `
        class A {
            @Input()
            value = {};
            @Get()
            list() { return []; }
        }
        `,
        ['0-5 TYPE class A'],
    ));

test('tsjs: comments belong to declarations rather than to their decorators', async () => {
    const found = await blocks(`
        // The shape of things
        @Schema(() => {
            return {};
        })
        export class A {
            // How many
            @Field(() => {
                return Int;
            })
            count() {
            }
        }
    `);
    assert.deepEqual(
        found.map(({ startLine, endLine, summary, symbolName }) => [startLine, endLine, summary, symbolName]),
        [
            [0, 11, 'The shape of things', 'A'],
            [1, 3, '() => { ... }', undefined],
            [5, 10, 'How many', 'count'],
            [6, 8, '() => { ... }', undefined],
        ],
    );
});

test('tsjs: blocks sharing a line are described from the inside', async () => {
    const [first, second, ...others] = await blocks(`
        load((data) => {
            // Shown right away
            show(data);
        }, (error) => {
            // Logged only
            // in production
            log(error);
        });
    `);
    assert.ok(first && second);
    assert.deepEqual(others, []);
    assert.deepEqual([first.startLine, first.endLine, first.summary], [0, 2, '(data) => { ... }']);
    assert.equal(first.insertionLine, undefined, 'The line above the first callback is free');
    assert.deepEqual([second.startLine, second.endLine, second.summary], [3, 7, 'Logged only']);
    assert.equal(second.description, 'in production');
    assert.deepEqual(second.docLines, { start: 4, end: 5 });
    assert.equal(second.insertionLine, 4);
    assert.equal(second.insertionIndent, '    ');
});

test('tsjs: inner descriptions end at the first marker', async () => {
    const found = await blocks(`
        try {
            load();
        } catch (e) {
            // Expected offline
            // @step: Report
            // Sends the error home.
            report(e);
            // @end
        }
    `);
    const handler = found.find((block) => block.annotationTargetLine === 2);
    assert.equal(handler?.summary, 'Expected offline');
    assert.equal(handler.description, '');
    assert.deepEqual(handler.docLines, { start: 3, end: 3 });
});

test('tsjs: step descriptions are not reused in JSX', async () => {
    const [loop, condition] = await blocks(
        `
        const a = <div>
            {/* @step: List */}
            {/* One row per item */}
            {items.map((item) => (
                <b>{item}</b>
            ))}
            {/* @end */}
            {/* Shown to guests */}
            {/* only */}
            {!user && (
                <Login />
            )}
        </div>;
        `,
        'sample.tsx',
    );
    assert.equal(loop?.hasExplicitDescription, false);
    assert.equal(condition?.summary, 'Shown to guests');
    assert.equal(condition.description, 'only');
    assert.deepEqual([condition.startLine, condition.endLine, condition.annotationTargetLine], [7, 11, 9]);
});

// endregion

// region React and JSX

test('tsjs: hooks show when they run', async () => {
    const cases: [string, string, string[], string[]][] = [
        ['useEffect(() => {\n}, [a, b.c, ...rest])', 'useEffect(...)', ['deps[a, b.c, ...rest]'], ['Depends on: a, b.c, ...rest']],
        ['useEffect(() => {\n}, [])', 'useEffect(...)', ['deps[]'], ['Runs once after mounting']],
        ['useEffect(() => {\n})', 'useEffect(...)', [], ['Runs after every render']],
        ['useMemo(() => {\n}, [])', 'useMemo(...)', ['deps[]'], []],
        ['useMemo(() => {\n}, deps)', 'useMemo(...)', [], ['Depends on: deps']],
        ['useImperativeHandle(ref, () => ({\n}), [a])', 'useImperativeHandle(...)', ['deps[a]'], ['Depends on: a']],
        ['useReducer((state) => {\n}, [])', 'useReducer(...)', [], []],
        ['const { a, b } = useStore((state) => {\n}, shallow)', 'const { a, b } = useStore(...)', [], []],
        [
            'useMemo(() => {\n}, [firstDependency, secondDependency])',
            'useMemo(...)',
            ['deps[firstDependency, secondDepend…]'],
            ['Depends on: firstDependency, secondDependency'],
        ],
    ];
    for (const [call, ...expected] of cases) {
        const { summary, badges, details } = await singleBlock(`${call};`);
        assert.deepEqual([summary, badges, details], expected, call);
    }
});

test('tsjs: callbacks of hooks have no block of their own', async () => {
    await assertBlocks(
        `
        const total = useMemo(
            () => {
                return sum(items);
            },
            [items],
        );
        `,
        ['0-5 DSL const total = useMemo(...)'],
    );
    await assertBlocks('app.use((req) => {\n});\nuser((a) => {\n});', ['0-1 CLOSURE (req) => { ... }', '2-3 CLOSURE (a) => { ... }']);
});

test('tsjs: conditions and lists between JSX tags are blocks', () =>
    assertBlocks(
        `
        const a = (
            <main>
                {a && b.c > 1 && (
                    <A.B x={1} />
                )}
                {list?.length ? list.map((x) => (
                    <C key={x} />
                )) : (
                    <></>
                )}
                {React.Children.map(children, (child) => (
                    <D>{child}</D>
                ))}
                {render(() => {
                    run();
                })}
                {
                    plain
                }
                <E icon={ok && (
                    <F />
                )} />
                {ready && data!.items!.map((x) => (
                    <G />
                ))}
            </main>
        );
        `,
        [
            '2-4 CONTROL_FLOW {a && b.c > 1 && <A.B>}',
            '5-9 CONTROL_FLOW {list?.length ? list.map(…) : <>}',
            '5-7 CLOSURE (x) => ...',
            '10-12 LOOP {React.Children.map(…)}',
            '13-15 CLOSURE () => { ... }',
            '22-24 CONTROL_FLOW {ready && data!.items!.map(…)}',
        ],
        'sample.tsx',
    ));

test('tsjs: the comment template follows the line above the block', async () => {
    const found = await blocks(
        `
        const a = (
            <div onClick={() => {
                run();
            }}>
                <b onClick={() => {
                    run();
                }} />
                <b
                    onClick={() => {
                        run();
                    }}
                />
            </div>
        );
        `,
        'sample.jsx',
    );
    assert.deepEqual(found.map((block) => block.commentTemplate), ['LINE_COMMENT', 'JSX_COMMENT', 'LINE_COMMENT']);
});

// endregion

// region Calls and literals

test('tsjs: promise chains', () =>
    assertBlocks(
        `
        fetch(\`/api/\${id}\`)
            .then(parse);
        fetch(url).then((response) => {
            show(response);
        });
        Promise.all([
            a(),
        ]).then(show);
        new Promise((resolve) => {
            resolve();
        }).finally(done);
        cache.then;
        `,
        [
            '0-1 ASYNC fetch(`/api/${id}`).then()',
            '2-4 ASYNC fetch(url).then()',
            '5-7 ASYNC Promise.all([…]).then()',
            '8-10 ASYNC new Promise(...).finally()',
        ],
    ));

test('tsjs: pipelines need array methods', () =>
    assertBlocks(
        `
        const a = db
            .select()
            .from(users)
            .orderBy(id);
        const b = text
            .split(',')
            .map(Number);
        const c = items.map((item) => {
            return item;
        });
        `,
        ["4-6 TRANSFORM text.split(',').map()", '7-9 CLOSURE (item) => { ... }'],
    ));

const LITERAL = '{\n    a: 1,\n    b: 2,\n    c: 3,\n}';

test('tsjs: long literals are blocks when they have a name', async () => {
    await assertBlocks(`const a: A = ${LITERAL};`, ['0-4 DSL const a = {…}']);
    await assertBlocks(`const a = <A>${LITERAL};`, ['0-4 DSL const a = {…}']);
    await assertBlocks(`export = ${LITERAL};`, ['0-4 DSL export = {…}']);
    await assertBlocks(`export default ${LITERAL};`, ['0-4 DSL export default {…}']);
    await assertBlocks(`this.state = ${LITERAL};`, ['0-4 DSL this.state = {…}']);
    await assertBlocks(`class A {\nprivate state = ${LITERAL};\n}`, ['0-6 TYPE class A', '1-5 DSL state = {…}']);
    await assertBlocks(`call(${LITERAL});\nconst a = { b: ${LITERAL} };\nf(() => (${LITERAL}));`, [
        '5-9 DSL const a = {…}',
        '10-14 CLOSURE () => ...',
    ]);
});

test('tsjs: configuration calls', async () => {
    const cases: [string, string][] = [
        [`const schema = z.object(${LITERAL}).partial();`, 'const schema = z.object({…}).partial()'],
        [`const User = new Schema(${LITERAL}, options);`, 'const User = new Schema({…}, options)'],
        [`const styles = StyleSheet.create(${LITERAL});`, 'const styles = StyleSheet.create({…})'],
        [`const { data } = useQuery(${LITERAL});`, 'const { data } = useQuery({…})'],
        [`const { data } = await useQuery<User>(${LITERAL});`, 'const { data } = useQuery({…})'],
        [`export default defineConfig((env) => (${LITERAL}));`, 'export default defineConfig(...)'],
    ];
    for (const [source, label] of cases) {
        await assertBlocks(source, [`0-4 DSL ${label}`]);
    }
    await assertBlocks(`const user = await prisma.user.create(${LITERAL});`, []);
    await assertBlocks('const small = z.object({\n    a: 1,\n});', []);
});

test('tsjs: tests are recognized by the whole callee', () =>
    assertBlocks(
        `
        test('a', { timeout: 10 }, () => {
            run();
        });
        await test.step("b", async () => {
            run();
        });
        const it2 = it('c', () => {
            run();
        });
        context.subscribe(() => {
            run();
        });
        `,
        ["0-2 DSL test('a')", '3-5 DSL test.step("b")', '6-8 CLOSURE () => { ... }', '9-11 CLOSURE () => { ... }'],
    ));

// endregion

// region Statements

test('tsjs: labels of the same case are one block', () =>
    assertBlocks(
        `
        switch (kind) {
            default:
            case 'a':
                run();
            case 'b': run();
            case 'c':
        }
        `,
        ['0-6 CONTROL_FLOW switch (kind)', "1-3 CONTROL_FLOW default, 'a': ..."],
    ));

test('tsjs: shared boundary lines belong to the block they open', () =>
    assertBlocks(
        `
        try {
            run();
        } catch ({ message }) {
            log(message);
        } finally { done(); }
        `,
        ['0-4 ERROR try / catch / finally', '2-4 ERROR catch ({ message })'],
    ));

test('tsjs: catch blocks list the types they test for in every dialect', async () => {
    const source = `
        try {
            run();
        } catch (error) {
            if (error instanceof NotFound || error instanceof http.Gone) return;
            try { retry(); } catch (error) { error instanceof Hidden; }
        }
    `;
    for (const fileName of ['sample.ts', 'sample.tsx', 'sample.js']) {
        const found = await blocks(source, fileName);
        const details = ['Catches: NotFound | http.Gone'];
        assert.deepEqual(found.map((block) => block.details), [details, details], fileName);
    }
});

test('tsjs: comments behind and between the parts of a statement are not part of its lines', () =>
    assertBlocks(
        `
        if (a) {
            run();
        } // trailing
        // Otherwise
        else {
            stop();
        } // the end
        while (b) run(); /* more
        */
        `,
        ['0-6 CONTROL_FLOW if (a)'],
    ));

test('tsjs: kinds of type declarations', () =>
    assertBlocks(
        `
        const A = class B {
            a = 1;
        };
        export default class C {
            a = 1;
        }
        mixin(class extends D {
            a = 1;
        });
        export declare namespace E {
            const a: 1;
        }
        type F = {
            a: 1;
        }
        declare module 'g' {
            global {
                const a: 1;
            }
        }
        `,
        [
            '0-2 TYPE class A',
            '3-5 TYPE class C',
            '6-8 CLOSURE class extends D { ... }',
            '9-11 TYPE namespace E',
            '12-14 TYPE type F',
            '15-19 TYPE module g',
            '16-18 TYPE declare global',
        ],
    ));

// endregion
