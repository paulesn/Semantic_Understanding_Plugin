import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { Memento, Uri } from 'vscode';
import { EnabledFiles } from '../../src/split/enabledFiles.ts';

const uri = (value: string): Uri => ({ toString: () => value }) as Uri;

/** State of a workspace that outlives a session. */
function createState(): Memento {
    const values = new Map<string, unknown>();
    return {
        keys: () => [...values.keys()],
        get: <T>(key: string, fallback?: T) => (values.get(key) as T | undefined) ?? fallback,
        update: async (key: string, value: unknown) => void values.set(key, value),
    } as Memento;
}

test('splitEnabledFiles: remembers files across sessions', () => {
    const state = createState();
    const files = new EnabledFiles(state);
    const file = uri('file:///src/main.rs');
    assert.ok(!files.has(file));
    files.set(file, true);
    files.set(uri('untitled:Untitled-1'), true);
    assert.ok(files.has(uri('untitled:Untitled-1')));

    const nextSession = new EnabledFiles(state);
    assert.ok(nextSession.has(file));
    assert.ok(!nextSession.has(uri('untitled:Untitled-1')), 'the name will belong to another file');
    nextSession.set(file, false);
    assert.ok(!new EnabledFiles(state).has(file));
});

test('splitEnabledFiles: follows renamed files and folders', () => {
    const files = new EnabledFiles(createState());
    ['file:///a/one.rs', 'file:///a/b/two.rs', 'file:///ab/three.rs'].forEach((value) => files.set(uri(value), true));
    files.rename(uri('file:///a'), uri('file:///c'));
    files.rename(uri('file:///ab/three.rs'), uri('file:///ab/3.rs'));
    const known = ['file:///c/one.rs', 'file:///c/b/two.rs', 'file:///ab/3.rs'];
    known.forEach((value) => assert.ok(files.has(uri(value)), value));
    ['file:///a/one.rs', 'file:///ab/three.rs'].forEach((value) => assert.ok(!files.has(uri(value)), value));
});

test('splitEnabledFiles: does not count what is known about an overwritten file', () => {
    const files = new EnabledFiles(createState());
    const [file, other] = [uri('file:///a.rs'), uri('file:///b.rs')];
    files.set(other, true);
    files.rename(file, other);
    assert.ok(!files.has(other));

    files.set(file, true);
    files.set(other, true);
    files.rename(file, other);
    assert.ok(files.has(other) && !files.has(file));
});
