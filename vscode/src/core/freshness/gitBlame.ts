import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { locateForGit, parentsOf, runGit } from '../git/runGit.ts';
import { type LineTimestamps, parsePorcelainTimestamps } from './blame.ts';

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
async function blamePath(path: string, content: string | Uint8Array, signal: AbortSignal): Promise<LineTimestamps | undefined> {
    const { directory, relativePath } = locateForGit(path);
    const args = ['blame', '--porcelain', '--contents', '-', '--', relativePath];
    const result = await runGit(directory, args, { input: content, signal });
    if (result.status === 'notFound') {
        return parentsOf(path).some(isRepository) ? undefined : new Map();
    }
    if (result.status !== 'finished') {
        return undefined;
    }
    if (result.exitCode === 0) {
        return parsePorcelainTimestamps(result.output.toString('utf8'));
    }
    return NO_HISTORY.test(result.errors) ? new Map() : undefined;
}

/** Whether `directory` is the root of a repository, for which worktrees and submodules only have a file. */
function isRepository(directory: string): boolean {
    return existsSync(join(directory, '.git'));
}
