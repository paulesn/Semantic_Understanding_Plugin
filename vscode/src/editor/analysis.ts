import { readFileSync, statSync } from 'node:fs';
import { basename, dirname, join, relative } from 'node:path';
import * as vscode from 'vscode';
import type { Tree } from 'web-tree-sitter';
import { extractBlocks, type Extraction } from '../core/blocks/extraction.ts';
import type { SemanticBlock } from '../core/blocks/models.ts';
import { compareExitPoints } from '../core/exits/grouping.ts';
import type { Baseline } from '../core/freshness/baseline.ts';
import type { LineTimestamps } from '../core/freshness/blame.ts';
import { CodeCopies, type VerifiedCode } from '../core/freshness/codeCopies.ts';
import { evaluateFreshness, type Judgement, type KnownDescription } from '../core/freshness/evaluate.ts';
import { blameLines } from '../core/freshness/gitBlame.ts';
import { codeKeyOf, identityKeys, linesHash, pathOfKey } from '../core/freshness/hasher.ts';
import { HASH_FILE_NAME } from '../core/freshness/hashFile.ts';
import { HashStore } from '../core/freshness/hashStore.ts';
import type { HiddenDescription } from '../core/freshness/hidden.ts';
import { FileRenames, isWithin, renamedPath } from '../core/freshness/renames.ts';
import type { HashChanges } from '../core/freshness/siblings.ts';
import { findAbandonedCode } from '../core/freshness/verifiedCode.ts';
import type { ExtractionContext, GrammarName, LanguageSupport } from '../core/lang/languageSupport.ts';
import { trim } from '../core/text.ts';
import { extensionOf, resolveLanguage } from '../languages/registry.ts';
import { GrammarLoader } from '../languages/treeSitter.ts';
import type { AnalysisService, DocumentAnalysis, OtherVersion } from '../services.ts';
import { affectsSettings, readSettings } from '../settings/config.ts';
import { encodeForGit } from './gitText.ts';

const EDIT_DELAY_MS = 250;

/** Larger files are generated or data; analyzing them on every edit would block the extension host. */
const MAX_FILE_LENGTH = 1_500_000;

/** Features may still be working with the syntax tree of the version before the latest one. */
const SUPERSEDED_TREE_LIFETIME_MS = 10_000;

const MAX_CACHED_FILES = 64;

/** Creates the service analyzing all open documents of supported languages. */
export function createAnalysisService(context: vscode.ExtensionContext, log: vscode.LogOutputChannel): AnalysisService & vscode.Disposable {
    // Without a folder, there is no storage for the workspace, and nothing is recorded about the files anyway
    const copies = context.storageUri && new CodeCopies(join(context.storageUri.fsPath, 'verified-code'));
    return new DocumentAnalyzer(join(context.extensionUri.fsPath, 'dist', 'grammars'), copies, log);
}

/** History of one version of a document. */
interface Blame {
    readonly version: number;
    readonly abortion: AbortController;
    /** Missing until git has answered. */
    timestamps?: LineTimestamps;
}

/** Everything known about one open document. */
interface DocumentState {
    readonly document: vscode.TextDocument;
    readonly language: LanguageSupport;
    isClosed: boolean;
    /** Whether the analysis has to be repeated although the document has not changed. */
    isOutdated: boolean;
    /** Version of the last finished analysis, which has no result for files that are too large. */
    analyzedVersion?: number;
    analysis?: DocumentAnalysis;
    /** Analysis in progress. */
    running?: Promise<void>;
    timer?: NodeJS.Timeout;
    blame?: Blame;
    /** Last judgements of the descriptions by identity key. */
    judgements: ReadonlyMap<string, Judgement>;
    /**
     * Verified code hashes by identity key that describe unsaved text, `undefined` if the stored one is to be forgotten. They
     * are not stored before the document is saved because they would be wrong if the changes were discarded.
     */
    readonly unsavedHashes: Map<string, string | undefined>;
    /** Whether `unsavedHashes` are about to be stored after the document was saved. */
    isStoring: boolean;
    /** Descriptions whose blocks were not found by the last analysis. */
    hidden: readonly HiddenDescription[];
    /** Files next to the document that were consulted by the last analysis. */
    readonly neighbours: Set<string>;
}

