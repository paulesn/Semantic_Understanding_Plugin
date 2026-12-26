/** A version of a file in the history. */
export interface FileVersion {
    /** Hash of the commit. */
    readonly commit: string;
    /** When its author has made the commit, in seconds since the epoch. Unlike the time of the commit, a rebase keeps it. */
    readonly time: number;
    /** Hash of the content. */
    readonly blob: string;
}

/** What `git log` tells about a file. */
export interface FileLog {
    /** The versions of the file. A merge may list the same one several times. */
    readonly versions: readonly FileVersion[];
    /** Paths that the file has or had, relative to the root of the repository. */
    readonly names: ReadonlySet<string>;
}

/**
 * Arguments that make git tell about a file what `parseFileLog` reads, no matter what a user or a repository has configured. Some
 * settings would hide versions without any error.
 */
export const LOG_ARGUMENTS: readonly string[] = [
    ...[
        'log.showRoot=true',
        'log.diffMerges=separate',
        'diff.relative=false',
        'diff.orderFile=/dev/null',
        'i18n.logOutputEncoding=UTF-8',
        // Beyond, only the files changed in the same commit are taken for possible former names of a file, rather than all files
        'diff.renameLimit=100',
    ].flatMap((setting) => ['-c', setting]),
    ...['log', '-m', '--raw', '-z', '--no-abbrev', '--max-count=10000', '--format=%H %at', '--no-color'],
    // Would start programs that the repository chooses
    ...['--no-show-signature', '--no-ext-diff', '--no-textconv'],
];

/**
 * Parses the output of git with `LOG_ARGUMENTS`. Commits in which the file was deleted, or was something else than a file, such as
 * a symbolic link, are no versions of it.
 */
export function parseFileLog(output: string): FileLog {
    const versions: FileVersion[] = [];
    const names = new Set<string>();
    let commit = '';
    let time = 0;
    const parts = output.split('\0');
    for (let index = 0; index < parts.length; index++) {
        const header = /^([0-9a-f]{40,}) (-?\d*)$/.exec(parts[index] ?? '');
        // The first change of a commit begins with a line break
        const change = /^\n?:\d+ (\d+) [0-9a-f]+ ([0-9a-f]+) ([A-Z])\d*$/.exec(parts[index] ?? '');
        if (header !== null) {
            commit = header[1] ?? '';
            time = Number(header[2]);
        } else if (change !== null) {
            const [, mode = '', blob = '', status = ''] = change;
            if (mode.startsWith('100')) {
                versions.push({ commit, time, blob });
            }
            // A file that was renamed or copied has two names
            const nameCount = status === 'R' || status === 'C' ? 2 : 1;
            parts.slice(index + 1, index + 1 + nameCount).forEach((name) => names.add(name));
            index += nameCount;
        }
    }
    return { versions, names };
}
