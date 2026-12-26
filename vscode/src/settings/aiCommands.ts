import * as vscode from 'vscode';
import type { LineRange, SemanticBlock, SemanticBlockKind } from '../core/blocks/models.ts';
import { planCollectWithResponse } from '../core/edit/collect.ts';
import { planDescription } from '../core/edit/insertion.ts';
import { linesHash } from '../core/freshness/hasher.ts';
import { extractBlockContext } from '../core/llm/contextExtractor.ts';
import { buildPrompt, cleanResponse } from '../core/llm/promptBuilder.ts';
import { analyzedEditor, blockTarget, parseReference, requireDescribable } from '../editor/editing/blockTarget.ts';
import { labelFor } from '../editor/editing/blockPresentation.ts';
import { linesToCollect, markerSyntax } from '../editor/editing/collectTarget.ts';
import type { TextEdit } from '../editor/editing/movement.ts';
import { NotApplicable, reportProblems } from '../editor/editing/problems.ts';
import { applyEdits, placeCursor } from '../editor/editing/textChanges.ts';
import type { DocumentAnalysis, Services } from '../services.ts';
import { BlockTracker, CodeAnchor } from './codeTracker.ts';
import { readSettings } from './config.ts';
import { FollowedDocument } from './followedDocument.ts';
import { Generations } from './generations.ts';
import { reportRequestFailure, whenReady } from './llmService.ts';
import { checkTrust, confirmSendingCode } from './sendingConsent.ts';

const MAX_LABEL_LENGTH = 40;

/** Attempts to insert a description while the user is typing. */
const MAX_ATTEMPTS = 5;

const EMPTY_ANSWER = 'The model returned an empty description.';

/** Registers the commands that let the configured model describe code. */
export function registerAiCommands(services: Services): vscode.Disposable {
    const generations = new Generations();
    const describer = new Describer(services, generations);
    const register = (name: string, run: (argument: unknown) => Promise<void>): vscode.Disposable =>
        vscode.commands.registerCommand(`semanticUnderstanding.${name}`, (argument: unknown) => reportProblems(services, () => run(argument)));
    return vscode.Disposable.from(
        generations,
        register('generateDescription', (argument) => describer.describeBlock(argument)),
        register('collectWithAi', (argument) => describer.collect(argument)),
        register('openSettings', async () => {
            await vscode.commands.executeCommand('workbench.action.openSettings', `@ext:${services.context.extension.id}`);
        }),
    );
}

/** Code to be described and the way to find it again after edits. */
interface Follower {
    onEdited(changes: readonly vscode.TextDocumentContentChangeEvent[]): void;
}

class Describer {
    readonly #services: Services;
    readonly #generations: Generations;
    /** Blocks waiting for their description. */
    readonly #waiting = new Map<BlockTracker, FollowedDocument>();

    constructor(services: Services, generations: Generations) {
        this.#services = services;
        this.#generations = generations;
    }

