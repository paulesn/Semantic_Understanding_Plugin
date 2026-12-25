import * as vscode from 'vscode';
import { isLocalEndpoint, parseHttpUrl } from '../core/llm/presets.ts';
import type { Settings } from './config.ts';

/** Global state listing the hosts the user has agreed to send code to. */
const CONFIRMED_HOSTS = 'semanticUnderstanding.hostsReceivingCode';

/** Why AI features do not work in Restricted Mode. */
export const UNTRUSTED_MESSAGE = 'AI features are turned off because you have not trusted this workspace.';

/**
 * Returns whether AI features may be used, which is not the case before the user trusts the workspace. Explains it to the
 * user if not.
 */
export function checkTrust(): boolean {
    const { isTrusted } = vscode.workspace;
    if (!isTrusted) {
        const manage = 'Manage Workspace Trust';
        void vscode.window
            .showWarningMessage(UNTRUSTED_MESSAGE, manage)
            .then((choice) => choice === manage && vscode.commands.executeCommand('workbench.trust.manage'));
    }
    return isTrusted;
}

/**
 * Returns whether code may be sent to the configured endpoint. The user is asked before the first request to each host,
 * except for servers on this machine.
 */
export async function confirmSendingCode(state: vscode.Memento, settings: Settings['llm']): Promise<boolean> {
    const { baseUrl, contextLinesBefore, contextLinesAfter } = settings;
    const host = parseHttpUrl(baseUrl)?.host;
    const confirmedHosts = (): readonly string[] => state.get<readonly string[]>(CONFIRMED_HOSTS, []);
    if (host === undefined || isLocalEndpoint(baseUrl) || confirmedHosts().includes(host)) {
        return true;
    }
    const send = 'Send Code';
    const detail = [
        `To have code described, the block or selection is sent to this server together with up to ${contextLinesBefore} lines before and ${contextLinesAfter} lines after it.`,
        'You are asked only once for each server. The number of lines can be changed in the settings.',
    ].join('\n\n');
    const choice = await vscode.window.showInformationMessage(`Send code to ${host}?`, { modal: true, detail }, send);
    if (choice !== send) {
        return false;
    }
    await state.update(CONFIRMED_HOSTS, [...new Set([...confirmedHosts(), host])]);
    return true;
}