class DocumentAnalyzer implements AnalysisService, vscode.Disposable {
    readonly onDidChange: vscode.Event<vscode.TextDocument>;
    readonly #changes = new vscode.EventEmitter<vscode.TextDocument>();
    readonly #log: vscode.LogOutputChannel;
    readonly #grammars: GrammarLoader;
    readonly #copies: CodeCopies | undefined;
    readonly #states = new Map<vscode.TextDocument, DocumentState>();
    /** Stores by the path of their file. */
    readonly #stores = new Map<string, HashStore>();
    /** `HashStore.knownDescriptions` of files that belong to no store. */
    readonly #knownElsewhere = new Map<string, KnownDescription>();
    readonly #renames = new FileRenames();
    /** What is known about all documents only here, by their path, when files were about to be renamed. */
    #statesBeforeRename: ReadonlyMap<string, Pick<DocumentState, 'unsavedHashes' | 'hidden'>> = new Map();
    readonly #neighbourFiles = new FileCache();
    /** Trees to be deleted soon, with the timers doing so. */
    readonly #supersededTrees = new Map<Tree, NodeJS.Timeout>();
    readonly #subscriptions: vscode.Disposable;

    constructor(grammarDirectory: string, copies: CodeCopies | undefined, log: vscode.LogOutputChannel) {
        this.onDidChange = this.#changes.event;
        this.#log = log;
        this.#grammars = new GrammarLoader(grammarDirectory);
        this.#copies = copies;
        const storeWatcher = vscode.workspace.createFileSystemWatcher(`**/.vscode/${HASH_FILE_NAME}`);
        const onStoreChanged = (uri: vscode.Uri): void => this.#onStoreChanged(uri.fsPath);
        this.#subscriptions = vscode.Disposable.from(
            this.#changes,
            storeWatcher,
            storeWatcher.onDidCreate(onStoreChanged),
            storeWatcher.onDidChange(onStoreChanged),
            storeWatcher.onDidDelete(onStoreChanged),
            vscode.workspace.onDidOpenTextDocument((document) => this.#open(document)),
            vscode.workspace.onDidCloseTextDocument((document) => this.#close(document)),
            vscode.workspace.onDidChangeTextDocument((event) => this.#onEdited(event)),
            vscode.workspace.onDidSaveTextDocument((document) => void this.#onSaved(document)),
            vscode.workspace.onWillRenameFiles(() => this.#onRenaming()),
            vscode.workspace.onDidRenameFiles(({ files }) => files.forEach(({ oldUri, newUri }) => this.#onRenamed(oldUri, newUri))),
            vscode.workspace.onDidCreateFiles(({ files }) => files.forEach((uri) => this.#forget(uri))),
            vscode.workspace.onDidDeleteFiles(({ files }) => files.forEach((uri) => this.#forget(uri))),
            vscode.workspace.onDidChangeConfiguration((event) => {
                if (affectsSettings(event, 'recognizeRegions')) {
                    this.#states.forEach((state) => this.#invalidate(state));
                }
            }),
            // All of these decide on what can be known about the history of a file
            vscode.workspace.onDidGrantWorkspaceTrust(() => this.#refreshAll()),
            vscode.workspace.onDidChangeWorkspaceFolders(() => this.#refreshAll()),
            vscode.window.onDidChangeVisibleTextEditors((editors) => editors.forEach(({ document }) => this.#onShown(document))),
        );
        vscode.workspace.textDocuments.forEach((document) => this.#open(document));
    }

    dispose(): void {
        this.#subscriptions.dispose();
        for (const document of [...this.#states.keys()]) {
            this.#close(document);
        }
        for (const [tree, timer] of this.#supersededTrees) {
            clearTimeout(timer);
            tree.delete();
        }
        this.#supersededTrees.clear();
        this.#stores.forEach((store) => store.flush());
    }

    isSupported(document: vscode.TextDocument): boolean {
        return languageOf(document) !== undefined;
    }

    peek(document: vscode.TextDocument): DocumentAnalysis | undefined {
        return this.#states.get(document)?.analysis;
    }

    async get(document: vscode.TextDocument): Promise<DocumentAnalysis | undefined> {
        const state = this.#open(document);
        while (state !== undefined && !state.isClosed) {
            if (state.analyzedVersion === document.version && !state.isOutdated) {
                return state.analysis;
            }
            await this.#analyze(state);
        }
        return undefined;
    }

    async markFresh(document: vscode.TextDocument, block: SemanticBlock, code?: readonly string[]): Promise<void> {
        const analysis = await this.get(document);
        const state = this.#states.get(document);
        if (analysis === undefined || state === undefined) {
            return;
        }
        const index = findBlock(analysis.blocks, block);
        const current = analysis.blocks[index];
        const key = identityKeys(relativePathOf(document.uri), analysis.blocks)[index];
        if (current !== undefined && key !== undefined) {
            const verified = verifiedCode(state, key, code ?? linesOf(analysis, current));
            this.#remember(state, new Map([[key, verified.bodyHash]]));
            // The file may be closed before it is changed by something else, and nobody else has the code that was shown to a model
            this.#keepCode(document, [verified]);
            this.#refreshFreshness(state);
        }
    }

    expectDescription(document: vscode.TextDocument, comment: string, code: readonly string[]): void {
        const state = this.#states.get(document);
        if (state !== undefined) {
            const verified = verifiedCode(state, undefined, code);
            const known = { text: comment.split('\n').map(trim).join('\n').trim(), verifiedHash: verified.bodyHash };
            state.hidden = [...state.hidden, { known, count: Infinity }];
            this.#keepCode(document, [verified]);
        }
    }

    baselineOf(document: vscode.TextDocument, block: SemanticBlock): Baseline | undefined {
        const state = this.#states.get(document);
        const blocks = state?.analysis?.blocks ?? [];
        const key = identityKeys(relativePathOf(document.uri), blocks)[findBlock(blocks, block)] ?? '';
        const judgement = state?.judgements.get(key);
        if (state === undefined || judgement?.status !== 'STALE') {
            return undefined;
        }
        const store = this.#storeOf(document.uri);
        const stored = store?.entry(key);
        const isUnsaved = state.unsavedHashes.has(key);
        const bodyHash = isUnsaved ? state.unsavedHashes.get(key) : stored?.bodyHash;
        if (bodyHash !== undefined) {
            return { status: 'verified', bodyHash, time: isUnsaved ? undefined : stored?.updatedAtEpochSec };
        }
        const { time, verifiedHash } = (store?.knownDescriptions ?? this.#knownElsewhere).get(codeKeyOf(key, judgement.bodyHash)) ?? {};
        if (time !== undefined) {
            return { status: 'written', time };
        }
        return verifiedHash === undefined ? undefined : { status: 'verified', bodyHash: verifiedHash, time: undefined };
    }

    async verifiedCode(document: vscode.TextDocument, key: string, bodyHash: string): Promise<readonly string[] | undefined> {
        const language = languageOf(document);
        return language && this.#copies?.read(key, bodyHash, language.commentSyntax);
    }

    async analyzeOther(document: vscode.TextDocument, text: string): Promise<OtherVersion | undefined> {
        const language = languageOf(document);
        const context = { fileName: basename(document.uri.path), readRelative: () => undefined };
        const extraction = language && (await this.#extractBlocks(document, language, text, context));
        extraction?.source.tree?.delete();
        return extraction?.isComplete === true ? { lines: extraction.source.lines, blocks: extraction.blocks } : undefined;
    }

    gitPaths(uri: vscode.Uri): readonly [current: string, ...former: string[]] | undefined {
        const isInWorkspace = (path: vscode.Uri): boolean => vscode.workspace.getWorkspaceFolder(path) !== undefined;
        if (!vscode.workspace.isTrusted || uri.scheme !== 'file' || !isInWorkspace(uri)) {
            return undefined;
        }
        const formerPaths = this.#renames.formerPaths(uri.fsPath).filter((path) => isInWorkspace(vscode.Uri.file(path)));
        return [uri.fsPath, ...formerPaths];
    }

    /** Starts keeping track of `document` if it is supported. */
    #open(document: vscode.TextDocument): DocumentState | undefined {
        const known = this.#states.get(document);
        const language = languageOf(document);
        if (known !== undefined || language === undefined || document.isClosed) {
            return known;
        }
        const state: DocumentState = {
            document,
            language,
            isClosed: false,
            isOutdated: false,
            judgements: new Map(),
            unsavedHashes: new Map(),
            isStoring: false,
            hidden: [],
            neighbours: new Set(),
        };
        this.#states.set(document, state);
        void this.#analyze(state);
        return state;
    }

    /** Also called before `document` is opened again with another language. */
    #close(document: vscode.TextDocument): void {
        const state = this.#states.get(document);
        if (state !== undefined) {
            this.#states.delete(document);
            state.isClosed = true;
            clearTimeout(state.timer);
            state.blame?.abortion.abort();
            this.#releaseLater(state.analysis);
        }
    }

    #onEdited({ document, contentChanges }: vscode.TextDocumentChangeEvent): void {
        const state = this.#states.get(document);
        // The event is also sent when only the "unsaved" mark of the document changes
        if (state !== undefined && contentChanges.length > 0) {
            clearTimeout(state.timer);
            state.timer = setTimeout(() => void this.#analyze(state), EDIT_DELAY_MS);
        }
    }

    async #onSaved(document: vscode.TextDocument): Promise<void> {
        for (const dependent of this.#states.values()) {
            if (dependent.neighbours.has(document.uri.fsPath)) {
                this.#invalidate(dependent);
            }
        }
        const state = this.#states.get(document);
        if (state === undefined) {
            return;
        }
        state.isStoring = true;
        const analysis = await this.get(document).finally(() => (state.isStoring = false));
        if (analysis !== undefined && !document.isDirty) {
            // Descriptions that have disappeared again, such as every intermediate state while typing one, are dropped
            const keys = new Set(identityKeys(relativePathOf(document.uri), analysis.blocks));
            const current = [...state.unsavedHashes].filter(([key, hash]) => hash === undefined || keys.has(key));
            state.unsavedHashes.clear();
            this.#remember(state, new Map(current));
        }
    }

    /** Keeps what would be lost because VS Code closes the documents and opens them again under their new path. */
    #onRenaming(): void {
        const states = [...this.#states.values()];
        this.#statesBeforeRename = new Map(
            states.map(({ document, unsavedHashes, hidden }) => [document.uri.fsPath, { unsavedHashes: new Map(unsavedHashes), hidden }]),
        );
    }

    /** By now, a renamed document may already have been opened and judged like a new one. */
    #onRenamed(from: vscode.Uri, to: vscode.Uri): void {
        this.#renames.rename(from.fsPath, to.fsPath);
        const store = this.#storeOf(to);
        if (store !== undefined) {
            this.#storeOf(from)?.moveTo(store, relativePathOf(from), relativePathOf(to));
        }
        for (const state of this.#states.values()) {
            const { uri } = state.document;
            const oldPath = renamedPath(uri.fsPath, to.fsPath, from.fsPath);
            if (oldPath !== undefined || isWithin(uri.fsPath, from.fsPath)) {
                state.blame?.abortion.abort();
                delete state.blame;
                state.judgements = new Map();
                state.unsavedHashes.clear();
            }
            if (oldPath !== undefined) {
                const renamedKey = (key: string): string => relativePathOf(uri) + key.slice(pathOfKey(key).length);
                const before = this.#statesBeforeRename.get(oldPath);
                before?.unsavedHashes.forEach((bodyHash, key) => state.unsavedHashes.set(renamedKey(key), bodyHash));
                state.hidden = (before?.hidden ?? []).map((description) => {
                    const { siblingKey } = description;
                    return siblingKey === undefined ? description : { ...description, siblingKey: renamedKey(siblingKey) };
                });
                this.#refreshFreshness(state);
            }
        }
    }

    /** What is found at `uri` from now on is another file. */
    #forget(uri: vscode.Uri): void {
        this.#renames.forget(uri.fsPath);
        this.#storeOf(uri)?.forgetKnown(relativePathOf(uri));
    }

    #onShown(document: vscode.TextDocument): void {
        const state = this.#states.get(document);
        if (state !== undefined) {
            this.#refreshFreshness(state);
        }
    }

    /**
     * Applies what others may have changed in a store to all of its documents. The store itself may have noticed the change
     * before, for example when it was about to write, so whether it is news to the store does not matter.
     */
    #onStoreChanged(path: string): void {
        const store = this.#stores.get(path);
        if (store !== undefined) {
            const states = [...this.#states.values()];
            states.filter(({ document }) => this.#storeOf(document.uri) === store).forEach((state) => this.#refreshFreshness(state));
        }
    }

    #invalidate(state: DocumentState): void {
        state.isOutdated = true;
        void this.#analyze(state);
    }

    /** Analyzes the current version of a document, joining an analysis that is already in progress. */
    #analyze(state: DocumentState): Promise<void> {
        clearTimeout(state.timer);
        state.running ??= this.#run(state).finally(() => {
            delete state.running;
            if (state.isOutdated && !state.isClosed) {
                void this.#analyze(state);
            }
        });
        return state.running;
    }

    async #run(state: DocumentState): Promise<void> {
        // Lets VS Code process other events between the analyses of several documents
        await new Promise((resolve) => setImmediate(resolve));
        if (state.isClosed) {
            return;
        }
        const { document } = state;
        const { version } = document;
        state.isOutdated = false;
        const analysis = await this.#extract(state);
        if (state.isClosed || document.version !== version) {
            this.#releaseLater(analysis);
            return;
        }
        const { analysis: previous, judgements } = state;
        state.analyzedVersion = version;
        state.analysis = analysis && this.#withFreshness(state, analysis);
        if (previous !== undefined && analysis !== undefined) {
            this.#keepAbandonedCode(state, previous, judgements);
        }
        this.#releaseLater(previous);
        if (previous !== undefined || analysis !== undefined) {
            this.#changes.fire(document);
        }
    }

    /** Finds the blocks and exit points in the current text. A failing language still leaves comment-delimited blocks. */
    async #extract(state: DocumentState): Promise<DocumentAnalysis | undefined> {
        const { document, language } = state;
        const { version } = document;
        const extraction = await this.#extractBlocks(document, language, document.getText(), this.#extractionContext(state));
        if (extraction === undefined) {
            this.#log.info(`${document.uri.fsPath} is too large to be analyzed.`);
            return undefined;
        }
        const { source, blocks, isComplete } = extraction;
        let exitPoints: DocumentAnalysis['exitPoints'] = [];
        try {
            if (isComplete) {
                exitPoints = language.findExitPoints(source).sort(compareExitPoints);
            }
        } catch (error) {
            this.#report(language, 'analysis', error);
        }
        return { version, language, source, blocks, exitPoints };
    }

    /** Finds the blocks in `rawText`, a version of `document`. Resolves to `undefined` if it is too large. */
    async #extractBlocks(
        document: vscode.TextDocument,
        language: LanguageSupport,
        rawText: string,
        context: ExtractionContext,
    ): Promise<Extraction | undefined> {
        // The kind of line breaks must not decide on whether a file is too large
        const text = rawText.replace(/\r\n?/g, '\n');
        if (text.length > MAX_FILE_LENGTH) {
            return undefined;
        }
        const { recognizeRegions } = readSettings(document.uri);
        return extractBlocks(text, {
            language,
            grammar: grammarOf(document, language),
            context,
            recognizeRegions,
            parse: (grammar, grammarText) => this.#grammars.parse(grammar, grammarText),
            onError: (step, error) => this.#report(language, step, error),
        });
    }

    #report(language: LanguageSupport, step: string, error: unknown): void {
        this.#log.error(`${language.displayName}: ${step} failed.`, error);
    }

    #extractionContext({ document, neighbours }: DocumentState): ExtractionContext {
        neighbours.clear();
        return {
            fileName: basename(document.uri.path),
            readRelative: (relativePath) => {
                if (document.uri.scheme !== 'file') {
                    return undefined;
                }
                const path = join(dirname(document.uri.fsPath), relativePath);
                neighbours.add(path);
                return this.#neighbourFiles.read(path);
            },
        };
    }

    #refreshAll(): void {
        this.#states.forEach((state) => this.#refreshFreshness(state));
    }

    /** Re-evaluates the descriptions of the last analysis with what has become known since. */
    #refreshFreshness(state: DocumentState): void {
        const { analysis } = state;
        if (analysis !== undefined && !state.isClosed) {
            const updated = this.#withFreshness(state, analysis);
            if (updated.blocks.some((block, index) => block.freshness !== analysis.blocks[index]?.freshness)) {
                state.analysis = updated;
                this.#changes.fire(state.document);
            }
        }
    }

    #withFreshness(state: DocumentState, analysis: DocumentAnalysis): DocumentAnalysis {
        const { document, language, unsavedHashes } = state;
        const store = this.#storeOf(document.uri);
        store?.refresh();
        if (store !== undefined && !document.isDirty && !state.isStoring && analysis.version === document.version) {
            // Changes were undone or discarded: the text is that of the file again
            unsavedHashes.clear();
        }
        const path = relativePathOf(document.uri);
        const knownDescriptions = store?.knownDescriptions ?? this.#knownElsewhere;
        const { blocks, judgements, verified, known, hidden, needsBlame } = evaluateFreshness({
            blocks: analysis.blocks,
            keys: identityKeys(path, analysis.blocks),
            lines: analysis.source.lines,
            syntax: language.commentSyntax,
            storedHashes: store?.verifiedHashes(path) ?? new Map(),
            unsavedHashes,
            blame: state.blame?.version === analysis.version ? state.blame.timestamps : undefined,
            known: (code) => knownDescriptions.get(code),
            previous: state.judgements,
            hidden: state.hidden,
        });
        // A file that is unreadable for now, e.g. because of a merge conflict, may know better
        if (store?.isUnreadable !== true) {
            known.forEach((description, code) => knownDescriptions.set(code, description));
            this.#remember(state, verified);
        }
        state.judgements = judgements;
        state.hidden = hidden;
        if (needsBlame && document.version === analysis.version) {
            void this.#startBlame(state);
        }
        return { ...analysis, blocks };
    }

