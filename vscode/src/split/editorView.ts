import * as vscode from 'vscode';
import type { SourceText } from '../core/source.ts';
import type { DocumentAnalysis, Services } from '../services.ts';
import { affectsSettings, readSettings } from '../settings/config.ts';
import { commentsIn } from './commentEdit.ts';
import { EditorScroller, type ScrolledEditor } from './editorScroller.ts';
import { type EditorSettings, affectsEditorSettings, readEditorSettings } from './editorSettings.ts';
import type { PaneComment, PaneNotice, PaneSize } from './protocol.ts';
import { CommentTracker, type TrackedComment, moveThrough } from './trackedComments.ts';
import { type Anchor, type GroupLayout, type VisibleLines, hasCreptUp, layOutLines, widthOfGroup } from './viewLayout.ts';
import { WrapColumnFinder, columnsOf, estimateWrapColumn, wrapColumnsOf } from './wordWrap.ts';

/** Rows far outside of the pane, for lines whose position is unknown. */
const OUT_OF_VIEW = 1_000_000;

/** Shortest time between two requests for code lenses, which language servers may need a while to answer. */
const LENS_REFRESH_INTERVAL_MS = 5000;

/** Default of `editor.scrollBeyondLastColumn`: space VS Code leaves to the right of the longest line. */
const SCROLL_BEYOND_LAST_COLUMN = 4;

const NOTHING_VISIBLE: VisibleLines = { lines: [], rowsAbove: 0, isAnchored: false };

/** Decorations replacing comments that were moved to the pane. */
export class CommentHider implements vscode.Disposable {
    readonly #withIndicator: vscode.TextEditorDecorationType;
    readonly #withoutIndicator: vscode.TextEditorDecorationType;

    constructor() {
        // The only way to take text out of a line: VS Code adds the value of this property to the style sheet as it is
        const hidden: vscode.DecorationRenderOptions = {
            textDecoration: 'none; display: none',
            rangeBehavior: vscode.DecorationRangeBehavior.ClosedClosed,
        };
        this.#withoutIndicator = vscode.window.createTextEditorDecorationType(hidden);
        this.#withIndicator = vscode.window.createTextEditorDecorationType({ ...hidden, after: { contentText: ' 💬' } });
    }

    dispose(): void {
        this.#withIndicator.dispose();
        this.#withoutIndicator.dispose();
    }

