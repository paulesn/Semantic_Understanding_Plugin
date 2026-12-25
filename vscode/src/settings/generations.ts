import * as vscode from 'vscode';

/** Runs when the user clicks on a request in the status bar. It needs an argument, so the Command Palette does not list it. */
const CANCEL_COMMAND = 'semanticUnderstanding.cancelGeneration';

/** What the status bar says about a request. */
export interface GenerationLabel {
    readonly text: string;
    readonly tooltip: string;
}

/**
 * Requests to a model that are in progress. Each of them is shown in the status bar, where a click cancels it. VS Code's
 * own progress in the status bar cannot be cancelled, and a notification would cover the code for the whole time.
 */
export class Generations implements vscode.Disposable {
    readonly #running = new Map<number, AbortController>();
    readonly #subscription: vscode.Disposable;
    #lastId = 0;

    constructor() {
        this.#subscription = vscode.commands.registerCommand(CANCEL_COMMAND, (id: unknown) => {
            if (typeof id === 'number') {
                this.#running.get(id)?.abort();
            }
        });
    }

    dispose(): void {
        this.#running.forEach((abortion) => abortion.abort());
        this.#subscription.dispose();
    }

    /** Runs `task`, whose signal is aborted when the user cancels it, and also when `closed` is. */
    async run(closed: AbortSignal, { text, tooltip }: GenerationLabel, task: (signal: AbortSignal) => Promise<void>): Promise<void> {
        const id = ++this.#lastId;
        const abortion = new AbortController();
        this.#running.set(id, abortion);

        const item = vscode.window.createStatusBarItem(vscode.StatusBarAlignment.Left);
        item.name = 'Semantic Understanding: AI Request';
        item.text = `$(loading~spin) ${text}`;
        item.tooltip = `${tooltip}\nClick to cancel`;
        item.command = { command: CANCEL_COMMAND, title: 'Cancel', arguments: [id] };
        item.show();
        try {
            await task(AbortSignal.any([abortion.signal, closed]));
        } finally {
            item.dispose();
            this.#running.delete(id);
        }
    }
}