    /** Keeps the code that descriptions did match in the `previous` version, as nobody else may have it. */
    #keepAbandonedCode(state: DocumentState, previous: DocumentAnalysis, judgements: DocumentState['judgements']): void {
        const abandoned = findAbandonedCode(judgements, state.judgements);
        if (abandoned.length > 0) {
            const keys = identityKeys(relativePathOf(state.document.uri), previous.blocks);
            const code = abandoned.flatMap((key) => {
                const block = previous.blocks[keys.indexOf(key)];
                return block === undefined ? [] : [verifiedCode(state, key, linesOf(previous, block))];
            });
            this.#keepCode(state.document, code);
        }
    }

    /** Copies verified code, unless the file is outside of the workspace. */
    #keepCode({ uri }: vscode.TextDocument, code: readonly VerifiedCode[]): void {
        if (this.#storeOf(uri) !== undefined) {
            this.#copies?.save(code).catch((error: unknown) => this.#log.warn('Verified code could not be copied.', error));
        }
    }

    /** Remembers the code hashes against which descriptions in the last analysis were verified. */
    #remember({ document, analyzedVersion, unsavedHashes }: DocumentState, hashes: HashChanges): void {
        const isSaved = !document.isDirty && analyzedVersion === document.version;
        const store = isSaved ? this.#storeOf(document.uri) : undefined;
        hashes.forEach((bodyHash, key) => {
            if (store === undefined) {
                unsavedHashes.set(key, bodyHash);
            } else {
                unsavedHashes.delete(key);
                store.record(key, bodyHash);
            }
        });
    }

    /**
     * Asks git for the age of the current lines, unless it was already asked about this version. Files that extensions open
     * in the background can be many, so only visible ones are worth a process.
     */
    async #startBlame(state: DocumentState): Promise<void> {
        const { document } = state;
        const { version, uri } = document;
        const isVisible = vscode.window.visibleTextEditors.some((editor) => editor.document === document);
        const paths = this.gitPaths(uri);
        if (state.blame?.version === version || !isVisible || paths === undefined) {
            return;
        }
        state.blame?.abortion.abort();
        const blame: Blame = { version, abortion: new AbortController() };
        state.blame = blame;
        const content = await encodeForGit(document);
        const [path, ...formerPaths] = paths;
        const timestamps = await blameLines(path, content, blame.abortion.signal, formerPaths);
        if (timestamps !== undefined && state.blame === blame) {
            blame.timestamps = timestamps;
            this.#refreshFreshness(state);
        }
    }

    /** Store of the workspace folder containing the file at `uri`; files outside of the workspace have none. */
    #storeOf(uri: vscode.Uri): HashStore | undefined {
        const folder = vscode.workspace.getWorkspaceFolder(uri);
        if (folder?.uri.scheme !== 'file') {
            return undefined;
        }
        const path = join(folder.uri.fsPath, '.vscode', HASH_FILE_NAME);
        let store = this.#stores.get(path);
        if (store === undefined) {
            store = new HashStore(path, (message) => this.#log.warn(message));
            this.#stores.set(path, store);
        }
        return store;
    }

    #releaseLater(analysis: DocumentAnalysis | undefined): void {
        const tree = analysis?.source.tree;
        if (tree !== undefined) {
            const release = (): void => {
                this.#supersededTrees.delete(tree);
                tree.delete();
            };
            this.#supersededTrees.set(tree, setTimeout(release, SUPERSEDED_TREE_LIFETIME_MS));
        }
    }
}

