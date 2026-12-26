import assert from 'node:assert/strict';
import { existsSync, mkdtempSync, readdirSync, readFileSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test, type TestContext } from 'node:test';
import { CodeCopies, type VerifiedCode } from '../../../src/core/freshness/codeCopies.ts';
import type { Judgement } from '../../../src/core/freshness/evaluate.ts';
import { linesHash } from '../../../src/core/freshness/hasher.ts';
import { findAbandonedCode } from '../../../src/core/freshness/verifiedCode.ts';
import { C_STYLE, HASH_STYLE } from '../../../src/core/lang/commentSyntax.ts';

const KEY = 'a.rs::load::112233445566#0';
const FILE = '112233445566';

const hashOf = (lines: readonly string[]): string => linesHash(lines, { start: 0, end: lines.length - 1 }, C_STYLE);

const verified = (key: string | undefined, ...lines: readonly string[]): VerifiedCode => ({ key, bodyHash: hashOf(lines), lines });

function createCopies(context: TestContext): { readonly directory: string; readonly copies: CodeCopies } {
    const root = mkdtempSync(join(tmpdir(), 'semantic-copies-'));
    context.after(() => rmSync(root, { recursive: true, force: true }));
    const directory = join(root, 'data', 'verified-code');
    return { directory, copies: new CodeCopies(directory) };
}

test('code copies: keep whole blocks by their description and code', async (context) => {
    const { directory, copies } = createCopies(context);
    const code = verified(KEY, '// Doubles', 'fn f(x) {', '', '\treturn x * 2; // ü', '}');
    assert.equal(await copies.read(KEY, code.bodyHash, C_STYLE), undefined);
    await copies.save([]);
    assert.equal(existsSync(directory), false);

    await copies.save([code]);
    assert.deepEqual(await copies.read(KEY, code.bodyHash, C_STYLE), code.lines);
    assert.deepEqual(readdirSync(directory), [`${FILE}-${code.bodyHash}.txt`]);
    // The code is the same, so the last form counts
    const formatted = verified('renamed.rs::load::112233445566#3', 'fn f(x) { return x * 2; }');
    void copies.save([formatted]);
    assert.deepEqual(await copies.read(KEY, code.bodyHash, C_STYLE), formatted.lines);
});

test('code copies: tell apart blocks with the same code', async (context) => {
    const { copies } = createCopies(context);
    const other = 'a.rs::load::aabbccddeeff#0';
    const first = verified(KEY, '// First', 'go();');
    const second = verified(other, '// Second', '  go();');
    await copies.save([first, second]);
    assert.deepEqual(await copies.read(KEY, first.bodyHash, C_STYLE), first.lines);
    assert.deepEqual(await copies.read(other, first.bodyHash, C_STYLE), second.lines);
    // The description had another wording when its code was verified, or the block was not known yet
    const reworded = 'a.rs::load::000000000000#0';
    assert.notEqual(await copies.read(reworded, first.bodyHash, C_STYLE), undefined);
    await copies.save([verified(undefined, 'wait();')]);
    assert.deepEqual(await copies.read(KEY, hashOf(['wait();']), C_STYLE), ['wait();']);
});

test('code copies: do not return anything but the code asked for', async (context) => {
    const { directory, copies } = createCopies(context);
    const code = verified(KEY, 'one();');
    await copies.save([code]);
    writeFileSync(join(directory, `${FILE}-${code.bodyHash}.txt`), 'two();');
    assert.equal(await copies.read(KEY, code.bodyHash, C_STYLE), undefined);
    // Hashes are read from a file in the repository
    writeFileSync(join(directory, '..', 'secret.txt'), 'three();');
    assert.equal(await copies.read(KEY, '../secret', C_STYLE), undefined);
    assert.equal(await copies.read(KEY, '', C_STYLE), undefined);
    assert.equal(await copies.read(KEY, hashOf(['x # y']), HASH_STYLE), undefined);
});

test('code copies: are limited in number and size', async (context) => {
    const { directory, copies } = createCopies(context);
    const many = Array.from({ length: 500 }, (_, index) => verified(KEY, `f(${index});`));
    await copies.save(many);
    many.forEach(({ bodyHash }, index) => utimesSync(join(directory, `${FILE}-${bodyHash}.txt`), 1000, 1000 + index));
    await copies.save([verified(KEY, 'x'.repeat(100_001))]);
    assert.equal(readdirSync(directory).length, 500);

    const [oldest = verified(KEY), second = verified(KEY), third = verified(KEY)] = many;
    // Whatever is saved again is not the oldest anymore
    await copies.save([oldest, verified(KEY, 'new();')]);
    assert.equal(readdirSync(directory).length, 500);
    assert.deepEqual(await copies.read(KEY, oldest.bodyHash, C_STYLE), oldest.lines);
    assert.equal(await copies.read(KEY, second.bodyHash, C_STYLE), undefined);
    assert.deepEqual(await copies.read(KEY, third.bodyHash, C_STYLE), third.lines);
});

test('code copies: go on after a failure', async (context) => {
    const { directory, copies } = createCopies(context);
    writeFileSync(join(directory, '..', '..', 'data'), 'in the way');
    await assert.rejects(copies.save([verified(KEY, 'x')]));
    rmSync(join(directory, '..'));
    await copies.save([verified(KEY, 'x')]);
    assert.equal(readFileSync(join(directory, `${FILE}-${hashOf(['x'])}.txt`), 'utf8'), 'x');
});

test('abandoned code: what descriptions did match but do not anymore', () => {
    const judged = (judgements: Readonly<Record<string, string>>): ReadonlyMap<string, Judgement> =>
        new Map(Object.entries(judgements).map(([key, bodyHash]) => [key, { bodyHash, status: key.startsWith('Old') ? 'STALE' : 'FRESH' }]));
    const find = (former: Readonly<Record<string, string>>, current: Readonly<Record<string, string>>): string[] =>
        findAbandonedCode(judged(former), judged(current));
    const former = { 'A#0': 'a', 'B#0': 'b', 'A#1': 'a', 'Old#0': 'c' };
    assert.deepEqual(find(former, former), []);
    assert.deepEqual(find(former, { ...former, 'B#0': 'b2', 'Old#0': 'c2' }), ['B#0']);
    // The blocks cannot be found for the moment
    assert.deepEqual(find(former, {}), ['A#0', 'B#0', 'A#1']);
    // Others have the same code, or have it now
    assert.deepEqual(find(former, { ...former, 'A#0': 'a2' }), ['A#0']);
    assert.deepEqual(find({ 'A#0': 'a', 'B#0': 'b' }, { 'A#0': 'b', 'B#0': 'a' }), ['A#0', 'B#0']);
    assert.deepEqual(find({ 'A#0': 'a', 'B#0': 'a' }, { 'B#0': 'a' }), ['A#0']);
    // Somebody is typing a description
    assert.deepEqual(find({ 'A#0': 'a', 'B#0': 'b' }, { 'A2#0': 'a', 'B#0': 'b' }), []);
    assert.deepEqual(find({ 'A#0': 'a' }, { 'A2#0': 'a2' }), ['A#0']);
    assert.deepEqual(find({ 'A#0': 'a' }, { 'Old#0': 'a' }), ['A#0'], 'the former description has returned');
});
