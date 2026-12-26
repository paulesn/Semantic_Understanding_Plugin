import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { dirname } from 'node:path';
import type { KnownDescription } from './evaluate.ts';
import { deserializeHashes, serializeHashes, type StoredHash } from './hashFile.ts';
import { pathOfKey } from './hasher.ts';
import { isWithin } from './renames.ts';

const WRITE_DELAY_MS = 500;

/** Modifies the entries and returns whether that had an effect. */
type Change = (entries: Map<string, StoredHash>) => boolean;

/**
 * Verified code hashes of one workspace folder, persisted in a `semantic-hashes.json`.
 *
 * The file may be under version control and be changed by others at any time. It is therefore merged with the current
 * content on disk whenever new entries are written, and it is not created before there is something to write. The file is
 * small, so it is accessed synchronously, which rules out interleaved writes and works while VS Code shuts down.
 */
export class HashStore {
    readonly path: string;
    /** What `evaluateFreshness` found out about descriptions, by their code. It is not persisted. */
    readonly knownDescriptions = new Map<string, KnownDescription>();
    readonly #warn: (message: string) => void;
    /** Content of the file with the unwritten changes. */
    #entries = new Map<string, StoredHash>();
    /** Changes since the last write, to be repeated if someone else changes the file. */
    #unwritten: Change[] = [];
    /** Identifies the version of the file that `#entries` was read from; `undefined` when there is none. */
    #version: string | undefined;
    /** Whether the file has a content that must not be overwritten because it cannot be understood. */
    #isUnreadable = false;
    #timer: NodeJS.Timeout | undefined;

    /** @param warn Receives a message when the file cannot be read or written. */
    constructor(path: string, warn: (message: string) => void) {
        this.path = path;
        this.#warn = warn;
        this.refresh();
    }

    /** Reads the file again if it was changed by someone else, and returns whether it was. */
    refresh(): boolean {
        const version = this.#versionOnDisk();
        if (version === this.#version) {
            return false;
        }
        this.#version = version;
        this.#isUnreadable = false;
        this.#entries = new Map();
        if (version !== undefined) {
            try {
                this.#entries = this.#read();
            } catch (error) {
                this.#isUnreadable = true;
                this.#warn(`${this.path} is ignored until it is repaired or deleted: ${messageOf(error)}`);
            }
        }
        const changes = this.#unwritten;
        this.#unwritten = [];
        changes.forEach((change) => this.#apply(change));
        return true;
    }

    #read(): Map<string, StoredHash> {
        const entries = deserializeHashes(readFileSync(this.path, 'utf8'));
        if (entries === undefined) {
            throw new Error('It is not valid JSON or from a newer version.');
        }
        return entries;
    }

    /** Whether there is a file whose content is not known because it cannot be understood. */
    get isUnreadable(): boolean {
        return this.#isUnreadable;
    }

    /** Code hash against which the description with the given identity key was last verified. */
    verifiedHash(key: string): string | undefined {
        return this.#entries.get(key)?.bodyHash;
    }

    /** What is recorded about the description with the given identity key. */
    entry(key: string): StoredHash | undefined {
        return this.#entries.get(key);
    }

    /** All verified code hashes in the file at the relative `path` by identity key. */
    verifiedHashes(path: string): ReadonlyMap<string, string> {
        const isInFile = ([key]: readonly [string, unknown]): boolean => key.startsWith(`${path}::`);
        return new Map([...this.#entries].filter(isInFile).map(([key, { bodyHash }]) => [key, bodyHash]));
    }

    /**
     * Remembers that the description with the given identity key matches the code hashed to `bodyHash`, or forgets which code
     * it matches if that is `undefined`.
     */
    record(key: string, bodyHash: string | undefined): void {
        if (this.verifiedHash(key) === bodyHash) {
            return;
        }
        const entry = bodyHash === undefined ? undefined : { bodyHash, updatedAtEpochSec: Math.floor(Date.now() / 1000) };
        this.#apply((entries) => {
            const isNew = entries.get(key)?.bodyHash !== bodyHash;
            if (entry === undefined) {
                entries.delete(key);
            } else if (isNew) {
                entries.set(key, entry);
            }
            return isNew;
        });
        this.#writeLater();
    }

