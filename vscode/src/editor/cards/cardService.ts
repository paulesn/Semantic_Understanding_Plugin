import { basename } from 'node:path';
import * as vscode from 'vscode';
import { containsLine, type LineRange, type SemanticBlock } from '../../core/blocks/models.ts';
import { describeChanges } from '../../core/changes/blockChanges.ts';
import { findChangedBlocks } from '../../core/changes/changedBlocks.ts';
import { textVersion } from '../../core/changes/textVersion.ts';
import { isWithin } from '../../core/freshness/renames.ts';
import type { AnalysisService, CardService, DocumentAnalysis, LlmService } from '../../services.ts';
import { plainMessage } from '../../plainMessage.ts';
import { readSettings } from '../../settings/config.ts';
import { parseReference } from '../editing/blockTarget.ts';
import { BusyBlocks } from './busyBlocks.ts';
import { CardPainter } from './cardPainter.ts';
import { cardHoverMarkdown, HOVER_COMMANDS } from './cardHover.ts';
import { affectsCardStyle, BadgeIcons, readCardStyle } from './cardStyle.ts';
import type { CardStyle } from './cardSvg.ts';
import { CollapsedStateStore } from './collapsedStateStore.ts';
import { type CardHost, EditorCards } from './editorCards.ts';
import { foldingObstacle, foldLines } from './foldCommands.ts';
import { type FormerText, findFormerText } from './formerText.ts';
import { BLOCK_DOCUMENTS, FoldingProvider, type FoldSource, type ProvidedFold } from './foldingProvider.ts';
import { mergeFolds, planFolds } from './foldPlan.ts';
import { indentationFolds } from './indentationFolds.ts';

/** VS Code always comes with an extension that folds these, so there is nothing to make up for. */
const LANGUAGES_WITH_FOLDS: ReadonlySet<string> = new Set(['typescript', 'typescriptreact', 'javascript', 'javascriptreact']);

/** How long the status bar tells what has changed. */
const RESULT_DURATION_MS = 15_000;

/** Creates the service that shows collapsed blocks as cards, and registers the commands for it. */
export function createCardService(
    context: vscode.ExtensionContext,
    log: vscode.LogOutputChannel,
    analysis: AnalysisService,
    llm: LlmService,
): CardService & vscode.Disposable {
    return new Cards(context, log, analysis, llm);
}

class Cards implements CardService, CardHost, FoldSource, vscode.Disposable {
    readonly onDidChange: vscode.Event<vscode.TextEditor>;
    readonly log: vscode.LogOutputChannel;
    readonly painter = new CardPainter();
    readonly folding: FoldingProvider;
    readonly #changes = new vscode.EventEmitter<vscode.TextEditor>();
    readonly #analysis: AnalysisService;
    readonly #llm: LlmService;
    readonly #store: CollapsedStateStore;
    readonly #icons: BadgeIcons;
    readonly #subscriptions: vscode.Disposable;
    readonly #busy = new Map<vscode.TextDocument, BusyBlocks>();
    #styles = new WeakMap<vscode.TextDocument, CardStyle>();
    /** Documents in which blocks can be folded or not. */
    #foldingAvailability = new WeakMap<vscode.TextDocument, boolean>();
    /** One per document and column in which it is or was shown; the ones used last at the end. */
    #views: EditorCards[] = [];
    /** Folding commands in progress. */
    #commands: Promise<void> = Promise.resolve();
    /** Editor the user worked in last. While a webview such as the comment pane has the focus, no editor is active. */
    #lastActive = vscode.window.activeTextEditor;
    /**
     * Edit after which the user has not moved the cursor yet. It tells apart typing from moving the cursor, both of which are
     * reported as changes of the selection by keyboard.
     */
    #lastEdit: vscode.TextDocumentChangeEvent | undefined;
    /** Tells in the status bar what changes were found last. */
    #result: vscode.StatusBarItem | undefined;

