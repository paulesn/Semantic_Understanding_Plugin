import * as vscode from 'vscode';
import { containsLine, type SemanticBlock } from '../../core/blocks/models.ts';
import type { DocumentAnalysis, Services } from '../../services.ts';
import { descriptionObstacle } from './commentPlace.ts';
import { buildOutline, innermostNodeAt, nodeCovering, type OutlineNode, rangeOf } from './outline.ts';
import { NotApplicable } from './problems.ts';

/** Identifies a block in arguments of commands, for example those invoked from a hover or the Semantic Blocks view. */
export interface BlockReference {
    readonly uri: vscode.Uri;
    /** 0-based inclusive lines. */
    readonly startLine: number;
    readonly endLine: number;
}

/** An editor showing the current version of an analyzed document. */
export interface AnalyzedEditor {
    readonly editor: vscode.TextEditor;
    readonly analysis: DocumentAnalysis;
    readonly outline: readonly OutlineNode[];
}

/** The block a command acts on. */
export interface BlockTarget extends AnalyzedEditor {
    readonly node: OutlineNode;
}

/**
 * Reads a command argument, which may have been serialized into a link. Returns `undefined` for anything else that VS
 * Code passes to commands, such as the URI of the file when they are invoked from a context menu.
 */
export function parseReference(argument: unknown): BlockReference | undefined {
    if (typeof argument !== 'object' || argument === null) {
        return undefined;
    }
    const { uri, startLine, endLine } = argument as Partial<Record<keyof BlockReference, unknown>>;
    if (typeof startLine !== 'number' || typeof endLine !== 'number') {
        return undefined;
    }
    if (typeof uri === 'string') {
        return { uri: vscode.Uri.parse(uri, true), startLine, endLine };
    }
    const isUri = typeof uri === 'object' && uri !== null && 'scheme' in uri && typeof uri.scheme === 'string';
    return isUri ? { uri: vscode.Uri.from(uri as vscode.Uri), startLine, endLine } : undefined;
}

/** Finds the editor for `reference`, opening its file if necessary, or returns the active one. */
export async function analyzedEditor(services: Services, reference?: BlockReference): Promise<AnalyzedEditor> {
    const editor = reference === undefined ? vscode.window.activeTextEditor : await editorFor(reference.uri);
    if (editor === undefined || !services.analysis.isSupported(editor.document)) {
        throw new NotApplicable('Semantic blocks are not supported in this editor.');
    }
    const analysis = await services.analysis.get(editor.document);
    if (analysis === undefined) {
        throw new NotApplicable('This file is too large to find semantic blocks in it.');
    }
    return { editor, analysis, outline: buildOutline(analysis.blocks) };
}

/** The innermost block at the cursor that satisfies `accept`, or the block of the card the cursor is on. */
export function nodeAtCursor(
    services: Services,
    { editor, outline }: Pick<AnalyzedEditor, 'editor' | 'outline'>,
    accept?: (block: SemanticBlock) => boolean,
): OutlineNode | undefined {
    const { line } = editor.selection.active;
    const card = services.cards.collapsedBlocks(editor).find((block) => containsLine(rangeOf(block), line));
    // The rows of a card may be the first lines of blocks that are hidden in it
    return card === undefined ? innermostNodeAt(outline, line, accept) : nodeCovering(outline, rangeOf(card));
}

/**
 * Finds the block given by the `argument` of a command or, without one, the innermost block at the cursor that satisfies
 * `accept`. If there is none, `obstacle` tells the user.
 */
export async function blockTarget(
    services: Services,
    argument: unknown,
    accept?: (block: SemanticBlock) => boolean,
    obstacle = 'There is no semantic block at the cursor.',
): Promise<BlockTarget> {
    const reference = parseReference(argument);
    const context = await analyzedEditor(services, reference);
    const { outline } = context;
    if (reference !== undefined) {
        const node = nodeCovering(outline, { start: reference.startLine, end: reference.endLine });
        if (node === undefined) {
            throw new NotApplicable('The block has changed in the meantime. Please try again.');
        }
        return { ...context, node };
    }
    const node = nodeAtCursor(services, context, accept);
    if (node === undefined) {
        throw new NotApplicable(obstacle);
    }
    return { ...context, node };
}

/** Makes sure that a description can be inserted for `block`, which begins on `startLine` now. */
export function requireDescribable({ language, source: { lines } }: DocumentAnalysis, block: SemanticBlock, startLine: number): void {
    const obstacle = descriptionObstacle({ lines, language }, block, startLine);
    if (obstacle !== undefined) {
        throw new NotApplicable(obstacle);
    }
}

/** The editor showing `uri`, preferring the active one. */
async function editorFor(uri: vscode.Uri): Promise<vscode.TextEditor> {
    const shows = (editor: vscode.TextEditor | undefined): boolean => editor?.document.uri.toString() === uri.toString();
    const { activeTextEditor, visibleTextEditors } = vscode.window;
    const visible = shows(activeTextEditor) ? activeTextEditor : visibleTextEditors.find(shows);
    return visible ?? vscode.window.showTextDocument(uri);
}
