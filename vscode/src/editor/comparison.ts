import { basename } from 'node:path';
import * as vscode from 'vscode';
import type { LineRange, SemanticBlock } from '../core/blocks/models.ts';
import { withFormerCode } from '../core/freshness/baseline.ts';
import { identityKeys, linesHash, siblingKeyOf, summaryHashOf } from '../core/freshness/hasher.ts';
import { describeMissing, describeOrigin } from '../core/freshness/searchOutcome.ts';
import { ellipsized, trim } from '../core/text.ts';
import type { Services } from '../services.ts';
import { blockTarget } from './editing/blockTarget.ts';
import { rangeOf } from './editing/outline.ts';
import { explain, NotApplicable, reportProblems } from './editing/problems.ts';
import { findFormerCode } from './formerCode.ts';

/** Scheme of the texts on the left side of comparisons, which nobody can edit. */
const SCHEME = 'semantic-understanding-verified';

/** Context key with the left side of the comparison in front as long as its description is outdated, and nothing otherwise. */
const OUTDATED_CONTEXT = 'semanticUnderstanding.outdatedComparisons';

const WHITESPACE_SETTING = 'diffEditor.ignoreTrimWhitespace';

/** How long to search without asking for the attention of the user. */
const QUIET_MS = 1500;

const MAX_NAME_LENGTH = 50;

/** A description that is compared with its code. */
interface ReviewedDescription {
    readonly document: vscode.TextDocument;
    /** Identity key of its block without the path of the file. */
    readonly key: string;
    /** How many blocks had the same name and description. If one is added or removed, the key may belong to another block. */
    readonly siblingCount: number;
}

interface Comparison extends ReviewedDescription {
    /** Text of the left side. */
    readonly text: string;
}

/** A description with its block in the current text. */
interface LocatedDescription {
    readonly document: vscode.TextDocument;
    readonly block: SemanticBlock;
    readonly range: LineRange;
    readonly lines: readonly string[];
}

/** Whether `document` is the left side of a comparison, which stands for a file that is shown next to it. */
export function isFormerText({ uri }: vscode.TextDocument): boolean {
    return uri.scheme === SCHEME;
}

/** Registers the command that compares a block with the code its outdated description did match. */
export function registerComparison(services: Services): vscode.Disposable {
    return new Comparisons(services);
}

class Comparisons implements vscode.TextDocumentContentProvider, vscode.Disposable {
    readonly onDidChange: vscode.Event<vscode.Uri>;
    readonly #changes = new vscode.EventEmitter<vscode.Uri>();
    readonly #services: Services;
    /** Those that are open, by the URI of their left side. */
    readonly #comparisons = new Map<string, Comparison>();
    readonly #subscriptions: vscode.Disposable;

