import { spawn } from 'node:child_process';
import { existsSync, statSync } from 'node:fs';
import { dirname, isAbsolute, relative, sep } from 'node:path';

const TIMEOUT_MS = 8000;

/** How long it may take to read what git has written before it ended. */
const REST_OF_OUTPUT_MS = 200;

/** What became of a git command. */
export type GitResult =
    | {
          readonly status: 'finished';
          /** 0 if git succeeded, -1 if something else has ended it. */
          readonly exitCode: number;
          readonly output: Buffer;
          /** In English. Not complete if git succeeded. */
          readonly errors: string;
      }
    /** `notFound` if git could not be started, usually because it is not installed. */
    | { readonly status: 'notFound' | 'aborted' | 'timedOut' };

/** Optional parts of a git command. */
export interface GitOptions {
    /** What git reads from its standard input. */
    readonly input?: string | Uint8Array;
    /** Ends git when it is aborted. */
    readonly signal?: AbortSignal;
    readonly timeoutMs?: number;
    /** Additional environment variables. */
    readonly environment?: Readonly<Record<string, string>>;
}

/**
 * Runs git with `args` in `directory`. Never rejects; what a failure means is up to the caller.
 *
 * Git executes what is configured in the repository, so it must only be run for files of workspaces the user trusts, see
 * `AnalysisService.gitPaths`.
 */
export function runGit(directory: string, args: readonly string[], options: GitOptions = {}): Promise<GitResult> {
    const { input = '', signal, timeoutMs = TIMEOUT_MS, environment } = options;
    if (signal?.aborted) {
        return Promise.resolve({ status: 'aborted' });
    }
    const inherited = { ...process.env };
    // Git sets them for an editor it has started. Unless they name the root of the files, it would take each directory for that.
    if (!isAbsolute(inherited['GIT_WORK_TREE'] ?? '')) {
        delete inherited['GIT_DIR'];
        delete inherited['GIT_INDEX_FILE'];
        delete inherited['GIT_WORK_TREE'];
    }
    const running = new Promise<GitResult>((resolve) => {
        const git = spawn('git', args, {
            cwd: directory,
            env: {
                ...inherited,
                // Nothing here is worth keeping others from working with the repository
                GIT_OPTIONAL_LOCKS: '0',
                GIT_TERMINAL_PROMPT: '0',
                // Keeps the errors in English
                LC_ALL: 'C',
                ...environment,
            },
            signal,
            stdio: 'pipe',
            windowsHide: true,
        });
        const finish = (result: GitResult): void => {
            clearTimeout(timer);
            resolve(result);
        };
        const timer = setTimeout(() => {
            finish({ status: 'timedOut' });
            git.kill();
        }, timeoutMs);
        git.on('error', () => finish({ status: signal?.aborted === true ? 'aborted' : 'notFound' }));
        if (git.pid === undefined) {
            return; // There may not even be streams, only the event above
        }

        const output: Buffer[] = [];
        const errors: Buffer[] = [];
        git.stdout.on('data', (chunk: Buffer) => output.push(chunk));
        git.stderr.on('data', (chunk: Buffer) => errors.push(chunk));
        // Git does not read its input if it fails early, e.g. outside of a repository
        git.stdin.on('error', () => undefined);
        git.stdin.end(input);
        git.on('exit', (exitCode, killedBy) => {
            // Commands started by git may keep its output open
            if (exitCode === 0 || killedBy !== null) {
                git.stderr.destroy();
            } else {
                setTimeout(() => git.stderr.destroy(), REST_OF_OUTPUT_MS);
            }
            if (killedBy !== null) {
                git.stdout.destroy();
            }
        });
        git.on('close', (exitCode) =>
            finish({
                status: 'finished',
                exitCode: exitCode ?? -1,
                output: Buffer.concat(output),
                errors: Buffer.concat(errors).toString('utf8'),
            }),
        );
    });
    // Some reasons for not being able to start a process are thrown instead of being sent as an event
    return running.catch((): GitResult => ({ status: 'notFound' }));
}

/**
 * Returns where to ask git about the file at `path`, which does not have to exist anymore: the innermost existing directory,
 * as the repository may be another one than that of the workspace, e.g. a submodule, and the path from there.
 */
export function locateForGit(path: string): { readonly directory: string; readonly relativePath: string } {
    const directory = parentsOf(path).find(isDirectory) ?? dirname(path);
    return { directory, relativePath: relative(directory, path).replaceAll(sep, '/') };
}

/** The directories containing `path`, the innermost first. */
export function parentsOf(path: string): string[] {
    const parent = dirname(path);
    return parent === path ? [] : [parent, ...parentsOf(parent)];
}

function isDirectory(path: string): boolean {
    return existsSync(path) && statSync(path).isDirectory();
}
