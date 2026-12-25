import { basename } from 'node:path';
import * as vscode from 'vscode';
import type { Services } from '../services.ts';
import { affectsSettings, readSettings } from '../settings/config.ts';
import { isPaneTab } from '../split/commentPane.ts';
import { EnabledFiles } from '../split/enabledFiles.ts';
import { type StatusItem, statusItems } from './status/statusItems.ts';

/** Position among the items on the right: left of the cursor position and language, which describe the file as well. */
const PRIORITY = 200;

/** Items for collapsing blocks, which is not possible in editors that are part of something else, such as a comparison. */
const CARD_ACTIONS: ReadonlySet<string> = new Set(['collapseAll', 'expandAll']);

/** Registers the status bar items acting on the active editor. They are hidden while it is not a supported one. */
export function registerStatusBar(services: Services): vscode.Disposable {
    return new StatusBar(services);
}

class StatusBar implements vscode.Disposable {
    readonly #services: Services;
    readonly #items = new Map<string, vscode.StatusBarItem>();
    readonly #subscriptions: vscode.Disposable;

    constructor(services: Services) {
        this.#services = services;
        const update = (): void => this.#update();
        this.#subscriptions = vscode.Disposable.from(
            vscode.window.onDidChangeActiveTextEditor(update),
            vscode.window.onDidChangeTextEditorViewColumn(update),
            // Also sent when the active document gets another language
            vscode.workspace.onDidOpenTextDocument((document) => {
                if (document === vscode.window.activeTextEditor?.document) {
                    update();
                }
            }),
            // The comment pane is opened, closed, hidden behind another tab, or renamed after the file it belongs to
            vscode.window.tabGroups.onDidChangeTabs(update),
            vscode.window.tabGroups.onDidChangeTabGroups(update),
            vscode.workspace.onDidChangeConfiguration((event) => {
                if (affectsSettings(event, 'exitPoints') || affectsSettings(event, 'fade')) {
                    update();
                }
            }),
        );
        update();
    }

    dispose(): void {
        this.#subscriptions.dispose();
        this.#items.forEach((item) => item.dispose());
    }

    #update(): void {
        const { document, viewColumn } = vscode.window.activeTextEditor ?? {};
        if (document === undefined || !this.#services.analysis.isSupported(document)) {
            this.#items.forEach((item) => item.hide());
            return;
        }
        const { exitPoints, fade } = readSettings(document);
        const modes = { comments: this.#isCommentPaneShowing(document), exitPoints: exitPoints.enabled, fade: fade.enabled };
        statusItems(modes).forEach((content, index) => {
            if (viewColumn === undefined && CARD_ACTIONS.has(content.id)) {
                this.#items.get(content.id)?.hide();
            } else {
                this.#show(content, PRIORITY - index);
            }
        });
    }

    #show({ id, name, command, text, tooltip, label }: StatusItem, priority: number): void {
        let item = this.#items.get(id);
        if (item === undefined) {
            item = vscode.window.createStatusBarItem(id, vscode.StatusBarAlignment.Right, priority);
            item.name = `Semantic Understanding: ${name}`;
            item.command = command;
            this.#items.set(id, item);
        }
        item.text = text;
        item.tooltip = new vscode.MarkdownString(tooltip);
        item.accessibilityInformation = { label };
        item.show();
    }

    #isCommentPaneShowing({ uri, isUntitled }: vscode.TextDocument): boolean {
        const pane = vscode.window.tabGroups.all.map(({ activeTab }) => activeTab).find((tab) => tab !== undefined && isPaneTab(tab));
        if (pane === undefined) {
            return false;
        }
        // The pane follows the active editor among the files it is switched on for. Untitled files are not remembered,
        // but their names are unique.
        return isUntitled ? pane.label.endsWith(`: ${basename(uri.path)}`) : new EnabledFiles(this.#services.context.workspaceState).has(uri);
    }
}
