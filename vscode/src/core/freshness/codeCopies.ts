import { mkdir, readdir, readFile, rename, rm, stat, writeFile } from 'node:fs/promises';
import { join } from 'node:path';
import type { CommentSyntax } from '../lang/commentSyntax.ts';
import { linesHash, summaryHashOf } from './hasher.ts';

const MAX_COPIES = 500;
const MAX_SIZE = 100_000;

/** Code that a description was verified against. */
export interface VerifiedCode {
    /** Identity key of the block, or `undefined` if the block was not found yet. */
    readonly key: string | undefined;
    /** Hash of the code. */
    readonly bodyHash: string;
    /** Lines of the block. */
    readonly lines: readonly string[];
}

/**
 * Copies of the code that descriptions were verified against, as code that was never committed is lost with the first edit.
 *
 * Each file is named after the description and the code, so that there is nothing to keep in step with the files of the user. The
 * code alone would not do: blocks with the same code have different comments. The copies are only of use on this computer. They
 * must not be stored in the workspace, where they would be committed.
 */
export class CodeCopies {
    readonly #directory: string;
    /** The last access, as reading has to wait for what is being written. */
    #last: Promise<unknown> = Promise.resolve();

    /** @param directory Where to keep the files. Created when there is something to be kept. */
    constructor(directory: string) {
        this.#directory = directory;
    }

    /** Keeps the code of blocks. The oldest files are deleted if there are too many. */
    save(blocks: readonly VerifiedCode[]): Promise<void> {
        return this.#enqueue(async () => {
            const files = blocks.map(({ key, bodyHash, lines }) => ({ name: nameOf(key, bodyHash), text: lines.join('\n') }));
            const accepted = files.filter(({ text }) => text.length <= MAX_SIZE);
            if (accepted.length === 0) {
                return;
            }
            await mkdir(this.#directory, { recursive: true });
            for (const { name, text } of accepted) {
                // Nobody ever sees half of a file, not even after a crash
                const temporary = join(this.#directory, `${name}.${process.pid}.tmp`);
                await writeFile(temporary, text);
                await rename(temporary, join(this.#directory, name));
            }
            await this.#deleteOldest();
        });
    }

    /**
     * Returns the lines of the block with the given identity `key` when its code was the one hashed to `bodyHash`, or `undefined`
     * if there is no copy. The description may have had another wording then.
     */
    read(key: string, bodyHash: string, syntax: CommentSyntax): Promise<readonly string[] | undefined> {
        return this.#enqueue(async () => {
            const names = await readdir(this.#directory).catch((): string[] => []);
            const exact = nameOf(key, bodyHash);
            const candidates = names.filter((name) => name.endsWith(nameOf(undefined, bodyHash))).sort((a, b) => Number(b === exact) - Number(a === exact));
            for (const name of candidates) {
                const text = await readFile(join(this.#directory, name), 'utf8').catch(() => undefined);
                const lines = text?.split('\n') ?? [];
                // The file may be damaged or from a version that computed other hashes
                if (linesHash(lines, { start: 0, end: lines.length - 1 }, syntax) === bodyHash) {
                    return lines;
                }
            }
            return undefined;
        });
    }

    #enqueue<T>(access: () => Promise<T>): Promise<T> {
        const result = this.#last.then(access);
        this.#last = result.catch(() => undefined);
        return result;
    }

    async #deleteOldest(): Promise<void> {
        const names = await readdir(this.#directory);
        if (names.length <= MAX_COPIES) {
            return;
        }
        const files = await Promise.all(
            names.map(async (name) => {
                const path = join(this.#directory, name);
                return { path, time: (await stat(path)).mtimeMs };
            }),
        );
        const oldest = files.sort((a, b) => a.time - b.time).slice(0, -MAX_COPIES);
        await Promise.all(oldest.map(({ path }) => rm(path, { force: true })));
    }
}

function nameOf(key: string | undefined, bodyHash: string): string {
    return `${key === undefined ? '' : summaryHashOf(key)}-${bodyHash}.txt`;
}
