import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { CommentTemplate } from '../../../src/core/blocks/models.ts';
import { C_STYLE, type CommentSyntax, HASH_STYLE, JS_STYLE, JSX_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { formatDescriptionComment } from '../../../src/core/lang/descriptionComments.ts';
import { type BlockContext, extractBlockContext } from '../../../src/core/llm/contextExtractor.ts';
import { buildPrompt, cleanResponse } from '../../../src/core/llm/promptBuilder.ts';

/** What is inserted into the code for a raw model response. */
function formatGeneratedComment(response: string, indent: string, template: CommentTemplate, syntax: CommentSyntax): string {
    return formatDescriptionComment(cleanResponse(response, syntax), indent, template, syntax);
}

const CONTEXT: BlockContext = {
    blockCode: 'if items.is_empty() {\n    return;\n}',
    beforeContext: 'let items = load();',
    afterContext: 'process(items);',
    blockKind: 'CONTROL_FLOW',
    indent: '    ',
    languageName: 'Rust',
    fenceTag: 'rust',
};

test('contextExtractor: extracts a block and its surroundings with clamped bounds', () => {
    const lines = [
        ...['fn outer() {', '    let x = 1;', '    if x > 0 {', '        println!("{}", x);', '    }'],
        ...['    let done = true;', '}'],
    ];
    const context = extractBlockContext(lines, { startLine: 2, endLine: 4, kind: 'CONTROL_FLOW', linesBefore: 10, linesAfter: 10 });
    assert.deepEqual(context, {
        blockCode: '    if x > 0 {\n        println!("{}", x);\n    }',
        beforeContext: 'fn outer() {\n    let x = 1;',
        afterContext: '    let done = true;\n}',
        blockKind: 'CONTROL_FLOW',
        indent: '    ',
        languageName: 'source',
        fenceTag: '',
    });
    const narrow = extractBlockContext(lines, { startLine: 2, endLine: 4, kind: 'CONTROL_FLOW', linesBefore: 1, linesAfter: 0 });
    assert.equal(narrow.beforeContext, '    let x = 1;');
    assert.equal(narrow.afterContext, '');
});

test('promptBuilder: contains the block and its surroundings', () => {
    const { systemPrompt, userPrompt } = buildPrompt(CONTEXT);
    assert.match(systemPrompt, /^You write concise, understanding-first descriptions for Rust code blocks\.\nOutput rules:\n- Line 1: /);
    assert.equal(
        userPrompt,
        [
            'Summarize the following Rust FLOW block.',
            '',
            ...['Context before block:', '```rust', 'let items = load();', '```'],
            '',
            ...['Target block to describe:', '```rust', 'if items.is_empty() {', '    return;', '}', '```'],
            '',
            ...['Context after block:', '```rust', 'process(items);', '```'],
        ].join('\n'),
    );
});

test('promptBuilder: leaves out blank surroundings and falls back to a neutral language name', () => {
    const { systemPrompt, userPrompt } = buildPrompt(extractBlockContext(['a', 'b'], { startLine: 0, endLine: 1, kind: 'STEP' }));
    assert.match(systemPrompt, /for source code blocks/);
    assert.equal(userPrompt, 'Summarize the following source STEP block.\n\nTarget block to describe:\n```\na\nb\n```');
});

test('promptBuilder: strips fences and comment prefixes from responses', () => {
    const raw = [
        ...['```rust', '/// Validates incoming QASM file list', '// Exits early when no files match the directory scan.'],
        ...['- Logs the missing directory path to stderr.', '```'],
    ].join('\r\n');
    assert.equal(
        formatGeneratedComment(raw, '    ', 'DOC_COMMENT', C_STYLE),
        '    /// Validates incoming QASM file list\n' +
            '    /// Exits early when no files match the directory scan.\n' +
            '    /// Logs the missing directory path to stderr.\n',
    );
    assert.equal(
        formatGeneratedComment('# Reads file contents safely\n# Closes descriptor automatically.', '    ', 'HASH_COMMENT', HASH_STYLE),
        '    # Reads file contents safely\n    # Closes descriptor automatically.\n',
    );
});

test('promptBuilder: removes the delimiters of any comment style', () => {
    assert.deepEqual(cleanResponse('"""Loads the config.\n\nFalls back to defaults."""', HASH_STYLE), ['Loads the config.', 'Falls back to defaults.']);
    assert.deepEqual(cleanResponse('{/* @step: Navigation header */}', JSX_STYLE), ['Navigation header']);
    assert.deepEqual(cleanResponse('/** Parses input. */', C_STYLE), ['Parses input.']);
});

test('promptBuilder: keeps at most four lines', () => {
    assert.deepEqual(cleanResponse('a\nb\n\nc\nd\ne', C_STYLE), ['a', 'b', 'c', 'd']);
    assert.deepEqual(cleanResponse('```\n```', C_STYLE), []);
});

test('promptBuilder: leaves out lines that would mean something to the extension or to tools', () => {
    // Models imitate the markers in the code around the block
    assert.deepEqual(cleanResponse('// @step(io): Load data\n// @desc: From disk.\n// @end', C_STYLE), ['Load data', 'From disk.']);
    assert.deepEqual(cleanResponse('Load data\n- @end\nregion Other\n#endregion\nFrom disk.', C_STYLE), ['Load data', 'From disk.']);
    assert.deepEqual(cleanResponse('@ts-nocheck\nLoad data // eslint-disable-line', JS_STYLE), []);
    assert.deepEqual(cleanResponse('Load data\n# type: ignore', HASH_STYLE), ['Load data']);
});

test('promptBuilder: removes control characters', () => {
    assert.deepEqual(cleanResponse('\u202eLoad\0 data\u2066\tfrom \u001b[1mdisk', C_STYLE), ['Load data\tfrom [1mdisk']);
});

test('promptBuilder: every line break ends a line of the answer', () => {
    for (const lineBreak of ['\n', '\r', '\r\n', '\u0085', '\u2028', '\u2029']) {
        assert.equal(formatGeneratedComment(`Sum up.${lineBreak}injected();`, '', 'DOC_COMMENT', C_STYLE), '/// Sum up.\n/// injected();\n');
    }
});

test('promptBuilder: formats docstrings and JSX comments', () => {
    assert.equal(
        formatGeneratedComment('Loads the config.\nFalls back to defaults.', '    ', 'DOCSTRING', HASH_STYLE),
        '    """Loads the config.\n\n    Falls back to defaults.\n    """\n',
    );
    assert.equal(formatGeneratedComment('// Shows the menu', '  ', 'JSX_COMMENT', JS_STYLE), '  {/* Shows the menu */}\n');
});

test('promptBuilder: line comments in hash languages never use slashes', () => {
    const syntax = { ...HASH_STYLE, stripPrefixes: ['#', '//'] };
    assert.equal(formatGeneratedComment('// Retries failed uploads', '', 'LINE_COMMENT', syntax), '# Retries failed uploads\n');
});
