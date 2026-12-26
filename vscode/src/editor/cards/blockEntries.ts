import { compareBlocks, containsLine, type LineRange, type SemanticBlock } from '../../core/blocks/models.ts';
import { identityKeys } from '../../core/freshness/hasher.ts';
import type { Foldable } from './foldPlan.ts';
import { affectsLines, codeOf, findCopies, findReturned, findSuccessors, type LineChange, moveLines, type Position, replacesEnd, shiftEnd, shiftRange, withoutSpace } from './trackedLines.ts';

/** A block whose state changes this often within this time is being fought over. */
const MAX_FLIPS = 10;
export const FLIP_PERIOD_MS = 3000;

/** Collapsed blocks remembered after they disappeared. */
const MAX_LOST = 200;

/** A block and how it is shown in one editor. */
export class BlockEntry implements Foldable {
    block: SemanticBlock;
    /** Current lines, which differ from those of `block` between an edit and the next analysis. */
    startLine: number;
    endLine: number;
    isCollapsed = false;
    wantedRows = 1;
    guards: number[] = [];
    /** Last visible line of the fold hiding the lines of this block, as far as known. */
    fold: number | undefined;
    /**
     * Last visible line of a fold of another extension that made the user's wish to collapse the block known, but only hides
     * a part of it. It has to be replaced by that of the card.
     */
    partialFold: number | undefined;
    /** Whether something else than the block is folded on its first line, such as its comment. */
    hasForeignFold = false;
    /** Whether an edit may have removed or displaced the fold. */
    isUncertain = false;
    /** Whether the block is about to be expanded, so that a fold does not turn it into a card but has to be removed. */
    isExpanding = false;
    /** Whether it is being found out if the user or another extension unfolded the block. */
    isInQuestion = false;
    /** Whether the user wants the block to be collapsed even if the cursor is inside, until that is done. */
    isRequested = false;
    /** Whether it was edited while it was collapsed, upon which VS Code may have kept folds inside of it that belong to other code. */
    hasStrayFolds = false;
    /** What the block looked like when it disappeared from the document, or `undefined` if it is not to be collapsed again. */
    code: string | undefined;
    /** Its identity key at that time, or `undefined` if the block has been found since, but with other code. */
    key: string | undefined;
    /** When the block was collapsed or expanded without a request from this extension. */
    #flips: readonly number[] = [];

    constructor(block: SemanticBlock) {
        this.block = block;
        this.startLine = block.startLine;
        this.endLine = block.endLine;
    }

    get lines(): LineRange {
        return { start: this.startLine, end: this.endLine };
    }

    /** The block with its current line numbers. */
    get currentBlock(): SemanticBlock {
        return moveLines(this.block, this.startLine - this.block.startLine);
    }

    /** Whether the state of the block changes all the time, so that it is better left alone for a while. */
    get isRestless(): boolean {
        const now = Date.now();
        return this.#flips.filter((time) => time > now - FLIP_PERIOD_MS).length >= MAX_FLIPS;
    }

    noteFlip(): void {
        this.#flips = [...this.#flips, Date.now()].slice(-MAX_FLIPS);
    }

    /** Collapses or expands the block because of an explicit request. */
    request(isCollapsed: boolean): void {
        this.isCollapsed = isCollapsed;
        this.isExpanding = !isCollapsed;
        if (!isCollapsed) {
            this.#adoptPartialFold();
        }
        this.isInQuestion = false;
        this.isRequested = isCollapsed;
        this.#flips = [];
    }

    /** Follows the user or VS Code in expanding the block, whose fold may not be gone yet. */
    expand(): void {
        this.isExpanding = this.isCollapsed;
        this.isCollapsed = false;
        this.#adoptPartialFold();
    }

