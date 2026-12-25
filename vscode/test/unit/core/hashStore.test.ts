import assert from 'node:assert/strict';
import fs, { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { syncBuiltinESMExports } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test, type TestContext } from 'node:test';
import { deserializeHashes, HASH_FILE_NAME, serializeHashes } from '../../../src/core/freshness/hashFile.ts';
import { HashStore } from '../../../src/core/freshness/hashStore.ts';

const KEY = 'src/main.rs::find_qasm_files::a1b2c3d4e5f6#0';
const OTHER_KEY = 'src/lib.rs::STEP::112233445566#1';

test('hashFile: entries survive a round trip', () => {
    const entries = new Map([
        [KEY, { bodyHash: '9f8e7d6c5b4a', updatedAtEpochSec: 1797800000 }],
        [OTHER_KEY, { bodyHash: 'abcdef123456', updatedAtEpochSec: 1797800123 }],
    ]);
    assert.deepEqual(deserializeHashes(serializeHashes(entries)), new Map([...entries].reverse()));
});

test('hashFile: writes the same bytes as the JetBrains plugin', () => {
    const entry = { bodyHash: 'abc', updatedAtEpochSec: 7 };
    assert.equal(
        serializeHashes(new Map([["b::Vec<&'a T>=::1#0", entry], ['B::x::1#10', entry], ['B::x::1#2', entry]])),
        [
            '{',
            '  "version": 2,',
            '  "verified": {',
            ...['  "B::x::1#10": {', '    "bodyHash": "abc",', '    "updatedAtEpochSec": 7', '  },'].map((line) => `  ${line}`),
            ...['  "B::x::1#2": {', '    "bodyHash": "abc",', '    "updatedAtEpochSec": 7', '  },'].map((line) => `  ${line}`),
            '    "b::Vec\\u003c\\u0026\\u0027a T\\u003e\\u003d::1#0": {',
            '      "bodyHash": "abc",',
            '      "updatedAtEpochSec": 7',
            '    }',
            '  }',
            '}',
            '',
        ].join('\n'),
    );
    assert.equal(serializeHashes(new Map()), '{\n  "version": 2,\n  "verified": {}\n}\n');
});

test('hashFile: skips malformed entries and rejects other files', () => {
    const json = '{"version":2,"verified":{"a":{"bodyHash":"1"},"b":{"bodyHash":" "},"c":3,"d":{"updatedAtEpochSec":1}}}';
    assert.deepEqual(deserializeHashes(json), new Map([['a', { bodyHash: '1', updatedAtEpochSec: 0 }]]));
    assert.deepEqual(deserializeHashes('{}'), new Map());
    assert.equal(deserializeHashes('<<<<<<< HEAD\n{}'), undefined);
    assert.equal(deserializeHashes('[]'), undefined);
});

test('hashFile: entries of older versions count as not recorded, and newer files are not understood', () => {
    const entries = '{"a":{"bodyHash":"1"}}';
    assert.deepEqual(deserializeHashes(`{"version":1,"entries":${entries}}`), new Map());
    assert.deepEqual(deserializeHashes(`{"version":1,"verified":${entries}}`), new Map());
    assert.equal(deserializeHashes(`{"version":3,"verified":${entries}}`), undefined);
    // Version 1 read these regardless of the version
    assert.equal('entries' in JSON.parse(serializeHashes(new Map())), false);
});

/** Creates a store in a new workspace folder. */
function setUp(context: TestContext): { readonly path: string; readonly store: HashStore; readonly warnings: string[] } {
    const folder = mkdtempSync(join(tmpdir(), 'semantic-hashes-'));
    context.after(() => rmSync(folder, { recursive: true, force: true }));
    const path = join(folder, '.vscode', HASH_FILE_NAME);
    const warnings: string[] = [];
    return { path, store: new HashStore(path, (message) => warnings.push(message)), warnings };
}

test('hashStore: creates the file only when there is something to store', (context) => {
    const { path, store } = setUp(context);
    assert.equal(store.verifiedHash(KEY), undefined);
    store.flush();
    assert.equal(existsSync(dirname(path)), false);

    store.record(KEY, 'one');
    assert.equal(store.verifiedHash(KEY), 'one');
    store.flush();
    assert.deepEqual([...(deserializeHashes(readFileSync(path, 'utf8')) ?? [])].map(([key, { bodyHash }]) => [key, bodyHash]), [[KEY, 'one']]);
    assert.deepEqual(readdirSync(dirname(path)), [HASH_FILE_NAME], 'no temporary file is left behind');
    assert.equal(new HashStore(path, assert.fail).verifiedHash(KEY), 'one');
});

