import { randomBytes } from 'node:crypto';
import * as vscode from 'vscode';
import type { HostMessage, PaneMessage, PaneSize } from './protocol.ts';
import { type GroupLayout, withGroupWidth } from './viewLayout.ts';

/** Type under which VS Code restores the pane after a restart. */
export const PANE_VIEW_TYPE = 'semanticUnderstanding.comments';

const WIDTH_KEY = 'splitComments.paneWidth';
const DEFAULT_WIDTH = 320;
const MIN_WIDTH = 160;
const MAX_WIDTH = 900;

/** How long to wait for VS Code to create the editor group of a new pane. */
const GROUP_TIMEOUT_MS = 15_000;

/** The pane also changes its width while other groups are being closed, for example together with the window. */
const WIDTH_SETTLING_MS = 500;

/** The webview next to the editor. Knows nothing about comments: it exchanges messages and takes care of its size. */
export class CommentPane implements vscode.Disposable {
    readonly #panel: vscode.WebviewPanel;
    readonly #state: vscode.Memento;
    readonly #subscriptions: vscode.Disposable[] = [];
    #size: PaneSize | undefined;
    /** Whether the pane has a group of its own whose width was already set, so that the user made all further changes. */
    #hasOwnWidth: boolean;
    #widthTimer: NodeJS.Timeout | undefined;
    #isDisposed = false;

