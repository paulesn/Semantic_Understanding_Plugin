import type * as vscode from 'vscode';
import type { LineRange } from '../../core/blocks/models.ts';
import { selectedLines } from '../../core/edit/collect.ts';
import { aboveDirectives } from '../../core/edit/insertion.ts';
import { type CommentSyntax, JSX_STYLE } from '../../core/lang/commentSyntax.ts';
import { indentationOf } from '../../core/text.ts';
import type { DocumentAnalysis, Services } from '../../services.ts';
import type { AnalyzedEditor, BlockReference } from './blockTarget.ts';
import { markerObstacle } from './commentPlace.ts';
import { NotApplicable } from './problems.ts';

/**
 * Lines to be collected as a block: those of `reference` or else of `selection`, extended to whole cards and to the
 * directives directly above, as these would apply to the marker otherwise. The selection has to be read as soon as the
 * command starts, because the user may move the cursor while the file is being analyzed.
 */
export function linesToCollect(
    services: Services,
    { editor, analysis }: AnalyzedEditor,
    reference: BlockReference | undefined,
    selection: vscode.Selection | undefined,
): LineRange {
    const selected = reference === undefined ? selection && selectedLines(selection) : { start: reference.startLine, end: reference.endLine };
    if (selected === undefined || selected.end >= analysis.source.lines.length) {
        throw new NotApplicable('Select the lines to be collected as a semantic block first.');
    }
    // Only the first rows of a card can be selected, but they stand for the whole block
    const cards = services.cards.collapsedBlocks(editor).filter((block) => block.startLine <= selected.end && selected.start <= block.endLine);
    const line = Math.min(selected.start, ...cards.map(({ startLine }) => startLine));
    const { lines } = analysis.source;
    const template = syntaxAtLine(analysis, line) === JSX_STYLE ? 'JSX_COMMENT' : 'LINE_COMMENT';
    return {
        start: aboveDirectives({ line, indent: indentationOf(lines[line] ?? '') }, template, lines, analysis.language.commentSyntax).line,
        end: Math.max(selected.end, ...cards.map(({ endLine }) => endLine)),
    };
}

/** The syntax of markers around `lines`, provided that comments are possible there. */
export function markerSyntax(analysis: DocumentAnalysis, lines: LineRange): CommentSyntax {
    const { language, source } = analysis;
    const obstacle = markerObstacle({ lines: source.lines, language }, lines);
    if (obstacle !== undefined) {
        throw new NotApplicable(obstacle);
    }
    return syntaxAtLine(analysis, lines.start);
}

function syntaxAtLine({ language, source }: DocumentAnalysis, line: number): CommentSyntax {
    const offset = source.offsetAt(line, indentationOf(source.line(line)).length);
    return language.commentSyntaxAt?.(source, offset) ?? language.commentSyntax;
}
