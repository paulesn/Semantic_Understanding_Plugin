import assert from 'node:assert/strict';
import { test } from 'node:test';
import { tsjs } from '../../../src/languages/tsjs.ts';
import { parseSource } from '../paritySupport.ts';

// Exit and suspension points in cases the golden files in testdata/parity/tsjs do not cover

async function assertExits(source: string, ...expected: readonly string[]): Promise<void> {
    const found = tsjs.findExitPoints(await parseSource(tsjs, 'sample.ts', source));
    assert.deepEqual(found.map(({ kind, label }) => `${kind} ${label}`), expected, source);
}

test('tsjs: rejections are recognized by position', async () => {
    await assertExits('new Promise((ok, fail) => fail(error));', 'THROW fail(error)');
    await assertExits('new Promise(function (resolve, reject) { cb(() => reject(1)); });', 'THROW reject(1)');
    await assertExits('new Promise(({ a }, reject = noop) => { reject(1); });', 'THROW reject(1)');
    await assertExits('new Promise((resolve, reject) => { resolve(1); });');
    await assertExits('new Promise((resolve, reject) => { items.map((reject) => reject(1)); });');
    await assertExits('run((resolve, reject) => reject(1));');
    await assertExits('reject(1); controller.reject(1); new Reject();');
});

test('tsjs: calls leaving the function or process are exits', async () => {
    await assertExits('Promise.reject(error); my.Promise.reject(1);', 'THROW Promise.reject(error)');
    await assertExits("process.exit(); child.process.exit(1); process.on('exit', done);", 'THROW process.exit()');
});

test('tsjs: breaks out of switches are no exits', async () => {
    await assertExits('switch (a) { case 1: break; default: { break; } }');
    await assertExits('sw: switch (a) { case 1: for (;;) { break sw; } }');
    await assertExits('while (a) { switch (b) { case 1: break; } break; }', 'BREAK break');
    await assertExits('loop: while (a) { switch (b) { case 1: break loop; } }', 'BREAK break loop');
    await assertExits('switch (b) { case 1: for (;;) { break; } }', 'BREAK break');
});

test('tsjs: labels leave out comments and wrapping', () =>
    assertExits(
        'function f() {\n    return load( // from the cache\n        id,\n        /* force */ true,\n    );\n}',
        'RETURN return load(id, true)',
    ));

test('tsjs: await inside of other constructs', async () => {
    await assertExits(
        'async function f() { for await (const a of b) await a; if (!(await c)) throw await d; }',
        ...['AWAIT for await (const a of b)', 'AWAIT await a', 'AWAIT await c', 'THROW throw await d', 'AWAIT await d'],
    );
    await assertExits('const a = (await load<User>(id)).name;', 'AWAIT await load<User>(id)');
    await assertExits('await Promise.reject<void>(1);', 'AWAIT await Promise.reject<void>(1)', 'THROW Promise.reject<void>(1)');
    await assertExits('await using file = open(); await (file = open());', 'AWAIT await (file = open())');
});

test('tsjs: comments and strings contain no exits', () =>
    assertExits("// return 1\n/* throw 2 */\nconst a = 'return 3' + `throw ${b} await 4`;"));

test('tsjs: exits are located at the keyword', async () => {
    const code = 'async function f() {\n    // comment\n    return a;\n    for await (const b of c) {}\n}';
    const found = tsjs.findExitPoints(await parseSource(tsjs, 'sample.ts', code));
    assert.deepEqual(found.map(({ line, offset }) => [line, offset]), [
        [2, code.indexOf('return')],
        [3, code.indexOf('await')],
    ]);
});
