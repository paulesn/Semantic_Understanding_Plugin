import { existsSync } from 'node:fs';
import { join } from 'node:path';
import { type FileLog, type FileVersion, LOG_ARGUMENTS, parseFileLog } from './fileHistory.ts';
import { OFFLINE, readGitObjects } from './objects.ts';
import { type GitOptions, type GitResult, locateForGit, parentsOf, runGit } from './runGit.ts';

/** What git knows about a file in one commit. */
export type FormerVersion =
    | { readonly status: 'found'; readonly content: Uint8Array }
    /** `new` if the commit does not contain the file, `noCommit` if the repository has none yet. */
    | { readonly status: 'new' | 'noCommit' | 'noRepository' | 'noGit' }
    | { readonly status: 'failed'; readonly reason: string };

/** Where a branch has left the main one. */
export type BranchPoint =
    | {
          readonly status: 'found';
          /** Hash of the last commit that both have in common. */
          readonly commit: string;
          /** Name of the main branch, for example `main`. */
          readonly mainBranch: string;
      }
    /** There is no such commit, or it is not known. The `explanation` for the user is empty if there is nothing to explain. */
    | { readonly status: 'none'; readonly explanation: string };

const REMOTE = 'refs/remotes/origin/';
const LOCAL = 'refs/heads/';
const UNREADABLE: BranchPoint = { status: 'none', explanation: 'Git could not read the main branch.' };

/** Takes names of files literally, which may look like patterns. */
const ENVIRONMENT = { ...OFFLINE, GIT_LITERAL_PATHSPECS: '1' };

/**
 * Reads a file as of `commit`, by default the last one.
 *
 * @param paths Its current path, followed by those it had before it was renamed, see `AnalysisService.gitPaths`.
 */
export async function readFormerVersion([path, ...formerPaths]: readonly [string, ...string[]], commit = 'HEAD'): Promise<FormerVersion> {
    const check = await run(locateForGit(path).directory, 'rev-parse', '--verify', '--quiet', `${commit}^{commit}`);
    if (!isSuccessful(check)) {
        return explain(check, path);
    }
    for (const candidate of [path, ...formerPaths]) {
        const { directory, relativePath } = locateForGit(candidate);
        const { result, contents } = await readGitObjects(directory, [`${commit}:./${relativePath}`]);
        const [content] = contents;
        if (content !== undefined) {
            return { status: 'found', content };
        }
        // A former directory may not exist anymore, and the one around it may not belong to a repository
        if (candidate === path && !isSuccessful(result)) {
            return { status: 'failed', reason: reasonOf(result) };
        }
    }
    // Git also calls files missing whose content is not available
    for (const candidate of [path, ...formerPaths]) {
        const { directory, relativePath } = locateForGit(candidate);
        const listing = await run(directory, 'ls-tree', '--name-only', '-z', commit, '--', `./${relativePath}`);
        if (isSuccessful(listing) ? listing.output.length > 0 : candidate === path) {
            return { status: 'failed', reason: isSuccessful(listing) ? 'the file is missing in the repository' : reasonOf(listing) };
        }
    }
    return { status: 'new' };
}

/**
 * Finds the last commit that the branch checked out in the repository of the file at `path` has in common with the main branch:
 * the one that `origin` names as such, or else `main` or `master`.
 */
export async function findBranchPoint(path: string): Promise<BranchPoint> {
    const { directory } = locateForGit(path);
    const remoteHead = linesOf(await run(directory, 'for-each-ref', '--format=%(symref)', 'refs/remotes/origin/HEAD'));
    if (remoteHead === undefined) {
        return UNREADABLE;
    }
    const [head = ''] = remoteHead;
    const names = head.startsWith(REMOTE) ? [head.slice(REMOTE.length)] : ['main', 'master'];
    // What was fetched last may be older than the local branch, or newer
    const refsOf = (name: string): string[] => [REMOTE + name, LOCAL + name];
    // Begins with a star if it is checked out, or else with a space
    const existing = linesOf(await run(directory, 'for-each-ref', '--format=%(HEAD)%(refname)', ...names.flatMap(refsOf)));
    if (existing === undefined) {
        return UNREADABLE;
    }
    const existingRefsOf = (name: string): string[] => refsOf(name).filter((ref) => existing.some((line) => line.slice(1) === ref));
    const mainBranch = names.find((name) => existingRefsOf(name).length > 0);
    if (mainBranch === undefined) {
        return { status: 'none', explanation: 'There is no main branch to compare with.' };
    }
    if (existing.includes(`*${LOCAL}${mainBranch}`)) {
        return { status: 'none', explanation: '' };
    }
    // Of several common commits, this is the one closest to the branch
    const result = await run(directory, 'merge-base', 'HEAD', ...existingRefsOf(mainBranch));
    const [commit] = linesOf(result) ?? [];
    if (commit !== undefined) {
        return { status: 'found', commit, mainBranch };
    }
    const isUnrelated = result.status === 'finished' && result.errors.trim() === '';
    return isUnrelated ? { status: 'none', explanation: `No commit shared with ${mainBranch} was found.` } : UNREADABLE;
}