    private constructor(context: vscode.ExtensionContext, panel: vscode.WebviewPanel, hasOwnWidth: boolean, onMessage: (message: PaneMessage) => void) {
        this.#panel = panel;
        this.#state = context.workspaceState;
        this.#hasOwnWidth = hasOwnWidth;
        const { webview } = panel;
        webview.options = {
            enableScripts: true,
            localResourceRoots: [
                vscode.Uri.joinPath(context.extensionUri, 'dist', 'webview'),
                vscode.Uri.joinPath(context.extensionUri, 'media', 'split'),
            ],
        };
        const icon = (theme: string): vscode.Uri => vscode.Uri.joinPath(context.extensionUri, 'media', 'split', `comments-${theme}.svg`);
        panel.iconPath = { light: icon('light'), dark: icon('dark') };
        this.#subscriptions.push(
            webview.onDidReceiveMessage((message: PaneMessage) => {
                if (message.type === 'ready' || message.type === 'resize') {
                    this.#resize(message.size);
                }
                onMessage(message);
            }),
        );
        webview.html = contentOf(webview, context.extensionUri);
    }

    /** Opens the pane next to the active editor, which keeps the focus. */
    static open(context: vscode.ExtensionContext, onMessage: (message: PaneMessage) => void): CommentPane {
        const column = { viewColumn: vscode.ViewColumn.Beside, preserveFocus: true };
        const pane = new CommentPane(context, vscode.window.createWebviewPanel(PANE_VIEW_TYPE, 'Comments', column), false, onMessage);
        void pane.#place();
        return pane;
    }

    /** Takes over the pane of the previous session. */
    static restore(context: vscode.ExtensionContext, panel: vscode.WebviewPanel, onMessage: (message: PaneMessage) => void): CommentPane {
        return new CommentPane(context, panel, true, onMessage);
    }

    /** Called when the pane was closed by the user, but not by `dispose`. */
    onDidClose(listener: () => void): void {
        this.#subscriptions.push(
            this.#panel.onDidDispose(() => {
                if (!this.#isDisposed) {
                    this.#release();
                    listener();
                }
            }),
        );
    }

    /** Called when the pane was hidden behind another tab or is visible again. */
    onDidChangeVisibility(listener: () => void): void {
        this.#subscriptions.push(
            this.#panel.onDidChangeViewState(() => {
                if (!this.#panel.visible) {
                    // The content is discarded and reports its size again when it is back
                    this.#size = undefined;
                }
                listener();
            }),
        );
    }

    dispose(): void {
        if (!this.#isDisposed) {
            this.#release();
            this.#panel.dispose();
        }
    }

    /** Size of the visible pane, or `undefined` while there is nothing to see yet. */
    get size(): PaneSize | undefined {
        return this.#panel.visible ? this.#size : undefined;
    }

    get isVisible(): boolean {
        return this.#panel.visible;
    }

    get viewColumn(): vscode.ViewColumn | undefined {
        return this.#panel.viewColumn;
    }

    set title(title: string) {
        if (this.#panel.title !== title) {
            this.#panel.title = title;
        }
    }

    /** Brings the pane to the front, next to the active editor if `isBeside`. */
    reveal({ isBeside = false, preserveFocus = true } = {}): void {
        // Without a column, VS Code would move the pane into the group of the active editor
        this.#panel.reveal(isBeside ? vscode.ViewColumn.Beside : this.#panel.viewColumn, preserveFocus);
    }

    post(message: HostMessage): void {
        void this.#panel.webview.postMessage(message);
    }

    #release(): void {
        this.#isDisposed = true;
        clearTimeout(this.#widthTimer);
        this.#subscriptions.forEach((subscription) => subscription.dispose());
    }

    #resize(size: PaneSize): void {
        const isResized = size.width !== this.#size?.width;
        this.#size = size;
        if (this.#hasOwnWidth && isResized) {
            clearTimeout(this.#widthTimer);
            this.#widthTimer = setTimeout(() => this.#rememberWidth(size.width), WIDTH_SETTLING_MS);
        }
    }

    /** Only counts beside other groups. Alone, the pane is as wide as the window. */
    #rememberWidth(width: number): void {
        if (this.#panel.visible && vscode.window.tabGroups.all.length > 1) {
            void this.#state.update(WIDTH_KEY, width);
        }
    }

    /** New editor groups get half of the space, which is too much for comments. */
    async #place(): Promise<void> {
        const group = await this.#findGroup();
        if (group?.tabs.length !== 1) {
            // The pane shares a group with other tabs, whose size is none of our business
            return;
        }
        const width = Math.min(Math.max(this.#state.get(WIDTH_KEY, DEFAULT_WIDTH), MIN_WIDTH), MAX_WIDTH);
        const layout = await vscode.commands.executeCommand<GroupLayout>('vscode.getEditorLayout');
        const resized = this.#isDisposed ? undefined : withGroupWidth(layout, group.viewColumn - 1, width);
        if (resized !== undefined) {
            await vscode.commands.executeCommand('vscode.setEditorLayout', resized);
        }
        this.#hasOwnWidth = true;
    }

    /** The editor group of the pane, which VS Code creates and reports with some delay. */
    async #findGroup(): Promise<vscode.TabGroup | undefined> {
        const { tabGroups } = vscode.window;
        const find = (): vscode.TabGroup | undefined =>
            tabGroups.all.find(({ viewColumn, tabs }) => viewColumn === this.#panel.viewColumn && tabs.some(isPaneTab));
        const subscriptions: vscode.Disposable[] = [];
        let timer: NodeJS.Timeout | undefined;
        await new Promise<void>((resolve) => {
            const check = (): void => {
                if (this.#isDisposed || find() !== undefined) {
                    resolve();
                }
            };
            subscriptions.push(tabGroups.onDidChangeTabs(check), tabGroups.onDidChangeTabGroups(check), this.#panel.onDidChangeViewState(check));
            timer = setTimeout(resolve, GROUP_TIMEOUT_MS);
            check();
        });
        clearTimeout(timer);
        subscriptions.forEach((subscription) => subscription.dispose());
        return this.#isDisposed ? undefined : find();
    }
}

/** Whether `tab` shows the comment pane, possibly one of the previous session that is not in use yet. */
export function isPaneTab({ input }: vscode.Tab): boolean {
    // VS Code adds a prefix of its own to the type
    return input instanceof vscode.TabInputWebview && input.viewType.endsWith(PANE_VIEW_TYPE);
}

function contentOf(webview: vscode.Webview, extensionUri: vscode.Uri): string {
    const nonce = randomBytes(16).toString('base64');
    const script = webview.asWebviewUri(vscode.Uri.joinPath(extensionUri, 'dist', 'webview', 'pane.js')).toString();
    const style = webview.asWebviewUri(vscode.Uri.joinPath(extensionUri, 'media', 'split', 'pane.css')).toString();
    return `<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8">
    <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'nonce-${nonce}'; script-src 'nonce-${nonce}';">
    <meta name="viewport" content="width=device-width, initial-scale=1.0">
    <link rel="stylesheet" nonce="${nonce}" href="${style}">
    <title>Comments</title>
</head>
<body>
    <header id="header" hidden><span>Comments</span><span id="count"></span></header>
    <main id="code">
        <div id="active-line" hidden></div>
        <div id="scroller"><div id="rows" role="list" aria-label="Line comments" aria-describedby="help"></div></div>
        <div id="notice" hidden><p id="notice-text"></p><button id="enable" type="button" hidden>Show Them Here</button></div>
        <div id="hint" role="status" aria-live="polite"></div>
    </main>
    <p id="help" hidden>Up and Down arrow keys move between comments, with Ctrl or Command between lines. Enter edits the comment of a line or adds one, Delete removes it, and Escape returns to the code.</p>
    <script nonce="${nonce}" src="${script}"></script>
</body>
</html>`;
}