test('hashStore: lists and forgets entries of a file', (context) => {
    const { path, store } = setUp(context);
    store.record('a.rs::f::1#0', 'one');
    store.record('a.rs::f::1#1', 'two');
    store.record('a.rs2::f::1#0', 'three');
    assert.deepEqual([...store.verifiedHashes('a.rs')], [['a.rs::f::1#0', 'one'], ['a.rs::f::1#1', 'two']]);
    store.flush();
    store.record('a.rs::f::1#0', undefined);
    store.record('a.rs::g::1#0', undefined);
    assert.deepEqual([...store.verifiedHashes('a.rs')], [['a.rs::f::1#1', 'two']]);
    store.flush();
    assert.deepEqual([...(deserializeHashes(readFileSync(path, 'utf8')) ?? new Map()).keys()], ['a.rs2::f::1#0', 'a.rs::f::1#1']);
});

test('hashStore: writes shortly after an entry was recorded', async (context) => {
    const { path, store } = setUp(context);
    store.record(KEY, 'one');
    assert.equal(existsSync(path), false);
    await new Promise((resolve) => setTimeout(resolve, 700));
    assert.equal(existsSync(path), true);
});

test('hashStore: merges with entries written by others', (context) => {
    const { path, store } = setUp(context);
    store.record(KEY, 'one');
    store.flush();
    writeFileSync(path, serializeHashes(new Map([[OTHER_KEY, { bodyHash: 'theirs', updatedAtEpochSec: 5 }]])));
    store.record(KEY, 'two');
    store.flush();
    const entries = deserializeHashes(readFileSync(path, 'utf8'));
    assert.deepEqual(entries?.get(OTHER_KEY), { bodyHash: 'theirs', updatedAtEpochSec: 5 });
    assert.equal(entries?.get(KEY)?.bodyHash, 'two');
});

test('hashStore: notices changes made right after its own', (context) => {
    const { path, store } = setUp(context);
    const theirs = serializeHashes(new Map([[OTHER_KEY, { bodyHash: 'theirs', updatedAtEpochSec: 5 }]]));
    const { renameSync } = fs;
    context.mock.method(fs, 'renameSync', (from: string, to: string) => {
        renameSync(from, to);
        writeFileSync(path, theirs);
    });
    syncBuiltinESMExports();
    store.record(KEY, 'one');
    store.flush();
    context.mock.restoreAll();
    syncBuiltinESMExports();
    assert.equal(store.refresh(), true);
    assert.equal(store.verifiedHash(OTHER_KEY), 'theirs');
});

test('hashStore: notices changes made by others', (context) => {
    const { path, store } = setUp(context);
    assert.equal(store.refresh(), false);
    mkdirSync(dirname(path));
    writeFileSync(path, serializeHashes(new Map([[KEY, { bodyHash: 'theirs', updatedAtEpochSec: 5 }]])));
    assert.equal(store.refresh(), true);
    assert.equal(store.refresh(), false);
    assert.equal(store.verifiedHash(KEY), 'theirs');
    rmSync(path);
    assert.equal(store.refresh(), true);
    assert.equal(store.verifiedHash(KEY), undefined);
});

test('hashStore: never overwrites a file it does not understand', (context) => {
    const { path, store, warnings } = setUp(context);
    mkdirSync(dirname(path));
    writeFileSync(path, '<<<<<<< HEAD');
    store.record(KEY, 'one');
    store.flush();
    assert.equal(readFileSync(path, 'utf8'), '<<<<<<< HEAD');
    assert.equal(store.verifiedHash(KEY), 'one');
    assert.equal(warnings.length, 1);

    writeFileSync(path, serializeHashes(new Map()));
    store.flush();
    assert.equal(deserializeHashes(readFileSync(path, 'utf8'))?.get(KEY)?.bodyHash, 'one');
});

test('hashStore: replaces a file of an older version', (context) => {
    const { path, store, warnings } = setUp(context);
    mkdirSync(dirname(path));
    const old = '{"version":1,"entries":{"a":{"bodyHash":"1","updatedAtEpochSec":5}}}';
    writeFileSync(path, old);
    store.flush();
    assert.equal(store.verifiedHash('a'), undefined);
    assert.equal(readFileSync(path, 'utf8'), old, 'nothing was recorded');
    store.record(KEY, 'one');
    store.flush();
    assert.deepEqual([...(deserializeHashes(readFileSync(path, 'utf8')) ?? new Map()).keys()], [KEY]);
    assert.deepEqual(warnings, []);
});