/** Reads text files, remembering the content of the most recently used ones until they change. */
class FileCache {
    readonly #entries = new Map<string, { readonly version: string; readonly text: string }>();

    /** Content of the file with normalized line breaks, or `undefined` if there is no such text file. */
    read(path: string): string | undefined {
        try {
            const stats = statSync(path, { throwIfNoEntry: false });
            if (stats?.isFile() !== true || stats.size > MAX_FILE_LENGTH) {
                return undefined;
            }
            const version = `${stats.mtimeMs} ${stats.size}`;
            const cached = this.#entries.get(path);
            const entry = cached?.version === version ? cached : { version, text: readFileSync(path, 'utf8').replace(/\r\n?/g, '\n') };
            // Entries are kept in the order of their last use
            this.#entries.delete(path);
            this.#entries.set(path, entry);
            for (const oldest of [...this.#entries.keys()].slice(0, -MAX_CACHED_FILES)) {
                this.#entries.delete(oldest);
            }
            return entry.text;
        } catch {
            return undefined;
        }
    }
}

/** Language of `document`, or `undefined` for internal documents like the old side of a diff or the output panel. */
function languageOf({ uri, languageId }: vscode.TextDocument): LanguageSupport | undefined {
    const isEditable = uri.scheme === 'untitled' || vscode.workspace.fs.isWritableFileSystem(uri.scheme) === true;
    return isEditable ? resolveLanguage(uri.path, languageId) : undefined;
}

/** Grammar of `document`. Unusual extensions say nothing, but VS Code may know that the file is TypeScript. */
function grammarOf({ uri, languageId }: vscode.TextDocument, language: LanguageSupport): GrammarName | undefined {
    const extension = extensionOf(uri.path);
    return language.grammarFor(languageId === 'typescript' && !language.fileExtensions.includes(extension) ? 'ts' : extension);
}

/** Path of the file at `uri` as used in identity keys: relative to its workspace folder if it has one, with forward slashes. */
function relativePathOf(uri: vscode.Uri): string {
    const folder = vscode.workspace.getWorkspaceFolder(uri);
    return folder === undefined ? uri.path : relative(folder.uri.fsPath, uri.fsPath).replaceAll('\\', '/');
}

function linesOf({ source }: DocumentAnalysis, { startLine, endLine }: SemanticBlock): readonly string[] {
    return source.lines.slice(startLine, endLine + 1);
}

function verifiedCode({ language }: DocumentState, key: string | undefined, lines: readonly string[]): VerifiedCode {
    return { key, bodyHash: linesHash(lines, { start: 0, end: lines.length - 1 }, language.commentSyntax), lines };
}

/** Index of the current version of `block`, which may come from an earlier analysis, or -1 if it is gone. */
function findBlock(blocks: readonly SemanticBlock[], block: SemanticBlock): number {
    const exact = blocks.findIndex(({ startLine, endLine }) => startLine === block.startLine && endLine === block.endLine);
    if (exact >= 0) {
        return exact;
    }
    const isSame = (candidate: SemanticBlock): boolean =>
        candidate.kind === block.kind && candidate.symbolName === block.symbolName && candidate.summary === block.summary;
    const distance = (candidate: SemanticBlock): number => Math.abs(candidate.startLine - block.startLine);
    const [closest] = blocks.filter(isSame).sort((a, b) => distance(a) - distance(b));
    return closest === undefined ? -1 : blocks.indexOf(closest);
}