/** What git tells about the history of a file. */
export type FileHistory =
    | {
          readonly status: 'found';
          /** Empty if git does not know the file. */
          readonly versions: readonly FileVersion[];
          /** Whether these are all versions. Otherwise, git has taken too long. */
          readonly isComplete: boolean;
      }
    /** The `reason` is the end of a sentence. */
    | { readonly status: 'failed'; readonly reason: string };

/**
 * Lists the versions of a file in the history of the last commit, including those under former names.
 *
 * @param paths Its current path, followed by those it had before it was renamed, see `AnalysisService.gitPaths`.
 */
export async function listVersions(
    [path, ...formerPaths]: readonly [string, ...string[]],
    limits: Pick<GitOptions, 'signal' | 'timeoutMs'> = {},
): Promise<FileHistory> {
    const options = { ...limits, environment: ENVIRONMENT };
    const check = await runGit(locateForGit(path).directory, ['rev-parse', '--verify', '--quiet', 'HEAD^{commit}'], options);
    if (!isSuccessful(check)) {
        const { status } = explain(check, path);
        if (status === 'noCommit' || status === 'noRepository') {
            return { status: 'found', versions: [], isComplete: true };
        }
        return { status: 'failed', reason: status === 'noGit' ? 'it was not found' : reasonOf(check) };
    }
    const versions: FileVersion[] = [];
    let isComplete = true;
    for (const candidate of [path, ...formerPaths]) {
        const { directory, relativePath } = locateForGit(candidate);
        const log = async (...args: readonly string[]): Promise<FileLog & { readonly result: GitResult }> => {
            const result = await runGit(directory, [...LOG_ARGUMENTS, ...args], options);
            return { result, ...parseFileLog(result.status === 'finished' ? result.output.toString('utf8') : '') };
        };
        // Fails in a partial clone where the file was added, since git compares it with others then. What it has told is right.
        const followed = await log('--follow', '-M', 'HEAD', '--', relativePath);
        // Git follows one name at a time, and loses versions where a branch was merged that did not know a new name yet
        const root = await runGit(directory, ['rev-parse', '--show-cdup'], options);
        const parents = isSuccessful(root) ? root.output.toString('utf8').trimEnd() : '';
        const names = new Set([relativePath, ...[...followed.names].map((name) => parents + name)]);
        const all = await log('--full-history', '--no-renames', 'HEAD', '--', ...names);
        const isTimedOut = [followed, all].some(({ result }) => result.status === 'timedOut');
        if (candidate === path && !isSuccessful(all.result) && !isTimedOut) {
            return { status: 'failed', reason: reasonOf(all.result) };
        }
        isComplete &&= !isTimedOut;
        versions.push(...followed.versions, ...all.versions);
    }
    return { status: 'found', versions, isComplete };
}

function run(directory: string, ...args: readonly string[]): Promise<GitResult> {
    return runGit(directory, args, { environment: ENVIRONMENT });
}

function isSuccessful(result: GitResult): result is Extract<GitResult, { status: 'finished' }> {
    return result.status === 'finished' && result.exitCode === 0;
}

/** Lines printed by git, `undefined` if it failed. */
function linesOf(result: GitResult): string[] | undefined {
    return isSuccessful(result) ? result.output.toString('utf8').split('\n').filter((line) => line !== '') : undefined;
}

/** Tells the user why there is no last commit to compare a file with. */
export function describeObstacle(version: Exclude<FormerVersion, { status: 'found' }>): string {
    switch (version.status) {
        case 'new':
            return 'This file is new since the last commit, so there is nothing to collapse.';
        case 'noCommit':
            return 'There is no commit to compare with yet.';
        case 'noRepository':
            return 'This file is not in a Git repository.';
        case 'noGit':
            return 'Git was not found.';
        case 'failed':
            return `Git could not read the last commit: ${version.reason}.`;
    }
}

/** Why there is no commit to read the file at `path` from. */
function explain(result: GitResult, path: string): FormerVersion {
    if (result.status === 'notFound') {
        // Worktrees and submodules have a file instead of a directory
        return { status: parentsOf(path).some((directory) => existsSync(join(directory, '.git'))) ? 'noGit' : 'noRepository' };
    }
    if (result.status === 'finished') {
        // Without the end, this is also said about worktrees whose repository was moved
        if (/^fatal: not a git repository \(or any /m.test(result.errors)) {
            return { status: 'noRepository' };
        }
        // Without a message, git only says that there is no such commit
        if (result.errors.trim() === '') {
            return { status: 'noCommit' };
        }
    }
    return { status: 'failed', reason: reasonOf(result) };
}

/** What git has to say about its failure, as part of a sentence. */
function reasonOf(result: GitResult): string {
    if (result.status === 'finished') {
        if (result.errors.includes('promisor remote')) {
            return 'parts of the repository were not downloaded yet';
        }
        const [, reason] = /^(?:fatal|error): (.*)$/m.exec(result.errors) ?? [];
        return reason ?? `exit code ${result.exitCode}`;
    }
    return result.status === 'timedOut' ? 'it took too long' : 'it could not be run';
}
