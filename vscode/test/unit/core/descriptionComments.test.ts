import assert from 'node:assert/strict';
import { test } from 'node:test';
import type { CommentTemplate } from '../../../src/core/blocks/models.ts';
import { C_STYLE, HASH_STYLE, JAVA_STYLE, JS_STYLE, JSX_STYLE, JVM_STYLE } from '../../../src/core/lang/commentSyntax.ts';
import { emptyDescriptionComment, formatDescriptionComment } from '../../../src/core/lang/descriptionComments.ts';

/** An empty comment with `|` marking the caret. */
function empty(indent: string, template: CommentTemplate, syntax = C_STYLE): string {
    const { text, caretOffset } = emptyDescriptionComment(indent, template, syntax);
    return `${text.slice(0, caretOffset)}|${text.slice(caretOffset)}`;
}

function docstring(...lines: readonly string[]): string {
    return formatDescriptionComment(lines, '    ', 'DOCSTRING', HASH_STYLE);
}

test('descriptionComments: empty comments place the caret where the summary goes', () => {
    assert.equal(empty('    ', 'DOC_COMMENT'), '    /// |\n');
    assert.equal(empty('        ', 'LINE_COMMENT'), '        // |\n');
    assert.equal(empty('    ', 'HASH_COMMENT', HASH_STYLE), '    # |\n');
    assert.equal(empty('    ', 'BLOCK_DOC_LINE'), '    /**\n     * |\n     */\n');
    assert.equal(empty('    ', 'DOCSTRING', HASH_STYLE), '    """|"""\n');
    assert.equal(empty('  ', 'JSX_COMMENT', JS_STYLE), '  {/* | */}\n');
});

test('descriptionComments: line comments use the delimiters of the language', () => {
    assert.equal(empty('  ', 'LINE_COMMENT', HASH_STYLE), '  # |\n');
    assert.equal(empty('  ', 'LINE_COMMENT', JSX_STYLE), '  {/* | */}\n');
    assert.equal(formatDescriptionComment(['a', 'b'], '', 'LINE_COMMENT', HASH_STYLE), '# a\n# b\n');
    assert.equal(formatDescriptionComment(['a'], '', 'LINE_COMMENT', JS_STYLE), '// a\n');
    assert.equal(formatDescriptionComment([], '', 'LINE_COMMENT', JS_STYLE), '');
});

test('descriptionComments: formats block doc comments', () => {
    assert.equal(
        formatDescriptionComment(['Validates user credentials.', 'Returns false on expired tokens.'], '    ', 'BLOCK_DOC_LINE', C_STYLE),
        '    /**\n     * Validates user credentials.\n     * Returns false on expired tokens.\n     */\n',
    );
    assert.equal(formatDescriptionComment(['Skips src/*/x.'], '', 'BLOCK_DOC_LINE', C_STYLE), '/**\n * Skips src/ * /x.\n */\n');
});

test('descriptionComments: formats JSX comments one per line', () => {
    assert.equal(
        formatDescriptionComment(['Navigation header', 'Closes with */'], '  ', 'JSX_COMMENT', JS_STYLE),
        '  {/* Navigation header */}\n  {/* Closes with * / */}\n',
    );
});

test('descriptionComments: text never has an effect beyond its comment', () => {
    // Block comments nest in Kotlin, so `/*` would comment out the rest of the file
    assert.equal(formatDescriptionComment(['Handles /api/* here.'], '', 'BLOCK_DOC_LINE', JVM_STYLE), '/**\n * Handles /api/ * here.\n */\n');
    // A backslash continues a line comment on the next line in C and C++
    assert.equal(formatDescriptionComment(['Splits at \\', 'or C:\\temp\\ '], '', 'LINE_COMMENT', C_STYLE), '// Splits at \\.\n// or C:\\temp\\.\n');
    assert.equal(formatDescriptionComment(['Splits at \\'], '', 'DOC_COMMENT', C_STYLE), '/// Splits at \\.\n');
    // Up to C++14, ??/ is another way to write it
    assert.equal(formatDescriptionComment(['Really??/'], '', 'LINE_COMMENT', C_STYLE), '// Really??/.\n');
    // Java translates unicode escapes before it recognizes comments
    assert.equal(formatDescriptionComment(['In C:\\users'], '', 'BLOCK_DOC_LINE', JAVA_STYLE), '/**\n * In C:\\ users\n */\n');
    assert.equal(formatDescriptionComment(['Ends \\u002a\\u002f'], '', 'LINE_COMMENT', JAVA_STYLE), '// Ends \\ u002a\\ u002f\n');
    assert.equal(formatDescriptionComment(['In C:\\users'], '', 'LINE_COMMENT', JVM_STYLE), '// In C:\\users\n');
});

test('descriptionComments: formats docstrings like PEP 257', () => {
    assert.equal(docstring('Loads the config.'), '    """Loads the config."""\n');
    assert.equal(
        docstring('Loads the config.', 'Falls back to defaults.', 'Raises on bad YAML.'),
        '    """Loads the config.\n\n    Falls back to defaults.\n    Raises on bad YAML.\n    """\n',
    );
});

test('descriptionComments: escapes the contents of docstrings', () => {
    assert.equal(docstring('Splits on \\n and """.'), '    """Splits on \\\\n and \\"\\"\\"."""\n');
    assert.equal(docstring('Says "hi"'), '    """Says "hi\\""""\n');
    assert.equal(docstring('Adds """'), '    """Adds \\"\\"\\""""\n');
    assert.equal(docstring('Adds \\"'), '    """Adds \\\\\\""""\n');
    // On its own line the closing delimiter cannot merge with a trailing quote
    assert.equal(docstring('Says "hi"', 'More.'), '    """Says "hi"\n\n    More.\n    """\n');
    // A trailing backslash must not escape the closing delimiter
    assert.equal(docstring('Ends with \\'), '    """Ends with \\\\"""\n');
});
