import type * as vscode from 'vscode';
import { parseHttpUrl } from '../core/llm/presets.ts';

/** Name of the secret holding all keys, so that they can be listed and changed together. */
const SECRET_NAME = 'semanticUnderstanding.apiKeys';

/** Told about what happens in an `ApiKeyStore`. Neither function ever receives a key. */
export interface ApiKeyStoreListener {
    /** Other keys are known than before, for example because another window changed them. */
    onChange(): void;
    onError(message: string, error: unknown): void;
}

/**
 * API keys in the secret storage of VS Code, which are never written to settings, files, or logs.
 *
 * Every key belongs to the origin (scheme, host, and port) of the endpoint it was entered for. Pointing the Base URL to
 * another server therefore never sends the key of the previous one there.
 */
export class ApiKeyStore implements vscode.Disposable {
    readonly #secrets: vscode.SecretStorage;
    readonly #listener: ApiKeyStoreListener;
    readonly #subscription: vscode.Disposable;
    /** Keys by origin; missing until they have been read. */
    #keys: ReadonlyMap<string, string> | undefined;
    /** Accesses to the secret storage happen one after another, because changing a key means rewriting all of them. */
    #last: Promise<unknown> = Promise.resolve();

    constructor(secrets: vscode.SecretStorage, listener: ApiKeyStoreListener) {
        this.#secrets = secrets;
        this.#listener = listener;
        this.#subscription = secrets.onDidChange(({ key }) => {
            // As long as nobody has asked for a key, there is no reason to bother the keychain of the system
            if (key === SECRET_NAME && this.#keys !== undefined) {
                void this.#enqueue(() => this.#read()).catch((error: unknown) => this.#reportUnreadable(error));
            }
        });
    }

    dispose(): void {
        this.#subscription.dispose();
    }

    /** Whether there is a key for the endpoint, as far as known: always `false` before the first `load`. */
    has(baseUrl: string): boolean {
        return this.#keys?.has(originOf(baseUrl) ?? '') === true;
    }

    /** Makes sure the keys have been read. Never rejects. */
    async load(): Promise<void> {
        await this.#loaded().catch((error: unknown) => this.#reportUnreadable(error));
    }

    /** The key for the endpoint. Rejects with a message for the user if the secret storage does not work. */
    async get(baseUrl: string): Promise<string | undefined> {
        return (await this.#loadedOrExplained()).get(originOf(baseUrl) ?? '');
    }

    /** Stores the key for the endpoint, replacing the previous one. Rejects if that is not possible. */
    async set(baseUrl: string, apiKey: string): Promise<void> {
        const origin = originOf(baseUrl);
        if (origin === undefined) {
            throw new Error('An API key can only be stored for a valid Base URL.');
        }
        await this.#change((keys) => keys.set(origin, apiKey.trim()));
    }

    /** Origins of all endpoints with a key, in alphabetical order. Rejects like `get`. */
    async origins(): Promise<readonly string[]> {
        return [...(await this.#loadedOrExplained()).keys()].sort();
    }

    /** Forgets the keys of the given origins. */
    async delete(origins: readonly string[]): Promise<void> {
        await this.#change((keys) => origins.forEach((origin) => keys.delete(origin)));
    }

    #loaded(): Promise<ReadonlyMap<string, string>> {
        return this.#enqueue(async () => this.#keys ?? (await this.#read()));
    }

    async #loadedOrExplained(): Promise<ReadonlyMap<string, string>> {
        try {
            return await this.#loaded();
        } catch (error) {
            this.#reportUnreadable(error);
            throw new Error('The API keys could not be read from the secret storage.', { cause: error });
        }
    }

    #change(change: (keys: Map<string, string>) => void): Promise<void> {
        return this.#enqueue(async () => {
            // Another window may have stored a key just now. If reading fails, nothing may be written either: it would
            // replace the keys that could not be read
            const keys = new Map(await this.#read());
            change(keys);
            await (keys.size === 0 ? this.#secrets.delete(SECRET_NAME) : this.#secrets.store(SECRET_NAME, JSON.stringify(Object.fromEntries(keys))));
            this.#remember(keys);
        });
    }

    async #read(): Promise<ReadonlyMap<string, string>> {
        const keys = parseKeys(await this.#secrets.get(SECRET_NAME));
        this.#remember(keys);
        return keys;
    }

    #remember(keys: ReadonlyMap<string, string>): void {
        const previous = this.#keys ?? new Map<string, string>();
        this.#keys = keys;
        if (previous.size !== keys.size || [...keys].some(([origin, key]) => previous.get(origin) !== key)) {
            this.#listener.onChange();
        }
    }

    #reportUnreadable(error: unknown): void {
        this.#listener.onError('The secret storage could not be read.', error);
    }

    #enqueue<T>(task: () => Promise<T>): Promise<T> {
        const result = this.#last.then(task);
        this.#last = result.catch(() => undefined);
        return result;
    }
}

/** Scheme, host, and port of an endpoint, or `undefined` if the URL is not valid. */
export function originOf(baseUrl: string): string | undefined {
    return parseHttpUrl(baseUrl)?.origin;
}

function parseKeys(secret: string | undefined): ReadonlyMap<string, string> {
    let root: unknown;
    try {
        root = JSON.parse(secret ?? '{}');
    } catch {
        root = undefined;
    }
    const entries = typeof root === 'object' && root !== null ? Object.entries(root) : [];
    return new Map(entries.filter((entry): entry is [string, string] => typeof entry[1] === 'string' && entry[1] !== ''));
}