    /** Makes sure that a partial fold is unfolded together with the block. */
    #adoptPartialFold(): void {
        this.fold ??= this.partialFold;
        this.partialFold = undefined;
    }

    /** Uses the version of the block found by a later analysis. */
    replaceBlock(block: SemanticBlock): void {
        this.block = block;
        this.startLine = block.startLine;
        this.endLine = block.endLine;
        this.guards = this.guards.filter((line) => containsLine(this.lines, line));
    }

    /** Follows an edit. Returns whether it affected the lines of the block rather than only moving them. */
    shift(changes: readonly LineChange[]): boolean {
        const isAffected = changes.some((change) => affectsLines(change, this.lines));
        const { start, end } = shiftRange(this.lines, changes);
        this.startLine = start;
        this.endLine = end;
        const follow = (line: number): number => changes.reduce(shiftEnd, line);
        this.guards = this.guards.map(follow);
        this.fold = this.fold === undefined ? undefined : follow(this.fold);
        this.partialFold = this.partialFold === undefined ? undefined : follow(this.partialFold);
        this.isUncertain ||= isAffected && this.fold !== undefined;
        this.hasStrayFolds ||= isAffected && this.isCollapsed;
        return isAffected;
    }
}

/** One version of an analyzed document. */
export interface BlockSource {
    readonly blocks: readonly SemanticBlock[];
    readonly lines: readonly string[];
    /** Whether the text could only be parsed in part. */
    readonly hasErrors: boolean;
}

/** All blocks of a document with their state, which they keep while the document is edited. */
export class BlockEntries {
    #all: readonly BlockEntry[] = [];
    #lost: readonly BlockEntry[] = [];
    /** Keys of blocks that were collapsed when the document was last open, but have been hidden by syntax errors since. */
    #awaited: readonly string[] = [];
    /** Text of the document at that time, see `codeOf`. */
    #openedCode = '';
    #hasErrors = false;
    #disarranged: LineRange | undefined;
    #scattered: LineRange | undefined;
    /** Text of the last analyzed version. */
    #text: readonly string[] = [];

    /** Current blocks in the order of `compareBlocks`. */
    get all(): readonly BlockEntry[] {
        return this.#all;
    }

    /**
     * Collapsed blocks that are not in the document anymore. They are collapsed again should they return, unless a copy has
     * remained: the two cannot be told apart, and the user has not collapsed that one.
     */
    get lost(): readonly BlockEntry[] {
        return this.#lost;
    }

