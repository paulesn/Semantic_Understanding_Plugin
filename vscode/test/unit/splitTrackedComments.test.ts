import assert from 'node:assert/strict';
import { test } from 'node:test';
import { C_STYLE } from '../../src/core/lang/commentSyntax.ts';
import { SourceText } from '../../src/core/source.ts';
import { extractInlineComments } from '../../src/core/split/inlineComments.ts';
import { CommentTracker, type CommentedLine, type TextChange, describeLine, isUnique, movePosition, relocate } from '../../src/split/trackedComments.ts';

function change(startLine: number, startCharacter: number, endLine: number, endCharacter: number, text: string): TextChange {
    return { range: { start: { line: startLine, character: startCharacter }, end: { line: endLine, character: endCharacter } }, text };
}

/** Applies changes to `source`, which must be ordered from the end to the start like those of VS Code. */
function apply(source: string, changes: readonly TextChange[]): string {
    return changes.reduce((text, { range: { start, end }, text: inserted }) => {
        const { lineStarts } = new SourceText(text);
        const offset = (line: number, character: number): number => (lineStarts[line] ?? 0) + character;
        return text.slice(0, offset(start.line, start.character)) + inserted + text.slice(offset(end.line, end.character));
    }, source);
}

const SOURCE = 'let a = 1; // one\nlet b = 2; // two\nlet c = 3;\nlet d = 4; // four';

const read = (source: string) => extractInlineComments(new SourceText(source), C_STYLE);

test('splitTrackedComments: moves positions along with the text around them', () => {
    const position = { line: 3, character: 5 };
    assert.deepEqual(movePosition(position, change(3, 7, 4, 0, 'x\ny')), position, 'changes behind it');
    assert.deepEqual(movePosition(position, change(1, 0, 2, 0, '')), { line: 2, character: 5 }, 'a removed line above');
    assert.deepEqual(movePosition(position, change(0, 4, 0, 4, 'a\r\nb\r\n')), { line: 5, character: 5 }, 'inserted lines above');
    assert.deepEqual(movePosition(position, change(3, 1, 3, 2, 'abc')), { line: 3, character: 7 }, 'a change on the same line');
    assert.deepEqual(movePosition(position, change(2, 8, 3, 2, '')), { line: 2, character: 11 }, 'joined lines');
    assert.deepEqual(movePosition(position, change(3, 5, 3, 5, '\n  ')), { line: 4, character: 2 }, 'a line break right before it');
    assert.equal(movePosition(position, change(3, 0, 3, 9, 'new')), undefined, 'replaced text');
});

test('splitTrackedComments: predicts what the next analysis will find', () => {
    const cases: readonly (readonly TextChange[])[] = [
        [change(0, 0, 0, 0, '// header\n\n')],
        [change(1, 0, 2, 0, '')],
        [change(3, 4, 3, 5, 'renamed'), change(0, 4, 0, 5, 'first')],
        [change(2, 10, 2, 10, '\nlet x = 0;\n')],
        [change(1, 9, 1, 9, '\n    ')],
    ];
    for (const changes of cases) {
        const tracker = new CommentTracker();
        tracker.replace(read(SOURCE));
        const ids = new Map(tracker.comments.map(({ text, id }) => [text, id]));
        tracker.move(changes);
        const predicted = tracker.comments;
        tracker.replace(read(apply(SOURCE, changes)));
        const position = ({ line, startColumn, endColumn, text, id }: (typeof predicted)[number]) => ({ line, startColumn, endColumn, text, id });
        assert.deepEqual(predicted.map(position), tracker.comments.map(position));
        assert.ok(tracker.comments.every(({ text, id }) => ids.get(text) === id), 'the comments keep their identity');
    }
});