    /** Hides exactly `ranges` in `editor`. */
    apply(editor: vscode.TextEditor, ranges: readonly vscode.Range[], showIndicator: boolean): void {
        editor.setDecorations(this.#withIndicator, showIndicator ? ranges : []);
        editor.setDecorations(this.#withoutIndicator, showIndicator ? [] : ranges);
    }
}

/**
 * The text editor whose comments are shown in the pane: keeps track of its comments and of where its lines are, and
 * hides the comments in the code as long as the pane shows them.
 */
export class EditorView implements ScrolledEditor, vscode.Disposable {
    readonly editor: vscode.TextEditor;
    readonly scroller: EditorScroller;
    readonly #services: Services;
    readonly #hider: CommentHider;
    readonly #onChange: () => void;
    readonly #subscriptions: vscode.Disposable;
    readonly #tracker = new CommentTracker();
    readonly #wrapFinder = new WrapColumnFinder();
    #settings: EditorSettings;
    /** Text the comments were read from. */
    #source: SourceText | undefined;
    #isTooLarge = false;
    #visible = NOTHING_VISIBLE;
    /** Whether lines are wrapped although the setting says otherwise. */
    #isWrapped = false;
    /** Whether the editor was found to be as high as the pane, which is not the case in unusual window layouts. */
    #isHeightConfirmed = false;
    #wrapColumn: number | undefined;
    #groupWidth: number | undefined;
    /** Size of the pane, which has the same height as the editor; `undefined` while it is not visible. */
    #paneSize: PaneSize | undefined;
    #lensLines: ReadonlySet<number> = new Set();
    #lensesReadAt = 0;
    #lensTimer: NodeJS.Timeout | undefined;
    #columns = 0;
    /** Identifies the comments currently hidden in the code. */
    #hiddenKey = '';
    #isDisposed = false;

    /** @param onChange Called when the pane has to be updated. */
    constructor(services: Services, hider: CommentHider, editor: vscode.TextEditor, onChange: () => void) {
        this.editor = editor;
        this.#services = services;
        this.#hider = hider;
        this.#onChange = onChange;
        this.#settings = readEditorSettings(editor);
        this.scroller = new EditorScroller(this, () => this.#onSettled());
        const { document } = editor;
        this.#subscriptions = vscode.Disposable.from(
            services.analysis.onDidChange((changed) => {
                if (changed === document) {
                    this.#readComments(services.analysis.peek(document));
                }
            }),
            services.cards.onDidChange((changed) => {
                if (changed === editor) {
                    this.#update();
                }
            }),
            vscode.workspace.onDidChangeTextDocument((event) => {
                if (event.document === document && event.contentChanges.length > 0) {
                    this.#onEdited(event.contentChanges);
                }
            }),
            vscode.window.onDidChangeTextEditorVisibleRanges((event) => {
                if (event.textEditor === editor) {
                    this.#onScrolled();
                }
            }),
            vscode.window.onDidChangeTextEditorSelection((event) => {
                if (event.textEditor === editor) {
                    this.#update();
                }
            }),
            vscode.window.onDidChangeTextEditorOptions((event) => {
                if (event.textEditor === editor) {
                    this.#onSettingsChanged();
                }
            }),
            vscode.workspace.onDidChangeConfiguration((event) => {
                if (affectsEditorSettings(event)) {
                    this.#onSettingsChanged();
                }
                if (affectsSettings(event, 'comments')) {
                    this.#source = undefined;
                    this.#readComments(services.analysis.peek(document));
                }
            }),
        );
        void this.refresh();
    }

    dispose(): void {
        this.#isDisposed = true;
        this.#subscriptions.dispose();
        this.scroller.dispose();
        clearTimeout(this.#lensTimer);
        if (vscode.window.visibleTextEditors.includes(this.editor)) {
            this.#hider.apply(this.editor, [], false);
        }
    }

    /**
     * Tells how large the pane showing this editor's comments is, or that it is not visible. The comments are only
     * hidden in the code while they can be read in the pane.
     */
    setPaneSize(size: PaneSize | undefined): void {
        const { width, height, characterWidth } = size ?? {};
        const isResized = width !== this.#paneSize?.width || height !== this.#paneSize?.height || characterWidth !== this.#paneSize?.characterWidth;
        this.#paneSize = size;
        if (isResized && size !== undefined) {
            this.#isHeightConfirmed = false;
            this.#wrapFinder.reset();
            void this.#measureGroup();
            this.scroller.settle();
        }
        this.#updateHiding();
    }

    get settings(): EditorSettings {
        return this.#settings;
    }

    get visible(): VisibleLines {
        return this.#visible;
    }

    get height(): number | undefined {
        return this.#paneSize && this.#paneSize.height - this.#settings.headerHeight;
    }

    get notice(): PaneNotice {
        if (this.#isTooLarge) {
            return 'tooLarge';
        }
        return this.#source !== undefined && this.#tracker.comments.length === 0 ? 'noComments' : 'none';
    }

    /** All comments of the file that belong into the pane. */
    get comments(): readonly TrackedComment[] {
        return this.#tracker.comments;
    }

    /** Width of the longest comment in columns. */
    get columns(): number {
        return this.#columns;
    }

    /** Comments on visible lines, except for those a card is painted over. */
    get visibleComments(): PaneComment[] {
        const visibleLines = new Set(this.#visible.lines.map(({ line }) => line));
        const isInCard = this.#findCards();
        return this.#tracker.comments
            .filter(({ line }) => visibleLines.has(line) && !isInCard(line))
            .map(({ id, line, text }) => ({ id, line, text }));
    }

    /** Position of `line`, which is out of view if the line is. */
    topOf(line: number): number {
        const { lines } = this.#visible;
        const isAbove = line < (lines[0]?.line ?? 0);
        return lines.find((candidate) => candidate.line === line)?.top ?? (isAbove ? -OUT_OF_VIEW : OUT_OF_VIEW);
    }

    /** Whether `line` is a part of a block shown as a card. */
    isInCard(line: number): boolean {
        return this.#findCards()(line);
    }

    commentAt(line: number): TrackedComment | undefined {
        return this.#tracker.at(line);
    }

    /** The comment with the given identity, wherever it is now. */
    findComment(id: number): TrackedComment | undefined {
        return this.#tracker.find(id);
    }

    /** The next line with a comment that can be reached without expanding a card. */
    nextComment(line: number, direction: 1 | -1): number | undefined {
        const isInCard = this.#findCards();
        const isAhead = (comment: TrackedComment): boolean => (comment.line - line) * direction > 0 && !isInCard(comment.line);
        const { comments } = this.#tracker;
        return (direction === 1 ? comments.find(isAhead) : comments.findLast(isAhead))?.line;
    }

    /** The next line that is not folded, as far as this is known. */
    nextLine(line: number, direction: 1 | -1): number | undefined {
        const { lines } = this.#visible;
        const next = lines[lines.findIndex((candidate) => candidate.line === line) + direction]?.line ?? line + direction;
        return next >= 0 && next < this.editor.document.lineCount ? next : undefined;
    }

    /** Reads the comments of the current version without waiting for a pause in typing. */
    async refresh(): Promise<void> {
        const analysis = await this.#services.analysis.get(this.editor.document);
        if (!this.#isDisposed) {
            this.#readComments(analysis);
        }
    }

    wrapColumns(line: number): readonly number[] {
        if (this.#wrapColumn === undefined || line >= this.editor.document.lineCount) {
            return [];
        }
        return wrapColumnsOf(this.editor.document.lineAt(line).text, this.#wrapColumn, this.#settings.wrapping);
    }

    /** Returns a test for lines that are part of a block shown as a card. */
    #findCards(): (line: number) => boolean {
        const blocks = this.#services.cards.collapsedBlocks(this.editor);
        return (line) => blocks.some(({ startLine, endLine }) => startLine <= line && line <= endLine);
    }

    #readComments(analysis: DocumentAnalysis | undefined): void {
        const { document } = this.editor;
        const isUnchanged = analysis?.source === this.#source && this.#source !== undefined;
        if (isUnchanged || (analysis !== undefined && analysis.version !== document.version)) {
            return;
        }
        this.#isTooLarge = analysis === undefined;
        this.#source = analysis?.source;
        const comments = analysis === undefined ? [] : commentsIn(analysis, readSettings(document.uri).comments.includeStandalone);
        this.#tracker.replace(comments);
        this.#columns = comments.reduce((widest, { text }) => Math.max(widest, columnsOf(text)), 0);
        this.#update(true);
        this.scroller.settle();
    }

    #onEdited(changes: readonly vscode.TextDocumentContentChangeEvent[]): void {
        this.#tracker.move(changes);
        this.#lensLines = new Set(
            [...this.#lensLines].flatMap((line) => moveThrough({ line, character: 0 }, changes)?.line ?? []),
        );
        // VS Code moves the decorations along by itself, so that nothing has to be hidden anew before the next analysis
        this.#layOut();
        this.#onChange();
    }

    #onScrolled(): void {
        const before = this.#visible.lines;
        this.#detectWrapping();
        this.#layOut();
        this.scroller.noteMovement(hasCreptUp(before, this.#visible.lines));
        this.#onChange();
    }

    /** The editor is at rest: a good moment for everything that is not worth delaying scrolling for. */
    #onSettled(): void {
        if (this.#isDisposed) {
            return;
        }
        this.#detectWrapping();
        this.#observeWrapping();
        this.#update();
        clearTimeout(this.#lensTimer);
        const waitingTime = Math.max(this.#lensesReadAt + LENS_REFRESH_INTERVAL_MS - Date.now(), 0);
        this.#lensTimer = setTimeout(() => void this.#readLenses(), waitingTime);
    }

    #onSettingsChanged(): void {
        this.#settings = readEditorSettings(this.editor);
        this.#isWrapped = false;
        this.#wrapFinder.reset();
        this.#lensesReadAt = 0;
        void this.#measureGroup();
        this.#update();
        this.scroller.settle();
    }

    #update(hasNewComments = false): void {
        this.#layOut();
        this.#updateHiding(hasNewComments);
        this.#onChange();
    }

    #layOut(): void {
        const { document, visibleRanges } = this.editor;
        const { lineHeight, paddingTop, lensHeight } = this.#settings;
        // Right after an edit, the visible ranges may still refer to the text before it
        const spans = visibleRanges.map((range) => document.validateRange(range));
        this.#wrapColumn = this.#findWrapColumn();
        const metrics = {
            lineHeight,
            paddingTop,
            spaceAbove: (line: number) => (this.#lensLines.has(line) ? lensHeight : 0),
            wrapColumns: (line: number) => this.wrapColumns(line),
        };
        this.#visible = layOutLines(spans, metrics, this.scroller.anchor ?? this.#anchorAtEnd());
    }

    /** Notices wrapped lines although the setting is off. Only reliable while the visible ranges are up to date. */
    #detectWrapping(): void {
        const { document, visibleRanges } = this.editor;
        const [first, last] = [visibleRanges[0]?.start, visibleRanges.at(-1)?.end];
        const isLastCutOff = last !== undefined && last.line < document.lineCount && last.character < document.lineAt(last.line).text.length;
        this.#isWrapped ||= isLastCutOff || (first?.character ?? 0) > 0;
    }

    /** Without space below the last line, the end of the file is at the bottom of the editor and no line at its top. */
    #anchorAtEnd(): Anchor | undefined {
        const { document, visibleRanges } = this.editor;
        const { lineHeight, scrollBeyondLastLine, scrollBarHeight } = this.#settings;
        const last = visibleRanges.at(-1)?.end.line;
        if (scrollBeyondLastLine || this.height === undefined || last !== document.lineCount - 1 || visibleRanges[0]?.start.line === 0) {
            return undefined;
        }
        const bottom = this.height - (this.#hasLongLines() ? scrollBarHeight : 0);
        return { line: last, top: bottom - (this.wrapColumns(last).length + 1) * lineHeight };
    }

    /** Whether some code is probably too long for the editor. Comments in the pane do not count. */
    #hasLongLines(): boolean {
        const columns = this.#estimateColumns();
        if (columns === undefined || this.#wrapColumn !== undefined) {
            return false;
        }
        const codeEnds = new Map(this.#tracker.comments.map(({ line, hiddenStartColumn }) => [line, hiddenStartColumn]));
        const { document } = this.editor;
        for (let line = 0; line < document.lineCount; line++) {
            if ((codeEnds.get(line) ?? document.lineAt(line).text.length) + SCROLL_BEYOND_LAST_COLUMN > columns) {
                return true;
            }
        }
        return false;
    }

    #findWrapColumn(): number | undefined {
        const { wordWrap, wordWrapColumn } = this.#settings;
        if (wordWrap === 'wordWrapColumn') {
            return wordWrapColumn;
        }
        if (wordWrap === 'off' && !this.#isWrapped) {
            return undefined;
        }
        const column = this.#wrapFinder.find(this.#estimateColumns());
        return wordWrap === 'bounded' ? Math.min(column ?? wordWrapColumn, wordWrapColumn) : column;
    }