    /** Lines that were edited together with folded blocks. The folds may be anywhere in them, or be gone. */
    get disarranged(): readonly LineRange[] {
        const expanded = this.#all.filter(({ isCollapsed, hasStrayFolds }) => hasStrayFolds && !isCollapsed);
        return [...(this.#disarranged === undefined ? [] : [this.#disarranged]), ...expanded.map(({ lines }) => lines)];
    }

    /**
     * Lines whose text was replaced together with the end of folded blocks, or with blocks that end elsewhere now or cannot be
     * folded. VS Code has kept folds that may start and end anywhere in these lines, even across the blocks.
     */
    get scattered(): LineRange | undefined {
        return this.#scattered;
    }

    get blocks(): SemanticBlock[] {
        return this.#all.map(({ block }) => block);
    }

    /** Blocks that are collapsed, including those hidden in others. */
    get collapsed(): ReadonlySet<SemanticBlock> {
        return new Set(this.#all.filter(({ isCollapsed }) => isCollapsed).map(({ block }) => block));
    }

    /** Identity keys of the blocks to be collapsed when the document is opened again. Syntax errors may hide some of them now. */
    get collapsedKeys(): readonly string[] {
        const keys = identityKeys('', this.blocks).filter((_, index) => this.#all[index]?.isCollapsed);
        const hidden = this.#lost.flatMap(({ code, key }) => (code === undefined || key === undefined ? [] : [key]));
        return this.#hasErrors ? [...keys, ...hidden, ...this.#awaited] : keys;
    }

    /** Collapses exactly the blocks with the given identity keys, some of which may not be found until syntax errors are gone. */
    restore(collapsedKeys: ReadonlySet<string>): void {
        this.forgetLost();
        const keys = identityKeys('', this.blocks);
        this.#all.forEach((entry, index) => (entry.isCollapsed = collapsedKeys.has(keys[index] ?? '')));
        this.#awaited = this.#hasErrors ? [...collapsedKeys].filter((key) => !keys.includes(key)).slice(-MAX_LOST) : [];
        this.#openedCode = this.#awaited.length === 0 ? '' : withoutSpace(this.#text);
    }

    /** Forgets blocks that disappeared. */
    forgetLost(): void {
        this.#lost = [];
        this.#awaited = [];
    }

    /** The editor was closed and is shown again. VS Code should have restored its folds if the document is still the same. */
    onReopened(isUnchanged: boolean): void {
        for (const entry of this.#all) {
            entry.fold = isUnchanged ? entry.fold : undefined;
            entry.isUncertain = entry.fold !== undefined;
            entry.hasStrayFolds &&= isUnchanged;
        }
    }

    /** VS Code has forgotten the folds in `lines`, also those that were right. */
    onSwept(lines: LineRange): void {
        const isSwept = ({ startLine, endLine }: BlockEntry): boolean => startLine <= lines.end && lines.start <= endLine;
        this.#all.filter(isSwept).forEach((entry) => (entry.isUncertain ||= entry.fold !== undefined));
    }

    /** VS Code does not fold the `blocked` ones. It may have kept folds in their lines that never belonged to a block. */
    onBlocked(blocked: readonly BlockEntry[]): void {
        this.#scattered = blocked.reduce<LineRange | undefined>((lines, entry) => unite(entry.lines, lines), this.#scattered);
    }

    /** The folds are where they should be, inside of the `expanded` blocks as well. */
    onFoldsArranged(expanded: readonly BlockEntry[]): void {
        this.#disarranged = undefined;
        this.#scattered = undefined;
        expanded.forEach((entry) => (entry.hasStrayFolds = false));
    }

    /** Follows an edit until the document has been analyzed again. */
    onEdited(changes: readonly LineChange[]): void {
        let disarranged = this.#disarranged && shiftRange(this.#disarranged, changes);
        let scattered = this.#scattered && shiftRange(this.#scattered, changes);
        for (const entry of [...this.#all, ...this.#lost]) {
            const isEndReplaced = changes.some((change) => replacesEnd(change, entry.lines));
            // Collapsed blocks may be folded without that being known, because VS Code restores folds when a file is shown again
            if (entry.shift(changes) && (entry.fold !== undefined || entry.isCollapsed)) {
                disarranged = unite(entry.lines, disarranged);
                scattered = isEndReplaced ? unite(entry.lines, scattered) : scattered;
            }
        }
        this.#disarranged = disarranged;
        this.#scattered = scattered;
    }

    /** Hands the state of blocks over to their versions in a new analysis. `cursors` are where the user is working. */
    onAnalyzed({ blocks, lines, hasErrors }: BlockSource, cursors: readonly Position[] = []): void {
        const successors = findSuccessors(this.#all, blocks);
        const entries = new Map<SemanticBlock, BlockEntry>();
        const missing: BlockEntry[] = [];
        this.#all.forEach((entry, index) => {
            const successor = successors[index];
            if (successor !== undefined) {
                entries.set(successor, entry);
            } else if (entry.isCollapsed) {
                missing.push(entry);
            }
        });
        const candidates = this.#lost.filter(({ code }) => code !== undefined);
        const returned = findReturned(candidates, blocks.filter((block) => !entries.has(block)), lines);
        candidates.forEach((entry, index) => {
            const block = returned[index];
            if (block !== undefined) {
                entries.set(block, entry);
            }
        });
        const current = new Set(entries.values());

        // Code that is being typed often breaks the syntax of everything below. Cards for code that has not been touched
        // are kept until the document can be parsed again.
        const kept = missing.filter((entry) => hasErrors && this.#isUntouched(entry, lines));
        kept.forEach((entry) => entry.replaceBlock(entry.currentBlock));
        const newlyLost = missing.filter((entry) => !kept.includes(entry));
        const keys = newlyLost.length === 0 ? [] : identityKeys('', this.blocks);
        for (const entry of newlyLost) {
            entry.code = codeOf(entry.block, this.#text);
            entry.key = keys[this.#all.indexOf(entry)];
        }
        const lost = [...this.#lost.filter((entry) => !current.has(entry)), ...newlyLost];
        const copies = findCopies(lost, blocks, lines);
        lost.filter((_, index) => copies[index]).forEach((entry) => (entry.code = undefined));
        // Folds of blocks that will not return are still to be removed
        this.#lost = lost.filter(({ code, fold }) => code !== undefined || fold !== undefined).slice(-MAX_LOST);

        const all = blocks.map((block) => {
            const entry = entries.get(block) ?? new BlockEntry(block);
            if (entry.fold !== undefined && entry.endLine !== block.endLine) {
                entry.isUncertain = true;
                this.#scattered = unite(unite(entry.lines, { start: block.startLine, end: block.endLine }), this.#scattered);
            }
            entry.replaceBlock(block);
            return entry;
        });
        this.#all = kept.length === 0 ? all : [...all, ...kept].sort((a, b) => compareBlocks(a.block, b.block));
        this.#hasErrors = hasErrors;
        this.#findHidden(lines, cursors);
        this.#text = lines;
    }

    /**
     * Looks for collapsed blocks that could not be found before the text became `lines`. Those that were collapsed when the
     * document was last open are collapsed again. Those with a cursor stay open, and so do those edited in the meantime, unless
     * that has just completed them. A file without any blocks is not in its usual state, even if it has no errors.
     */
    #findHidden(lines: readonly string[], cursors: readonly Position[]): void {
        if (this.#awaited.length === 0 && this.#lost.length === 0) {
            return;
        }
        const isInUse = (entry: BlockEntry): boolean => {
            const code = codeOf(entry.block, lines);
            const wasEdited = !this.#openedCode.includes(code) && withoutSpace(this.#text).includes(code);
            const hasCursor = cursors.some(({ line, character }) => containsLine(entry.lines, line) && (line > entry.startLine || character > 0));
            return wasEdited || hasCursor;
        };
        const keys = identityKeys('', this.blocks);
        this.#lost.filter(({ key = '' }) => keys.includes(key)).forEach((entry) => (entry.key = undefined));
        const found = this.#all.filter((_, index) => this.#awaited.includes(keys[index] ?? ''));
        found.forEach((entry) => (entry.isCollapsed ||= !isInUse(entry)));
        this.#awaited = this.#hasErrors || this.#all.length === 0 ? this.#awaited.filter((key) => !keys.includes(key)) : [];
    }

    /** The entries for `blocks`, which may come from an earlier analysis. */
    find(blocks: readonly SemanticBlock[]): BlockEntry[] {
        const entries = new Map(this.#all.map((entry) => [entry.block, entry]));
        const others = blocks.filter((block) => !entries.has(block));
        const tracked = others.map((block) => ({ block, lines: { start: block.startLine, end: block.endLine } }));
        const successors = others.length === 0 ? [] : findSuccessors(tracked, this.blocks);
        return [...blocks, ...successors].flatMap((block) => (block && entries.get(block)) ?? []);
    }

    #isUntouched({ block, startLine, endLine }: BlockEntry, lines: readonly string[]): boolean {
        const before = this.#text.slice(block.startLine, block.endLine + 1);
        const now = lines.slice(startLine, endLine + 1);
        return before.length === now.length && before.every((line, index) => line === now[index]);
    }
}

function unite(range: LineRange, other = range): LineRange {
    return { start: Math.min(range.start, other.start), end: Math.max(range.end, other.end) };
}
