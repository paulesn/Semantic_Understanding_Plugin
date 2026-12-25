import { containsLine, type LineRange } from '../../core/blocks/models.ts';
import { isMarker, opensDescription } from '../../core/blocks/parser.ts';
import { separatorBefore } from '../../core/edit/insertion.ts';
import { type BlockMovePlan, type DropTarget, planMove } from '../../core/edit/reorder.ts';
import { type CommentSyntax, extractCommentBody } from '../../core/lang/commentSyntax.ts';
import { indentationOf, isBlank, trim } from '../../core/text.ts';
import { type CodeCharacter, CodeLines, type LanguageTraits } from './codeLines.ts';
import { isWithin, type OutlineNode } from './outline.ts';
import { countJoinedStatements } from './scopeKinds.ts';
import { ScopeLines } from './scopeLines.ts';

export type Direction = 'up' | 'down';

/** End of a scope. */
const CLOSING = /^(?:[)\]}]|<\/)/;

/** Reasons not to move a block, as shown to the user. */
export const MOVE_OBSTACLES = {
    FIRST: 'This block is already the first one in its scope.',
    LAST: 'This block is already the last one in its scope.',
    RESULT: 'The last expression is the result of the code around it and has to stay last.',
    INSEPARABLE: 'This block is part of a larger statement and cannot be moved on its own.',
    NO_GAP: 'A block cannot be placed there because it would split a statement.',
    UNSUITABLE: 'This kind of code cannot be placed there.',
    ONLY: 'This block is the only code in its scope, which must not become empty.',
    NESTED: 'A block cannot be moved into itself.',
} as const;

export type MoveObstacle = keyof typeof MOVE_OBSTACLES;

/** The file a block is moved in. */
export interface MovableSource {
    /** Lines without line breaks. */
    readonly lines: readonly string[];
    readonly language: LanguageTraits;
    readonly outline: readonly OutlineNode[];
}

/** A position in the text; the column counts UTF-16 code units. */
export interface TextPosition {
    readonly line: number;
    readonly column: number;
}

/** Replacement of the text between two positions of the original text. Lines in `text` are separated by `\n`. */
export interface TextEdit {
    readonly start: TextPosition;
    readonly end: TextPosition;
    readonly text: string;
}

/**
 * A block move expressed as removing its lines in one place and inserting them in another. In contrast to replacing
 * everything in between, this leaves folds, breakpoints, and cursors in the code it jumps over alone.
 */
export interface BlockMove extends BlockMovePlan {
    /** Whether a blank line stays behind so that comments above and below do not merge. */
    readonly leavesBlank: boolean;
    /** Change to a line the block jumped over, which became or is no longer the last one of a comma-separated list. */
    readonly separator?: TextEdit;
    /** Lines of the block, together with annotations attached to it, before the move. */
    readonly source: LineRange;
}

/** Plans moving `node` past the previous or next block or statement in its scope. */
export function planStep(source: MovableSource, node: OutlineNode, direction: Direction): BlockMove | MoveObstacle {
    const code = new CodeLines(source.lines, source.language);
    const scope = scopeOf(source, node, code);
    if (!scope.isSeparable) {
        return 'INSEPARABLE';
    }
    const insertLine = direction === 'up' ? scope.lineAbovePrevious() : scope.lineBelowNext();
    if (insertLine === undefined || !keepsHeader(code, scope, scope, insertLine)) {
        return direction === 'up' ? 'FIRST' : 'LAST';
    }
    return planWithinScope(source, scope, insertLine);
}

/**
 * Plans moving `node` to where `target` is: before it when moving up, after it when moving down. Returns `undefined` if
 * it is there already.
 */
