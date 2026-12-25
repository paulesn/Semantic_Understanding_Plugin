import type * as vscode from 'vscode';

const STATE_KEY = 'splitComments.enabledFiles';

/** Remembers for which files the comments are shown in the pane, across restarts. */
export class EnabledFiles {
    readonly #state: vscode.Memento;
    readonly #files: Set<string>;

    constructor(state: vscode.Memento) {
        this.#state = state;
        this.#files = new Set(state.get<readonly string[]>(STATE_KEY, []));
    }

    has(uri: vscode.Uri): boolean {
        return this.#files.has(uri.toString());
    }

    set(uri: vscode.Uri, isEnabled: boolean): void {
        const key = uri.toString();
        if (isEnabled !== this.#files.has(key)) {
            if (isEnabled) {
                this.#files.add(key);
            } else {
                this.#files.delete(key);
            }
            this.#save();
        }
    }

    /** Follows a renamed file, or all files in a renamed folder. What is known about files that were there before does not count. */
    rename(oldUri: vscode.Uri, newUri: vscode.Uri): void {
        const [oldKey, newKey] = [oldUri.toString(), newUri.toString()];
        const filesAt = (path: string): string[] => [...this.#files].filter((key) => key === path || key.startsWith(`${path}/`));
        const [renamed, replaced] = [filesAt(oldKey), filesAt(newKey)];
        [...renamed, ...replaced].forEach((key) => this.#files.delete(key));
        renamed.forEach((key) => this.#files.add(newKey + key.slice(oldKey.length)));
        if (renamed.length + replaced.length > 0) {
            this.#save();
        }
    }

    #save(): void {
        // The names of untitled files are given to other files in the next session
        const lasting = [...this.#files].filter((key) => !key.startsWith('untitled:'));
        void this.#state.update(STATE_KEY, lasting);
    }
}
