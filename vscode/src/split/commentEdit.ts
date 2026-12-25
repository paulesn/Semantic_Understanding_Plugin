import * as vscode from 'vscode';
import { type InlineComment, canAppendComment, computeCommentEdit, extractInlineComments } from '../core/split/inlineComments.ts';
import type { SyntaxAtOffset } from '../core/split/inlineComments.ts';
import { scanLines } from '../core/lang/commentScanner.ts';
import { trim, trimEnd } from '../core/text.ts';
import type { AnalysisService, DocumentAnalysis } from '../services.ts';
import { type CommentedLine, type TextPosition, describeLine, isUnique, moveThrough, relocate } from './trackedComments.ts';

/** Finds the comments that can be shown in the pane, in line order. */
export function commentsIn({ source, language }: DocumentAnalysis, includeStandalone: boolean): InlineComment[] {
    return extractInlineComments(source, language.commentSyntax, { includeStandalone, syntaxAt: syntaxResolver({ source, language }) });
}

function syntaxResolver({ source, language }: Pick<DocumentAnalysis, 'source' | 'language'>): SyntaxAtOffset | undefined {
    return language.commentSyntaxAt === undefined
        ? undefined
        : (offset) => language.commentSyntaxAt?.(source, offset) ?? language.commentSyntax;
}

/** Explains why `line`, which has no comment in the pane, cannot get one, or returns `undefined` if it can. */
export function obstacleToComment(analysis: DocumentAnalysis, line: number): string | undefined {
    const { source, language } = analysis;
    const syntaxAt = syntaxResolver(analysis);
    if (!canAppendComment(source, line, language.commentSyntax, syntaxAt)) {
        return 'A comment on this line would change the code.';
    }
    const scanned = scanLines(source.lines, language.commentSyntax, syntaxAt && ((at, column) => syntaxAt(source.offsetAt(at, column))));
    return scanned[line]?.commentColumn === undefined ? undefined : 'This line already has a comment, which stays in the code.';
}

/** What came of an edit. */
export interface EditResult {
    readonly status: 'applied' | 'unchanged' | 'lineChanged' | 'closed' | 'failed';
    /** Line of the comment now. */
    readonly line: number;
}

/** Versions of the document to try before giving up, in case it is changed by something else at the same time. */
const MAX_ATTEMPTS = 3;

/** A comment being changed or written in the pane. Follows its line while the document changes. */
export class CommentEdit implements vscode.Disposable {
    static #nextId = 1;

    readonly id = CommentEdit.#nextId++;
    readonly document: vscode.TextDocument;
    /** Text of the comment when the edit began; empty for a new one. */
    readonly initialText: string;
    /** Text typed so far. */
    draft: string;
    readonly #original: CommentedLine;
    readonly #wasUnique: boolean;
    readonly #subscription: vscode.Disposable;
    /** A character that belongs to the line, or `undefined` once it was replaced. */
    #position: TextPosition | undefined;
    #line: number;

    /** @param comment The existing comment to be changed, if any. */
    constructor(document: vscode.TextDocument, line: number, comment: InlineComment | undefined) {
        const { text } = document.lineAt(line);
        this.document = document;
        this.initialText = comment?.text ?? '';
        this.draft = this.initialText;
        this.#original = describeLine(text, comment);
        this.#wasUnique = isUnique(this.#original, document.getText().split(/\r\n|\r|\n/));
        // The end of the line would move to the next one if a line break was inserted there
        this.#position = { line, character: comment?.startColumn ?? Math.max(trimEnd(text).length - 1, 0) };
        this.#line = line;
        this.#subscription = vscode.workspace.onDidChangeTextDocument((event) => {
            if (event.document === document && event.contentChanges.length > 0) {
                this.#position = this.#position && moveThrough(this.#position, event.contentChanges);
                this.#line = Math.min(this.#position?.line ?? this.#line, document.lineCount - 1);
            }
        });
    }

    dispose(): void {
        this.#subscription.dispose();
    }

    /** Line of the comment according to the changes seen so far. */
    get line(): number {
        return this.#line;
    }

    /** Applies the edit to the current version of the document as a single step for "Undo". Empty text removes the comment. */
    async commit(analysisService: AnalysisService, newText: string): Promise<EditResult> {
        if (trim(newText) === this.initialText) {
            // Merely clicking a comment must not normalize its spacing
            return { status: 'unchanged', line: this.#line };
        }
        for (let attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            const analysis = await analysisService.get(this.document);
            if (analysis === undefined) {
                break;
            }
            const comments = new Map(commentsIn(analysis, true).map((comment) => [comment.line, comment]));
            const lines = analysis.source.lines.map((text, line) => describeLine(text, comments.get(line)));
            const line = relocate(this.#original, this.#position?.line, lines, this.#wasUnique);
            if (line === undefined || (this.#original.comment === undefined && obstacleToComment(analysis, line) !== undefined)) {
                return { status: 'lineChanged', line: this.#line };
            }
            if (await this.#apply(analysis, line, comments.get(line), newText)) {
                return { status: 'applied', line };
            }
            if (this.document.version === analysis.version) {
                // Not a conflict with another change: the document is read-only, for example
                break;
            }
        }
        return { status: this.document.isClosed ? 'closed' : 'failed', line: this.#line };
    }

    async #apply({ source, language }: DocumentAnalysis, line: number, comment: InlineComment | undefined, text: string): Promise<boolean> {
        const lineText = source.line(line);
        const endOfCode = source.offsetAt(line, trimEnd(lineText).length);
        // The end of a line may be in another syntax than its beginning, as in `return <div>`
        const syntax = (comment === undefined ? language.commentSyntaxAt?.(source, endOfCode) : undefined) ?? language.commentSyntax;
        const change = computeCommentEdit(lineText, comment, text, syntax);
        if (change === undefined) {
            return true;
        }
        const edit = new vscode.WorkspaceEdit();
        edit.replace(this.document.uri, new vscode.Range(line, change.startColumn, line, change.endColumn), change.replacement);
        return vscode.workspace.applyEdit(edit);
    }
}