export function planDrop(source: MovableSource, node: OutlineNode, target: OutlineNode): BlockMove | MoveObstacle | undefined {
    if (node === target) {
        return undefined;
    }
    if (isWithin(target, node)) {
        return 'NESTED';
    }
    const code = new CodeLines(source.lines, source.language);
    const scope = scopeOf(source, node, code);
    const isDownwards = node.block.startLine < target.block.startLine;
    if (isInPlace(source.lines, scope.movedLines, isDownwards ? target.block.endLine + 1 : target.block.startLine)) {
        return undefined;
    }
    if (!scope.isSeparable) {
        return 'INSEPARABLE';
    }
    const targetScope = scopeOf(source, target, code);
    // Nothing follows directly on a block that is the beginning of a statement, but something can precede it
    if (!(isDownwards ? targetScope.isSeparable : targetScope.isStart)) {
        return 'NO_GAP';
    }
    const insertLine = isDownwards ? targetScope.lineAfter(target.block.endLine) : targetScope.lineBefore(target.block.startLine);
    if (isInPlace(source.lines, scope.movedLines, insertLine)) {
        return undefined;
    }
    const leavesGuard = code.isInIncludeGuard(scope.movedLines.start) !== code.isInIncludeGuard(insertLine);
    if (leavesGuard || !keepsHeader(code, scope, targetScope, insertLine)) {
        return 'UNSUITABLE';
    }
    return scope.isShared(targetScope) ? planWithinScope(source, scope, insertLine) : planIntoScope(source, code, scope, targetScope, insertLine);
}

/** Plans moving `node` behind everything else in its scope. Returns `undefined` if it is there already. */
export function planDropAtEnd(source: MovableSource, node: OutlineNode): BlockMove | MoveObstacle | undefined {
    const code = new CodeLines(source.lines, source.language);
    const scope = scopeOf(source, node, code);
    if (!scope.isSeparable) {
        return 'INSEPARABLE';
    }
    const insertLine = scope.lineAfterLast();
    if (isInPlace(source.lines, scope.movedLines, insertLine)) {
        return undefined;
    }
    return keepsHeader(code, scope, scope, insertLine) ? planWithinScope(source, scope, insertLine) : 'UNSUITABLE';
}

/** Whether imports, calls of other constructors, and the like still come first when the block of `scope` is at `insertLine`. */
function keepsHeader(code: CodeLines, scope: ScopeLines, targetScope: ScopeLines, insertLine: number): boolean {
    const { start, end } = scope.movedLines;
    const isHeader = (line: number | undefined): boolean => line !== undefined && scope.staysFirst(line);
    const below = code.firstCodeLine(insertLine);
    if (isHeader(code.firstCodeLine(start, end))) {
        return insertLine < start || isHeader(code.firstCodeLine(end + 1, insertLine - 1));
    }
    return below === undefined || !targetScope.staysFirst(below);
}

function scopeOf({ outline }: MovableSource, node: OutlineNode, code: CodeLines): ScopeLines {
    return new ScopeLines(code, node, node.parent?.children ?? outline);
}

/** Whether only blank lines separate the block from `insertLine`. */
function isInPlace(lines: readonly string[], { start, end }: LineRange, insertLine: number): boolean {
    const between = insertLine > end ? lines.slice(end + 1, insertLine) : lines.slice(insertLine, start);
    return between.every(isBlank);
}

/** Moves the block of `scope` without changing its indentation, keeping the separators of a list between its items. */
function planWithinScope(source: MovableSource, scope: ScopeLines, insertLine: number): BlockMove | MoveObstacle {
    const moved = scope.movedLines;
    const move = scope.canReach(insertLine) && scope.canFollow(insertLine) ? planTo(source, moved, { insertLine, keepsIndentation: true }) : 'NO_GAP';
    if (typeof move === 'string') {
        return move;
    }
    const isDownwards = insertLine > moved.end;
    const own = scope.lastCharacter(moved.start, moved.end);
    const neighbour = isDownwards ? scope.lastCharacter(moved.end + 1, insertLine - 1) : scope.lastCharacter(insertLine, moved.start - 1);
    if (own === undefined || neighbour === undefined) {
        return move;
    }
    const [last, other] = isDownwards ? [neighbour, own] : [own, neighbour];
    if (scope.isRemainder(last)) {
        return 'UNSUITABLE';
    }
    if (scope.hasSeparators && (last.char === ';' || scope.isLast(last.line))) {
        return exchangeSeparators(source, move, last, other);
    }
    return scope.isResult(last) ? 'RESULT' : move;
}

