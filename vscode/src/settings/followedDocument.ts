import * as vscode from 'vscode';
import { renamedPath } from '../core/freshness/renames.ts';

/** Time after which a file has certainly been renamed. VS Code announces that, but does not tell if it fails. */
const RENAMING_MS = 2000;
const POLLING_MS = 20;

/**
 * A document in which the user goes on working while a model describes some of it. VS Code closes a document when its file is
 * renamed and opens another one with the same text under the new path, which takes its place here.
 */
export class FollowedDocument implements vscode.Disposable {
    /** Fires when another document has taken the place of the former one. */
    readonly onDidRename: vscode.Event<void>;
    /** Aborted when the user closes the document. */
    readonly closed: AbortSignal;
    readonly #renames = new vscode.EventEmitter<void>();
    readonly #subscriptions: vscode.Disposable;
    #document: vscode.TextDocument;
    #isRenaming = false;

    /** Calls `onEdited` for all changes to the text. */
    constructor(document: vscode.TextDocument, onEdited: (changes: readonly vscode.TextDocumentContentChangeEvent[]) => void) {
        const closing = new AbortController();
        this.#document = document;
        this.closed = closing.signal;
        this.onDidRename = this.#renames.event;
        this.#subscriptions = vscode.Disposable.from(
            this.#renames,
            vscode.workspace.onDidChangeTextDocument((event) => {
                if (event.document === this.#document && event.contentChanges.length > 0) {
                    onEdited(event.contentChanges);
                }
            }),
            vscode.workspace.onWillRenameFiles(({ files }) => (this.#isRenaming ||= this.#uriAfter(files) !== undefined)),
            vscode.workspace.onDidRenameFiles(({ files }) => this.#onRenamed(this.#uriAfter(files))),
            vscode.workspace.onDidCloseTextDocument((closed) => {
                if (closed === this.#document && !this.#isRenaming) {
                    closing.abort();
                }
            }),
        );
    }

    dispose(): void {
        this.#subscriptions.dispose();
    }

    /** The document at the moment. While its file is being renamed, it may be closed already. */
    get document(): vscode.TextDocument {
        return this.#document;
    }

    /** The document as soon as its file is not being renamed, or `undefined` if the user has closed it. */
    async settled(): Promise<vscode.TextDocument | undefined> {
        for (const end = Date.now() + RENAMING_MS; this.#isRenaming && Date.now() < end; ) {
            await new Promise((resolve) => setTimeout(resolve, POLLING_MS));
        }
        this.#isRenaming = false;
        return isOpen(this.#document) ? this.#document : undefined;
    }

    /** What the document will be called after `files` have been renamed, or `undefined` if that does not affect it. */
    #uriAfter(files: vscode.FileRenameEvent['files']): vscode.Uri | undefined {
        const { uri } = this.#document;
        const renamed = files.reduce((current, { oldUri, newUri }) => {
            const path = renamedPath(current.path, oldUri.path, newUri.path);
            return path === undefined ? current : newUri.with({ path });
        }, uri);
        return renamed === uri ? undefined : renamed;
    }

    #onRenamed(uri: vscode.Uri | undefined): void {
        if (uri !== undefined) {
            this.#isRenaming = false;
            this.#document = vscode.workspace.textDocuments.find((document) => document.uri.toString() === uri.toString()) ?? this.#document;
            this.#renames.fire();
        }
    }
}

/** Whether the document still has a tab. VS Code keeps documents in memory for a while after the user has closed them. */
function isOpen(document: vscode.TextDocument): boolean {
    const uri = document.uri.toString();
    const isShownIn = ({ input }: vscode.Tab): boolean =>
        (input instanceof vscode.TabInputText && input.uri.toString() === uri) ||
        (input instanceof vscode.TabInputTextDiff && [input.original, input.modified].some((side) => side.toString() === uri));
    const hasTab = vscode.window.tabGroups.all.some(({ tabs }) => tabs.some(isShownIn));
    // Notebooks and custom editors have tabs of their own kind
    return !document.isClosed && (hasTab || vscode.window.visibleTextEditors.some((editor) => editor.document === document));
}
