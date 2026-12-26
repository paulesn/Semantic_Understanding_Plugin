import * as vscode from 'vscode';
import { plainMessage } from '../../plainMessage.ts';
import type { Services } from '../../services.ts';

/** A command cannot do anything in the current situation; the message tells the user why. */
export class NotApplicable extends Error {}

/** Runs a command, telling the user in a short notification if it was not possible. */
export async function reportProblems(services: Services, run: () => Promise<void>): Promise<void> {
    try {
        await run();
    } catch (error) {
        if (error instanceof NotApplicable) {
            void vscode.window.showInformationMessage(plainMessage(error.message));
            return;
        }
        services.log.error(error instanceof Error ? error : String(error));
        void vscode.window.showErrorMessage(error instanceof Error ? plainMessage(error.message) : 'The command failed.');
    }
}

/** Tells the user something in a longer text: VS Code only shows the first line of a message without a button. */
export function explain(message: string): void {
    void vscode.window.showInformationMessage(plainMessage(message), 'OK');
}
