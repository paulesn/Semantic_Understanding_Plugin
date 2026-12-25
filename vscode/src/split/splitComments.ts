import { basename } from 'node:path';
import * as vscode from 'vscode';
import { trim } from '../core/text.ts';
import { plainMessage } from '../plainMessage.ts';
import type { Services } from '../services.ts';
import { CommentEdit, commentsIn, obstacleToComment } from './commentEdit.ts';
import { CommentPane, PANE_VIEW_TYPE, isPaneTab } from './commentPane.ts';
import { type Draft, DraftStore } from './draftStore.ts';
import { CommentHider, EditorView } from './editorView.ts';
import { EnabledFiles } from './enabledFiles.ts';
import type { PaneMessage, PaneState } from './protocol.ts';

/** Closing all editors closes the pane as well, but possibly before the file it belongs to. */
const CLOSE_DELAY_MS = 150;

/** How long VS Code may take to hand over the pane of the previous session once the extension is running. */
const RESTORE_TIMEOUT_MS = 3000;

/** Why a comment could not be saved, given the name of its file. */
const FAILURES = {
    lineChanged: (fileName: string) => `its line in ${fileName} has been changed in the meantime`,
    closed: (fileName: string) => `${fileName} has been closed`,
    failed: (fileName: string) => `${fileName} cannot be changed`,
} as const;

/** Registers the pane showing line comments next to the code instead of at the end of its lines. */
export function registerSplitComments(services: Services): vscode.Disposable {
    return new SplitComments(services);
}

/**
 * Decides which editor the pane belongs to. There is a single pane, which follows the active editor among the files it
 * was switched on for. Comments are only taken out of the code while the pane shows them, so that they are never lost
 * from sight.
 */
class SplitComments implements vscode.Disposable {
    readonly #services: Services;
    readonly #enabledFiles: EnabledFiles;
    readonly #drafts: DraftStore;
    readonly #hider = new CommentHider();
    readonly #subscriptions: vscode.Disposable;
    #pane: CommentPane | undefined;
    #view: EditorView | undefined;
    #edit: CommentEdit | undefined;
    /** Editor the user worked in last. While the pane has the focus, no editor is active. */
    #lastActive: vscode.TextEditor | undefined;
    /** Messages of the pane being processed, one after the other: saving a comment takes several steps. */
    #messages: Promise<void> = Promise.resolve();
    /** Whether VS Code may still be about to restore the pane of the previous session. */
    #mayBeRestored = true;
    readonly #startedAt = Date.now();
    #restoreTimer: NodeJS.Timeout | undefined;
    /** Whether it is being found out why the pane was closed. */
    #isClosing = false;
    #isDisposed = false;