    /**
     * Moves what is known about the file or directory `from` to the path `to` in `target`, which may be this store. It
     * replaces what is known about files that were there before.
     */
    moveTo(target: HashStore, from: string, to: string): void {
        let moved: ReadonlyMap<string, StoredHash> = new Map();
        const take: Change = (entries) => (moved = takeEntries(entries, from)).size > 0;
        const put: Change = (entries) => putEntries(entries, to, moved);
        if (target === this) {
            this.#apply((entries) => {
                take(entries);
                return put(entries);
            });
        } else {
            this.#apply(take);
            target.#apply(put);
            target.#writeLater();
        }
        this.#writeLater();
        putEntries(target.knownDescriptions, to, takeEntries(this.knownDescriptions, from));
    }

    /** Forgets `knownDescriptions` in the file or directory at `path` because it was created or deleted. */
    forgetKnown(path: string): void {
        takeEntries(this.knownDescriptions, path);
    }

    #apply(change: Change): void {
        // Whether it has an effect on a content that is unknown for now will only turn out later
        if (change(this.#entries) || this.#isUnreadable) {
            this.#unwritten.push(change);
        }
    }

    #writeLater(): void {
        this.#timer ??= setTimeout(() => this.flush(), WRITE_DELAY_MS);
    }

    /** Writes changes now instead of shortly after they were made. */
    flush(): void {
        clearTimeout(this.#timer);
        this.#timer = undefined;
        this.refresh();
        if (this.#unwritten.length === 0 || this.#isUnreadable) {
            return;
        }
        try {
            this.#version = this.#replaceFile(serializeHashes(this.#entries));
        } catch (error) {
            this.#warn(`Cannot write ${this.path}: ${messageOf(error)}`);
            return;
        }
        this.#unwritten = [];
    }

    /**
     * Replaces the file atomically, so that neither a crash nor a concurrent reader ever sees half of it, and returns its
     * new version.
     */
    #replaceFile(content: string): string | undefined {
        const directory = dirname(this.path);
        if (!existsSync(directory)) {
            // Not recursive: a workspace folder deleted in the meantime must not come back
            mkdirSync(directory);
        }
        const temporary = `${this.path}.${process.pid}.tmp`;
        try {
            writeFileSync(temporary, content);
            // Determined before renaming, as someone else may replace the file right after that
            const version = this.#versionOnDisk(temporary);
            renameSync(temporary, this.path);
            return version;
        } catch {
            // Windows refuses to replace a file that another program has open
            rmSync(temporary, { force: true });
            writeFileSync(this.path, content);
            return this.#versionOnDisk();
        }
    }

    #versionOnDisk(path = this.path): string | undefined {
        try {
            const { ino, mtimeMs, size } = statSync(path);
            return `${ino} ${mtimeMs} ${size}`;
        } catch {
            return undefined;
        }
    }
}

/** Removes the entries of `path`, a file or directory, and returns them by the rest of their key. */
function takeEntries<T>(entries: Map<string, T>, path: string): ReadonlyMap<string, T> {
    const taken = [...entries].filter(([key]) => isWithin(pathOfKey(key), path));
    taken.forEach(([key]) => entries.delete(key));
    return new Map(taken.map(([key, entry]) => [key.slice(path.length), entry]));
}

/** Replaces the entries of `path` with those returned by `takeEntries`, and returns whether there were any. */
function putEntries<T>(entries: Map<string, T>, path: string, taken: ReadonlyMap<string, T>): boolean {
    const replaced = takeEntries(entries, path);
    taken.forEach((entry, rest) => entries.set(path + rest, entry));
    return taken.size + replaced.size > 0;
}

function messageOf(error: unknown): string {
    return error instanceof Error ? error.message : String(error);
}
