import { type GitOptions, type GitResult, runGit } from './runGit.ts';

/**
 * Environment that keeps git from downloading what is missing in a partial clone, for which it would execute programs that the
 * repository chooses. It only allows a protocol that no url or command in a configuration file can be named after. The
 * variable made for this, `GIT_NO_LAZY_FETCH`, lets recent versions of git take such files for nonexistent.
 */
export const OFFLINE = { GIT_ALLOW_PROTOCOL: '\n' };

/** Outcome of `readGitObjects`. */
export interface GitObjects {
    readonly result: GitResult;
    /** Content of each file in the order asked for, `undefined` for those that do not exist. Empty if git failed. */
    readonly contents: readonly (Buffer | undefined)[];
}

/**
 * Reads files from the history. Their `names` are those of git: the hash of a blob, or `HEAD:./a.rs` for a path relative to
 * `directory`.
 *
 * Returns the bytes in the repository, which may differ from those of an unchanged file on disk: git can be configured to
 * convert line breaks, or to keep large files elsewhere, and of a symbolic link it only knows the target. Asking for the
 * converted content (`--filters`) would execute programs that the repository chooses.
 *
 * Fails if one of the files is not available locally, which is possible in a partial clone.
 */
export async function readGitObjects(
    directory: string,
    names: readonly string[],
    options: Pick<GitOptions, 'signal' | 'timeoutMs'> = {},
): Promise<GitObjects> {
    // Git reads one name per line and calls an empty one missing
    const input = names.map((name) => `${name.includes('\n') ? '' : name}\n`).join('');
    const result = await runGit(directory, ['cat-file', '--batch'], { ...options, input, environment: OFFLINE });
    const isSuccessful = result.status === 'finished' && result.exitCode === 0;
    return { result, contents: isSuccessful ? parseGitObjects(result.output) : [] };
}

/** Parses the output of `git cat-file --batch`. */
export function parseGitObjects(output: Buffer): (Buffer | undefined)[] {
    const contents: (Buffer | undefined)[] = [];
    let position = 0;
    while (position < output.length) {
        const lineEnd = output.indexOf('\n', position);
        const header = output.toString('utf8', position, lineEnd < 0 ? output.length : lineEnd);
        const [, type, size] = /^[0-9a-f]{40,} ([a-z]+) (\d+)$/.exec(header) ?? [];
        position = lineEnd < 0 ? output.length : lineEnd + 1;
        if (size === undefined) {
            contents.push(undefined);
            continue;
        }
        const end = position + Number(size);
        contents.push(type === 'blob' ? output.subarray(position, end) : undefined);
        position = end + 1;
    }
    return contents;
}
