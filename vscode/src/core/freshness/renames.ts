/** What `path` is called after `from`, a file or directory, was renamed to `to`; `undefined` if that does not affect it. */
export function renamedPath(path: string, from: string, to: string): string | undefined {
    return isWithin(path, from) ? to + path.slice(from.length) : undefined;
}

/** Whether `path` is `parent` or lies in it. */
export function isWithin(path: string, parent: string): boolean {
    return path === parent || (path.startsWith(parent) && /[\\/]/.test(path.charAt(parent.length)));
}

/**
 * The files and directories renamed since the editor was started. Git takes a renamed file for a new one until it is staged,
 * so its history has to be looked up under its former paths.
 */
export class FileRenames {
    /** In the order in which they happened. Without `from`, files were created or deleted at `to`. */
    readonly #changes: { readonly from?: string; readonly to: string }[] = [];

    /** To be called when the file or directory `from` was renamed or moved to `to`. */
    rename(from: string, to: string): void {
        this.#changes.push({ from, to });
    }

    /** To be called when `path` was created or deleted: what is found there from now on is another file. */
    forget(path: string): void {
        if (this.#changes.some(({ to }) => isWithin(to, path) || isWithin(path, to))) {
            this.#changes.push({ to: path });
        }
    }

    /** Former paths of the file that is now at `path`, the latest first. */
    formerPaths(path: string): string[] {
        const paths = new Set<string>();
        let current = path;
        for (const { from, to } of this.#changes.toReversed()) {
            if (from !== undefined && isWithin(current, to)) {
                current = from + current.slice(to.length);
                paths.add(current);
            } else if (isWithin(current, from ?? to)) {
                // The file that was there before is another one
                break;
            }
        }
        paths.delete(path);
        return [...paths];
    }
}