    /** Estimated number of columns fitting into the editor. */
    #estimateColumns(): number | undefined {
        const characterWidth = this.#paneSize?.characterWidth ?? 0;
        return this.#groupWidth !== undefined && characterWidth > 0
            ? estimateWrapColumn({ ...this.#settings.widths, groupWidth: this.#groupWidth, characterWidth, lineCount: this.editor.document.lineCount })
            : undefined;
    }

    /** Compares what is visible with what would be if lines were wrapped at a certain column. */
    #observeWrapping(): void {
        const { document, visibleRanges } = this.editor;
        const { lines, rowsAbove } = this.#visible;
        const { wordWrap, wrapping, lineHeight } = this.#settings;
        const [first, last] = [lines[0], lines.at(-1)];
        // The number of visible rows says something as long as they are the only thing filling the editor
        const isFilled = last !== undefined && last.line < document.lineCount - 1 && !lines.some(({ line }) => this.#lensLines.has(line));
        const firstRowTop = first === undefined ? 0 : first.top + rowsAbove * lineHeight;
        const rows = isFilled && this.height !== undefined ? Math.floor((this.height - firstRowTop) / lineHeight) : undefined;
        if (wordWrap === 'off' && !this.#isWrapped) {
            this.#isHeightConfirmed ||= rows === lines.length;
            if (rows === undefined || rows === lines.length || !this.#isHeightConfirmed) {
                return;
            }
        }
        const observation = { spans: visibleRanges, rows, lineText: (line: number) => document.lineAt(line).text };
        const isExplained = this.#wrapFinder.observe(observation, wrapping);
        if (wordWrap === 'off') {
            // Something else may take up space as well, such as a peek view
            this.#isWrapped = isExplained && this.#wrapFinder.find(undefined) !== undefined;
        }
    }

    async #measureGroup(): Promise<void> {
        const { viewColumn } = this.editor;
        const layout = await vscode.commands.executeCommand<GroupLayout>('vscode.getEditorLayout');
        const width = viewColumn === undefined ? undefined : widthOfGroup(layout, viewColumn - 1);
        if (!this.#isDisposed && width !== this.#groupWidth) {
            this.#groupWidth = width;
            this.#update();
        }
    }