test('splitTrackedComments: marks comments on edited lines as outdated', () => {
    const tracker = new CommentTracker();
    tracker.replace(read(SOURCE));
    tracker.move([change(1, 14, 1, 15, 'T')]);
    assert.deepEqual(tracker.comments.map(({ isOutdated }) => isOutdated), [false, true, false]);
    const id = tracker.at(1)?.id;
    tracker.replace(read(SOURCE.replace('two', 'Two')));
    assert.equal(tracker.at(1)?.text, 'Two');
    assert.equal(tracker.at(1)?.id, id);
    assert.equal(tracker.at(1)?.isOutdated, false);
    assert.equal(tracker.at(2), undefined);
});

test('splitTrackedComments: finds comments by an identity that no other file uses', () => {
    const [first, second] = [new CommentTracker(), new CommentTracker()];
    first.replace(read(SOURCE));
    second.replace(read(SOURCE));
    const id = first.at(1)?.id ?? 0;
    first.move([change(0, 0, 0, 0, '// header\n\n')]);
    assert.equal(first.find(id)?.line, 3);
    assert.equal(second.find(id), undefined);
    first.move([change(3, 0, 4, 0, '')]);
    assert.equal(first.find(id), undefined);
});

function linesOf(source: string): CommentedLine[] {
    const text = new SourceText(source);
    const comments = new Map(read(source).map((comment) => [comment.line, comment]));
    return text.lines.map((line, index) => describeLine(line, comments.get(index)));
}

test('splitTrackedComments: finds the line of an edit again', () => {
    const lines = linesOf(SOURCE);
    const [first, , third] = lines;
    assert.ok(first && third);
    assert.deepEqual(first, { code: 'let a = 1;', comment: 'one' });
    assert.equal(relocate(first, 0, lines, true), 0);
    assert.equal(relocate(first, 0, linesOf('let   renamed = 1;  // one'), true), 0, 'code may change below the same comment');
    assert.equal(relocate(third, 2, linesOf(SOURCE.replace('let c = 3', 'let  c  = 3')), true), 2, 'white space does not matter');
    // All text was replaced: positions say nothing, but the content does
    assert.equal(relocate(first, undefined, linesOf(`// new\n\n${SOURCE}`), true), 2);
    assert.equal(relocate(third, undefined, linesOf(`// new\n\n${SOURCE}`), true), 4);
});

test('splitTrackedComments: knows whether a line has copies', () => {
    const isUniqueIn = (line: CommentedLine | undefined, source: string): boolean => line !== undefined && isUnique(line, source.split('\n'));
    const [first, , third] = linesOf(SOURCE);
    assert.ok(isUniqueIn(first, SOURCE));
    assert.ok(isUniqueIn(third, SOURCE));
    assert.ok(isUniqueIn(first, `${SOURCE}\nlet a = 1; // two\nlet a = 1;`), 'another comment makes another line');
    assert.ok(!isUniqueIn(first, `${SOURCE}\n  let  a = 1;   //one`), 'white space makes no difference');
    assert.ok(!isUniqueIn(third, `${SOURCE}\n${SOURCE}`));
});

test('splitTrackedComments: refuses to guess the line of an edit', () => {
    const lines = linesOf(SOURCE);
    const [first, , third] = lines;
    assert.ok(first && third);
    assert.equal(relocate(first, 0, linesOf('let a = 1; // changed'), true), undefined, 'somebody else changed the comment');
    assert.equal(relocate(first, 0, linesOf('let a = 1;'), true), undefined, 'somebody else removed the comment');
    assert.equal(relocate(third, 0, linesOf('let other = 3;'), true), undefined, 'a new comment is about the code it was written for');
    assert.equal(relocate(third, 0, linesOf('let c = 3; // added'), true), undefined, 'there is a comment now');
    assert.equal(relocate(first, undefined, linesOf(`${SOURCE}\n${SOURCE}`), true), undefined, 'there are two such lines');
    assert.equal(relocate(first, undefined, lines, false), undefined, 'the line may be a copy of the one that was deleted');
    assert.equal(relocate({ code: '', comment: undefined }, undefined, linesOf('\n\n'), true), undefined, 'blank lines look the same');
});