    /** Adds a generated description to the block given by `argument`, or to the innermost one at the cursor that has none. */
    async describeBlock(argument: unknown): Promise<void> {
        if (!checkTrust()) {
            return;
        }
        const { editor, analysis, node } = await blockTarget(this.#services, argument, (block) => !block.hasExplicitDescription);
        const { document } = editor;
        if (node.block.hasExplicitDescription) {
            throw new NotApplicable('This block already has a description.');
        }
        if (this.#isWaiting(document, analysis, node.block)) {
            throw new NotApplicable('The description of this block is already being generated.');
        }
        requireDescribable(analysis, node.block, node.block.startLine);
        const tracker = new BlockTracker(analysis, node.block);
        await following(document, tracker, async (followed) => {
            this.#waiting.set(tracker, followed);
            try {
                if (await this.#canSendCode(document)) {
                    await this.#describe(followed, tracker);
                }
            } finally {
                this.#waiting.delete(tracker);
            }
        });
    }

    #isWaiting(document: vscode.TextDocument, analysis: DocumentAnalysis, block: SemanticBlock): boolean {
        return [...this.#waiting].some(([tracker, followed]) => followed.document === document && tracker.locate(analysis)?.block === block);
    }

    async #describe(followed: FollowedDocument, tracker: BlockTracker): Promise<void> {
        const analysis = await this.#analysisOf(followed);
        const { block, live } = undescribed(tracker, analysis);
        const label = { text: `Describing ${shorten(labelFor(block))}`, tooltip: `Waiting for ${readSettings().llm.model}` };
        await this.#generations.run(followed.closed, label, async (signal) => {
            await this.#whileBusy(followed, tracker, block, async () => {
                const response = await this.#ask(followed.document, analysis, live, block.kind, signal);
                if (response !== undefined) {
                    await this.#insertDescription(followed, tracker, linesIn(analysis, live), response);
                }
            });
        });
    }

    /** Runs `task` while the card of `block`, which `tracker` follows, shows that it is waiting for a description. */
    async #whileBusy(followed: FollowedDocument, tracker: BlockTracker, block: SemanticBlock, task: () => Promise<void>): Promise<void> {
        const { analysis, cards } = this.#services;
        let busy: { readonly document: vscode.TextDocument; readonly block: SemanticBlock } | undefined;
        const mark = (document: vscode.TextDocument, waiting: SemanticBlock): void => {
            busy = { document, block: waiting };
            cards.setBusy(document, waiting, true);
        };
        mark(followed.document, block);
        const renaming = followed.onDidRename(async () => {
            const { document } = followed;
            const current = await analysis.get(document);
            const located = current && tracker.locate(current);
            if (located !== undefined && busy !== undefined) {
                mark(document, located.block);
            }
        });
        try {
            await task();
        } finally {
            renaming.dispose();
            if (busy?.document.isClosed === false) {
                cards.setBusy(busy.document, busy.block, false);
            }
            busy = undefined;
        }
    }

    /** Inserts the description of `sentCode` contained in `response` and leaves the card as it was. */
    async #insertDescription(followed: FollowedDocument, tracker: BlockTracker, sentCode: readonly string[], response: string): Promise<void> {
        const { analysis, cards } = this.#services;
        const { target, insertion } = await this.#edit(followed, (current) => {
            const located = undescribed(tracker, current);
            const { language, source } = current;
            requireDescribable(current, located.block, located.live.start);
            const planned = planDescription(
                { ...located, lines: source.lines, syntax: language.commentSyntax },
                cleanResponse(response, language.commentSyntax),
            );
            if (planned === undefined) {
                throw new NotApplicable(EMPTY_ANSWER);
            }
            const collapsedIn = editorsOf(followed.document).filter((editor) => cards.isCollapsed(editor, located.block));
            const start = { line: planned.line, column: 0 };
            const isUpToDate = isSameCode(current, located.live, sentCode);
            return { target: { ...located, collapsedIn, isUpToDate }, insertion: planned, edits: [{ start, end: start, text: planned.text }] };
        });

        const { document } = followed;
        const updated = await analysis.get(document);
        const { start, end } = insertion.blockLines;
        const isTarget = (block: SemanticBlock): boolean =>
            block.startLine === start && block.endLine === end && block.kind === target.block.kind && block.hasExplicitDescription;
        const described = updated?.blocks.find(isTarget) ?? (updated && tracker.locate(updated)?.block);
        // While the user is typing, the block may be missing because its code is incomplete
        if (described?.hasExplicitDescription === true) {
            await analysis.markFresh(document, described, target.isUpToDate ? undefined : sentCode);
            for (const editor of target.collapsedIn) {
                if (editorsOf(document).includes(editor) && !cards.isCollapsed(editor, described)) {
                    await cards.collapse(editor, [described]);
                }
            }
        } else {
            analysis.expectDescription(document, insertion.text, sentCode);
        }
    }

    /** Wraps the selected lines in `@step` and `@end` comments with a generated description. */
    async collect(argument: unknown): Promise<void> {
        if (!checkTrust()) {
            return;
        }
        // The user may move the cursor as soon as the command has been started
        const selection = vscode.window.activeTextEditor?.selection;
        const reference = parseReference(argument);
        const target = await analyzedEditor(this.#services, reference);
        const { editor: { document }, analysis } = target;
        const lines = linesToCollect(this.#services, target, reference, selection);
        markerSyntax(analysis, lines);

        const anchor = new CodeAnchor(analysis.source.lines, lines);
        await following(document, anchor, async (followed) => {
            if (await this.#canSendCode(document)) {
                await this.#collect(followed, anchor, selection);
            }
        });
    }

    async #collect(followed: FollowedDocument, anchor: CodeAnchor, selection: vscode.Selection | undefined): Promise<void> {
        const analysis = await this.#analysisOf(followed);
        const lines = selectionIn(anchor, analysis);
        const label = { text: 'Describing the selected lines', tooltip: `Waiting for ${readSettings().llm.model}` };
        await this.#generations.run(followed.closed, label, async (signal) => {
            const response = await this.#ask(followed.document, analysis, lines, 'STEP', signal);
            if (response === undefined) {
                return;
            }
            const editor = vscode.window.activeTextEditor;
            // Whoever has gone on working does not want the cursor to jump
            const hasWaited = selection !== undefined && editor?.document === followed.document && editor.selection.isEqual(selection);
            const sentCode = linesIn(analysis, lines);
            const { caret, opening, step, isUpToDate } = await this.#edit(followed, (current) => {
                const range = selectionIn(anchor, current);
                const plan = planCollectWithResponse(current.source.lines, range, markerSyntax(current, range), response);
                if (plan === undefined) {
                    throw new NotApplicable(EMPTY_ANSWER);
                }
                const first = { line: range.start, column: 0 };
                const last = { line: range.end, column: current.source.line(range.end).length };
                return {
                    caret: plan.caret,
                    opening: plan.opening,
                    step: { start: range.start, end: range.end + plan.opening.split('\n').length },
                    isUpToDate: isSameCode(current, range, sentCode),
                    edits: [
                        { start: first, end: first, text: plan.opening },
                        { start: last, end: last, text: plan.closing },
                    ],
                };
            });
            if (hasWaited && editor !== undefined) {
                await placeCursor(editor, caret);
            }
            const service = this.#services.analysis;
            const { document } = followed;
            const updated = await service.get(document);
            const block = updated?.blocks.find(({ startLine, endLine }) => startLine === step.start && endLine === step.end);
            if (block !== undefined) {
                await service.markFresh(document, block, isUpToDate ? undefined : sentCode);
            } else {
                service.expectDescription(document, opening, sentCode);
            }
        });
    }

    /** Returns whether a request can be made. The user may have to set up a provider and to agree to sending code first. */
    async #canSendCode(document: vscode.TextDocument): Promise<boolean> {
        const { context, llm } = this.#services;
        await whenReady(llm);
        if (!llm.isConfigured() && !(await llm.setUp())) {
            return false;
        }
        return confirmSendingCode(context.globalState, readSettings(document).llm);
    }

    /** The answer of the model, or `undefined` if the user cancelled the request or was told why it failed. */
    async #ask(
        document: vscode.TextDocument,
        { language, source }: DocumentAnalysis,
        lines: LineRange,
        kind: SemanticBlockKind,
        signal: AbortSignal,
    ): Promise<string | undefined> {
        const { contextLinesBefore, contextLinesAfter } = readSettings(document).llm;
        const context = extractBlockContext(source.lines, {
            startLine: lines.start,
            endLine: lines.end,
            kind,
            linesBefore: contextLinesBefore,
            linesAfter: contextLinesAfter,
            languageName: language.displayName,
            fenceTag: language.fenceTag,
        });
        const { llm } = this.#services;
        try {
            const response = await llm.generate(buildPrompt(context), signal);
            return signal.aborted ? undefined : response;
        } catch (error) {
            if (!signal.aborted) {
                reportRequestFailure(llm, error instanceof Error ? error.message : 'The request failed.');
            }
            return undefined;
        }
    }

    /**
     * Applies the edits that `plan` derives from the current text as a single undo step and returns the plan. Planning is
     * repeated if the user has typed something in between.
     */
    async #edit<T extends { readonly edits: readonly TextEdit[] }>(followed: FollowedDocument, plan: (analysis: DocumentAnalysis) => T): Promise<T> {
        for (let attempt = 1; ; attempt++) {
            const analysis = await this.#analysisOf(followed);
            const planned = plan(analysis);
            const { document } = followed;
            const { version } = document;
            try {
                await applyTo(document, planned.edits);
                return planned;
            } catch (error) {
                if (document.version === version || attempt === MAX_ATTEMPTS) {
                    throw error;
                }
            }
        }
    }

    async #analysisOf(followed: FollowedDocument): Promise<DocumentAnalysis> {
        const document = await followed.settled();
        const analysis = document && (await this.#services.analysis.get(document));
        if (document !== undefined && document !== (await followed.settled())) {
            // The file has been renamed in the meantime, or the document has been closed
            return this.#analysisOf(followed);
        }
        if (analysis === undefined) {
            const path = vscode.workspace.asRelativePath(followed.document.uri);
            throw new NotApplicable(document === undefined ? `${path} was closed before the description was ready.` : `Semantic blocks are not supported in ${path}.`);
        }
        return analysis;
    }
}