    constructor(services: Services) {
        this.#services = services;
        this.#enabledFiles = new EnabledFiles(services.context.workspaceState);
        this.#drafts = new DraftStore(services.context.workspaceState);
        const follow = (): void => this.#follow();
        this.#subscriptions = vscode.Disposable.from(
            this.#hider,
            vscode.commands.registerCommand('semanticUnderstanding.toggleSplitComments', () => this.#toggle()),
            vscode.window.registerWebviewPanelSerializer(PANE_VIEW_TYPE, {
                deserializeWebviewPanel: async (panel) => this.#restore(panel),
            }),
            vscode.window.onDidChangeActiveTextEditor(follow),
            vscode.window.onDidChangeVisibleTextEditors(follow),
            // Whether an editor is part of a diff is only known from its tab, which may be reported later
            vscode.window.tabGroups.onDidChangeTabs(follow),
            vscode.window.tabGroups.onDidChangeTabGroups(follow),
            vscode.workspace.onDidRenameFiles(({ files }) => {
                files.forEach(({ oldUri, newUri }) => this.#enabledFiles.rename(oldUri, newUri));
                this.#follow();
            }),
        );
        this.#drafts.leftOver.forEach((draft) => void this.#offerDraft(draft));
        this.#follow();
    }

    dispose(): void {
        this.#isDisposed = true;
        clearTimeout(this.#restoreTimer);
        this.#subscriptions.dispose();
        this.#drafts.dispose();
        this.#edit?.dispose();
        this.#view?.dispose();
        // The pane is left to VS Code, which restores it in the next session
    }

    #toggle(): void {
        const editor = vscode.window.activeTextEditor ?? this.#view?.editor;
        if (editor === undefined || !this.#isEligible(editor)) {
            void vscode.window.showInformationMessage('Open a file in a supported language to show its comments in a pane of their own.');
            return;
        }
        const { uri } = editor.document;
        const isShown = this.#pane?.isVisible === true && this.#view?.editor === editor;
        this.#enabledFiles.set(uri, !isShown);
        if (!isShown) {
            this.#follow();
            if (this.#pane?.isVisible === false) {
                this.#pane.reveal();
            }
        } else if (this.#findEditor() === undefined) {
            this.#closePane();
        } else {
            this.#follow();
        }
    }

    /** Lets the pane show the comments of the right editor, opening or closing it if necessary. */
    #follow(): void {
        if (this.#isClosing || this.#isDisposed) {
            return;
        }
        this.#lastActive = vscode.window.activeTextEditor ?? this.#lastActive;
        const editor = this.#findEditor();
        if (editor === undefined) {
            this.#show(undefined);
            const { all: groups } = vscode.window.tabGroups;
            if (groups.every(({ tabs }) => tabs.every(isPaneTab))) {
                // Nothing is left the pane could be about
                this.#closePane();
            }
            return;
        }
        const isOther = this.#view?.editor.document !== editor.document;
        this.#pane ??= this.#openPane();
        if (this.#pane !== undefined && !this.#pane.isVisible && isOther && editor === vscode.window.activeTextEditor) {
            // Something else was opened in the group of the pane, maybe this very editor
            this.#pane.reveal({ isBeside: this.#pane.viewColumn === editor.viewColumn });
        }
        this.#show(editor);
    }

