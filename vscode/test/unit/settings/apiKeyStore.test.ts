import assert from 'node:assert/strict';
import { test } from 'node:test';
import type * as vscode from 'vscode';
import { ApiKeyStore, originOf } from '../../../src/settings/apiKeyStore.ts';

const OPENAI = 'https://api.openai.com/v1';
const SECRET = 'semanticUnderstanding.apiKeys';

/** The secret storage shared by several windows. */
class FakeSecrets implements vscode.SecretStorage {
    readonly values = new Map<string, string>();
    readonly #listeners = new Set<(event: vscode.SecretStorageChangeEvent) => void>();
    reads = 0;
    isLocked = false;

    readonly onDidChange: vscode.Event<vscode.SecretStorageChangeEvent> = (listener) => {
        this.#listeners.add(listener);
        return { dispose: () => this.#listeners.delete(listener) };
    };

    async get(key: string): Promise<string | undefined> {
        this.reads++;
        if (this.isLocked) {
            throw new Error('The keychain is locked');
        }
        return this.values.get(key);
    }

    async store(key: string, value: string): Promise<void> {
        this.values.set(key, value);
        this.#listeners.forEach((listener) => listener({ key }));
    }

    async delete(key: string): Promise<void> {
        this.values.delete(key);
        this.#listeners.forEach((listener) => listener({ key }));
    }
}

function storeWith(secrets: FakeSecrets): { readonly store: ApiKeyStore; readonly changes: () => number; readonly errors: string[] } {
    let changes = 0;
    const errors: string[] = [];
    const store = new ApiKeyStore(secrets, { onChange: () => changes++, onError: (message) => errors.push(message) });
    return { store, changes: () => changes, errors };
}

test('api keys: belong to the origin of the endpoint', async () => {
    const { store } = storeWith(new FakeSecrets());
    await store.set(OPENAI, ' key ');
    assert.equal(await store.get('https://api.openai.com/v2/other'), 'key');
    for (const other of ['https://api.openai.com.evil.example/v1', 'http://api.openai.com/v1', 'https://api.openai.com:8443/v1', 'https://user@evil.example/', '', 'nonsense']) {
        assert.equal(await store.get(other), undefined, other);
        assert.equal(store.has(other), false, other);
    }
    assert.equal(originOf('http://localhost:11434/v1'), 'http://localhost:11434');
    await assert.rejects(store.set('nonsense', 'key'), /valid Base URL/);
});

test('api keys: their presence is known synchronously once loaded', async () => {
    const secrets = new FakeSecrets();
    secrets.values.set(SECRET, JSON.stringify({ 'https://api.openai.com': 'key' }));
    const { store, changes } = storeWith(secrets);
    assert.equal(store.has(OPENAI), false);
    assert.equal(secrets.reads, 0, 'the keychain is not opened before a key is needed');
    await Promise.all([store.load(), store.load()]);
    assert.equal(store.has(OPENAI), true);
    assert.equal(changes(), 1);
    assert.equal(secrets.reads, 1);
});

test('api keys: windows notice changes made by others and keep their keys', async () => {
    const secrets = new FakeSecrets();
    const first = storeWith(secrets);
    const second = storeWith(secrets);
    await first.store.load();
    await second.store.load();
    await first.store.set(OPENAI, 'a');
    await second.store.set('https://api.anthropic.com', 'b');
    for (const { store } of [first, second]) {
        assert.deepEqual(await store.origins(), ['https://api.anthropic.com', 'https://api.openai.com']);
        assert.equal(store.has(OPENAI), true);
    }
    await first.store.delete(['https://api.openai.com']);
    assert.equal(await second.store.get(OPENAI), undefined);
    await first.store.delete(await first.store.origins());
    assert.equal(secrets.values.size, 0, 'nothing is left behind');
});

test('api keys: a locked keychain is reported and never overwritten', async () => {
    const secrets = new FakeSecrets();
    secrets.values.set(SECRET, JSON.stringify({ 'https://api.openai.com': 'key' }));
    secrets.isLocked = true;
    const { store, errors } = storeWith(secrets);
    await store.load();
    assert.equal(store.has(OPENAI), false);
    await assert.rejects(store.get(OPENAI), /could not be read/);
    assert.equal(errors.length, 2);
    await assert.rejects(store.set('https://api.anthropic.com', 'other'), /locked/);
    secrets.isLocked = false;
    assert.equal(await store.get(OPENAI), 'key', 'it is tried again');
});

test('api keys: ignores damaged secrets', async () => {
    for (const secret of ['{', '[]', 'null', '"key"', '{"https://api.openai.com": 1}']) {
        const secrets = new FakeSecrets();
        secrets.values.set(SECRET, secret);
        const { store } = storeWith(secrets);
        assert.equal(await store.get(OPENAI), undefined, secret);
    }
});
