import assert from 'node:assert/strict';
import { test } from 'node:test';
import { java } from '../../../src/languages/java.ts';
import { isUncheckedByName } from '../../../src/languages/java/exitPoints.ts';
import { parseSource } from '../paritySupport.ts';

async function labelsOf(member: string): Promise<string[]> {
    return java.findExitPoints(await parseSource(java, 'Sample.java', `class A {\n${member}\n}`)).map((exit) => exit.label);
}

test('java: names of unchecked exceptions', () => {
    for (const name of ['IllegalStateException', 'AssertionError', 'NoSuchElementException', 'SecurityException']) {
        assert.ok(isUncheckedByName(name), name);
    }
    for (const name of ['IOException', 'Exception', 'GeneralSecurityException', 'OrderNotFoundException']) {
        assert.ok(!isUncheckedByName(name), name);
    }
});

test('java: custom exceptions are checked only where they could be', async () => {
    const throwing = 'throw new CustomException();';
    const unchecked = 'throw new CustomException() (unchecked)';
    const checked = 'throw new CustomException() (checked)';
    const members: readonly (readonly [string, readonly string[]])[] = [
        [`void m() { ${throwing} }`, [unchecked]],
        [`void m() throws Exception { ${throwing} }`, [checked]],
        [`A() throws Exception { ${throwing} }`, [checked]],
        [`@SneakyThrows void m() { ${throwing} }`, [checked]],
        [`void m() { try { ${throwing} } catch (Exception e) { } }`, [checked]],
        [`void m() { try { } catch (Exception e) { ${throwing} } }`, [unchecked]],
        [`void m() { try { ${throwing} } finally { } }`, [unchecked, 'finally']],
        [`Callable<A> c = () -> { ${throwing} };`, [checked]],
        [`{ ${throwing} }`, [checked]],
    ];
    for (const [member, labels] of members) {
        assert.deepEqual(await labelsOf(member), labels, member);
    }
});

test('java: rethrown exceptions have no suffix', async () => {
    assert.deepEqual(await labelsOf('void m() { throw e; throw wrap(e); }'), ['throw e', 'throw wrap(e)']);
});

test('java: breaks that only leave a switch are skipped', async () => {
    assert.deepEqual(
        await labelsOf(`
            void m() {
                l: for (;;) {
                    if (a) break;
                    s: switch (x) {
                        case 1: break;
                        case 2: break s;
                        case 3: break l;
                        default: continue l;
                    }
                }
            }
        `),
        ['break', 'break l', 'continue l'],
    );
});

test('java: anchors and kinds of exits', async () => {
    const source =
        'class A {\n  int m() {\n    try {\n      return // why\n        f("throw x;");\n    } finally { /* return */ }\n  }\n}';
    const exits = java.findExitPoints(await parseSource(java, 'Sample.java', source));
    assert.deepEqual(exits, [
        { line: 3, offset: source.indexOf('return //'), kind: 'RETURN', label: 'return f("throw x;")' },
        { line: 5, offset: source.indexOf('finally'), kind: 'FINALLY', label: 'finally' },
    ]);
});
