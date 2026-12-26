import * as vscode from 'vscode';
import { BlockBodyIndex, matchBlockForArrow, matchBlockForFold } from '../../core/blocks/foldMatching.ts';
import { containsLine, type LineRange, type SemanticBlock } from '../../core/blocks/models.ts';
import { identityKeys } from '../../core/freshness/hasher.ts';
import { isBlank } from '../../core/text.ts';
import { computeIndentColumns } from '../../core/ui/cardText.ts';
import type { DocumentAnalysis } from '../../services.ts';
import { BlockEntries, type BlockEntry, FLIP_PERIOD_MS } from './blockEntries.ts';
import type { CardPainter, PaintedCard } from './cardPainter.ts';
import { cardWidth, type CardStyle, rightEdgeOfCards, wantedRows } from './cardSvg.ts';
import { foldLines, type FoldingEditor, isCursorReported, isEndFolded, requestVisibleRanges, revealLines, unfoldAll, untilFoldsApplied, visibleRangesOf } from './foldCommands.ts';
import type { FoldingProvider } from './foldingProvider.ts';
import { findObstacles, type FoldPlan, type PlannedCard, planFolds } from './foldPlan.ts';
import { type LineChange, shiftEnd } from './trackedLines.ts';
import { VisibleLines } from './visibleLines.ts';

/** What the cards of all editors share. */
export interface CardHost {
    readonly painter: CardPainter;
    readonly folding: FoldingProvider;
    readonly log: vscode.LogOutputChannel;
    styleFor(document: vscode.TextDocument): CardStyle;
    /** Keys of the blocks to be collapsed when a document is shown for the first time or in an additional editor. */
    initiallyCollapsed(cards: EditorCards): ReadonlySet<string>;
    isBusy(block: SemanticBlock): boolean;
    /** Whether the settings allow for folding blocks in `document`. */
    isFoldingAvailable(document: vscode.TextDocument): boolean;
    /** Tells VS Code how the blocks of `document` can be folded now if that changed. */
    announceFolds(document: vscode.TextDocument): boolean;
    /** Makes VS Code forget all folds in `lines` of the document. `editor` has the focus, but others may show it as well. */
    sweepFolds(cards: EditorCards, editor: vscode.TextEditor, lines: LineRange): Promise<void>;
    /** Runs `task` after all others, because folding commands act on the active editor and must not interfere. */
    runExclusively(task: () => Promise<void>): Promise<void>;
    /** Called when other cards are shown than before. */
    onCardsChanged(editor: vscode.TextEditor): void;
    /** Called when blocks were collapsed or expanded. */
    onStateChanged(cards: EditorCards): void;
}

/** Number of attempts to fold blocks before giving up until something changes. */
const MAX_ATTEMPTS = 3;

/**
 * Time after which folding is tried again if the commands did not have any effect. They act on the editor with the focus,
 * and VS Code uses editors in many places, for example for commit messages. The time is doubled with each failure.
 */
const RETRY_DELAY_MS = 1000;
const MAX_RETRIES = 6;

/** Time until VS Code has reported the consequences of sweeping folds for sure. */
const SWEEP_EFFECT_MS = 1000;

/** Largest number of rows of a card, i.e. ten for the description and one for the declaration. */
const MAX_ROWS = 11;

/** Cards painted beyond the visible ones so that scrolling does not reveal code first, and when to paint more. */
const PAINTED_MARGIN = 30;
const REQUIRED_MARGIN = 8;

/** A card that is visible in the editor, unless it is scrolled out of view. */
interface ShownCard {
    readonly entry: BlockEntry;
    readonly rows: number;
}

/** What has to be done so that the editor shows the intended cards. */
interface PendingWork {
    readonly fold: readonly PlannedCard<BlockEntry>[];
    readonly unfold: readonly number[];
    /** Lines that must not be hidden by any fold. */
    readonly reveal: readonly number[];
    /** Lines in which VS Code may have kept folds that are in the way of others. */
    readonly sweep: LineRange | undefined;
}

/** Cards that were replaced by others. */
interface FormerCards {
    /** Of the blocks that were collapsed, see `EditorCards.collapsedKeys`. */
    readonly keys: ReadonlySet<string>;
    /** Those of the ones collapsed instead. */
    readonly replacedBy: readonly string[];
    /** Version of the document at that time. */
    readonly version: number;
}

/** What the user did according to the visible lines. */
interface Observation {
    readonly folded: readonly BlockEntry[];
    /** Cards that have been unfolded, which may have been done by another extension as well. */
    readonly unfolded: readonly BlockEntry[];
}

/**
 * The collapsed blocks of a document in one editor column.
 *
 * VS Code neither lets extensions draw folded code nor tells them about it. So this class reconciles three things: which
 * blocks are to be collapsed, which lines VS Code has folded, and which cards are painted over the lines left visible.
 * Lines are folded with VS Code's own commands; the user may do the same at any time, which is noticed by comparing the
 * visible lines with the expected ones.
 */
export class EditorCards {
    readonly document: vscode.TextDocument;
    column: vscode.ViewColumn;
    /** Whether the tab was closed, which may be noticed before the editor disappears. */
    isClosed = false;
    /** Whether the blocks have got their initial state. If not, the next analysis starts with the one that was saved. */
    hasInitialState = false;
    readonly #host: CardHost;
    readonly #entries = new BlockEntries();
    /** Missing while the document is not visible in this column. */
    #editor: vscode.TextEditor | undefined;
    #detachedVersion: number | undefined;
    #analysis: DocumentAnalysis | undefined;
    #plan: FoldPlan<BlockEntry> | undefined;
    #bodies: BlockBodyIndex | undefined;
    #tabSize = 4;
    /** Distance of the right edge of the cards from the left edge of the code in pixels. */
    #rightEdge = 0;
    #isRelated: ((block: SemanticBlock) => boolean) | undefined;
    /** Number of lines the editor has space for, as far as known. */
    #capacity = 0;
    /** Whether the code after `line` is folded, as found out for an editor that ended there with `count` visible lines. */
    #checkedEnd: { readonly line: number; readonly count: number; readonly isFolded: boolean } | undefined;
    #isReconciling = false;
    /** Whether VS Code has not reported yet what a new editor shows. */
    #isOpening = false;
    /** Requests to collapse or expand blocks that are waiting for earlier commands. */
    #pendingRequests = 0;
    #retryAt = 0;
    #failures = 0;
    #retryTimer: NodeJS.Timeout | undefined;
    /** Whether the text around the cursor was replaced, so that it is on some line the user has not chosen. */
    #isCursorDisplaced = false;
    /**
     * Whether the user sees the cursor while the text and the folds do not fit together, or `undefined` as soon as they do. In
     * between, VS Code reports lines as hidden that are visible.
     */
    #isCursorSeen: boolean | undefined;
    /** When folds were swept for the sake of another editor. */
    #sweptAt = 0;
    /** What VS Code has reported last, to tell new folds from those that came into view. */
    #lastReport: { readonly generation: number; readonly visible: VisibleLines } | undefined;
    /** First lines of the folds that appeared one at a time, because the user has clicked their arrows. */
    readonly #clicked = new Set<number>();
    #isSweeping = false;
    /** The cards as they were before `showOnly` was called first, until all blocks are collapsed or expanded. */
    #formerCards: FormerCards | undefined;
    /** Lines that must not be hidden by any fold. Those hidden by cards do not matter anymore. */
    #linesToReveal: readonly number[] = [];
    /** Lines revealed without having been in view since. If the editor lost the focus meanwhile, the command had no effect on it. */
    #unseenLines: readonly number[] = [];
    /** Incremented with every change to the lines, to notice changes during asynchronous work. */
    #generation = 0;
    /** Shown cards when listeners were last notified. */
    #reported = '';
    #painted: { readonly from: number; readonly to: number } | undefined;