    constructor(context: vscode.ExtensionContext, log: vscode.LogOutputChannel, analysis: AnalysisService, llm: LlmService) {
        this.onDidChange = this.#changes.event;
        this.log = log;
        this.#analysis = analysis;
        this.#llm = llm;
        this.#store = new CollapsedStateStore(context.workspaceState);
        this.#icons = new BadgeIcons(context.extensionUri.fsPath);
        this.folding = new FoldingProvider(this);
        const restyle = (): void => {
            this.#styles = new WeakMap();
            this.#views.forEach((view) => view.updateLayout());
        };
        this.#subscriptions = vscode.Disposable.from(
            this.#changes,
            this.painter,
            this.folding,
            analysis.onDidChange((document) => this.#onAnalyzed(document)),
            vscode.workspace.onDidChangeTextDocument((event) => this.#onEdited(event)),
            vscode.workspace.onDidCloseTextDocument((document) => this.#forget(document)),
            vscode.workspace.onDidRenameFiles((event) => this.#onRenamed(event)),
            vscode.window.onDidChangeVisibleTextEditors(() => this.#attachEditors()),
            vscode.window.onDidChangeTextEditorViewColumn(() => this.#attachEditors()),
            vscode.window.tabGroups.onDidChangeTabs(({ closed }) => closed.forEach((tab) => this.#onTabClosed(tab))),
            vscode.window.onDidChangeActiveTextEditor((editor) => {
                if (editor !== undefined) {
                    this.#lastActive = editor;
                    this.#viewOf(editor)?.refresh();
                }
            }),
            vscode.window.onDidChangeTextEditorVisibleRanges(({ textEditor }) => this.#viewOf(textEditor)?.refresh()),
            vscode.window.onDidChangeTextEditorSelection((event) => this.#onSelected(event)),
            vscode.window.onDidChangeTextEditorOptions(({ textEditor }) => this.#viewOf(textEditor)?.onOptionsChanged()),
            vscode.window.onDidChangeActiveColorTheme(restyle),
            vscode.workspace.onDidChangeConfiguration((event) => {
                if (affectsCardStyle(event)) {
                    restyle();
                }
                if (event.affectsConfiguration('editor')) {
                    this.#foldingAvailability = new WeakMap();
                    this.#views.forEach((view) => view.refresh());
                }
            }),
            vscode.languages.registerHoverProvider(BLOCK_DOCUMENTS, { provideHover: (document, position) => this.#hover(document, position) }),
            vscode.commands.registerCommand('semanticUnderstanding.collapseAll', () => this.#runInActiveEditor((editor) => this.collapseAll(editor))),
            vscode.commands.registerCommand('semanticUnderstanding.expandAll', () => this.#runInActiveEditor((editor) => this.expandAll(editor))),
            vscode.commands.registerCommand('semanticUnderstanding.collapseUnchanged', () =>
                this.#runInActiveEditor((editor) => this.collapseUnchanged(editor)),
            ),
            // What it says is about the active editor and its current text
            vscode.window.onDidChangeActiveTextEditor(() => this.#hideResult()),
            { dispose: () => this.#hideResult() },
            vscode.commands.registerCommand('semanticUnderstanding.toggleBlock', (argument: unknown) => this.#toggle(argument)),
        );
        this.#attachEditors();
    }

    dispose(): void {
        this.#subscriptions.dispose();
        this.#views.forEach((view) => view.dispose());
        this.#views = [];
    }

    collapsedBlocks(editor: vscode.TextEditor): readonly SemanticBlock[] {
        return this.#viewOf(editor)?.shownBlocks ?? [];
    }

    isCollapsed(editor: vscode.TextEditor, block: SemanticBlock): boolean {
        return this.#viewOf(editor)?.isCollapsed(block) === true;
    }

    async collapse(editor: vscode.TextEditor, blocks: readonly SemanticBlock[]): Promise<void> {
        await (await this.#currentView(editor))?.setCollapsed(blocks, true);
    }

    async expand(editor: vscode.TextEditor, blocks: readonly SemanticBlock[]): Promise<void> {
        await (await this.#currentView(editor))?.setCollapsed(blocks, false);
    }

    async collapseAll(editor: vscode.TextEditor): Promise<void> {
        this.#hideResult();
        await (await this.#currentView(editor))?.setAllCollapsed(true);
    }

    async expandAll(editor: vscode.TextEditor): Promise<void> {
        this.#hideResult();
        await (await this.#currentView(editor))?.setAllCollapsed(false);
    }

    async collapseUnchanged(editor: vscode.TextEditor): Promise<void> {
        this.#hideResult();
        const view = await this.#currentView(editor);
        const { document } = editor;
        if (view === undefined || (await view.restoreFormerCards())) {
            return;
        }
        let analysis: DocumentAnalysis | undefined;
        let former: FormerText | undefined;
        // The text may be edited while git is running
        while (former === undefined || analysis?.version !== document.version) {
            analysis = await this.#analysis.get(document);
            if (document.isClosed) {
                return;
            }
            if (analysis === undefined) {
                explain('This file is too large to be analyzed.');
                return;
            }
            const { language } = analysis;
            const progress = { location: vscode.ProgressLocation.Window, title: 'Comparing with the last commit' };
            former = await vscode.window.withProgress(progress, () => findFormerText(document, language, this.#analysis));
            // Whoever has gone on to another file would neither see the message nor know what has happened when they return
            if (document.isClosed || vscode.window.activeTextEditor !== editor) {
                return;
            }
        }
        if ('obstacle' in former) {
            explain(former.obstacle);
            return;
        }
        const current = textVersion(analysis.source.lines, analysis.blocks, analysis.language.commentSyntax);
        const changes = findChangedBlocks(former.version, current);
        const canGoBack = await view.showOnly(changes.cards, changes.openLines);
        if (view.isClosed || document.isClosed) {
            return;
        }
        const isActive = vscode.window.activeTextEditor === editor;
        const place = isActive ? '' : `${basename(document.uri.path)}: `;
        if (document.version !== analysis.version) {
            explain(`${place}The file has changed in the meantime. Run the command${isActive ? '' : ' there'} again.`);
            return;
        }
        const hint = isActive && canGoBack ? ' Run the command again to go back.' : '';
        const message = place + describeChanges(changes, former.base) + hint;
        if (isActive) {
            this.#showResult(message);
        }
        if (!isActive || changes.removed.length > 0 || changes.isRearranged) {
            // Nothing in the editor shows what is gone, and the status bar has only little space
            explain(message);
        }
    }

    #showResult(message: string): void {
        this.#hideResult();
        const item = vscode.window.createStatusBarItem('changes', vscode.StatusBarAlignment.Left);
        item.name = 'Semantic Understanding: Changes';
        // The name of a branch must not be taken for an icon
        item.text = message.replaceAll('$(', '$ (');
        // The status bar cuts off long texts
        item.tooltip = message;
        item.show();
        this.#result = item;
        setTimeout(() => item.dispose(), RESULT_DURATION_MS);
    }

    #hideResult(): void {
        this.#result?.dispose();
        this.#result = undefined;
    }

    setBusy(document: vscode.TextDocument, block: SemanticBlock, busy: boolean): void {
        const blocks = this.#busy.get(document) ?? new BusyBlocks();
        this.#busy.set(document, blocks);
        blocks.set(block, busy, this.#analysis.peek(document)?.blocks ?? []);
        this.#viewsOf(document).forEach((view) => view.repaint());
    }

    setDimmed(editor: vscode.TextEditor, isRelated: ((block: SemanticBlock) => boolean) | undefined): void {
        this.#viewOf(editor)?.setDimmed(isRelated);
    }

    styleFor(document: vscode.TextDocument): CardStyle {
        let style = this.#styles.get(document);
        if (style === undefined) {
            style = readCardStyle(document, this.#icons);
            this.#styles.set(document, style);
        }
        return style;
    }

    initiallyCollapsed(view: EditorCards): ReadonlySet<string> {
        // VS Code also copies the folds of an editor that is split
        const other = this.#viewsOf(view.document).findLast((candidate) => candidate !== view && candidate.hasInitialState);
        return other === undefined ? this.#store.load(view.document) : new Set(other.collapsedKeys);
    }

    isBusy(block: SemanticBlock): boolean {
        return [...this.#busy.values()].some((blocks) => blocks.has(block));
    }

    isFoldingAvailable(document: vscode.TextDocument): boolean {
        const isAvailable = this.#foldingAvailability.get(document) ?? foldingObstacle(document) === undefined;
        this.#foldingAvailability.set(document, isAvailable);
        return isAvailable;
    }

    announceFolds(document: vscode.TextDocument): boolean {
        return this.folding.announce(document, this.#foldsOf(document));
    }

    async sweepFolds(cards: EditorCards, editor: vscode.TextEditor, lines: LineRange): Promise<void> {
        const { document } = editor;
        const notify = (): void => this.#viewsOf(document).filter((view) => view !== cards).forEach((view) => view.onSwept(lines));
        notify();
        await this.folding.sweep(document, lines, async (unfold) => {
            // Commands act on the active editor, which may be another one by now
            if (editor === vscode.window.activeTextEditor) {
                await foldLines({ editor, isCursorSeen: cards.isCursorSeen }, { unfold });
            }
        });
        notify();
    }

    runExclusively(task: () => Promise<void>): Promise<void> {
        this.#commands = this.#commands.then(task).catch((error: unknown) => this.log.error('Folding failed.', error));
        return this.#commands;
    }

    onCardsChanged(editor: vscode.TextEditor): void {
        this.#changes.fire(editor);
    }

    onStateChanged(view: EditorCards): void {
        if (view.hasInitialState && view.blocks.length > 0) {
            this.#store.save(view.document, view.collapsedKeys);
        }
    }

    async blockFolds(document: vscode.TextDocument): Promise<readonly ProvidedFold[] | undefined> {
        const analysis = this.#analysis.isSupported(document) ? await this.#analysis.get(document) : undefined;
        return analysis && this.#foldsOf(document);
    }

    async otherFolds(document: vscode.TextDocument): Promise<readonly ProvidedFold[] | undefined> {
        if (!this.#analysis.isSupported(document) || LANGUAGES_WITH_FOLDS.has(document.languageId)) {
            return undefined;
        }
        const analysis = await this.#analysis.get(document);
        if (analysis === undefined) {
            return undefined;
        }
        const tabSize = vscode.workspace.getConfiguration('editor', document).get<unknown>('tabSize');
        const { source, language } = analysis;
        const folds = indentationFolds(source.lines, typeof tabSize === 'number' ? tabSize : 4, language.commentSyntax.indentationBased);
        const cards = this.#viewsOf(document).flatMap(({ plan }) => [...plan.cards.values()].filter(({ isOutermost }) => isOutermost));
        return folds.filter(({ start }) => !cards.some(({ entry, foldLine }) => entry.startLine <= start && start <= foldLine));
    }

    /** Folds of the blocks in all editors showing `document`. */
    #foldsOf(document: vscode.TextDocument): readonly ProvidedFold[] {
        const isActive = (view: EditorCards): number => (view.editor === vscode.window.activeTextEditor ? 0 : 1);
        const views = this.#viewsOf(document).filter(({ editor }) => editor !== undefined);
        const plans = views.sort((a, b) => isActive(a) - isActive(b)).map(({ plan }) => plan);
        if (plans.length > 0) {
            return mergeFolds(plans).map(({ start, end, entry }) => toFold(start, end, entry.block));
        }
        const blocks = (this.#analysis.peek(document)?.blocks ?? []).map((block) => ({ ...block, isCollapsed: false, wantedRows: 1, guards: [], block }));
        return planFolds(blocks).folds.map(({ start, end, entry }) => toFold(start, end, entry.block));
    }

    #viewsOf(document: vscode.TextDocument): EditorCards[] {
        return this.#views.filter((view) => view.document === document);
    }

    #viewOf(editor: vscode.TextEditor): EditorCards | undefined {
        return this.#views.find(
            (view) => view.editor === editor || (view.document === editor.document && view.column === editor.viewColumn && view.editor !== undefined),
        );
    }

    /** The cards of `editor` after the current text has been analyzed. */
    async #currentView(editor: vscode.TextEditor): Promise<EditorCards | undefined> {
        await this.#analysis.get(editor.document);
        // The editor may have been opened just before
        this.#attachEditors();
        return this.#viewOf(editor);
    }

    /** Creates cards for new editors. Those of hidden editors are kept until their tab is closed. */
    #attachEditors(): void {
        // Diff editors and embedded ones do not have a column
        const editors = vscode.window.visibleTextEditors.filter(
            ({ document, viewColumn }) => viewColumn !== undefined && this.#analysis.isSupported(document),
        );
        for (const view of this.#views) {
            if (view.editor !== undefined && !editors.includes(view.editor)) {
                view.detach();
            }
        }
        this.#views = this.#views.filter((view) => view.editor !== undefined || !view.isClosed);
        for (const editor of editors) {
            const { document, viewColumn } = editor;
            const attached = this.#views.find((view) => view.editor === editor);
            if (attached !== undefined) {
                attached.column = viewColumn ?? attached.column;
                continue;
            }
            const known = this.#views.find((view) => view.document === document && view.column === viewColumn && view.editor === undefined);
            const view = known ?? new EditorCards(this, document, viewColumn ?? vscode.ViewColumn.One);
            const analysis = known === undefined ? this.#analysis.peek(document) : undefined;
            if (analysis !== undefined) {
                view.onAnalyzed(analysis);
            }
            this.#views = [...this.#views.filter((other) => other !== view), view];
            view.attach(editor);
        }
    }

    /** A new tab for the same document starts with the state of the other editors, or the one that was saved. */
    #onTabClosed({ input, group }: vscode.Tab): void {
        if (input instanceof vscode.TabInputText) {
            const uri = input.uri.toString();
            this.#views.filter((view) => view.column === group.viewColumn && view.document.uri.toString() === uri).forEach((view) => (view.isClosed = true));
            this.#attachEditors();
        }
    }

    #forget(document: vscode.TextDocument): void {
        this.#viewsOf(document).forEach((view) => view.dispose());
        this.#views = this.#views.filter((view) => view.document !== document);
        this.#busy.delete(document);
    }

    /** By now, VS Code may already show the files under their new names, for which there may even have been other documents. */
    #onRenamed(event: vscode.FileRenameEvent): void {
        this.#store.onRenamed(event);
        const renamed = this.#views.filter(({ document }) => event.files.some(({ newUri }) => isWithin(document.uri.path, newUri.path)));
        renamed.forEach((view) => (view.hasInitialState = false));
        new Set(renamed.map(({ document }) => document)).forEach((document) => this.#onAnalyzed(document));
    }

    #onAnalyzed(document: vscode.TextDocument): void {
        const analysis = this.#analysis.peek(document);
        const blocks = analysis?.blocks ?? [];
        this.#busy.get(document)?.onAnalyzed(blocks);
        if (analysis !== undefined) {
            this.#viewsOf(document).forEach((view) => view.onAnalyzed(analysis));
            // The document may just have become supported by changing its language
            this.#attachEditors();
        }
    }

    #onEdited(event: vscode.TextDocumentChangeEvent): void {
        const { document, contentChanges, reason } = event;
        if (contentChanges.length > 0) {
            if (document === vscode.window.activeTextEditor?.document) {
                this.#hideResult();
            }
            this.#lastEdit = event;
            this.#busy.get(document)?.onEdited(contentChanges);
            this.#viewsOf(document).forEach((view) => view.onEdited(contentChanges, reason !== undefined));
        }
    }

    /** Expands cards that are clicked, or whose hidden text the user is about to change. */
    #onSelected({ textEditor, selections, kind }: vscode.TextEditorSelectionChangeEvent): void {
        const [selection] = selections;
        const view = this.#viewOf(textEditor);
        const lastEdit = this.#lastEdit?.document === textEditor.document ? this.#lastEdit : undefined;
        view?.onFocused();
        if (kind === vscode.TextEditorSelectionChangeKind.Mouse || kind === vscode.TextEditorSelectionChangeKind.Keyboard) {
            this.#lastEdit = undefined;
            view?.onCursorMoved();
        }
        if (selection === undefined || selections.length !== 1 || view === undefined) {
            return;
        }
        const { document } = textEditor;
        const { start, end } = selection;
        const card = view.cardAt(start.line);
        if (card === undefined || end.line > card.rows.end) {
            return;
        }
        // Clicks on the image of a row are reported as clicks on the start of the line, which the hidden text begins with.
        // The second click of a double click selects a word. It matters if the cursor was already there.
        const isClicked = kind === vscode.TextEditorSelectionChangeKind.Mouse && start.character === 0 && start.line === end.line;
        const isTyped =
            kind === vscode.TextEditorSelectionChangeKind.Keyboard &&
            lastEdit?.contentChanges.some(({ range }) => containsLine(card.rows, range.start.line)) === true;
        // For example by the search or by going to a definition
        const isRevealed =
            !selection.isEmpty && kind !== vscode.TextEditorSelectionChangeKind.Mouse && kind !== vscode.TextEditorSelectionChangeKind.Keyboard;
        if (isTyped || isRevealed || (isClicked && readSettings(document).cards.expandOnClick)) {
            void view.setCollapsed([card.block], false);
        }
    }

    #hover(document: vscode.TextDocument, { line, character }: vscode.Position): vscode.Hover | undefined {
        const views = this.#viewsOf(document).filter(({ editor }) => editor !== undefined);
        views.forEach((view) => void view.checkVisibleLines());
        const card = character === 0 ? views.map((view) => view.cardAt(line)).find((candidate) => candidate !== undefined) : undefined;
        if (card === undefined) {
            return undefined;
        }
        const markdown = cardHoverMarkdown(card.block, {
            uri: document.uri.toString(),
            languageId: document.languageId,
            isModelConfigured: this.#llm.isConfigured(),
            isBusy: this.isBusy(card.block),
        });
        const content = new vscode.MarkdownString(markdown, true);
        content.isTrusted = { enabledCommands: HOVER_COMMANDS };
        return new vscode.Hover(content, new vscode.Range(card.rows.start, 0, card.rows.end, document.lineAt(card.rows.end).text.length));
    }

    async #runInActiveEditor(action: (editor: vscode.TextEditor) => Promise<void>): Promise<void> {
        const { activeTextEditor, visibleTextEditors } = vscode.window;
        const editor = activeTextEditor ?? visibleTextEditors.find((candidate) => candidate === this.#lastActive);
        if (editor === undefined || !this.#analysis.isSupported(editor.document)) {
            showMessage('Semantic blocks are not supported in this editor.');
        } else if (editor.viewColumn === undefined) {
            showMessage('Blocks cannot be shown as cards in comparisons and embedded editors.');
        } else if (checkFolding(editor.document)) {
            if (activeTextEditor === undefined) {
                await action(await vscode.window.showTextDocument(editor.document, editor.viewColumn));
                return;
            }
            // The commands of VS Code for folding need the focus, which may be elsewhere even now: the inputs for commit messages
            // and chats do not count as editors
            await vscode.commands.executeCommand('workbench.action.focusActiveEditorGroup');
            await action(activeTextEditor);
        }
    }

    /** Collapses or expands the block given by a command argument, or else the one at the cursor. */
    async #toggle(argument: unknown): Promise<void> {
        const reference = parseReference(argument);
        if (reference !== undefined && vscode.window.activeTextEditor?.document.uri.toString() !== reference.uri.toString()) {
            const isShown = ({ document }: vscode.TextEditor): boolean => document.uri.toString() === reference.uri.toString();
            const column = vscode.window.visibleTextEditors.find(isShown)?.viewColumn;
            await vscode.window.showTextDocument(reference.uri, column === undefined ? {} : { viewColumn: column });
        }
        await this.#runInActiveEditor(async (editor) => {
            const analysis = await this.#analysis.get(editor.document);
            const blocks = analysis?.blocks ?? [];
            const block =
                reference === undefined
                    ? this.#blockAtCursor(editor, blocks)
                    : blocks.find(({ startLine, endLine }) => startLine === reference.startLine && endLine === reference.endLine);
            if (block === undefined) {
                showMessage(reference === undefined ? 'There is no semantic block at the cursor.' : 'The block has changed in the meantime. Please try again.');
            } else {
                await (this.isCollapsed(editor, block) ? this.expand(editor, [block]) : this.collapse(editor, [block]));
            }
        });
    }

    #blockAtCursor(editor: vscode.TextEditor, blocks: readonly SemanticBlock[]): SemanticBlock | undefined {
        const { line } = editor.selection.active;
        const card = this.#viewOf(editor)?.cardAt(line);
        return card?.block ?? blocks.filter(({ startLine, endLine }) => startLine <= line && line <= endLine && startLine < endLine).at(-1);
    }
}

function toFold(start: number, end: number, { kind }: SemanticBlock): ProvidedFold {
    return kind === 'REGION' ? { start, end, kind: vscode.FoldingRangeKind.Region } : { start, end };
}

/** Whether blocks can be folded in `document`; tells the user what to change if not. */
function checkFolding(document: vscode.TextDocument): boolean {
    const obstacle = foldingObstacle(document);
    if (obstacle !== undefined) {
        const openSettings = 'Open Settings';
        void vscode.window
            .showWarningMessage(`Blocks cannot be collapsed because of the setting "${obstacle}".`, openSettings)
            .then((choice) => choice === openSettings && vscode.commands.executeCommand('workbench.action.openSettings', obstacle));
    }
    return obstacle === undefined;
}

function showMessage(message: string): void {
    void vscode.window.showInformationMessage(plainMessage(message));
}

/** Like `showMessage` for longer texts: VS Code only shows the first line of a message without a button. */
function explain(message: string): void {
    void vscode.window.showInformationMessage(plainMessage(message), 'OK');
}