test('hashStore: never overwrites a file of a newer version', (context) => {
    const { path, store, warnings } = setUp(context);
    mkdirSync(dirname(path));
    const newer = '{"version":3,"verified":{}}';
    writeFileSync(path, newer);
    store.record(KEY, 'one');
    store.flush();
    assert.equal(readFileSync(path, 'utf8'), newer);
    assert.match(warnings.join(), /newer version/);
});

test('hashStore: reports failures and keeps the entries', (context) => {
    const { path, store, warnings } = setUp(context);
    rmSync(dirname(dirname(path)), { recursive: true });
    store.record(KEY, 'one');
    store.flush();
    assert.match(warnings.join(), /^Cannot write/);
    assert.equal(existsSync(dirname(path)), false, 'a deleted workspace folder must not come back');
    assert.equal(store.verifiedHash(KEY), 'one');
});

/** The hashes `store` knows for `keys`. */
const hashesOf = (store: HashStore, ...keys: readonly string[]) => keys.map((key) => store.verifiedHash(key));

test('hashStore: entries follow renamed files and directories', (context) => {
    const { path, store } = setUp(context);
    store.record('src/a.rs::f::1#0', 'one');
    store.record('src/a.rs::f::1#1', 'two');
    store.record('src/a.rs2::f::1#0', 'three');
    store.record('b.rs::f::1#0', 'replaced');
    store.record('b.rs::g::1#0', 'replaced');
    store.flush();
    const [moved, replaced] = [{ time: 5, text: 'one' }, { time: 6, text: 'two' }];
    store.knownDescriptions.set('src/a.rs::h::1#0', moved).set('b.rs::i::1#0', replaced);
    store.moveTo(store, 'src/a.rs', 'b.rs');
    assert.deepEqual([...store.knownDescriptions], [['b.rs::h::1#0', moved]]);
    store.forgetKnown('b.rs');
    assert.equal(store.knownDescriptions.size, 0);
    assert.deepEqual(hashesOf(store, 'src/a.rs::f::1#0', 'b.rs::f::1#0', 'b.rs::f::1#1', 'b.rs::g::1#0', 'src/a.rs2::f::1#0'), [undefined, 'one', 'two', undefined, 'three']);
    store.moveTo(store, 'src', 'lib/x');
    store.flush();
    assert.deepEqual([...(deserializeHashes(readFileSync(path, 'utf8')) ?? new Map()).keys()], ['b.rs::f::1#0', 'b.rs::f::1#1', 'lib/x/a.rs2::f::1#0']);
});

test('hashStore: renaming files nothing is known about writes nothing', (context) => {
    const { path, store } = setUp(context);
    store.moveTo(store, 'a.rs', 'b.rs');
    store.flush();
    assert.equal(existsSync(path), false);
});

test('hashStore: renames also apply to what others have written in the meantime', (context) => {
    const { path, store } = setUp(context);
    const entries = serializeHashes(new Map([['a.rs::f::1#0', { bodyHash: 'theirs', updatedAtEpochSec: 5 }]]));
    mkdirSync(dirname(path));
    writeFileSync(path, `<<<<<<< HEAD\n${entries}`);
    store.refresh();
    store.moveTo(store, 'a.rs', 'b.rs');
    store.record('b.rs::g::1#0', 'mine');
    store.moveTo(store, 'b.rs', 'c.rs');
    store.flush();
    writeFileSync(path, entries);
    store.refresh();
    assert.deepEqual(hashesOf(store, 'a.rs::f::1#0', 'c.rs::f::1#0', 'c.rs::g::1#0'), [undefined, 'theirs', 'mine']);
    store.flush();
    assert.deepEqual([...(deserializeHashes(readFileSync(path, 'utf8')) ?? new Map()).keys()], ['c.rs::f::1#0', 'c.rs::g::1#0']);
});

test('hashStore: entries follow files moved to another workspace folder', (context) => {
    const { store } = setUp(context);
    const { store: other } = setUp(context);
    store.record('a.rs::f::1#0', 'one');
    other.record('src/b.rs::g::1#0', 'replaced');
    store.moveTo(other, 'a.rs', 'src/b.rs');
    [store, other].forEach((each) => each.flush());
    assert.deepEqual(hashesOf(store, 'a.rs::f::1#0'), [undefined]);
    assert.deepEqual(hashesOf(other, 'src/b.rs::f::1#0', 'src/b.rs::g::1#0'), ['one', undefined]);
});