    constructor(host: CardHost, document: vscode.TextDocument, column: vscode.ViewColumn) {
        this.#host = host;
        this.document = document;
        this.column = column;
    }

    get editor(): vscode.TextEditor | undefined {
        return this.#editor;
    }

    /** All blocks of the document. */
    get blocks(): readonly SemanticBlock[] {
        return this.#entries.blocks;
    }

    /** Keys of the blocks to be collapsed when the document is opened again. */
    get collapsedKeys(): readonly string[] {
        return this.#entries.collapsedKeys;
    }

    /** Whether the cursor is in view, if that is known better than from the visible lines reported by VS Code. */
    get isCursorSeen(): boolean | undefined {
        return this.#isCursorSeen;
    }

    /** Blocks shown as cards. */
    get shownBlocks(): SemanticBlock[] {
        return this.#shownCards().map(({ entry }) => entry.currentBlock);
    }

    get plan(): FoldPlan<BlockEntry> {
        this.#plan ??= planFolds(this.#entries.all);
        return this.#plan;
    }

    dispose(): void {
        clearTimeout(this.#retryTimer);
        // The editor may outlive the cards if the language of its document is changed
        if (this.#editor !== undefined && vscode.window.visibleTextEditors.includes(this.#editor)) {
            this.#host.painter.clear(this.#editor);
        }
        this.detach();
    }

    /** Continues in `editor`, which VS Code creates anew whenever the user returns to the document. */
    attach(editor: vscode.TextEditor): void {
        this.#editor = editor;
        this.#painted = undefined;
        this.#reported = '';
        // VS Code restores the folds of an editor, but not if the document has been changed in the meantime
        this.#entries.onReopened(this.#detachedVersion === this.document.version);
        this.#isCursorDisplaced = false;
        this.#isCursorSeen = undefined;
        this.#lastReport = undefined;
        this.#clicked.clear();
        this.#resetRetries();
        // The lines visible at this moment are those from before that
        this.#isOpening = true;
        this.#paint();
        void requestVisibleRanges(editor).then(() => {
            if (this.#editor === editor) {
                this.#isOpening = false;
                this.refresh();
            }
        });
    }

    detach(): void {
        this.#editor = undefined;
        this.#isRelated = undefined;
        this.#checkedEnd = undefined;
        this.#detachedVersion = this.document.version;
    }

    /** Whether the block is collapsed, no matter if its card is hidden in another one. */
    isCollapsed(block: SemanticBlock): boolean {
        return this.#entries.find([block])[0]?.isCollapsed === true;
    }

    /** The block whose card has a row on `line`. */
    cardAt(line: number): { readonly block: SemanticBlock; readonly rows: LineRange } | undefined {
        const card = this.#shownCards().find(({ entry, rows }) => entry.startLine <= line && line < entry.startLine + rows);
        return card && { block: card.entry.currentBlock, rows: { start: card.entry.startLine, end: card.entry.startLine + card.rows - 1 } };
    }

    /**
     * Follows an edit until the document has been analyzed again.
     *
     * @param isRevealed Whether VS Code shows the cursor at the changes, as it does when undoing them.
     */
    onEdited(changes: readonly LineChange[], isRevealed: boolean): void {
        const isReplaced = (line: number): boolean =>
            changes.some(({ range: { start, end } }) => start.line < end.line && containsLine({ start: start.line, end: end.line }, line));
        const isDisplaced = this.#cursorLines().some(isReplaced);
        this.#isCursorDisplaced ||= isDisplaced;
        const isInView = this.#isCursorSeen ?? (this.#editor !== undefined && isCursorReported(this.#editor));
        this.#isCursorSeen = isRevealed || (isInView && !isDisplaced);
        this.#entries.onEdited(changes);
        const follow = (line: number): number => changes.reduce(shiftEnd, line);
        this.#linesToReveal = this.#linesToReveal.map(follow);
        this.#unseenLines = this.#unseenLines.map(follow);
        this.#invalidate();
        this.#generation++;
    }

    /** Applies the results of a new analysis, or of one with updated freshness. If the text has changed since, another one follows. */
    onAnalyzed(analysis: DocumentAnalysis): void {
        if (analysis.version !== this.document.version) {
            return;
        }
        const previous = this.#analysis;
        this.#analysis = analysis;
        this.#bodies = undefined;
        if (previous?.version !== analysis.version || !hasSameLines(previous.blocks, analysis.blocks)) {
            this.#generation++;
        }
        const { blocks, source } = analysis;
        const hasErrors = source.tree?.rootNode.hasError === true;
        const cursors = this.#isCursorDisplaced ? [] : (this.#editor?.selections ?? []).map(({ active }) => active);
        this.#entries.onAnalyzed({ blocks, lines: source.lines, hasErrors }, cursors);
        if (!this.hasInitialState && (blocks.length > 0 || hasErrors)) {
            this.hasInitialState = true;
            this.#entries.restore(this.#host.initiallyCollapsed(this));
        }
        this.updateLayout();
        this.#host.onStateChanged(this);
    }

    /** Recomputes the size of the cards after changes to blocks or settings. */
    updateLayout(): void {
        const style = this.#host.styleFor(this.document);
        this.#tabSize = this.#tabSizeOfEditor();
        this.#rightEdge = rightEdgeOfCards(this.blocks, (block) => this.#indentationOf(block), style);
        for (const entry of this.#entries.all) {
            entry.wantedRows = wantedRows(entry.block, cardWidth(this.#rightEdge, this.#indentationOf(entry.block), style).width, style);
        }
        this.#invalidate();
        this.refresh();
    }

    /** Collapses or expands `blocks` and resolves when the editor shows it, or at once if it does not have the focus. */
    async setCollapsed(blocks: readonly SemanticBlock[], isCollapsed: boolean): Promise<void> {
        this.#entries.find(blocks).forEach((entry) => entry.request(isCollapsed));
        await this.#applyRequest();
    }

    /** Collapses or expands all blocks. Expanding also unfolds all other code. */
    async setAllCollapsed(isCollapsed: boolean): Promise<void> {
        this.#formerCards = undefined;
        this.#linesToReveal = [];
        this.#unseenLines = [];
        this.#entries.forgetLost();
        this.#entries.all.forEach((entry) => entry.request(isCollapsed));
        await this.#applyRequest({ unfoldsAll: !isCollapsed });
    }

    /**
     * Collapses exactly the blocks in `cards`, and unfolds everything else that hides one of the `openLines`. Resolves to whether
     * there is something else that `restoreFormerCards` would show.
     */
    async showOnly(cards: readonly SemanticBlock[], openLines: readonly number[]): Promise<boolean> {
        const { version } = this.document;
        const keys = this.#formerCards?.keys ?? new Set(this.collapsedKeys);
        const replaced = this.#replaceCards(cards, openLines);
        const former = { keys, replacedBy: this.collapsedKeys, version };
        this.#formerCards = former;
        await replaced;
        if (this.#formerCards !== former) {
            return false;
        }
        // Some of the blocks may have turned out to be impossible to fold
        const { collapsedKeys } = this;
        const isSame = keys.size === collapsedKeys.length && collapsedKeys.every((key) => keys.has(key));
        this.#formerCards = isSame ? undefined : { ...former, replacedBy: collapsedKeys };
        return !isSame;
    }

    /**
     * Shows the cards that there were before `showOnly` was called. Resolves to `false` if it was not, or if the text or the
     * cards have changed since.
     */
    async restoreFormerCards(): Promise<boolean> {
        const former = this.#formerCards;
        const { collapsedKeys } = this;
        const isUnchanged = former?.version === this.document.version && former.replacedBy.join('\n') === collapsedKeys.join('\n');
        if (former === undefined || !isUnchanged) {
            return false;
        }
        this.#formerCards = undefined;
        const { blocks } = this;
        const keys = identityKeys('', blocks);
        const replaced = this.#replaceCards(blocks.filter((_, index) => former.keys.has(keys[index] ?? '')), []);
        // Waits for those that cannot be found because of syntax errors
        this.#entries.restore(former.keys);
        this.#host.onStateChanged(this);
        await replaced;
        return true;
    }

    async #replaceCards(cards: readonly SemanticBlock[], openLines: readonly number[]): Promise<void> {
        this.#entries.forgetLost();
        const collapsed = new Set(this.#entries.find(cards));
        this.#entries.all.forEach((entry) => entry.request(collapsed.has(entry)));
        this.#linesToReveal = openLines;
        this.#unseenLines = [];
        this.#clicked.clear();
        await this.#applyRequest();
    }

    /** Follows changes to the indentation settings of the editor. */
    onOptionsChanged(): void {
        if (this.#tabSizeOfEditor() !== this.#tabSize) {
            this.updateLayout();
        }
    }

    setDimmed(isRelated: ((block: SemanticBlock) => boolean) | undefined): void {
        this.#isRelated = isRelated;
        this.repaint();
    }

    /** Paints all cards again after their appearance changed. */
    repaint(): void {
        this.#painted = undefined;
        this.#paint();
    }

    /**
     * Brings everything in line with what the editor shows. Folds made by the user turn into cards, and cards unfolded by
     * the user expand.
     */
    refresh(): void {
        if (this.#editor === undefined) {
            return;
        }
        this.#noteClick();
        if (this.#isReconciling || this.#isOpening || !this.#isUpToDate()) {
            this.#paint();
            return;
        }
        const { folded, unfolded } = this.#observe();
        if (folded.length > 1 && !this.#showsExpandedBlock()) {
            // This must have been "Fold All" or a similar command, which also affects what is not in view
            this.#collapseOutermost();
        }
        const canFold = this.#canFold();
        if (canFold && this.#pendingRequests === 0) {
            this.#entries.all.forEach((entry) => (entry.isExpanding &&= entry.fold !== undefined));
        }
        this.#paint();
        if (folded.length > 0) {
            this.#makeClickable(this.#editor, this.#outermostCards().filter(({ entry }) => folded.includes(entry)));
            this.#host.onStateChanged(this);
        }
        if (unfolded.length > 0 && Date.now() >= this.#sweptAt + SWEEP_EFFECT_MS) {
            void this.#investigate(unfolded);
        }
        const { fold, unfold, sweep } = this.#pendingWork();
        if (unfold.length === 0 && sweep === undefined) {
            this.#entries.onFoldsArranged(this.#expandedEntries());
            this.#host.announceFolds(this.document);
            if (fold.length === 0) {
                this.#entries.all.forEach((entry) => (entry.isRequested = false));
                this.#isCursorDisplaced = false;
                this.#isCursorSeen = undefined;
            }
        }
        if (canFold && this.#hasPendingWork()) {
            if (Date.now() >= this.#retryAt) {
                void this.#reconcileNext();
            } else if (this.#retryAt < Number.MAX_VALUE) {
                this.#refreshLater(this.#retryAt - Date.now());
            }
        }
    }

    /** Called when folds in `lines` are swept for another editor. Lost folds are restored when this one has the focus. */
    onSwept(lines: LineRange): void {
        this.#sweptAt = Date.now();
        this.#entries.onSwept(lines);
    }

    /** Tries again at once what failed before because another editor had the focus. */
    onFocused(): void {
        if (this.#failures > 0 && !this.#isReconciling) {
            this.#resetRetries();
            this.refresh();
        }
    }

    /** Called when the user moves the cursor or types, as opposed to edits and commands moving it. */
    onCursorMoved(): void {
        this.#isCursorDisplaced = false;
        this.#isCursorSeen = true;
    }

    /** Asks VS Code for the visible lines if it might not have reported folds, see `requestVisibleRanges`. */
    async checkVisibleLines(): Promise<void> {
        const { extent, folds } = this.#visibleLines();
        const lastLine = Math.max(extent?.end ?? 0, folds.at(-1)?.end ?? 0);
        const isCompletelyVisible = extent?.start === 0 && lastLine >= this.#lastCodeLine();
        const isReported = vscode.workspace.getConfiguration('editor', this.document).get('scrollBeyondLastLine', true);
        if (this.#editor !== undefined && isCompletelyVisible && !isReported && !this.#isReconciling) {
            await requestVisibleRanges(this.#editor);
        }
    }

    async #applyRequest(options: { readonly unfoldsAll?: boolean } = {}): Promise<void> {
        this.#invalidate();
        this.#resetRetries();
        this.hasInitialState = true;
        this.#host.onStateChanged(this);
        this.#paint();
        this.#pendingRequests++;
        await this.#host.runExclusively(async () => {
            this.#pendingRequests--;
            await this.#reconcile(options);
        });
        // An edit or a new analysis may have interrupted it
        for (let attempt = 1; attempt < MAX_ATTEMPTS && this.#canFold() && this.#retryAt === 0 && this.#hasPendingWork(); attempt++) {
            await this.#reconcileNext();
        }
    }

    /** Folds and unfolds what is pending as soon as the commands issued before are done. */
    #reconcileNext(): Promise<void> {
        return this.#host.runExclusively(() => this.#reconcile());
    }