    /** The editor whose comments should be in the pane: the active one if possible, but never one that is not visible. */
    #findEditor(): vscode.TextEditor | undefined {
        const { activeTextEditor, visibleTextEditors } = vscode.window;
        const isCandidate = (editor: vscode.TextEditor): boolean =>
            this.#enabledFiles.has(editor.document.uri) && this.#isEligible(editor);
        const current = this.#view?.editor;
        const byPriority = [activeTextEditor, visibleTextEditors.find((editor) => editor === current), ...visibleTextEditors];
        return byPriority.find((editor) => editor !== undefined && isCandidate(editor));
    }

    /** Diffs are excluded because they have to show all changes, and embedded editors because they are not beside the pane. */
    #isEligible({ document, viewColumn }: vscode.TextEditor): boolean {
        const group = vscode.window.tabGroups.all.find((candidate) => candidate.viewColumn === viewColumn);
        const input = group?.activeTab?.input;
        return (
            viewColumn !== undefined &&
            input instanceof vscode.TabInputText &&
            input.uri.toString() === document.uri.toString() &&
            this.#services.analysis.isSupported(document)
        );
    }

    #show(editor: vscode.TextEditor | undefined): void {
        if (this.#edit?.document !== editor?.document) {
            this.#settleEdit();
        }
        if (this.#view?.editor !== editor) {
            this.#view?.dispose();
            this.#view = editor && new EditorView(this.#services, this.#hider, editor, () => this.#render());
        }
        this.#view?.setPaneSize(this.#pane?.size);
        this.#render();
    }

    #openPane(): CommentPane | undefined {
        if (this.#mayBeRestored) {
            const leftover = vscode.window.tabGroups.all.flatMap(({ tabs }) => tabs).find(isPaneTab);
            if (leftover?.isActive === true && Date.now() - this.#startedAt < RESTORE_TIMEOUT_MS) {
                // VS Code passes it to the serializer as soon as it is displayed. That never happens if only the extension
                // was restarted: then the pane is still there, but nobody listens to it any more.
                this.#restoreTimer ??= setTimeout(() => this.#follow(), RESTORE_TIMEOUT_MS);
                return undefined;
            }
            this.#mayBeRestored = false;
            if (leftover !== undefined) {
                void vscode.window.tabGroups.close(leftover).then(() => this.#follow());
                return undefined;
            }
        }
        return this.#connect(CommentPane.open(this.#services.context, (message) => this.#onMessage(message)));
    }

    #restore(panel: vscode.WebviewPanel): void {
        this.#mayBeRestored = false;
        if (this.#pane !== undefined) {
            panel.dispose();
            return;
        }
        this.#pane = this.#connect(CommentPane.restore(this.#services.context, panel, (message) => this.#onMessage(message)));
        this.#follow();
    }

    #connect(pane: CommentPane): CommentPane {
        pane.onDidClose(() => void this.#onPaneClosed());
        pane.onDidChangeVisibility(() => {
            if (!pane.isVisible) {
                this.#settleEdit();
            }
            this.#view?.setPaneSize(pane.size);
            this.#render();
        });
        return pane;
    }

    #closePane(): void {
        this.#pane?.dispose();
        this.#forgetPane();
    }

    #forgetPane(): void {
        this.#pane = undefined;
        this.#settleEdit();
        this.#view?.dispose();
        this.#view = undefined;
    }

    /** Closing the pane switches it off for the file it belongs to, unless that is closed at the same time. */
    async #onPaneClosed(): Promise<void> {
        const document = this.#view?.editor.document;
        this.#forgetPane();
        this.#isClosing = true;
        await new Promise((resolve) => setTimeout(resolve, CLOSE_DELAY_MS));
        this.#isClosing = false;
        if (document !== undefined && isOpenInTab(document.uri)) {
            this.#enabledFiles.set(document.uri, false);
        }
        this.#follow();
    }

    #render(): void {
        const pane = this.#pane;
        const view = this.#view;
        if (pane?.size === undefined) {
            return;
        }
        if (view === undefined) {
            pane.title = 'Comments';
            pane.post(this.#inactiveState());
            return;
        }
        const { settings, visible, editor } = view;
        const fileName = basename(editor.document.uri.path);
        const edit = this.#edit?.document === editor.document ? this.#edit : undefined;
        pane.title = `Comments: ${fileName}`;
        pane.post({
            type: 'state',
            notice: view.notice,
            fileName,
            font: settings.font,
            lineHeight: settings.lineHeight,
            headerHeight: settings.headerHeight,
            count: view.comments.length,
            columns: view.columns,
            activeLine: editor.selection.active.line,
            lines: visible.lines,
            comments: view.visibleComments,
            ...(edit && { edit: { id: edit.id, line: edit.line, text: edit.initialText, top: view.topOf(edit.line) } }),
        });
    }

    #inactiveState(): PaneState {
        const editor = this.#findInactiveEditor();
        return {
            type: 'state',
            notice: 'inactive',
            fileName: editor === undefined ? '' : basename(editor.document.uri.path),
            font: { family: '', size: 0, weight: '', features: '', letterSpacing: 0, tabSize: 4 },
            lineHeight: 0,
            headerHeight: 0,
            count: 0,
            columns: 0,
            lines: [],
            comments: [],
        };
    }

    /** The editor whose comments the pane offers to show when there is no other. */
    #findInactiveEditor(): vscode.TextEditor | undefined {
        const editor = this.#lastActive;
        return editor !== undefined && vscode.window.visibleTextEditors.includes(editor) && this.#isEligible(editor) ? editor : undefined;
    }

    #onMessage(message: PaneMessage): void {
        if (message.type === 'scroll') {
            void this.#view?.scroller.scrollBy(message.lines);
            return;
        }
        this.#enqueue(message.type, () => this.#process(message));
    }

    /** Runs `task` after the messages received so far have been processed. */
    #enqueue(name: string, task: () => Promise<void>): void {
        this.#messages = this.#messages.then(task).catch((error: unknown) => this.#services.log.error(`Comment pane: "${name}" failed.`, error));
    }

    async #process(message: Exclude<PaneMessage, { type: 'scroll' }>): Promise<void> {
        const view = this.#view;
        switch (message.type) {
            case 'ready':
                // The text field is gone if the content was loaded again
                await this.#commitDraft();
                this.#show(this.#view?.editor);
                break;
            case 'resize':
                this.#show(view?.editor);
                break;
            case 'edit':
                await this.#beginEdit(message.line);
                break;
            case 'draft':
                if (this.#edit?.id === message.id) {
                    const { document, line } = this.#edit;
                    this.#edit.draft = message.text;
                    this.#drafts.setCurrent({ uri: document.uri.toString(), line, text: message.text });
                }
                break;
            case 'commit':
                await this.#commitEdit(message.id, message.text, message.keepFocus);
                break;
            case 'cancel':
                if (this.#edit?.id === message.id) {
                    const { line } = this.#edit;
                    this.#drafts.setCurrent(undefined);
                    this.#endEdit();
                    this.#render();
                    this.#pane?.post({ type: 'focus', line });
                }
                break;
            case 'delete':
                // While a text field is open, the key was pressed before it appeared and was meant for its text
                if (this.#edit === undefined) {
                    await this.#deleteComment(message.id);
                }
                break;
            case 'move': {
                const { line, direction, to } = message;
                const next = to === 'comment' ? view?.nextComment(line, direction) : view?.nextLine(line, direction);
                if (next !== undefined) {
                    view?.scroller.reveal(next);
                    this.#pane?.post({ type: 'focus', line: next });
                }
                break;
            }
            case 'undo':
            case 'redo':
                await this.#runInEditor(message.type);
                break;
            case 'leave':
                await this.#focusEditor();
                break;
            case 'enable': {
                const editor = this.#findInactiveEditor();
                if (editor !== undefined) {
                    this.#enabledFiles.set(editor.document.uri, true);
                    this.#follow();
                }
                break;
            }
        }
    }

    async #beginEdit(line: number): Promise<void> {
        await this.#commitDraft();
        const view = this.#view;
        const document = view?.editor.document;
        if (view === undefined || document === undefined || line < 0 || line >= document.lineCount) {
            return;
        }
        if (view.isInCard(line)) {
            this.#pane?.post({ type: 'hint', text: 'Expand the card to edit the comments of its code.' });
            return;
        }
        const { version } = document;
        if (view.commentAt(line)?.isOutdated !== false) {
            // There is no comment as far as known, or it has just been changed in the code
            await view.refresh();
        }
        const comment = view.commentAt(line);
        if (this.#view !== view || document.version !== version) {
            return;
        }
        const analysis = this.#services.analysis.peek(document);
        if (analysis === undefined) {
            return;
        }
        const obstacle = comment === undefined ? obstacleToComment(analysis, line) : undefined;
        if (obstacle !== undefined) {
            this.#pane?.post({ type: 'hint', text: obstacle });
            return;
        }
        this.#edit = new CommentEdit(document, line, comment);
        this.#render();
    }

    /** Saves what was typed into a text field that has disappeared or is about to, e.g. because the pane was closed. */
    #settleEdit(): void {
        if (this.#edit !== undefined) {
            this.#enqueue('settle', () => this.#commitDraft());
        }
    }

    async #commitDraft(): Promise<void> {
        if (this.#edit !== undefined) {
            await this.#commitEdit(this.#edit.id, this.#edit.draft, false);
        }
    }

    async #commitEdit(id: number, text: string, keepFocus: boolean): Promise<void> {
        const edit = this.#edit;
        if (edit?.id !== id) {
            return;
        }
        const line = await this.#apply(edit, text);
        if (this.#edit === edit) {
            this.#endEdit();
        }
        this.#render();
        if (keepFocus) {
            this.#pane?.post({ type: 'focus', line });
        }
    }

    async #deleteComment(id: number): Promise<void> {
        const view = this.#view;
        const comment = view?.findComment(id);
        if (view === undefined || comment === undefined || comment.isOutdated) {
            return;
        }
        const edit = new CommentEdit(view.editor.document, comment.line, comment);
        const lineNow = await this.#apply(edit, '').finally(() => edit.dispose());
        this.#render();
        this.#pane?.post({ type: 'focus', line: view.nextComment(lineNow - 1, 1) ?? view.nextComment(lineNow, -1) ?? lineNow });
    }

    /** Changes the document and waits until the pane is up to date again. Resolves to the line of the comment. */
    async #apply(edit: CommentEdit, text: string): Promise<number> {
        const { status, line } = await edit.commit(this.#services.analysis, text);
        if (status !== 'applied' && status !== 'unchanged') {
            void this.#offerText(`The comment was not saved because ${FAILURES[status](basename(edit.document.uri.path))}.`, text);
        }
        if (status === 'applied' && this.#view?.editor.document === edit.document) {
            await this.#view.refresh();
        }
        return line;
    }

    /** Offers what was being typed when an earlier session ended. */
    async #offerDraft(draft: Draft): Promise<void> {
        const { line, text } = draft;
        const uri = vscode.Uri.parse(draft.uri);
        if (!(await this.#hasComment(uri, line, text))) {
            const place = `line ${line + 1} of ${basename(uri.path)}`;
            await this.#offerText(`The comment for ${place} was not saved because VS Code was closed while you were typing.`, text);
        }
        this.#drafts.dismiss(draft);
    }

    /** Whether the comment with the given text is in the file, possibly among unsaved changes restored by VS Code. */
    async #hasComment(uri: vscode.Uri, line: number, text: string): Promise<boolean> {
        try {
            // The names of untitled files belong to other files now
            const document = uri.scheme === 'untitled' ? undefined : await vscode.workspace.openTextDocument(uri);
            const analysis = document && (await this.#services.analysis.get(document));
            const comment = analysis && commentsIn(analysis, true).find((candidate) => candidate.line === line);
            return trim(text) === (comment?.text ?? '');
        } catch {
            return false;
        }
    }

    /** Explains why `text` did not become a comment, and lets the user take it elsewhere. */
    async #offerText(message: string, text: string): Promise<void> {
        const copy = 'Copy Text';
        const actions = text.trim() === '' ? [] : [copy];
        if ((await vscode.window.showWarningMessage(plainMessage(message), ...actions)) === copy) {
            await vscode.env.clipboard.writeText(text);
        }
    }

    #endEdit(): void {
        this.#edit?.dispose();
        this.#edit = undefined;
        this.#drafts.release();
    }

    /** Commands like "Undo" act on the active editor, which the pane is while it has the focus. */
    async #runInEditor(command: string): Promise<void> {
        await this.#focusEditor();
        await vscode.commands.executeCommand(command);
        await this.#view?.refresh();
        this.#pane?.reveal({ preserveFocus: false });
        this.#pane?.post({ type: 'resume' });
    }

    async #focusEditor(): Promise<void> {
        const editor = this.#view?.editor;
        if (editor?.viewColumn !== undefined) {
            await vscode.window.showTextDocument(editor.document, { viewColumn: editor.viewColumn });
        }
    }
}

function isOpenInTab(uri: vscode.Uri): boolean {
    return vscode.window.tabGroups.all.some(({ tabs }) =>
        tabs.some(({ input }) => input instanceof vscode.TabInputText && input.uri.toString() === uri.toString()),
    );
}