/** Runs `task` while `follower` is told about all edits of `document`, even if it is renamed. */
async function following(document: vscode.TextDocument, follower: Follower, task: (followed: FollowedDocument) => Promise<void>): Promise<void> {
    const followed = new FollowedDocument(document, (changes) => follower.onEdited(changes));
    try {
        await task(followed);
    } finally {
        followed.dispose();
    }
}

/** The tracked block in the current text, provided that it still needs a description. */
function undescribed(tracker: BlockTracker, analysis: DocumentAnalysis): NonNullable<ReturnType<BlockTracker['locate']>> {
    const located = tracker.locate(analysis);
    if (located === undefined) {
        throw new NotApplicable('The block was removed or rewritten before its description was ready.');
    }
    if (located.block.hasExplicitDescription) {
        throw new NotApplicable('The block has been described in the meantime.');
    }
    return located;
}

function linesIn({ source }: DocumentAnalysis, { start, end }: LineRange): readonly string[] {
    return source.lines.slice(start, end + 1);
}

/**
 * Whether the code in `lines` only differs from `code` in its formatting and comments, so that the user has not changed it while the
 * model was describing it.
 */
function isSameCode({ language, source }: DocumentAnalysis, lines: LineRange, code: readonly string[]): boolean {
    const { commentSyntax } = language;
    return linesHash(source.lines, lines, commentSyntax) === linesHash(code, { start: 0, end: code.length - 1 }, commentSyntax);
}