/** Moves the block of `scope` before `insertLine`, which is next to the block of `targetScope`, and adopts its indentation. */
function planIntoScope(source: MovableSource, code: CodeLines, scope: ScopeLines, targetScope: ScopeLines, insertLine: number): BlockMove | MoveObstacle {
    if (scope.isPart) {
        return 'INSEPARABLE';
    }
    const { movedLines: target } = targetScope;
    if (targetScope.isPart || !targetScope.canReach(insertLine) || !scope.canFollow(insertLine)) {
        return 'NO_GAP';
    }
    if (!scope.suits(targetScope, insertLine) || scope.escapesFunction(targetScope) || code.isInMacro(insertLine)) {
        return 'UNSUITABLE';
    }
    if (scope.isOnlyStatement) {
        return 'ONLY';
    }
    const moved = scope.movedLines;
    const own = scope.lastCharacter(moved.start, moved.end);
    const above = insertLine > target.end ? targetScope.lastCharacter(target.start, insertLine - 1) : undefined;
    if ((own !== undefined && scope.isResult(own)) || (above !== undefined && targetScope.isResult(above))) {
        return 'RESULT';
    }
    return planTo(source, moved, { insertLine, scopeLine: targetScope.alignedLine });
}

/**
 * Adapts the separators when the item ending with `last` is no longer the last one of its list and the one ending with
 * `other` takes its place: that one now ends like the last one did, for example without a comma.
 */
function exchangeSeparators(source: MovableSource, move: BlockMove, last: CodeCharacter, other: CodeCharacter): BlockMove {
    const separatorOf = ({ char }: CodeCharacter): string => (/[,;]/.test(char) ? char : '');
    // In Rust, only the branches of a "match" can do without a comma, and only if they end with a brace
    const required = source.language.id === 'rust' && last.char !== '}' ? ',' : '';
    const [ofLast, ofOther] = [separatorOf(last), separatorOf(other)];
    return ofLast === ',' ? move : withSeparator(withSeparator(move, last, ofOther || required), other, ofLast);
}

/** Replaces the separator of the item ending with `end`, which is in the moved block or in what it jumped over. */
function withSeparator(move: BlockMove, end: CodeCharacter, separator: string): BlockMove {
    const { line, column, char } = end;
    const start = /[,;]/.test(char) ? column : column + 1;
    if (!containsLine(move.source, line)) {
        return { ...move, separator: { start: { line, column: start }, end: { line, column: column + 1 }, text: separator } };
    }
    const index = insertedIndexOf(move, line);
    const text = move.inserted[index] ?? '';
    // The block keeps its indentation, so that columns stay the same
    return { ...move, inserted: move.inserted.with(index, text.slice(0, start) + separator + text.slice(column + 1)) };
}

function planTo({ lines, language }: MovableSource, source: LineRange, target: DropTarget): BlockMove | MoveObstacle {
    const plan = planMove(lines, source, target, language.commentSyntax);
    if (plan === undefined) {
        return 'NO_GAP';
    }
    const result = separateComments(lines, { ...plan, leavesBlank: false, source }, language.commentSyntax);
    const countJoined = (text: readonly string[]): number => (language.id === 'tsjs' ? countJoinedStatements(new CodeLines(text, language)) : 0);
    return countJoined(applyToLines(lines, result)) > countJoined(lines) ? 'UNSUITABLE' : result;
}

/**
 * Adds blank lines where `move` would put comments directly below others, or code below comments about something else:
 * consecutive comment lines are read as one and describe the code below them.
 */
function separateComments(lines: readonly string[], move: BlockMove, syntax: CommentSyntax): BlockMove {
    let result = move;
    if (joinsCommentAbove(applyToLines(lines, result), result.moved.start, syntax)) {
        const { moved } = result;
        result = { ...result, inserted: ['', ...result.inserted], moved: { start: moved.start + 1, end: moved.end + 1 } };
    }
    const below = lineAfterMove(result, result.removed.end + 1);
    const wasSeparate = !joinsCommentAbove(lines, result.removed.end + 1, syntax);
    if (wasSeparate && joinsCommentAbove(applyToLines(lines, result), below, syntax)) {
        const shift = result.moved.start > result.source.start ? 1 : 0;
        const { moved } = result;
        result = { ...result, leavesBlank: true, moved: { start: moved.start + shift, end: moved.end + shift } };
    }
    return result;
}

