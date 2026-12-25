import type * as vscode from 'vscode';

const STATE_KEY = 'splitComments.drafts';

/** Longer than VS Code takes to close a window. Changes made to documents in that time are lost. */
const CLOSING_TIME_MS = 5000;

/** Text typed into the pane that may not have become a comment. */
export interface Draft {
    readonly uri: string;
    /** 0-based line the comment is for. */
    readonly line: number;
    readonly text: string;
}

/**
 * Keeps the text being typed into the pane beyond the end of the session, because closing the window destroys the pane
 * without a chance to change the document.
 */
export class DraftStore {
    readonly #state: vscode.Memento;
    #leftOver: readonly Draft[];
    /** Drafts to be forgotten by the timers doing so. */
    readonly #released = new Map<NodeJS.Timeout, Draft>();
    #current: Draft | undefined;

    constructor(state: vscode.Memento) {
        this.#state = state;
        this.#leftOver = state.get<readonly Draft[]>(STATE_KEY, []);
    }

    /** Leaves everything that is not forgotten yet to the next session. */
    dispose(): void {
        [...this.#released.keys()].forEach(clearTimeout);
    }

    /** What was typed when earlier sessions ended. Kept until it is dismissed. */
    get leftOver(): readonly Draft[] {
        return this.#leftOver;
    }

    dismiss(draft: Draft): void {
        this.#leftOver = this.#leftOver.filter((other) => other !== draft);
        this.#store();
    }

    /** Replaces the text being typed; `undefined` forgets it. */
    setCurrent(draft: Draft | undefined): void {
        if (draft !== this.#current) {
            this.#current = draft;
            this.#store();
        }
    }

    /**
     * The text being typed was saved, or the user was told why not. It is not forgotten before it is certain that VS Code was
     * not about to close.
     */
    release(): void {
        if (this.#current !== undefined) {
            const timer = setTimeout(() => {
                this.#released.delete(timer);
                this.#store();
            }, CLOSING_TIME_MS);
            this.#released.set(timer, this.#current);
            this.#current = undefined;
        }
    }

    #store(): void {
        void this.#state.update(STATE_KEY, [...this.#leftOver, ...this.#released.values(), ...(this.#current === undefined ? [] : [this.#current])]);
    }
}