    #invalidate(): void {
        this.#plan = undefined;
        this.#painted = undefined;
    }

    /** Whether the known blocks are those of the current text. */
    #isUpToDate(): boolean {
        return this.#analysis?.version === this.document.version;
    }

    /** VS Code's commands act on the active editor. */
    #canFold(): boolean {
        const isActive = this.#editor !== undefined && this.#editor === vscode.window.activeTextEditor;
        return isActive && this.#isUpToDate() && this.#host.isFoldingAvailable(this.document);
    }

    #indentationOf({ startLine, annotationTargetLine }: SemanticBlock): number {
        const lines = this.#analysis?.source.lines ?? [];
        const text = [startLine, annotationTargetLine].map((line) => lines[line] ?? '').find((line) => !isBlank(line)) ?? '';
        return computeIndentColumns(text, this.#tabSize);
    }

    #tabSizeOfEditor(): number {
        const tabSize = this.#editor?.options.tabSize;
        return typeof tabSize === 'number' ? tabSize : this.#tabSize;
    }

    #expandedEntries(): BlockEntry[] {
        return this.#entries.all.filter(({ isCollapsed }) => !isCollapsed);
    }

    #outermostCards(): PlannedCard<BlockEntry>[] {
        return [...this.plan.cards.values()].filter(({ isOutermost }) => isOutermost);
    }

    #shownCards(): ShownCard[] {
        return this.#outermostCards().flatMap(({ entry: { fold, startLine }, entry, foldEnd }) => {
            // Until the fold has been adapted, for example after it was made by the user, there may be more or fewer rows than wanted
            const rows = (fold ?? -1) - startLine + 1;
            return fold !== undefined && fold < foldEnd && rows >= 1 && rows <= MAX_ROWS ? [{ entry, rows }] : [];
        });
    }

    /** The lines in view, including a fold at the end of the document. */
    #visibleLines(): VisibleLines {
        const ranges = this.#editor === undefined ? [] : visibleRangesOf(this.#editor);
        const visible = new VisibleLines(ranges);
        if (visible.extent === undefined) {
            // While folding, VS Code reports for a moment that no line is visible
            return visible;
        }
        const last = visible.extent.end;
        const { count } = visible;
        const lastCodeLine = this.#lastCodeLine();
        if (last >= lastCodeLine) {
            this.#capacity = Math.max(this.#capacity, count);
        } else if (count >= this.#capacity - 1 || !this.#canHideEnd(last, lastCodeLine)) {
            this.#capacity = count;
        } else if (this.#isCardAtEnd(last, lastCodeLine) || this.#isEndFolded(last, count)) {
            // VS Code omits an empty last line after a fold. That there is space left in the editor gives the fold away.
            return new VisibleLines(ranges, lastCodeLine);
        }
        return visible;
    }

    /** Whether the user has folded the code after `line`. Unless that is known, it is found out in the background. */
    #isEndFolded(line: number, count: number): boolean {
        if (this.#checkedEnd?.line === line && this.#checkedEnd.count === count) {
            return this.#checkedEnd.isFolded;
        }
        if (this.#canFold() && !this.#isReconciling) {
            this.#checkedEnd = { line, count, isFolded: false };
            void this.#checkEnd(line, count);
        }
        return false;
    }

    /** The visible lines are the same whether the end of the document was folded or the editor became smaller. */
    async #checkEnd(line: number, count: number): Promise<void> {
        await this.#host.runExclusively(async () => {
            const editor = this.#editor;
            const isUnchanged = editor !== undefined && this.#canFold() && visibleRangesOf(editor).at(-1)?.end === line;
            const isFolded = isUnchanged ? await isEndFolded(editor) : undefined;
            if (isFolded === undefined) {
                this.#checkedEnd = undefined;
                return;
            }
            this.#checkedEnd = { line, count, isFolded };
            if (!isFolded) {
                this.#capacity = count;
            }
        });
        this.refresh();
    }

    /** Last line of the document unless it is empty. */
    #lastCodeLine(): number {
        const last = this.document.lineCount - 1;
        return last > 0 && this.document.lineAt(last).text === '' ? last - 1 : last;
    }

    /** Whether there is a block that hides all lines after `line` when it is folded there. */
    #canHideEnd(line: number, lastCodeLine: number): boolean {
        return this.#isCardAtEnd(line, lastCodeLine) || this.#blockFoldedBy({ start: line, end: lastCodeLine }) !== undefined;
    }

    /** Whether `line` belongs to a card that stands for the rest of the document. */
    #isCardAtEnd(line: number, lastCodeLine: number): boolean {
        return this.#outermostCards().some(({ entry, foldLine, foldEnd }) => entry.startLine <= line && line <= foldLine && foldEnd >= lastCodeLine);
    }

    /** Compares the visible lines with the expected ones. Blocks that were folded by the user become collapsed. */
    #observe(): Observation {
        const visible = this.#visibleLines();
        const unfolded: BlockEntry[] = [];
        const folded: BlockEntry[] = [];
        const explained = new Set<number>();
        for (const card of this.#outermostCards()) {
            const { entry, foldLine } = card;
            const { fold: before, isUncertain } = entry;
            const line = this.#observedFold(card, visible);
            if (line === undefined) {
                continue;
            }
            entry.fold = line === 'unfolded' ? undefined : line;
            entry.isUncertain = false;
            if (entry.fold !== undefined) {
                explained.add(entry.fold);
                entry.partialFold = undefined;
            }
            if (entry.fold !== before) {
                this.#painted = undefined;
            }
            // Unfolding a card may also reveal another fold of the same code
            const isUnfolded = entry.fold === undefined || (entry.fold > foldLine && before !== undefined && before <= foldLine);
            if (isUnfolded && before !== undefined && !isUncertain && !this.#isReconciling) {
                unfolded.push(entry);
            }
        }
        if (this.#canFold()) {
            // Folds that VS Code has kept on edited lines are not the user's. In a card that is not folded yet, there may be some as well
            const unclear = [...this.#entries.disarranged, ...this.#outermostCards().map(({ entry, foldEnd }) => ({ start: entry.startLine, end: foldEnd }))];
            const revealed = this.#findHiddenLines(visible);
            const isRelevant = ({ start, end }: LineRange): boolean =>
                !explained.has(start) && !unclear.some((lines) => containsLine(lines, start)) && !revealed.some((line) => start < line && line <= end);
            for (const fold of visible.folds.filter(isRelevant)) {
                const { entry, isPartial = false } = this.#blockFoldedBy(fold) ?? {};
                if (entry === undefined || (isPartial && (entry.isExpanding || this.#isReconciling || !this.#clicked.has(fold.start)))) {
                    continue;
                }
                if (entry.isRestless) {
                    this.#refreshLater(FLIP_PERIOD_MS);
                    continue;
                }
                entry.fold = isPartial ? undefined : fold.start;
                if (!entry.isExpanding) {
                    entry.partialFold = isPartial ? fold.start : undefined;
                    entry.isCollapsed = true;
                    entry.isRequested = true;
                    entry.noteFlip();
                    folded.push(entry);
                }
            }
            if (!this.#isReconciling) {
                this.#noteForeignFolds(visible);
            }
        }
        if (folded.length > 0) {
            this.#invalidate();
        }
        return { folded, unfolded };
    }

    /**
     * Finds out what has become of the lines that have not been in view since they were revealed. Those that are still hidden are
     * revealed once more, unless the user has just folded them. Returns them.
     */
    #findHiddenLines(visible: VisibleLines): readonly number[] {
        const foldOver = (line: number): LineRange | undefined => visible.folds.find(({ start, end }) => start < line && line <= end);
        const isHiddenStill = (line: number): boolean => !this.#clicked.has(foldOver(line)?.start ?? NaN) && foldOver(line) !== undefined;
        const hidden = this.#outsideOfCards(this.#unseenLines).filter(isHiddenStill);
        this.#unseenLines = this.#unseenLines.filter((line) => !visible.includes(line) && foldOver(line) === undefined);
        this.#linesToReveal = [...this.#linesToReveal, ...hidden];
        return hidden;
    }

    /**
     * Compares what is in view with what VS Code has reported before. A click on an arrow adds a single fold in lines that were
     * visible. Several at once are the result of a command, such as the one that folds all comments. After an edit, VS Code may
     * report wrong lines, and others may have been folded for long when they are scrolled into view.
     */
    #noteClick(): void {
        if (this.#isOpening || !this.#isUpToDate()) {
            return;
        }
        const visible = this.#visibleLines();
        const before = this.#lastReport;
        this.#lastReport = { generation: this.#generation, visible };
        if (before?.generation !== this.#generation || this.#isSweeping) {
            this.#clicked.clear();
            return;
        }
        for (const line of [...this.#clicked].filter((start) => visible.includes(start) && visible.includes(start + 1))) {
            this.#clicked.delete(line);
        }
        const cards = this.#outermostCards();
        const isInCard = (line: number): boolean => cards.some(({ entry, foldEnd }) => containsLine({ start: entry.startLine, end: foldEnd }, line));
        const isNew = ({ start, end }: LineRange): boolean => !isInCard(start) && linesOf({ start: start + 1, end }).some((line) => before.visible.includes(line));
        if (visible.folds.some(isNew)) {
            // From now on, the user decides what is folded, be it with "Fold All", the keyboard, or the header on top
            this.#unseenLines = [];
        }
        const added = visible.folds.filter(
            ({ start }) =>
                before.visible.includes(start) &&
                before.visible.includes(start + 1) &&
                !isInCard(start),
        );
        const [first] = added;
        if (first !== undefined && added.length === 1) {
            this.#clicked.add(first.start);
        }
    }

    /**
     * Notes on which lines the user has folded something else than the block starting there, such as its comment. If this
     * extension offered the block there, VS Code would fold that instead as soon as it gives precedence to it.
     */
    #noteForeignFolds(visible: VisibleLines): void {
        const starts = new Set(visible.folds.map(({ start }) => start));
        for (const entry of this.#expandedEntries().filter(({ isRestless }) => !isRestless)) {
            const isFolded = starts.has(entry.startLine) && entry.fold === undefined;
            const isKnown = isFolded || (visible.includes(entry.startLine) && visible.includes(entry.startLine + 1));
            if (isKnown && entry.hasForeignFold !== isFolded) {
                entry.hasForeignFold = isFolded;
                this.#invalidate();
            }
        }
    }

    /**
     * Leaves alone what the user has folded with a range of their own instead of an `offered` one. VS Code would always prefer
     * it to that of a card. Returns whether there was any.
     */
    #giveUpManualFolds(offered: readonly LineRange[]): boolean {
        const { folds } = this.#visibleLines();
        const manual = [...this.plan.cards.values()].filter(({ entry: { partialFold } }) => {
            const fold = partialFold === undefined ? undefined : folds.find(({ start }) => start === partialFold);
            return fold !== undefined && !offered.some(({ start, end }) => start === fold.start && end === fold.end);
        });
        manual.forEach(({ entry }) => this.#giveUp(entry));
        if (manual.length > 0) {
            this.#invalidate();
        }
        return manual.length > 0;
    }

    /** Leaves the lines the way the user has folded them, because the card cannot take their place. */
    #giveUp(entry: BlockEntry): void {
        entry.isCollapsed = false;
        entry.isRequested = false;
        entry.fold = undefined;
        entry.partialFold = undefined;
    }

    /** Where the lines of a card are actually folded, see `VisibleLines.foldLineOf`. */
    #observedFold({ entry, foldLine, foldEnd }: PlannedCard<BlockEntry>, visible: VisibleLines): number | 'unfolded' | undefined {
        const top = visible.extent?.start ?? 0;
        // Without the first row, the lines after it tell the same. The last one does not, as it may be a closing bracket
        const first = entry.startLine < top && top < foldEnd ? top : entry.startLine;
        const line = visible.foldLineOf(first, foldEnd);
        if (line === undefined) {
            // The last visible lines do not tell whether what follows is folded or below the editor
            return visible.includes(first) && visible.includes(Math.max(first, foldLine + 1)) ? 'unfolded' : undefined;
        }
        // Many folds leave the closing bracket visible
        const isNative = visible.folds.some(({ start, end }) => start === entry.fold && end === foldEnd - 1);
        return line === 'unfolded' && isNative ? entry.fold : line;
    }

    /**
     * The expanded block that the user wants to collapse by folding `fold`, and whether that hides only a part of it, such as
     * the first branch of `if ... else`.
     */
    #blockFoldedBy(fold: LineRange): { readonly entry: BlockEntry; readonly isPartial?: boolean } | undefined {
        const offered = this.plan.folds.find(({ start, end }) => start === fold.start && end === fold.end)?.entry;
        if (offered !== undefined) {
            return offered.isCollapsed ? undefined : { entry: offered };
        }
        // The block may be a card in another editor, for which it is offered on the last row
        const elsewhere = this.plan.folds.find(
            ({ start, end, entry, role }) => role === 'expanded' && end === fold.end && start < fold.start && fold.start < start + entry.wantedRows,
        );
        if (elsewhere !== undefined) {
            return elsewhere;
        }
        const { source, language } = this.#analysis ?? {};
        if (source === undefined || language === undefined) {
            return undefined;
        }
        this.#bodies ??= new BlockBodyIndex(source.lines, language.commentSyntax);
        const bodies = this.#bodies;
        const candidates = this.#entries.all.filter((entry) => !entry.isCollapsed).map(({ block }) => block);
        const match = (end: number): SemanticBlock | undefined =>
            matchBlockForFold(candidates, { start: fold.start, end }, (block) => bodies.bodyOpenLine(block));
        const hasClosingLine = /^[\s)\]}>;,]*[)\]}>][\s)\]}>;,]*$/.test(source.line(fold.end + 1));
        const whole = match(fold.end) ?? (hasClosingLine ? match(fold.end + 1) : undefined);
        const block = whole ?? matchBlockForArrow(candidates, fold, (candidate) => bodies.headerLines(candidate));
        const entry = block && this.#entries.find([block])[0];
        return entry && { entry, isPartial: whole === undefined };
    }

    /** Whether the first lines of an expanded block are in view. */
    #showsExpandedBlock(): boolean {
        const visible = this.#visibleLines();
        return this.plan.folds.some(({ role, start }) => role === 'expanded' && visible.includes(start) && visible.includes(start + 1));
    }

    #collapseOutermost(): void {
        let lastLine = -1;
        for (const entry of this.#entries.all) {
            if (entry.endLine > lastLine) {
                entry.isCollapsed = true;
                entry.isRequested = true;
                lastLine = entry.endLine;
            }
        }
        this.#invalidate();
    }

    /**
     * Finds out why cards were unfolded. Usually the user did that, but VS Code also drops a fold when another extension
     * begins to offer one that overlaps with it.
     */
    async #investigate(entries: readonly BlockEntry[]): Promise<void> {
        entries.forEach((entry) => (entry.isInQuestion = true));
        const offered = await this.#host.folding.offeredFolds(this.document);
        const isImpaired = ({ foldLine, foldEnd }: PlannedCard<BlockEntry>): boolean =>
            offered !== undefined &&
            findObstacles(offered, [{ start: foldLine, end: foldEnd }]).length > 0 &&
            // A fold that leaves the closing bracket visible serves the card as well
            !offered.some(({ start, end }) => start === foldLine && end === foldEnd - 1);
        const expanded = entries.filter((entry) => {
            const card = this.plan.cards.get(entry);
            const isFoldedAgain = card !== undefined && entry.fold !== undefined && entry.fold <= card.foldLine;
            // Meanwhile there may have been a request to collapse or expand the block
            const isOpen = entry.isInQuestion && card !== undefined && !isFoldedAgain;
            entry.isInQuestion = false;
            if (isOpen) {
                entry.noteFlip();
            }
            return isOpen && (entry.isRestless || !isImpaired(card));
        });

        const visible = this.#visibleLines();
        const isRemaining = this.#outermostCards().some((card) => !expanded.includes(card.entry) && typeof this.#observedFold(card, visible) === 'number');
        // This must have been "Unfold All" if several cards are affected, but none is left. It also affects what is not in view.
        const isEverything = expanded.length > 1 && expanded.length === entries.length && !isRemaining;
        if (isEverything) {
            this.#entries.forgetLost();
        }
        (isEverything ? this.#entries.all : expanded).forEach((entry) => entry.expand());
        this.#invalidate();
        const isInside = ({ entry }: PlannedCard<BlockEntry>): boolean => expanded.some(({ lines }) => containsLine(lines, entry.startLine));
        while (this.#expandUnfolded(this.#outermostCards().filter(isInside)));
        this.#host.onStateChanged(this);
        this.refresh();
    }

    /** Lines the user is working on. VS Code never leaves the start of a selection in folded lines, unlike its end. */
    #cursorLines(): readonly number[] {
        return this.#isCursorDisplaced ? [] : (this.#editor?.selections.map(({ anchor }) => anchor.line) ?? []);
    }

    /**
     * Expands the blocks of `cards` that have a cursor in their hidden lines, because it proves that they are open already,
     * even if that has not been noticed. Folding them would move the cursor, and what is being typed, to other code.
     */
    #expandAtCursor(cards: readonly PlannedCard<BlockEntry>[]): void {
        const lines = this.#cursorLines();
        const open = cards.filter(({ entry, foldLine, foldEnd }) => {
            // An uncertain fold may be anywhere, even behind the block
            const lastRow = entry.isUncertain ? foldLine : Math.max(foldLine, entry.fold ?? 0);
            return !entry.isRequested && lines.some((line) => lastRow < line && line <= foldEnd);
        });
        if (open.length > 0) {
            open.forEach(({ entry }) => entry.expand());
            this.#invalidate();
        }
    }

    /** Expands the blocks of `cards` whose folds have disappeared, because the user has unfolded them as well. */
    #expandUnfolded(cards: readonly PlannedCard<BlockEntry>[]): boolean {
        const visible = this.#visibleLines();
        const cursors = this.#cursorLines();
        const unfolded = cards.filter((card) => {
            const { fold, isUncertain, partialFold, isRequested } = card.entry;
            const start = fold ?? partialFold;
            // VS Code itself unfolds the lines if there is a cursor in those of the longer fold of the card, or right below them
            if (start === undefined || (isRequested && cursors.some((line) => start < line && line <= card.foldEnd + 1))) {
                return false;
            }
            if (fold === undefined) {
                return visible.includes(start) && visible.includes(start + 1);
            }
            return !isUncertain && this.#observedFold(card, visible) === 'unfolded';
        });
        unfolded.forEach(({ entry }) => {
            entry.fold = undefined;
            entry.partialFold = undefined;
            entry.expand();
        });
        this.#invalidate();
        return unfolded.length > 0;
    }

    #pendingWork(): PendingWork {
        const cards = [...this.plan.cards.values()];
        const cardFolds = new Set(cards.map(({ foldLine }) => foldLine));
        const expanded = this.#expandedEntries().filter(({ isExpanding }) => isExpanding);
        const vanished = this.#entries.lost.filter(({ startLine, endLine }) => endLine > startLine);
        const folds = [...expanded, ...vanished].map(({ fold }) => fold).filter((line) => line !== undefined);
        return {
            fold: cards.filter(
                ({ entry, foldLine, isFoldable }) => isFoldable && !entry.isInQuestion && (entry.fold !== foldLine || entry.isUncertain),
            ),
            unfold: [...folds.filter((line) => !cardFolds.has(line)), ...this.#outsideOfCards(this.#entries.disarranged.flatMap(linesOf))],
            reveal: this.#outsideOfCards(this.#linesToReveal),
            sweep: this.#entries.scattered,
        };
    }

    /** Those of the `lines` that do not belong to a card. */
    #outsideOfCards(lines: readonly number[]): number[] {
        if (lines.length === 0) {
            return [];
        }
        const remaining = new Set(lines);
        for (const { entry, foldEnd } of this.#outermostCards()) {
            for (let line = entry.startLine; line <= foldEnd; line++) {
                remaining.delete(line);
            }
        }
        return [...remaining];
    }

    #hasPendingWork(): boolean {
        const { fold, unfold, reveal, sweep } = this.#pendingWork();
        return fold.length > 0 || unfold.length > 0 || reveal.length > 0 || sweep !== undefined;
    }

    /** Folds and unfolds lines until the editor shows what it should. */
    async #reconcile({ unfoldsAll = false }: { readonly unfoldsAll?: boolean } = {}): Promise<void> {
        if (!this.#canFold() || (!unfoldsAll && !this.#hasPendingWork())) {
            return;
        }
        this.#isReconciling = true;
        try {
            let isCurrent = await this.#foldPending(unfoldsAll);
            for (let attempt = 1; attempt < MAX_ATTEMPTS && isCurrent && this.#hasPendingWork(); attempt++) {
                isCurrent = await this.#foldPending(false);
            }
            const impossible = isCurrent ? this.#pendingWork().fold.filter(({ entry }) => entry.partialFold !== undefined) : [];
            if (impossible.length > 0) {
                impossible.forEach(({ entry }) => this.#giveUp(entry));
                this.#invalidate();
            }
            if (!isCurrent || !this.#hasPendingWork()) {
                this.#resetRetries();
            } else if (this.#failures < MAX_RETRIES) {
                this.#entries.onBlocked(this.#pendingWork().fold.map(({ entry }) => entry));
                this.#retryAt = Date.now() + RETRY_DELAY_MS * 2 ** this.#failures++;
            } else {
                this.#host.log.debug('Some cards could not be folded or unfolded.');
                this.#retryAt = Number.MAX_VALUE;
            }
        } finally {
            this.#isReconciling = false;
            this.#host.onStateChanged(this);
            this.refresh();
        }
    }

    /** Makes one attempt to fold and unfold what is pending. Returns `false` if the document or editor changed meanwhile. */
    async #foldPending(unfoldsAll: boolean): Promise<boolean> {
        const editor = this.#editor;
        const generation = this.#generation;
        const isCurrent = (): boolean => this.#generation === generation && this.#canFold();
        if (editor === undefined) {
            return false;
        }

        // What is not needed anymore disappears immediately. New folds take a moment, because VS Code has to ask for them.
        const { unfold, reveal, sweep } = this.#pendingWork();
        const linesToReveal = this.#linesToReveal;
        const expanded = this.#expandedEntries();
        const unfolded = [...expanded, ...this.#entries.lost];
        this.#paint();
        if (sweep !== undefined) {
            this.#isSweeping = true;
            await this.#host.sweepFolds(this, editor, sweep).finally(() => (this.#isSweeping = false));
            this.#entries.onSwept(sweep);
            if (!isCurrent()) {
                this.#host.announceFolds(this.document);
                return false;
            }
        }
        if (unfold.length + reveal.length > 0 && !unfoldsAll) {
            await untilFoldsApplied(this.#target(editor));
            if (!isCurrent()) {
                return false;
            }
        }
        if (unfoldsAll || unfold.length > 0) {
            await (unfoldsAll ? unfoldAll(this.#target(editor)) : foldLines(this.#target(editor), { unfold }));
            unfolded.forEach((entry) => (entry.fold = undefined));
        }
        if (reveal.length > 0 && isCurrent()) {
            await revealLines(this.#target(editor), reveal);
        }
        if (isCurrent()) {
            this.#entries.onFoldsArranged(expanded);
            // Others may have been added in the meantime
            if (this.#linesToReveal === linesToReveal) {
                this.#unseenLines = [...this.#unseenLines, ...linesToReveal];
                this.#linesToReveal = [];
            }
        }
        let isAnnounced = this.#host.announceFolds(this.document);
        let cards: readonly PlannedCard<BlockEntry>[] = [];
        if (this.#pendingWork().fold.length > 0) {
            isAnnounced = (await this.#removeObstacles(isCurrent)) || isAnnounced;
            if (isAnnounced) {
                await this.#host.folding.nextRequest(this.document);
            }
            if (isCurrent()) {
                await untilFoldsApplied(this.#target(editor));
            }
            if (isCurrent()) {
                this.#expandUnfolded(this.#pendingWork().fold);
                this.#expandAtCursor(this.#pendingWork().fold);
                cards = this.#pendingWork().fold;
            }
            await this.#fold(editor, cards);
        }
        if (!isCurrent()) {
            return false;
        }
        // Folding does not affect other cards. If one is unfolded nevertheless, the user has done it without that being noticed
        const isOnlyFolding = unfold.length + reveal.length === 0 && sweep === undefined && !unfoldsAll;
        const isOther = ({ entry, foldLine }: PlannedCard<BlockEntry>): boolean =>
            entry.fold === foldLine && !entry.isRequested && !cards.some((card) => card.entry === entry);
        const others = isOnlyFolding ? this.#outermostCards().filter(isOther) : [];
        if (reveal.length > 0 || !this.#showsUnfolded(unfold)) {
            await requestVisibleRanges(editor);
        }
        this.#observe();
        if (this.#hasPendingWork()) {
            await requestVisibleRanges(editor);
            this.#observe();
        }
        const opened = others.map(({ entry }) => entry).filter(({ fold }) => fold === undefined);
        if (opened.length > 0) {
            void this.#investigate(opened);
        }
        if (cards.some(({ entry, foldLine }) => entry.fold !== foldLine)) {
            // If the command had no effect on the cards in view, it probably had none on the others either
            const visible = this.#visibleLines();
            cards.filter((card) => this.#observedFold(card, visible) === undefined).forEach(({ entry }) => (entry.fold = undefined));
        }
        this.#invalidate();
        this.#paint();
        return isCurrent();
    }

    #target(editor: vscode.TextEditor): FoldingEditor {
        return { editor, isCursorSeen: this.#isCursorSeen };
    }

    /** Whether the lines below the unfolded `lines` are visible as far as they are in view. */
    #showsUnfolded(lines: readonly number[]): boolean {
        const { folds, extent } = this.#visibleLines();
        const folded = new Set([...folds.map(({ start }) => start), folds.length === 0 ? extent?.end : undefined]);
        const cards = new Set(this.#outermostCards().map(({ foldLine }) => foldLine));
        return lines.every((line) => !folded.has(line) || cards.has(line));
    }

    /** Folds the lines of `cards`, replacing the folds they had before. */
    async #fold(editor: vscode.TextEditor, cards: readonly PlannedCard<BlockEntry>[]): Promise<void> {
        const planned = new Set([...this.plan.cards.values()].map(({ foldLine }) => foldLine));
        const outdated = cards
            .flatMap(({ entry: { fold, isUncertain, partialFold } }) => [isUncertain ? undefined : fold, partialFold])
            .filter((line) => line !== undefined)
            .filter((line) => !planned.has(line));
        const hidden = cards.map(({ foldLine, foldEnd }) => ({ start: foldLine, end: foldEnd }));
        const changed = cards.filter(({ entry, foldLine }) => entry.fold !== foldLine);
        await foldLines(this.#target(editor), { fold: hidden.map(({ start }) => start), unfold: outdated }, hidden);
        for (const { entry, foldLine } of cards) {
            entry.fold = foldLine;
            // Until it turns out whether VS Code has accepted the fold of the card
            entry.partialFold = entry.partialFold === undefined ? undefined : foldLine;
            entry.isUncertain = false;
        }
        this.#invalidate();
        this.#makeClickable(editor, changed);
    }

    /** Moves the cursor away from the start of a row, because clicking a card is only noticed if that moves the cursor. */
    #makeClickable(editor: vscode.TextEditor, cards: readonly PlannedCard<BlockEntry>[]): void {
        const { selection } = editor;
        const { line, character } = selection.active;
        const isOnCard = cards.some(({ entry, foldLine }) => entry.startLine <= line && line <= foldLine);
        const lineLength = line < this.document.lineCount ? this.document.lineAt(line).text.length : 0;
        if (selection.isEmpty && character === 0 && isOnCard && lineLength > 0) {
            editor.selection = new vscode.Selection(line, lineLength, line, lineLength);
        }
    }

    /**
     * Makes sure that VS Code will accept the folds of all cards, although other extensions offer folds as well. Returns
     * whether something had to be changed.
     */
    async #removeObstacles(isCurrent: () => boolean): Promise<boolean> {
        let isChanged = false;
        for (let round = 1; round <= MAX_ATTEMPTS && isCurrent(); round++) {
            const wanted = [...this.plan.cards.values()]
                .filter(({ isFoldable }) => isFoldable)
                .map(({ entry, foldLine, foldEnd }) => ({ start: foldLine, end: foldEnd, entry }));
            const offered = await this.#host.folding.offeredFolds(this.document);
            if (round === 1 && offered !== undefined && isCurrent() && this.#giveUpManualFolds(offered)) {
                return this.#removeObstacles(isCurrent);
            }
            const obstacles = offered === undefined || !isCurrent() ? [] : findObstacles(offered, wanted);
            if (obstacles.length === 0) {
                return isChanged;
            }
            isChanged = true;
            let failures = 0;
            for (const { fold, blockedBy } of obstacles) {
                const { entry, start } = fold;
                const line = blockedBy?.start ?? start;
                if (line < entry.startLine || round === MAX_ATTEMPTS) {
                    if (entry.partialFold === undefined) {
                        entry.isCollapsed = false;
                    } else {
                        this.#giveUp(entry);
                    }
                    failures++;
                } else if (line < start && !entry.guards.includes(line)) {
                    entry.guards = [...entry.guards, line];
                }
            }
            if (failures > 0) {
                this.#host.log.info(`${failures} blocks cannot be collapsed because of folds of other extensions or the limit for folds.`);
            }
            this.#invalidate();
            // Extensions that registered later than this one have precedence on the lines of cards and guards
            this.#host.folding.takePrecedence();
            this.#host.announceFolds(this.document);
        }
        return isChanged;
    }

    #resetRetries(): void {
        this.#retryAt = 0;
        this.#failures = 0;
    }

    #refreshLater(delay: number): void {
        clearTimeout(this.#retryTimer);
        this.#retryTimer = setTimeout(() => this.refresh(), delay);
    }

    /** Shows the cards in and around the visible part of the editor. */
    #paint(): void {
        const editor = this.#editor;
        if (editor === undefined) {
            return;
        }
        const shown = this.#shownCards();
        const { start, end } = this.#visibleLines().extent ?? { start: 0, end: 0 };
        const indexOr = (index: number): number => (index < 0 ? shown.length : index);
        const from = indexOr(shown.findIndex(({ entry }) => entry.endLine >= start));
        const to = indexOr(shown.findIndex(({ entry }) => entry.startLine > end));
        const isPainted =
            this.#painted !== undefined &&
            this.#painted.from <= Math.max(from - REQUIRED_MARGIN, 0) &&
            this.#painted.to >= Math.min(to + REQUIRED_MARGIN, shown.length);
        if (!isPainted) {
            const window = { from: Math.max(from - PAINTED_MARGIN, 0), to: Math.min(to + PAINTED_MARGIN, shown.length) };
            const style = this.#host.styleFor(this.document);
            this.#host.painter.paint(editor, shown.slice(window.from, window.to).map((card) => this.#painting(card, style)), style);
            this.#painted = window;
        }
        const summary = shown.map(({ entry }) => `${entry.startLine}-${entry.endLine}`).join();
        if (summary !== this.#reported) {
            this.#reported = summary;
            this.#host.onCardsChanged(editor);
        }
    }

    #painting({ entry, rows }: ShownCard, style: CardStyle): PaintedCard {
        const { block, startLine } = entry;
        const indentation = this.#indentationOf(block);
        const { width, isAligned } = cardWidth(this.#rightEdge, indentation, style);
        const isDimmed = this.#isRelated?.(block) === false;
        return {
            block,
            line: startLine,
            indentation,
            rightEdge: isAligned ? this.#rightEdge : undefined,
            frame: { width, rows, isBusy: this.#host.isBusy(block), isDimmed },
        };
    }
}

function linesOf({ start, end }: LineRange): number[] {
    return Array.from({ length: end - start + 1 }, (_, index) => start + index);
}

function hasSameLines(first: readonly SemanticBlock[], second: readonly SemanticBlock[]): boolean {
    return (
        first.length === second.length &&
        first.every(({ startLine, endLine }, index) => startLine === second[index]?.startLine && endLine === second[index].endLine)
    );
}
