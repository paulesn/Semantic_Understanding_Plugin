import assert from 'node:assert/strict';
import { test } from 'node:test';
import { type CommentTemplate, newBlock, type SemanticBlock } from '../../../src/core/blocks/models.ts';
import {
    aboveDirectives,
    type CaretPosition,
    type DescriptionInsertion,
    insertionPoint,
    planDescription,
    planEmptyDescription,
    separatorBefore,
    summaryCaret,
} from '../../../src/core/edit/insertion.ts';
import { type CommentSyntax, C_STYLE, HASH_STYLE, JS_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { indentationOf } from '../../../src/core/text.ts';

const PYTHON = ['import os', '', 'class A:', '    def load(self):', '        return 1'];

function block(startLine: number, endLine: number, fields: Partial<SemanticBlock> = {}): SemanticBlock {
    return newBlock({ startLine, endLine, summary: 'load', kind: 'FUNCTION', hasExplicitDescription: false, ...fields });
}

/** Text after an insertion with the caret shown as `|`. */
function apply(lines: readonly string[], insertion: DescriptionInsertion | undefined): string {
    assert.ok(insertion);
    const result = [...lines.slice(0, insertion.line), ...insertion.text.slice(0, -1).split('\n'), ...lines.slice(insertion.line)];
    const { line, column } = insertion.caret;
    return result.map((text, index) => (index === line ? `${text.slice(0, column)}|${text.slice(column)}` : text)).join('\n');
}

test('insertion: goes above the block by default', () => {
    assert.deepEqual(insertionPoint(block(3, 4), 3, PYTHON), { line: 3, indent: '    ' });
});

test('insertion: an explicit insertion point follows edits above the block', () => {
    const documentedInside = block(1, 2, { insertionLine: 2, insertionIndent: '        ' });
    assert.deepEqual(insertionPoint(documentedInside, 3, PYTHON), { line: 4, indent: '        ' });
    // Without an explicit indentation the line at the insertion point decides
    assert.deepEqual(insertionPoint(block(1, 2, { insertionLine: 2 }), 3, PYTHON), { line: 4, indent: '        ' });
});

test('insertion: finds the end of the summary in every comment style', () => {
    const caret = (summary: string, ...lines: readonly string[]): CaretPosition =>
        summaryCaret(block(0, lines.length - 1, { summary, hasExplicitDescription: true }), 0, lines);
    assert.deepEqual(caret('Loads config', '// Loads config', 'f {', '}'), { line: 0, column: 15 });
    assert.deepEqual(caret('Loads config', '/**', ' * Loads config', ' */', 'f {', '}'), { line: 1, column: 15 });
    assert.deepEqual(caret('Loads config', '/** Loads config */', 'f {', '}'), { line: 0, column: 16 });
    assert.deepEqual(caret('Loads config', '{/* @step: Loads config */}', '<A />', '{/* @end */}'), { line: 0, column: 23 });
    // Placeholders of empty summaries do not occur in the text
    assert.deepEqual(caret('Semantic Step', '// @step:', 'f {', '}'), { line: 0, column: 9 });
    assert.deepEqual(caret('Semantic Step', '{/* @step: */}', 'f {', '}'), { line: 0, column: 10 });
    assert.deepEqual(caret('Escaped "text"', "'''", 'a', "'''"), { line: 0, column: 3 });
    const markup = ' * Loads {@code List<Row>} <b>now</b>';
    assert.deepEqual(caret('Loads List<Row> now', '/**', markup, ' */', 'f {', '}'), { line: 1, column: markup.length });
});

test('insertion: finds the summary inside of the docstring of a moved block', () => {
    const lines = ['', 'def load():', "    '''Loads config.", '', '    Details.', "    '''", '    return 1'];
    const documented = block(0, 5, { summary: 'Loads config.', hasExplicitDescription: true, docLines: { start: 1, end: 4 } });
    assert.deepEqual(summaryCaret(documented, 1, lines), { line: 2, column: 20 });
});

test('insertion: separates descriptions from the step above', () => {
    const separator = (lines: readonly string[], line: number, template: CommentTemplate, syntax = C_STYLE) =>
        separatorBefore(line, template, lines, syntax);
    const code = ['// @step: Load', '// Reads the file.', 'if (x) {', '}', '// @end', 'if (y) {', '}'];
    assert.equal(separator(code, 2, 'LINE_COMMENT'), '\n');
    assert.equal(separator(code, 1, 'LINE_COMMENT'), '\n');
    assert.equal(separator(code, 5, 'LINE_COMMENT'), '');
    // Doc comments cannot be mistaken for the description of a step
    assert.equal(separator(code, 2, 'DOC_COMMENT'), '');
    assert.equal(separator(code, 2, 'BLOCK_DOC_LINE'), '');

    const python = ['# @step: Load', 'if x:', '    pass'];
    assert.equal(separator(python, 1, 'HASH_COMMENT', HASH_STYLE), '\n');
    assert.equal(separator(python, 1, 'DOCSTRING', HASH_STYLE), '');
    assert.equal(separator(['{/* @step: List */}', '{rows.map((row) => (', '))}'], 1, 'JSX_COMMENT', JS_STYLE), '\n');
    assert.equal(separator(['// @step: Load', '', 'if (x) {', '}'], 2, 'LINE_COMMENT'), '');
});

test('insertion: separates descriptions from remarks on other code', () => {
    const cases = ['        // fall through', '    // ----', '    // NOLINTNEXTLINE', '    case 3:'];
    assert.equal(separatorBefore(1, 'LINE_COMMENT', cases, C_STYLE), '\n');
    assert.equal(separatorBefore(3, 'LINE_COMMENT', cases, C_STYLE), '\n');
    // Rulers and directives are never part of a description
    assert.equal(separatorBefore(2, 'LINE_COMMENT', cases.slice(1), C_STYLE), '');
});

/** Where a description of the block on the last of the `lines` goes. */
function lineAbove(commentTemplate: CommentTemplate, syntax: CommentSyntax, ...lines: string[]): number {
    const point = { line: lines.length - 1, indent: indentationOf(lines.at(-1) ?? '') };
    const { line, indent } = aboveDirectives(point, commentTemplate, lines, syntax);
    assert.equal(indent, point.indent);
    return line;
}

test('insertion: descriptions go above directives for the code below', () => {
    assert.equal(lineAbove('LINE_COMMENT', C_STYLE, 'a();', '// NOLINTNEXTLINE', '/* cppcheck-suppress foo */', 'if (b) {'), 1);
    assert.equal(lineAbove('BLOCK_DOC_LINE', JS_STYLE, '// @ts-ignore', '// prettier-ignore', '@A'), 0);
    // Ranges stay in front
    assert.equal(lineAbove('LINE_COMMENT', C_STYLE, '// NOLINTBEGIN', '// NOLINTNEXTLINE', 'if (b) {'), 1);
    assert.equal(lineAbove('LINE_COMMENT', C_STYLE, '// NOLINTBEGIN', 'if (b) {'), 1);
    assert.equal(lineAbove('LINE_COMMENT', C_STYLE, '// NOLINTNEXTLINE', '', 'if (b) {'), 2);

    assert.equal(lineAbove('JSX_COMMENT', JS_STYLE, '<ul>', '  {/* @ts-ignore */}', '  {rows.map(() => ('), 1);
    // This is text
    assert.equal(lineAbove('JSX_COMMENT', JS_STYLE, '  // @ts-ignore', '  {rows.map(() => ('), 1);

    const file = ['#!/usr/bin/env python', '# coding: utf-8', '# pylint: disable-next=foo', 'if a:'];
    assert.equal(lineAbove('HASH_COMMENT', HASH_STYLE, ...file), 2);
    // This belongs to another suite
    assert.equal(lineAbove('HASH_COMMENT', HASH_STYLE, '    # pylint: disable-next=foo', 'if a:'), 1);
});

test('insertion: descriptions stay out of strings and comments that look like directives', () => {
    assert.equal(lineAbove('LINE_COMMENT', C_STYLE, '/* Old:', '// NOLINTNEXTLINE */', 'if (b) {'), 2);
    assert.equal(lineAbove('LINE_COMMENT', JS_STYLE, 'a = `', '// prettier-ignore `', 'if (b) {'), 2);
    assert.equal(lineAbove('HASH_COMMENT', HASH_STYLE, 'a = """', '# noinspection A"""', 'if b:'), 2);
});

test('insertion: a description above a directive becomes the start of the block', () => {
    const lines = ['a();', '    // eslint-disable-next-line no-alert', '    if (b) {', '    }'];
    const target = { block: block(2, 3), live: { start: 2, end: 3 }, lines, syntax: JS_STYLE };
    const empty = planEmptyDescription(target);
    assert.equal(apply(lines, empty), 'a();\n    // |\n    // eslint-disable-next-line no-alert\n    if (b) {\n    }');
    assert.deepEqual(empty.blockLines, { start: 1, end: 4 });
    const described = planDescription(target, ['Warns']);
    assert.equal(apply(lines, described), 'a();\n    // Warns|\n    // eslint-disable-next-line no-alert\n    if (b) {\n    }');
    assert.deepEqual(described?.blockLines, { start: 1, end: 4 });
});

test('insertion: adds an empty docstring to the body of a moved function', () => {
    // The block was extracted before `import sys` was inserted
    const lines = ['import sys', 'import os', '', 'def load(path):', '    return 1'];
    const target = block(2, 3, { commentTemplate: 'DOCSTRING', insertionLine: 3, insertionIndent: '    ' });
    const insertion = planEmptyDescription({ block: target, live: { start: 3, end: 4 }, lines, syntax: HASH_STYLE });
    assert.equal(apply(lines, insertion), 'import sys\nimport os\n\ndef load(path):\n    """|"""\n    return 1');
    assert.deepEqual(insertion.blockLines, { start: 3, end: 5 });
});

test('insertion: adds an empty comment in the syntax of the language', () => {
    const lines = ['def f():', '    if ready:', '        go()'];
    const insertion = planEmptyDescription({ block: block(1, 2), live: { start: 1, end: 2 }, lines, syntax: HASH_STYLE });
    assert.equal(apply(lines, insertion), 'def f():\n    # |\n    if ready:\n        go()');
    assert.deepEqual(insertion.blockLines, { start: 1, end: 3 });
});

test('insertion: a description below a step is separated from it', () => {
    const lines = ['# @step: Start', 'if ready:', '    go()', '# @end'];
    const target = { block: block(1, 2), live: { start: 1, end: 2 }, lines, syntax: HASH_STYLE };
    const empty = planEmptyDescription(target);
    assert.equal(apply(lines, empty), '# @step: Start\n\n# |\nif ready:\n    go()\n# @end');
    const described = planDescription(target, ['Starts the engine']);
    assert.equal(apply(lines, described), '# @step: Start\n\n# Starts the engine|\nif ready:\n    go()\n# @end');
    assert.deepEqual(described?.blockLines, { start: 2, end: 4 });
});

test('insertion: a description of a clause is separated from the block below it', () => {
    const lines = ['} catch (e) {', '    if (b) {', '    }', '}'];
    const target = block(0, 3, { insertionLine: 1, insertionIndent: '    ', insertionSuffix: '\n' });
    const insertion = planDescription({ block: target, live: { start: 0, end: 3 }, lines, syntax: JS_STYLE }, ['Retries']);
    assert.equal(apply(lines, insertion), '} catch (e) {\n    // Retries|\n\n    if (b) {\n    }\n}');
    assert.deepEqual(insertion?.blockLines, { start: 0, end: 5 });
});

test('insertion: adds escaped, multi-line descriptions inside of the body', () => {
    const lines = ['def load(path):', '    return 1'];
    const target = block(0, 1, { commentTemplate: 'DOCSTRING', insertionLine: 1, insertionIndent: '    ' });
    const insertion = planDescription({ block: target, live: { start: 0, end: 1 }, lines, syntax: HASH_STYLE }, [
        'Loads """raw""" data.',
        'Returns 1.',
    ]);
    assert.equal(
        apply(lines, insertion),
        'def load(path):\n    """Loads \\"\\"\\"raw\\"\\"\\" data.|\n\n    Returns 1.\n    """\n    return 1',
    );
    assert.deepEqual(insertion?.blockLines, { start: 0, end: 5 });
});

test('insertion: places the caret behind the summary of block comments', () => {
    const lines = ['  render() {', '  }'];
    const target = (commentTemplate: CommentTemplate) => ({
        ...{ block: block(0, 1, { commentTemplate }), live: { start: 0, end: 1 } },
        ...{ lines, syntax: JS_STYLE },
    });
    assert.equal(apply(lines, planDescription(target('BLOCK_DOC_LINE'), ['Shows */ it.'])), '  /**\n   * Shows * / it.|\n   */\n  render() {\n  }');
    assert.equal(apply(lines, planDescription(target('JSX_COMMENT'), ['Shows it.', 'Twice.'])), '  {/* Shows it.| */}\n  {/* Twice. */}\n  render() {\n  }');
    assert.equal(planDescription(target('LINE_COMMENT'), []), undefined);
});
