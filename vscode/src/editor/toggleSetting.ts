import * as vscode from 'vscode';
import { plainMessage } from '../plainMessage.ts';

const SECTION = 'semanticUnderstanding';

/**
 * Flips a boolean setting of this extension. It is changed where it is defined, because a value in the workspace settings
 * would hide a change of the user settings.
 */
export async function toggleSetting(key: string): Promise<void> {
    const configuration = vscode.workspace.getConfiguration(SECTION);
    const isInWorkspace = configuration.inspect(key)?.workspaceValue !== undefined;
    const target = isInWorkspace ? vscode.ConfigurationTarget.Workspace : vscode.ConfigurationTarget.Global;
    try {
        await configuration.update(key, !configuration.get(key, false), target);
    } catch (error) {
        // For example because the settings file has unsaved changes, which VS Code explains well
        void vscode.window.showErrorMessage(plainMessage(error instanceof Error ? error.message : String(error)));
    }
}
