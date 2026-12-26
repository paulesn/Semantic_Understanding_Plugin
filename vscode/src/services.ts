import type * as vscode from 'vscode';
import type { SemanticBlock } from './core/blocks/models.ts';
import type { ExitPoint } from './core/exits/models.ts';
import type { Baseline } from './core/freshness/baseline.ts';
import type { LanguageSupport } from './core/lang/languageSupport.ts';
import type { ParsedSource } from './core/source.ts';

/** Result of analyzing one version of a document. */
export interface DocumentAnalysis {
    /** `TextDocument.version` this analysis was computed from. */
    readonly version: number;
    readonly language: LanguageSupport;
    readonly source: ParsedSource;
    /** Merged comment-delimited and structural blocks, ordered by start line, then larger blocks first. */
    readonly blocks: readonly SemanticBlock[];
    readonly exitPoints: readonly ExitPoint[];
}

/** Blocks of a text that is not in an editor. */
export interface OtherVersion {
    /** Lines without line breaks. */
    readonly lines: readonly string[];
    /** Like those of a `DocumentAnalysis`, but without descriptions from other files, such as the header of a C++ file. */
    readonly blocks: readonly SemanticBlock[];
}

/** Keeps an up-to-date analysis for every open, supported document. */
export interface AnalysisService {
    /** Fires after a document was (re)analyzed or the freshness of its blocks changed. */
    readonly onDidChange: vscode.Event<vscode.TextDocument>;
    /** Whether `document` is written in a supported language and not an internal document (diff, output, ...). */
    isSupported(document: vscode.TextDocument): boolean;
    /**
     * Latest finished analysis; may lag behind the document while the user types. Check `version` if that matters. Its syntax
     * tree is deleted shortly after a newer analysis has replaced it, so do not keep nodes.
     */
    peek(document: vscode.TextDocument): DocumentAnalysis | undefined;
    /** Analysis of the document's current version, computing it if needed. */
    get(document: vscode.TextDocument): Promise<DocumentAnalysis | undefined>;
    /**
     * Records that the description of `block` matches the lines of `code`, by default its current ones. Stored when the document
     * is saved.
     */
    markFresh(document: vscode.TextDocument, block: SemanticBlock, code?: readonly string[]): Promise<void>;
    /**
     * Remembers that `comment`, which was inserted into `document`, describes the lines of `code`, although its block cannot be
     * found because the code is incomplete for the moment. Recorded as soon as there is such a block.
     */
    expectDescription(document: vscode.TextDocument, comment: string, code: readonly string[]): void;
    /**
     * The code that the description of `block`, one of the latest analysis, did match before it became outdated. `undefined` if it
     * is not outdated, or if that is not known yet.
     */
    baselineOf(document: vscode.TextDocument, block: SemanticBlock): Baseline | undefined;
    /**
     * Lines of the block with the given identity `key` when its description was verified against the code hashed to `bodyHash`, or
     * `undefined` if there is no copy of them on this computer.
     */
    verifiedCode(document: vscode.TextDocument, key: string, bodyHash: string): Promise<readonly string[] | undefined>;
    /**
     * Finds the blocks of `text`, another version of the file in `document`, e.g. a former one. Resolves to `undefined` if the
     * text is too large or cannot be parsed.
     */
    analyzeOther(document: vscode.TextDocument, text: string): Promise<OtherVersion | undefined>;
    /**
     * Paths under which git may know the file at `uri`: its current one, followed by those it had before it was renamed.
     *
     * `undefined` if git must not be asked about it. Git executes what is configured in the repository, and trusting the
     * workspace says nothing about repositories elsewhere.
     */
    gitPaths(uri: vscode.Uri): readonly [current: string, ...former: string[]] | undefined;
}

/** Collapsed state of semantic blocks and their rendering as cards. */
export interface CardService {
    /** Fires when the set of collapsed blocks of an editor changed. */
    readonly onDidChange: vscode.Event<vscode.TextEditor>;
    /** Blocks currently shown as cards in `editor`, excluding blocks hidden inside another card. */
    collapsedBlocks(editor: vscode.TextEditor): readonly SemanticBlock[];
    isCollapsed(editor: vscode.TextEditor, block: SemanticBlock): boolean;
    collapse(editor: vscode.TextEditor, blocks: readonly SemanticBlock[]): Promise<void>;
    expand(editor: vscode.TextEditor, blocks: readonly SemanticBlock[]): Promise<void>;
    collapseAll(editor: vscode.TextEditor): Promise<void>;
    expandAll(editor: vscode.TextEditor): Promise<void>;
    /**
     * Collapses all blocks but those that have changed since the last commit, or since the last one shared with the main branch
     * if the file was not touched after the last commit. Called again, it brings the former cards back. Tells the user about it.
     */
    collapseUnchanged(editor: vscode.TextEditor): Promise<void>;
    /** Marks a block as waiting for an AI summary, which its card indicates. */
    setBusy(document: vscode.TextDocument, block: SemanticBlock, busy: boolean): void;
    /** Dims cards starting on lines for which `isRelated` returns false; `undefined` clears the effect. */
    setDimmed(editor: vscode.TextEditor, isRelated: ((block: SemanticBlock) => boolean) | undefined): void;
}

/** Access to the configured language model. */
export interface LlmService {
    /** Fires when the configuration or the stored key changed. */
    readonly onDidChange: vscode.Event<void>;
    /** Synchronous so that cards and menus can choose between "Generate" and "Add model here". */
    isConfigured(): boolean;
    /** Generates text; rejects with a user-presentable message, never containing the API key. */
    generate(prompt: { readonly systemPrompt: string; readonly userPrompt: string }, signal: AbortSignal): Promise<string>;
    /** Runs the guided provider setup. Resolves to `true` when a usable configuration was saved. */
    setUp(): Promise<boolean>;
}

/** Everything the features share. Created once in `activate`. */
export interface Services {
    readonly context: vscode.ExtensionContext;
    readonly log: vscode.LogOutputChannel;
    readonly analysis: AnalysisService;
    readonly cards: CardService;
    readonly llm: LlmService;
}
