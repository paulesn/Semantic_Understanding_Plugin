import { spawn } from 'node:child_process';
import { existsSync, statSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { type LineTimestamps, parsePorcelainTimestamps } from './blame.ts';

const TIMEOUT_MS = 8000;

/**
 * Errors for files outside of repositories, untracked ones, and those in repositories without a commit. All others, such as
 * a missing `blame.ignoreRevsFile`, say nothing about the file.
 */
const NO_HISTORY = /^fatal: (?:not a git repository \(or any |no such path .* in HEAD|no such ref: HEAD)/m;

/**
 * Determines when each line of a file was last changed. `content` is its current content, which may not be saved yet, in
 * the encoding of the file. `formerPaths` are those the file had before it was renamed, which git may not know about.
 *
 * Resolves to an empty map for files without a history: untracked ones, or because there is no repository. Resolves to
 * `undefined` when nothing is known about the history because git was not found, was aborted, took too long, or failed.
 */
export async function blameLines(
    filePath: string,
    content: string | Uint8Array,
    signal: AbortSignal,
    formerPaths: readonly string[] = [],
): Promise<LineTimestamps | undefined> {
    let result = await blamePath(filePath, content, signal);
    for (const path of formerPaths) {
        const candidate = result && (await blamePath(path, content, signal));
        if (result === undefined || candidate === undefined) {
            return undefined;
        }
        // The history at each of the paths may be that of another file
        if (countCommitted(candidate) > countCommitted(result)) {
            result = candidate;
        }
    }
    return result;
}

function countCommitted(timestamps: LineTimestamps): number {
    return [...timestamps.values()].filter(Number.isFinite).length;
}

/** Compares `content` with the history of the file at `path`, which does not have to exist anymore. */
function blamePath(path: string, content: string | Uint8Array, signal: AbortSignal): Promise<LineTimestamps | undefined> {
    const directory = parentsOf(path).find(isDirectory) ?? dirname(path);
    return new Promise((resolve) => {
        const git = spawn('git', ['blame', '--porcelain', '--contents', '-', '--', relative(directory, path)], {
            cwd: directory,
            // Keeps the errors in English
            env: { ...process.env, GIT_TERMINAL_PROMPT: '0', LC_ALL: 'C' },
            signal,
            stdio: 'pipe',
            timeout: TIMEOUT_MS,
            windowsHide: true,
        });
        const output: Buffer[] = [];
        const errors: Buffer[] = [];
        git.stdout.on('data', (chunk: Buffer) => output.push(chunk));
        git.stderr.on('data', (chunk: Buffer) => errors.push(chunk));
        // Commands started by git may keep it open
        git.on('exit', (exitCode) => exitCode === 0 && git.stderr.destroy());
        // Git does not read its input if it fails early, e.g. outside of a repository
        git.stdin.on('error', () => undefined);
        git.stdin.end(content);
        git.on('error', () => resolve(signal.aborted || parentsOf(path).some(isRepository) ? undefined : new Map()));
        git.on('close', (exitCode) => {
            if (exitCode === 0) {
                resolve(parsePorcelainTimestamps(Buffer.concat(output).toString('utf8')));
            } else {
                resolve(NO_HISTORY.test(Buffer.concat(errors).toString('utf8')) ? new Map() : undefined);
            }
        });
    });
}

/** The directories containing `path`, the innermost first. */
function parentsOf(path: string): string[] {
    const parent = dirname(path);
    return parent === path ? [] : [parent, ...parentsOf(parent)];
}

function isDirectory(path: string): boolean {
    return existsSync(path) && statSync(path).isDirectory();
}

/** Whether `directory` is the root of a repository, for which worktrees and submodules only have a file. */
function isRepository(directory: string): boolean {
    return existsSync(join(directory, '.git'));
}
