import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { Memento } from 'vscode';
import { type Draft, DraftStore } from '../../src/split/draftStore.ts';

/** State of a workspace that outlives a session, and the number of changes to it. */
function createState(): { readonly state: Memento; readonly updates: unknown[] } {
    const updates: unknown[] = [];
    const get = (_key: string, fallback: unknown): unknown => updates.at(-1) ?? fallback;
    return { state: { get, update: async (_key: string, value: unknown) => void updates.push(value) } as unknown as Memento, updates };
}

const draft = (text: string): Draft => ({ uri: 'file:///src/main.rs', line: 4, text });

test('splitDraftStore: remembers what was being typed when the session ended', () => {
    const { state } = createState();
    const drafts = new DraftStore(state);
    drafts.setCurrent(draft('a'));
    drafts.setCurrent(draft('ab'));
    assert.deepEqual(drafts.leftOver, []);
    assert.deepEqual(new DraftStore(state).leftOver, [draft('ab')]);
});

test('splitDraftStore: forgets what was discarded', () => {
    const { state, updates } = createState();
    const drafts = new DraftStore(state);
    drafts.setCurrent(undefined);
    assert.equal(updates.length, 0, 'nothing has changed');
    drafts.setCurrent(draft('a'));
    drafts.setCurrent(undefined);
    assert.deepEqual(new DraftStore(state).leftOver, []);
});

test('splitDraftStore: forgets what was saved once VS Code cannot be closing any more', ({ mock }) => {
    mock.timers.enable({ apis: ['setTimeout'] });
    const { state } = createState();
    const drafts = new DraftStore(state);
    drafts.setCurrent(draft('first'));
    drafts.release();
    drafts.release();
    mock.timers.tick(3000);
    drafts.setCurrent(draft('second'));
    assert.deepEqual(new DraftStore(state).leftOver, [draft('first'), draft('second')]);
    mock.timers.tick(3000);
    assert.deepEqual(new DraftStore(state).leftOver, [draft('second')]);
    drafts.release();
    drafts.dispose();
    mock.timers.tick(10_000);
    assert.deepEqual(new DraftStore(state).leftOver, [draft('second')], 'the end of the session comes first');
});

test('splitDraftStore: keeps what earlier sessions left behind until the user has seen it', () => {
    const { state } = createState();
    new DraftStore(state).setCurrent(draft('first'));
    const drafts = new DraftStore(state);
    drafts.setCurrent(draft('second'));
    drafts.setCurrent(undefined);
    drafts.setCurrent(draft('third'));
    const [first] = drafts.leftOver;
    assert.ok(first);
    assert.deepEqual(new DraftStore(state).leftOver, [draft('first'), draft('third')]);
    drafts.dismiss(first);
    assert.deepEqual(new DraftStore(state).leftOver, [draft('third')]);
});