    constructor(services: Services) {
        this.onDidChange = this.#changes.event;
        this.#services = services;
        const register = (name: string, run: (argument: unknown) => Promise<void>): vscode.Disposable =>
            vscode.commands.registerCommand(`semanticUnderstanding.${name}`, (argument: unknown) =>
                reportProblems(services, () => run(argument)),
            );
        this.#subscriptions = vscode.Disposable.from(
            this.#changes,
            vscode.workspace.registerTextDocumentContentProvider(SCHEME, this),
            vscode.workspace.onDidCloseTextDocument((document) => this.#onClosed(document)),
            services.analysis.onDidChange(() => this.#updateContext()),
            vscode.window.tabGroups.onDidChangeTabs(() => this.#updateContext()),
            vscode.window.tabGroups.onDidChangeTabGroups(() => this.#updateContext()),
            register('showChanges', (argument) => this.#showChanges(argument)),
            register('confirmComparison', () => this.#confirm()),
        );
        // The comparisons of an extension host that was restarted are still shown, but nobody knows their blocks anymore
        this.#updateContext();
    }

    dispose(): void {
        this.#subscriptions.dispose();
    }

    provideTextDocumentContent(uri: vscode.Uri): string | undefined {
        return this.#comparisons.get(uri.toString())?.text;
    }

    async #showChanges(argument: unknown): Promise<void> {
        const { analysis: service } = this.#services;
        const isOutdated = (block: SemanticBlock): boolean => block.hasExplicitDescription && block.freshness === 'STALE';
        const target = await blockTarget(this.#services, argument, isOutdated, 'There is no block with an outdated description at the cursor.');
        const { language, source, blocks } = target.analysis;
        const { document } = target.editor;
        const { block } = target.node;
        if (!isOutdated(block)) {
            throw new NotApplicable('The description of this block is not outdated.');
        }
        const baseline = service.baselineOf(document, block);
        if (baseline === undefined) {
            throw new NotApplicable('It is not known which code this description was about.');
        }
        const keys = identityKeys('', blocks);
        const key = keys[blocks.indexOf(block)] ?? '';
        const reviewed = { document, key, siblingCount: countSiblings(keys, key) };
        const outdated = { key, code: source.lines.slice(block.startLine, block.endLine + 1) };
        const found = await withProgress('Looking for the code this description was about', (signal) =>
            findFormerCode(service, { document, language, baseline, outdated, signal }),
        );
        // Whoever has gone on to something else does not want to be interrupted
        if (found === undefined || hasLeft(document)) {
            return;
        }
        const fileName = basename(document.uri.path);
        if (found.status === 'missing') {
            explain(describeMissing(baseline, fileName, found));
            return;
        }
        // The user may have edited the file in the meantime
        const current = await this.#locate(reviewed);
        if (current === undefined) {
            throw new NotApplicable('The block has changed in the meantime. Please try again.');
        }
        const code = current.lines.slice(current.range.start, current.range.end + 1);
        const hashOf = (lines: readonly string[]): string => linesHash(lines, { start: 0, end: lines.length - 1 }, language.commentSyntax);
        if (hashOf(code) === hashOf(found.code)) {
            this.#offerToMark(reviewed);
            return;
        }
        const name = ellipsized(current.block.symbolName ?? current.block.summary, MAX_NAME_LENGTH);
        const title = `${fileName}: ${name} · ${describeOrigin(baseline, found.version)} ↔ Current code`;
        const text = withFormerCode(current.lines, current.range, found.code).join('\n');
        await this.#open({ ...reviewed, text }, title, current.range.start + firstDifference(found.code, code));
        if (areEqualTrimmed(found.code, code)) {
            explainWhitespace(document);
        }
    }

    /** Shows `comparison` with the cursor on `line` of the file itself. */
    async #open(comparison: Comparison, title: string, line: number): Promise<void> {
        const { document } = comparison;
        const uri = formerUri(comparison);
        this.#comparisons.set(uri.toString(), comparison);
        // It may be open already, even if this extension was restarted and does not know
        this.#changes.fire(uri);
        const left = await vscode.workspace.openTextDocument(uri);
        if (left.languageId !== document.languageId) {
            await vscode.languages.setTextDocumentLanguage(left, document.languageId);
        }
        // Not the whole block: it would be selected, and the first key pressed would replace it
        const cursor = new vscode.Position(line, 0);
        await vscode.commands.executeCommand('vscode.diff', uri, document.uri, title, {
            selection: new vscode.Range(cursor, cursor),
            // Would otherwise take the place of the file if that is only open as a preview
            preview: false,
        });
        this.#updateContext();
    }

    #offerToMark(reviewed: ReviewedDescription): void {
        const markAccurate = 'Mark as Accurate';
        void vscode.window
            .showInformationMessage('Only the formatting or the comments of this block have changed since it was described.', markAccurate)
            .then((choice) => (choice === markAccurate ? reportProblems(this.#services, () => this.#markAccurate(reviewed)) : undefined));
    }

    /** Marks the description as accurate whose comparison is in front. */
    async #confirm(): Promise<void> {
        const comparison = this.#comparisonInFront();
        if (comparison === undefined) {
            throw new NotApplicable('There is no comparison with the code of an outdated description.');
        }
        await this.#markAccurate(comparison);
    }

    #comparisonInFront(): Comparison | undefined {
        const input = vscode.window.tabGroups.activeTabGroup.activeTab?.input;
        return input instanceof vscode.TabInputTextDiff ? this.#comparisons.get(input.original.toString()) : undefined;
    }

    async #markAccurate(reviewed: ReviewedDescription): Promise<void> {
        const current = await this.#locate(reviewed);
        if (current === undefined) {
            throw new NotApplicable('The block or its description has changed in the meantime. Please compare it again.');
        }
        await this.#services.analysis.markFresh(current.document, current.block);
    }

    /** Finds the block of a description in the current text. */
    async #locate({ document: { uri }, key, siblingCount }: ReviewedDescription): Promise<LocatedDescription | undefined> {
        // The file may have been closed and opened again
        const document = await vscode.workspace.openTextDocument(uri);
        const analysis = await this.#services.analysis.get(document);
        const keys = identityKeys('', analysis?.blocks ?? []);
        const block = analysis?.blocks[keys.indexOf(key)];
        if (analysis === undefined || block === undefined || countSiblings(keys, key) !== siblingCount) {
            return undefined;
        }
        return { document, block, range: rangeOf(block), lines: analysis.source.lines };
    }

    #onClosed({ uri }: vscode.TextDocument): void {
        if (uri.scheme === SCHEME) {
            // Also sent before the language of a document is changed, which is open again afterwards
            setTimeout(() => {
                if (!vscode.workspace.textDocuments.some((document) => document.uri.toString() === uri.toString())) {
                    this.#comparisons.delete(uri.toString());
                    this.#updateContext();
                }
            }, 0);
        }
    }

    /**
     * Lets VS Code show the button only as long as it is of use, and only in the group with the focus: if it is clicked in another
     * one, VS Code does not tell in which.
     */
    #updateContext(): void {
        const comparison = this.#comparisonInFront();
        const blocks = (comparison && this.#services.analysis.peek(comparison.document)?.blocks) ?? [];
        const isShown = comparison !== undefined && mayBeOutdated(blocks, comparison.key);
        void vscode.commands.executeCommand('setContext', OUTDATED_CONTEXT, isShown ? [formerUri(comparison).toString()] : []);
    }
}

/**
 * URI of the left side of a comparison. It is the same for all comparisons of a block, so that there is one tab for it. The path
 * tells VS Code the language.
 */
function formerUri({ document, key }: ReviewedDescription): vscode.Uri {
    return document.uri.with({ scheme: SCHEME, query: key });
}

/**
 * Whether the description with the given identity `key` is outdated, or its block was renamed or exchanged for another one whose
 * description is.
 */
function mayBeOutdated(blocks: readonly SemanticBlock[], key: string): boolean {
    const keys = identityKeys('', blocks);
    const isSame = keys.includes(key) ? (other: string) => other === key : (other: string) => summaryHashOf(other) === summaryHashOf(key);
    return blocks.some(({ freshness }, index) => freshness === 'STALE' && isSame(keys[index] ?? ''));
}

function countSiblings(keys: readonly string[], key: string): number {
    return keys.filter((other) => siblingKeyOf(other) === siblingKeyOf(key)).length;
}

/** Whether the user has gone on to something else than the file in `document`. */
function hasLeft(document: vscode.TextDocument): boolean {
    const { activeTextEditor, visibleTextEditors } = vscode.window;
    const isElsewhere = activeTextEditor !== undefined && activeTextEditor.document !== document && !isFormerText(activeTextEditor.document);
    return isElsewhere || !visibleTextEditors.some((editor) => editor.document === document);
}

/** Runs `search` with a sign of progress that can be ignored, and with a notification for cancelling it if it takes longer. */
async function withProgress<T>(title: string, search: (signal: AbortSignal) => Promise<T>): Promise<T> {
    const abortion = new AbortController();
    const running = search(abortion.signal);
    const options = { location: vscode.ProgressLocation.Notification, title, cancellable: true };
    const timer = setTimeout(() => {
        void vscode.window.withProgress(options, async (_, token) => {
            token.onCancellationRequested(() => abortion.abort());
            await Promise.allSettled([running]);
        });
    }, QUIET_MS);
    try {
        return await vscode.window.withProgress({ location: vscode.ProgressLocation.Window, title }, () => running);
    } finally {
        clearTimeout(timer);
    }
}

/**
 * Index of the first line of `current` that is different, if possible in more than the space around it, or else the last one,
 * behind which something was removed.
 */
function firstDifference(former: readonly string[], current: readonly string[]): number {
    const trimmed = current.findIndex((line, index) => trim(line) !== trim(former[index] ?? ''));
    const exact = current.findIndex((line, index) => line !== former[index]);
    return [trimmed, exact].find((index) => index >= 0) ?? current.length - 1;
}

function areEqualTrimmed(former: readonly string[], current: readonly string[]): boolean {
    return former.length === current.length && former.every((line, index) => trim(line) === trim(current[index] ?? ''));
}

/** Explains why VS Code does not show any change if only white space at the start or end of lines has changed. */
function explainWhitespace(document: vscode.TextDocument): void {
    const [section = '', name = ''] = WHITESPACE_SETTING.split('.');
    // Depends on the language, which VS Code only takes from a document, not from its URI
    if (vscode.workspace.getConfiguration(section, document).get(name) === true) {
        const openSettings = 'Open Settings';
        void vscode.window
            .showInformationMessage(
                `Only the indentation has changed, which comparisons do not show because of the setting "${WHITESPACE_SETTING}".`,
                openSettings,
            )
            .then((choice) => choice === openSettings && vscode.commands.executeCommand('workbench.action.openSettings', WHITESPACE_SETTING));
    }
}