/** Whether `line` and the comments directly above it would be read as one comment, or as code and its description. */
function joinsCommentAbove(lines: readonly string[], line: number, syntax: CommentSyntax): boolean {
    const text = trim(lines[line] ?? '');
    const comment = extractCommentBody(syntax, text);
    if (text === '' || (comment === undefined ? CLOSING.test(text) : isMarker(comment))) {
        return false;
    }
    const isReadApart = comment === undefined || /^[/!]/.test(comment);
    return !(isReadApart && isBelowStep(lines, line, syntax)) && separatorBefore(line, 'LINE_COMMENT', lines, syntax) !== '';
}

/** Whether the comments directly above `line` are those of a `@step` marker, which do not describe the code below. */
function isBelowStep(lines: readonly string[], line: number, syntax: CommentSyntax): boolean {
    for (let above = line - 1; above >= 0; above--) {
        const comment = extractCommentBody(syntax, trim(lines[above] ?? ''));
        if (comment === undefined || isMarker(comment)) {
            return comment !== undefined && opensDescription(trim(comment));
        }
    }
    return false;
}

/** The text of a file after `move`. */
export function applyToLines(lines: readonly string[], move: BlockMove): string[] {
    const { removed, leavesBlank, insertLine, inserted, separator } = move;
    const textOf = (line: number): string => {
        const text = lines[line] ?? '';
        return line === separator?.start.line ? text.slice(0, separator.start.column) + separator.text + text.slice(separator.end.column) : text;
    };
    return Array.from({ length: lines.length + 1 }, (_, line) => [
        ...(line === insertLine ? inserted : []),
        ...(line === removed.start && leavesBlank ? [''] : []),
        ...(line === lines.length || containsLine(removed, line) ? [] : [textOf(line)]),
    ]).flat();
}

/** Where the original `line` is after `move`. */
export function lineAfterMove(move: BlockMove, line: number): number {
    const { removed, leavesBlank, insertLine, inserted, source, moved } = move;
    if (containsLine(source, line)) {
        return moved.start + line - source.start;
    }
    const removedCount = removed.end - removed.start + 1 - Number(leavesBlank);
    return line - (line > removed.end ? removedCount : 0) + (line >= insertLine ? inserted.length : 0);
}

/** Where `position` in a block made up of `lines` is after `move`, staying between the same characters if it is re-indented. */
export function positionAfterMove(lines: readonly string[], move: BlockMove, { line, column }: TextPosition): TextPosition {
    if (!containsLine(move.source, line)) {
        return { line: lineAfterMove(move, line), column };
    }
    const newText = move.inserted[insertedIndexOf(move, line)] ?? '';
    const newColumn = column + indentationOf(newText).length - indentationOf(lines[line] ?? '').length;
    return { line: lineAfterMove(move, line), column: Math.min(Math.max(newColumn, 0), newText.length) };
}

/** Index of the original `line` of the block within the inserted lines, which may begin with separating blank lines. */
function insertedIndexOf({ inserted, source }: BlockMove, line: number): number {
    return inserted.findIndex((text) => !isBlank(text)) + line - source.start;
}

/** The changes to the text of a file consisting of `lines` that carry out `move`. */
export function editsFor(lines: readonly string[], move: BlockMove): readonly TextEdit[] {
    const { removed, leavesBlank, insertLine, inserted, separator } = move;
    const lastLine = lines.length - 1;
    const endOf = (line: number): TextPosition => ({ line, column: (lines[line] ?? '').length });
    const startOf = (line: number): TextPosition => ({ line, column: 0 });

    // The last line has no line break of its own; the one above it goes instead
    const removal =
        removed.end < lastLine
            ? { start: startOf(removed.start), end: startOf(removed.end + 1), text: leavesBlank ? '\n' : '' }
            : { start: endOf(removed.start - 1), end: endOf(lastLine), text: leavesBlank ? '\n' : '' };
    const insertion =
        insertLine <= lastLine
            ? { start: startOf(insertLine), end: startOf(insertLine), text: `${inserted.join('\n')}\n` }
            : { start: endOf(lastLine), end: endOf(lastLine), text: `\n${inserted.join('\n')}` };
    return [removal, insertion, ...(separator === undefined ? [] : [separator])];
}
