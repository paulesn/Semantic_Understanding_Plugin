import type { InlineComment } from '../core/split/inlineComments.ts';
import { collapseWhitespace, trim } from '../core/text.ts';

/** Position in a document; `vscode.Position` satisfies it. */
export interface TextPosition {
    readonly line: number;
    readonly character: number;
}

/** Replacement of a part of a document; `vscode.TextDocumentContentChangeEvent` satisfies it. */
export interface TextChange {
    readonly range: { readonly start: TextPosition; readonly end: TextPosition };
    readonly text: string;
}

/** A comment with an identity that survives edits. */
export interface TrackedComment extends InlineComment {
    readonly id: number;
    /** Whether its line was edited since the comment was read, so that its columns and text may be wrong. */
    readonly isOutdated: boolean;
}

/** Where `position` is after `change`, or `undefined` if it was inside of the replaced text. */
export function movePosition(position: TextPosition, { range: { start, end }, text }: TextChange): TextPosition | undefined {
    if (isBefore(position, start)) {
        return position;
    }
    if (isBefore(position, end)) {
        return undefined;
    }
    const inserted = text.split(/\r\n|\r|\n/);
    const lastLineLength = inserted.at(-1)?.length ?? 0;
    return {
        line: position.line + inserted.length - 1 - (end.line - start.line),
        character:
            position.line > end.line
                ? position.character
                : position.character - end.character + lastLineLength + (inserted.length === 1 ? start.character : 0),
    };
}

/** Applies `movePosition` for all changes of one event, which VS Code orders from the end of the document to its start. */
export function moveThrough(position: TextPosition, changes: readonly TextChange[]): TextPosition | undefined {
    return changes.reduce<TextPosition | undefined>((moved, change) => moved && movePosition(moved, change), position);
}

function isBefore(a: TextPosition, b: TextPosition): boolean {
    return a.line < b.line || (a.line === b.line && a.character < b.character);
}

/** The comments of one document. Between an edit and the next analysis they move along with their lines. */
export class CommentTracker {
    static #nextId = 1;

    #comments: readonly TrackedComment[] = [];

    /** All comments in line order. */
    get comments(): readonly TrackedComment[] {
        return this.#comments;
    }

    /** Takes over the result of an analysis. A comment keeps its identity if it is still on the same line. */
    replace(comments: readonly InlineComment[]): void {
        const known = new Map(this.#comments.map(({ line, id }) => [line, id]));
        this.#comments = comments.map((comment) => ({ ...comment, id: known.get(comment.line) ?? CommentTracker.#nextId++, isOutdated: false }));
    }

    /** Moves the comments along with an edit; comments inside of replaced text are gone. */
    move(changes: readonly TextChange[]): void {
        this.#comments = this.#comments.flatMap((comment) => {
            const start = moveThrough({ line: comment.line, character: comment.startColumn }, changes);
            if (start === undefined) {
                return [];
            }
            const shift = start.character - comment.startColumn;
            const isTouched = changes.some(({ range }) => range.start.line <= comment.line && range.end.line >= comment.line);
            return [
                {
                    ...comment,
                    line: start.line,
                    hiddenStartColumn: comment.hiddenStartColumn + shift,
                    startColumn: start.character,
                    endColumn: comment.endColumn + shift,
                    isOutdated: comment.isOutdated || isTouched,
                },
            ];
        });
    }

    /** The comment with the given identity unless it is gone. */
    find(id: number): TrackedComment | undefined {
        return this.#comments.find((comment) => comment.id === id);
    }

    /** The comment on `line`, if any. */
    at(line: number): TrackedComment | undefined {
        return this.#comments.find((comment) => comment.line === line);
    }
}

/** What identifies the line whose comment is being edited while the document changes. */
export interface CommentedLine {
    /** Code without the comment and without differences in white space. */
    readonly code: string;
    /** Text of the comment, or `undefined` when there is none yet. */
    readonly comment: string | undefined;
}

/** Identity of a line given its text and its comment. */
export function describeLine(lineText: string, comment: InlineComment | undefined): CommentedLine {
    const code = comment === undefined ? lineText : lineText.slice(0, comment.hiddenStartColumn);
    return { code: trim(collapseWhitespace(code)), comment: comment?.text };
}

/** Whether at most one of the lines with the given `texts` can be the one `original` describes. */
export function isUnique({ code, comment }: CommentedLine, texts: Iterable<string>): boolean {
    let count = 0;
    for (const text of texts) {
        const line = trim(collapseWhitespace(text));
        if (comment === undefined ? line === code : line.startsWith(code) && line.includes(collapseWhitespace(comment), code.length)) {
            count++;
        }
    }
    return count <= 1;
}

/**
 * Finds the line `original` describes in the current document, or returns `undefined` if it cannot be told for sure.
 *
 * `trackedLine` is where the edits seen so far moved it, or `undefined` if its text was replaced. Replaced text, as when
 * discarding all changes of a file, says nothing about where its lines went. A line is only found by its content if it is
 * unique and `wasUnique` when the edit began: the last one of several equal lines may be another one, and a comment on
 * the wrong line would be worse than none.
 */
export function relocate(
    original: CommentedLine,
    trackedLine: number | undefined,
    lines: readonly CommentedLine[],
    wasUnique: boolean,
): number | undefined {
    const tracked = trackedLine === undefined ? undefined : lines[trackedLine];
    if (tracked !== undefined && tracked.comment === original.comment) {
        // Code may change below a comment that stays the same, but a new comment is about the code it was written for
        if (original.comment !== undefined || tracked.code === original.code) {
            return trackedLine;
        }
    }
    if (!wasUnique) {
        return undefined;
    }
    const matches = [...lines.keys()].filter((line) => lines[line]?.code === original.code && lines[line]?.comment === original.comment);
    return matches.length === 1 ? matches[0] : undefined;
}
