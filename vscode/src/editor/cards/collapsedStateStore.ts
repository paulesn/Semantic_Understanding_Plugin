import * as vscode from 'vscode';

const PREFIX = 'collapsedBlocks:';

/**
 * Remembers across sessions which blocks of a file are collapsed.
 *
 * Blocks are identified by their symbol and description rather than their lines, see `identityKeys`, so that files may be
 * changed by others in the meantime.
 */
export class CollapsedStateStore {
    readonly #state: vscode.Memento;

    constructor(state: vscode.Memento) {
        this.#state = state;
    }

    /** Keys of the blocks that were collapsed when `document` was last open. */
    load({ uri }: vscode.TextDocument): ReadonlySet<string> {
        return new Set(this.#state.get<readonly string[]>(keyOf(uri), []));
    }

    /** Remembers the `keys` of the collapsed blocks in `document`. Unsaved new files are not worth it. */
    save({ uri, isUntitled }: vscode.TextDocument, keys: readonly string[]): void {
        const saved = this.#state.get<readonly string[]>(keyOf(uri), []);
        if (!isUntitled && (keys.length !== saved.length || keys.some((key, index) => key !== saved[index]))) {
            void this.#state.update(keyOf(uri), keys.length === 0 ? undefined : keys);
        }
    }

    /** Keeps the state of files that are renamed or moved within VS Code, one by one or together with their directory. */
    onRenamed({ files }: vscode.FileRenameEvent): void {
        const keysOf = (path: string): string[] => this.#state.keys().filter((key) => key === path || key.startsWith(`${path}/`));
        for (const { oldUri, newUri } of files) {
            const [from, to] = [keyOf(oldUri), keyOf(newUri)];
            // What is known about a file that was there before does not count
            keysOf(to).forEach((key) => void this.#state.update(key, undefined));
            for (const key of keysOf(from)) {
                void this.#state.update(to + key.slice(from.length), this.#state.get(key));
                void this.#state.update(key, undefined);
            }
        }
    }
}

function keyOf(uri: vscode.Uri): string {
    return PREFIX + vscode.workspace.asRelativePath(uri);
}