    /** Finds the lines below code lenses, which take up space between two lines. */
    async #readLenses(): Promise<void> {
        const { document } = this.editor;
        const { version } = document;
        this.#lensesReadAt = Date.now();
        const lenses =
            this.#settings.lensHeight === 0
                ? []
                : await vscode.commands
                      .executeCommand<readonly vscode.CodeLens[] | undefined>('vscode.executeCodeLensProvider', document.uri)
                      .then(undefined, (error: unknown) => {
                          this.#services.log.warn('Code lenses could not be read.', error);
                          return undefined;
                      });
        if (this.#isDisposed || lenses === undefined || document.version !== version) {
            return;
        }
        const lines = new Set(lenses.map(({ range }) => range.start.line));
        if (lines.size !== this.#lensLines.size || [...lines].some((line) => !this.#lensLines.has(line))) {
            this.#lensLines = lines;
            this.#update();
            this.scroller.settle();
        }
    }

    /**
     * Hides the comments on display in the pane, except on lines with a cursor: whoever edits a line should see all of
     * it. Comments on lines edited since the last analysis are left as they are because their extent is not known.
     */
    #updateHiding(isForced = false): void {
        const { editor } = this;
        const { showIndicator } = readSettings(editor.document.uri).comments;
        const isInCard = this.#findCards();
        const isEdited = (line: number): boolean => editor.selections.some(({ start, end }) => start.line <= line && line <= end.line);
        const hidden =
            this.#paneSize === undefined
                ? []
                : this.#tracker.comments.filter(({ line, isOutdated }) => !isOutdated && !isEdited(line) && !isInCard(line));
        const key = `${showIndicator} ${hidden.map(({ id }) => id).join()}`;
        if (isForced || key !== this.#hiddenKey) {
            this.#hiddenKey = key;
            const ranges = hidden.map(({ line, hiddenStartColumn, endColumn }) => new vscode.Range(line, hiddenStartColumn, line, endColumn));
            this.#hider.apply(editor, ranges, showIndicator);
        }
    }
}