function selectionIn(anchor: CodeAnchor, { source }: DocumentAnalysis): LineRange {
    const lines = anchor.locate(source.lines);
    if (lines === undefined) {
        throw new NotApplicable('The selected code was removed or rewritten before its description was ready.');
    }
    return lines;
}

async function applyTo(document: vscode.TextDocument, edits: readonly TextEdit[]): Promise<void> {
    const [editor] = editorsOf(document);
    if (editor !== undefined) {
        return applyEdits(editor, edits);
    }
    // The user has switched to another file
    const edit = new vscode.WorkspaceEdit();
    edit.set(
        document.uri,
        edits.map(({ start, end, text }) => new vscode.TextEdit(new vscode.Range(start.line, start.column, end.line, end.column), text)),
    );
    if (!(await vscode.workspace.applyEdit(edit))) {
        throw new Error(`${vscode.workspace.asRelativePath(document.uri)} could not be changed.`);
    }
}

function editorsOf(document: vscode.TextDocument): readonly vscode.TextEditor[] {
    const { activeTextEditor, visibleTextEditors } = vscode.window;
    const editors = visibleTextEditors.filter((editor) => editor.document === document);
    return [...editors.filter((editor) => editor === activeTextEditor), ...editors.filter((editor) => editor !== activeTextEditor)];
}

function shorten(text: string): string {
    return text.length <= MAX_LABEL_LENGTH ? text : `${text.slice(0, MAX_LABEL_LENGTH - 1).trimEnd()}…`;
}
